package ai.silksocial.app.sim

import ai.silksocial.app.ai.DmReason
import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.ReplySlot
import ai.silksocial.app.ai.StreamingJsonArrayReader
import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.BotFollowerEntity
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.settings.AiPurpose
import kotlinx.serialization.json.JsonObject

/** Replies: lazy thread discussions (streamed incrementally!), replies under user posts and answers to user comments. */
class ConversationEngine(private val w: World, private val actions: BotActions? = null) {

    private fun ownerPidOf(post: PostEntity): Long = when {
        post.feedProfileId > 0 -> post.feedProfileId
        post.profileId > 0 -> post.profileId
        else -> w.settings.activeProfileId
    }

    private suspend fun newSeeds(n: Int, pid: Long, matchBio: Boolean = false): List<Archetypes.PersonaSeed> {
        if (n <= 0) return emptyList()
        val profile = w.db.profiles().get(pid) ?: w.activeProfile()
        val topics = w.userTopics(profile).filter { it in Topics.all }
        return Archetypes.pick(
            count = n,
            rnd = w.rnd,
            language = w.settings.botLanguage,
            userTopics = topics,
            personalization = if (matchBio) w.settings.personalization.coerceAtMost(0.6f) else w.settings.personalization * 0.4f,
            hasUserBio = matchBio && !profile?.bio.isNullOrBlank(),
        )
    }

    /** Calls to action of the human post this thread belongs to (for natural "I'll DM you" style replies). */
    private fun intentsOf(post: PostEntity): Set<Intent> =
        if (post.authorKind == AuthorKind.USER) Intents.detect(post.text) else emptySet()

    /**
     * Writes replies to [target] with incremental streaming so replies pop in one by one.
     * Replies that answer a user post or user reply create notifications.
     */
    private suspend fun writeReplies(
        target: PostEntity,
        slots: List<ReplySlot>,
        newLevel: Int,
        allowNested: Boolean,
        realtime: Boolean,
    ): List<PostEntity> {
        if (slots.isEmpty()) return emptyList()
        val s = w.settings
        val pid = ownerPidOf(target)
        val profile = w.db.profiles().get(pid) ?: w.activeProfile()
        val ctx = w.promptContext(profile)
        val thread = w.threadLines(target)
        val targetLabel = thread.last().second.label
        val sysPrompt = Prompts.system(ctx)
        val userPrompt = Prompts.threadReplies(ctx, thread.map { it.second }, targetLabel, slots, allowNested, intentsOf(target))
        val tokens = w.approxTokens(slots.map { it.length }, 30)

        // Names already speaking in this thread (and the human) can not be reused by a "new" account.
        val threadAuthors = w.db.bots().getMany(
            (w.db.bots().repliedUnder(target.id) + thread.mapNotNull { (p, _) -> p.authorId.takeIf { p.authorKind == AuthorKind.BOT } }).distinct(),
        )
        val avoidNames = w.takenNames(pid, threadAuthors.map { it.name } + listOfNotNull(profile?.name, profile?.handle))
        val avoidHandles = setOfNotNull(profile?.handle?.lowercase()) + threadAuthors.map { it.handle.lowercase() }
        // Existing personas are chosen explicitly (e.g. the author answering back); one reply each per batch.
        val usedBotIds = mutableSetOf<String>()

        val now = System.currentTimeMillis()
        val span = (now - target.createdAt).coerceAtLeast(60_000L)
        val forceRuleAvatars = Prompts.rulesMentionAvatars(ctx.customRules)
        var batchAvatarHint: String? = null
        val created = mutableListOf<PostEntity>()
        val createdBySlot = mutableMapOf<Int, PostEntity>()
        val committedSlots = mutableSetOf<Int>()
        var itemIdx = 0
        // Global slot indices of the request in flight ("s" in the answer is 1-based within it).
        var batch: List<Int> = slots.indices.toList()

        suspend fun commitReply(item: JsonObject) {
            val i = itemIdx++
            val local = (((item.int("s") ?: item.int("slot")) ?: (i + 1)) - 1).coerceIn(0, batch.lastIndex)
            val idx = batch[local]
            if (!committedSlots.add(idx)) return
            val slot = slots[idx]
            val rawText = item.str("t") ?: item.str("text") ?: item.str("content") ?: item.str("reply") ?: item.str("body") ?: item.str("message") ?: run {
                committedSlots.remove(idx); return
            }
            val ownNames = listOfNotNull(slot.existing?.name, slot.existing?.handle, item.str("n"))
            val text = w.cleanText(rawText, 1500, ownNames)
            if (!TextGuard.isValidReply(text, slot.length, ownNames)) { committedSlots.remove(idx); return }
            // The same reply twice (small models loop) is dropped.
            if (created.any { it.text.equals(text, ignoreCase = true) }) { committedSlots.remove(idx); return }

            item.str("av")?.let { MediaSearch.cleanQuery(it, maxWords = 3) }?.takeIf { it.length >= 2 }?.let {
                batchAvatarHint = it
            }

            val bot = slot.existing?.let { e -> w.db.bots().get(e.id)?.takeIf { it.id !in usedBotIds } }
                ?: if (slot.existing != null) null else w.insertBots(
                    listOf(
                        w.personas.fromJson(
                            item, slot.newSeed, newLevel, s.internetAvatarShare, w.rnd, now, ownerProfileId = pid,
                            avoidNames = avoidNames, avoidHandles = avoidHandles, language = s.botLanguage,
                            forceTopicAvatar = forceRuleAvatars, fallbackAvatarHint = batchAvatarHint,
                        ),
                    ),
                ).firstOrNull()
            if (bot == null) { committedSlots.remove(idx); return }
            usedBotIds += bot.id
            avoidNames += NickPool.normalize(bot.name)

            val toSlot = if (allowNested) item.int("to")?.takeIf { it != idx + 1 } else null
            val parent = toSlot?.let { createdBySlot[it] } ?: target
            val createdAt = if (realtime) {
                now - w.rnd.nextLong(0, 20_000L) + i * 1000L
            } else {
                (target.createdAt + (span * w.rnd.nextDouble(0.05, 0.95)).toLong()).coerceAtMost(now)
            }.coerceAtLeast(parent.createdAt + 1000L).coerceAtMost(now)
            val likes = (parent.likes * w.rnd.nextDouble(0.0, 0.12) + w.rnd.nextInt(0, 6)).toInt()
            val stats = intArrayOf(likes * w.rnd.nextInt(8, 25), likes, 0, (likes * 0.05).toInt())
            val reply = w.postEntity(bot, text, w.hashtags(text, emptyList()), parent.topic, createdAt, stats, parent)

            w.db.posts().insert(reply)
            createdBySlot[idx + 1] = reply
            if (parent.id != target.id) {
                w.db.posts().addCounters(parent.id, replies = 1)
            }
            w.db.posts().addGenerated(parent.id, 1)
            w.db.posts().syncReplyCounts(listOf(parent.id))
            w.db.bots().touch(listOf(bot.id), now)

            if (slot.attachImage && text.length <= 200) {
                (item.str("img") ?: item.str("image_query"))
                    ?.let { MediaSearch.cleanQuery(it, maxWords = 4) }
                    ?.takeIf { it.isNotBlank() && ImageScoring.isConcreteQuery(it) }
                    ?.let { q ->
                        val preferGif = q.contains("gif", true) || q.contains("meme", true) || q.contains("reaction", true)
                        w.attachTopicImageAsync(reply.id, q, preferGif = preferGif)
                    }
            }

            if (parent.authorKind == AuthorKind.USER) {
                w.db.bots().promote(reply.authorId, Persistence.REFERENCED)
                w.notifications.push(parent.profileId, NotifKind.REPLY, "reply:${reply.id}", parent.id, reply.id, listOf(reply.authorId))
            } else if (profile != null && reply.text.contains("@${profile.handle}", ignoreCase = true)) {
                w.db.bots().promote(reply.authorId, Persistence.REFERENCED)
                w.notifications.push(profile.id, NotifKind.MENTION, "mention:${reply.id}", parent.id, reply.id, listOf(reply.authorId))
            }

            created += reply
        }

        var raw: String
        if (s.fastMode) {
            val reader = StreamingJsonArrayReader()
            raw = w.ai.textStream(sysPrompt, userPrompt, json = true, maxTokens = tokens, purpose = AiPurpose.REPLIES) { delta ->
                for (obj in reader.feed(delta)) {
                    commitReply(obj)
                }
            }
            if (created.size < slots.size && raw.isNotBlank()) {
                JsonExtract.items(raw, "replies").forEach { commitReply(it) }
            }
        } else {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens, purpose = AiPurpose.REPLIES)
            JsonExtract.items(raw, "replies").forEach { commitReply(it) }
        }
        if (created.isEmpty()) {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens, temperature = 0.7f, purpose = AiPurpose.REPLIES)
            val items = JsonExtract.items(raw, "replies")
            if (items.isEmpty()) throw IllegalStateException("Model returned no replies")
            items.forEach { commitReply(it) }
            if (created.isEmpty()) throw IllegalStateException("Model returned only empty or broken replies")
        }
        // Small local models sometimes stop after one or two replies: ask once more for the missing slots.
        val missing = slots.indices.filter { it !in committedSlots }
        if (slots.size >= 3 && missing.size * 2 > slots.size) {
            try {
                batch = missing
                itemIdx = 0
                val retryThread = w.threadLines(target).map { it.second }
                val retryPrompt = Prompts.threadReplies(ctx, retryThread, targetLabel, missing.map { slots[it] }, allowNested, intentsOf(target))
                val more = w.ai.text(sysPrompt, retryPrompt, json = true, maxTokens = w.approxTokens(missing.map { slots[it].length }, 30), purpose = AiPurpose.REPLIES)
                JsonExtract.items(more, "replies").forEach { commitReply(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // The first batch is already saved; a failed top-up is not an error.
            }
        }
        return created
    }

    private fun stanceAndLength(controversy: Float) = Pair(
        ContentPlanner.pickStance(w.rnd, controversy, w.settings.harshness),
        ContentPlanner.pickReplyLength(w.rnd, w.settings.lengthBias),
    )

    private fun shouldAttachReplyImage(): Boolean =
        w.settings.botImageShare > 0.01f && w.rnd.nextFloat() < (w.settings.botImageShare * 0.25f)

    /** Saved personas that have not spoken under [target] yet. */
    private suspend fun freshSaved(pid: Long, target: PostEntity): List<BotEntity> {
        val already = w.db.bots().repliedUnder(target.id).toSet()
        return w.db.bots().saved(pid).filter { it.id != target.authorId && it.id !in already }.shuffled(w.rnd)
    }

    /** Lazy discussion under any bot post, generated when the user opens the thread. */
    suspend fun threadReplies(postId: String, count: Int) {
        val target = w.db.posts().get(postId) ?: return
        w.db.posts().resyncGenerated(postId)
        val pid = ownerPidOf(target)
        val saved = freshSaved(pid, target)
        val existingCount = (0 until count).count { saved.isNotEmpty() && w.rnd.nextFloat() < 0.2f }.coerceAtMost(saved.size)
        val seeds = newSeeds(count - existingCount, pid)
        val controversy = if (target.authorKind == AuthorKind.USER) target.controversy else w.rnd.nextDouble(2.0, 8.0).toFloat()
        val slots = saved.take(existingCount).map { b ->
            val (st, len) = stanceAndLength(controversy)
            ReplySlot(w.existingPersona(b, false), null, st, len, attachImage = shouldAttachReplyImage())
        } + seeds.map { seed ->
            val (st, len) = stanceAndLength(controversy)
            ReplySlot(null, seed, st, len, attachImage = shouldAttachReplyImage())
        }
        val level = if (target.authorKind == AuthorKind.USER) Persistence.REFERENCED else Persistence.EPHEMERAL
        writeReplies(target, slots.shuffled(w.rnd), level, allowNested = slots.size >= 3, realtime = false)
    }

    /** Replies under the user's own post, scheduled by the promotion engine. */
    suspend fun userPostReplies(postId: String, count: Int, mentionIds: List<String>) {
        var target = w.db.posts().get(postId) ?: return
        w.db.posts().resyncGenerated(postId)
        // Ensure Vision describes the photo before bots reply to it, avoiding blind hallucinations.
        if (target.imagePath != null && target.imageDescription.isNullOrBlank() && w.ai.visionAvailable()) {
            runCatching {
                val b64 = w.media.base64ForVision(target.imagePath!!)
                if (b64 != null) {
                    val desc = w.ai.vision(Prompts.visionSystem(w.settings.botLanguage), Prompts.VISION_USER, b64)
                    val clean = JsonExtract.clean(desc).take(800)
                    if (clean.isNotBlank()) {
                        w.db.posts().setImageDescription(postId, clean)
                        target = target.copy(imageDescription = clean)
                    }
                }
            }
        }
        val pid = ownerPidOf(target)
        val topics = target.topic.split(',').filter { it.isNotBlank() }
        val already = w.db.bots().repliedUnder(target.id).toSet()
        val mentioned = w.db.bots().getMany(mentionIds).filter { it.id !in already }
        val saved = w.db.bots().saved(pid).filter { b -> b.id !in mentionIds && b.id !in already }
        val relevant = saved.filter { b -> b.interests.split(',').any { it in topics } }.shuffled(w.rnd)
        val followers = w.db.botFollowers().followerIds(target.profileId).toSet()
        val fans = saved.filter { it.id in followers }.shuffled(w.rnd)
        val existing = mutableListOf<BotEntity>()
        existing += mentioned
        var remaining = (count - existing.size).coerceAtLeast(0)
        repeat(remaining) {
            val r = w.rnd.nextFloat()
            val pick = when {
                r < 0.30f -> relevant.firstOrNull { it !in existing }
                r < 0.42f -> fans.firstOrNull { it !in existing }
                else -> null
            }
            if (pick != null) existing += pick
        }
        remaining = (count - existing.size).coerceAtLeast(0)
        val seeds = newSeeds(remaining, pid, matchBio = true)
        val slots = existing.map { b ->
            val (st, len) = stanceAndLength(target.controversy)
            ReplySlot(w.existingPersona(b, false), null, st, len, attachImage = shouldAttachReplyImage())
        } + seeds.map { seed ->
            val (st, len) = stanceAndLength(target.controversy)
            ReplySlot(null, seed, st, len, attachImage = shouldAttachReplyImage())
        }
        if (slots.isEmpty()) return
        val created = writeReplies(target, slots, Persistence.REFERENCED, allowNested = slots.size >= 3, realtime = true)
        actions?.afterRepliesToUserPost(target, created)
    }

    /** Generates a bot quote-post reacting to a human's post and places it near the top of the For You feed. */
    suspend fun quoteUserPost(postId: String) {
        val post = w.db.posts().get(postId) ?: return
        val pid = ownerPidOf(post)
        val profile = w.db.profiles().get(post.profileId) ?: w.activeProfile()
        val topics = post.topic.split(',').filter { it.isNotBlank() }
        val pool = w.db.bots().random(pid, 40)
        val bot = pool.firstOrNull { b -> b.interests.split(',').any { it in topics } } ?: pool.firstOrNull() ?: return
        val ctx = w.promptContext(profile)
        val stance = ContentPlanner.pickStance(w.rnd, post.controversy, w.settings.harshness)
        val raw = w.ai.text(
            Prompts.system(ctx),
            Prompts.quotePost(
                ctx, w.existingPersona(bot, false),
                profile?.name ?: "User", profile?.handle ?: "user", post.text, stance,
            ),
            json = true, maxTokens = 200, purpose = AiPurpose.FEED,
        )
        val obj = JsonExtract.firstObject(raw)
        val rawText = obj?.str("t") ?: obj?.str("text") ?: obj?.str("comment") ?: return
        val text = w.cleanText(rawText, 320, listOf(bot.name, bot.handle))
        if (!TextGuard.isValidPost(text, ownNames = listOf(bot.name, bot.handle))) return

        val now = System.currentTimeMillis()
        val stats = EngagementPlanner.botPostStats(bot.followers, 4, w.rnd, w.settings.popularity)
        val quote = w.postEntity(
            bot = bot,
            text = text,
            tags = w.hashtags(text, emptyList()),
            topic = post.topic,
            createdAt = now,
            stats = stats,
            quotedPostId = post.id,
        )
        val slot = (w.db.posts().minSlot(pid) ?: 1_000_000L) - 1
        w.db.posts().insert(quote)
        w.db.posts().setSlot(quote.id, slot)
        w.db.posts().addCounters(post.id, reposts = 1)
        w.db.bots().promote(bot.id, Persistence.REFERENCED, now)
        w.notifications.push(post.profileId, NotifKind.QUOTE, "quote:${quote.id}", post.id, quote.id, listOf(bot.id))
    }

    /** The author (and sometimes others) answer the user's comment, and act on what the user asked. */
    suspend fun replyBack(userReplyId: String, mentionIds: List<String>, authorForced: Boolean) {
        val reply = w.db.posts().get(userReplyId) ?: return
        val parent = reply.replyToId?.let { w.db.posts().get(it) }
        val intents = Intents.detect(reply.text)
        val slots = mutableListOf<ReplySlot>()
        val used = mutableSetOf<String>()
        val controversy = parent?.controversy ?: 4f
        val asksAuthor = intents.isNotEmpty()
        if (parent != null && parent.authorKind == AuthorKind.BOT && (authorForced || asksAuthor || parent.authorId in mentionIds)) {
            w.db.bots().get(parent.authorId)?.let { b ->
                val (st, len) = stanceAndLength(controversy)
                slots += ReplySlot(w.existingPersona(b), null, st, len, attachImage = shouldAttachReplyImage())
                used += b.id
            }
        }
        w.db.bots().getMany(mentionIds).filter { it.id !in used }.forEach { b ->
            val (st, len) = stanceAndLength(controversy)
            slots += ReplySlot(w.existingPersona(b), null, st, len, attachImage = shouldAttachReplyImage())
            used += b.id
        }
        if (w.rnd.nextFloat() < 0.3f) {
            val siblings = parent?.let { w.db.posts().replies(it.id) }?.filter { it.authorKind == AuthorKind.BOT && it.authorId !in used }
            val other = siblings?.randomOrNull(w.rnd)?.let { w.db.bots().get(it.authorId) }
            val (st, len) = stanceAndLength(controversy)
            slots += if (other != null) ReplySlot(w.existingPersona(other, false), null, st, len)
            else ReplySlot(null, newSeeds(1, ownerPidOf(reply)).first(), st, len)
        }
        if (slots.isNotEmpty()) {
            val created = writeReplies(reply, slots, Persistence.REFERENCED, allowNested = false, realtime = true)
            for (r in created) {
                val bot = w.db.bots().get(r.authorId) ?: continue
                if (bot.persistence < Persistence.SAVED) continue
                val note = "User replied to you: \"${reply.text.take(80)}\"; you answered: \"${r.text.take(80)}\". " + bot.relationNote
                w.db.bots().setRelationNote(bot.id, note.take(400))
            }
        }
        // The user asked the bot to do something in the thread: it really does it.
        val asked = parent?.takeIf { it.authorKind == AuthorKind.BOT }?.let { w.db.bots().get(it.authorId) }
            ?: mentionIds.firstOrNull()?.let { w.db.bots().get(it) }
        if (asked != null && intents.isNotEmpty()) {
            if (Intent.FOLLOW in intents && w.rnd.nextFloat() < 0.7f) {
                if (w.db.botFollowers().insert(BotFollowerEntity(reply.profileId, asked.id)) > 0) {
                    w.db.profiles().addFollowers(reply.profileId, 1)
                    w.notifications.push(reply.profileId, NotifKind.FOLLOW, "follow:${System.currentTimeMillis() / 3_600_000L}", actorIds = listOf(asked.id))
                }
            }
            if (Intent.DM in intents) {
                actions?.scheduleOpener(reply.profileId, asked.id, DmReason.REPLY_ASKED_DM, reply.text, delayMs = w.rnd.nextLong(8_000, 40_000))
            }
        }
    }
}
