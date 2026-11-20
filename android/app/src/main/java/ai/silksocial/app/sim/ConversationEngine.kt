package ai.silksocial.app.sim

import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.ReplySlot
import ai.silksocial.app.ai.StreamingJsonArrayReader
import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.PostEntity
import kotlinx.serialization.json.JsonObject

/** Replies: lazy thread discussions (streamed incrementally!), replies under user posts and answers to user comments. */
class ConversationEngine(private val w: World) {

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
            personalization = if (matchBio) w.settings.personalization.coerceAtLeast(0.75f) else w.settings.personalization * 0.5f,
            hasUserBio = matchBio && !profile?.bio.isNullOrBlank(),
        )
    }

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
        val userPrompt = Prompts.threadReplies(ctx, thread.map { it.second }, targetLabel, slots, allowNested)
        val tokens = w.approxTokens(slots.map { it.length }, 45)

        val now = System.currentTimeMillis()
        val span = (now - target.createdAt).coerceAtLeast(60_000L)
        val created = mutableListOf<PostEntity>()
        val createdBySlot = mutableMapOf<Int, PostEntity>()
        val committedSlots = mutableSetOf<Int>()
        var itemIdx = 0

        suspend fun commitReply(item: JsonObject) {
            val i = itemIdx++
            val idx = (((item.int("s") ?: item.int("slot")) ?: (i + 1)) - 1).coerceIn(0, slots.lastIndex)
            if (!committedSlots.add(idx)) return
            val slot = slots[idx]
            val rawText = item.str("t") ?: item.str("text") ?: item.str("content") ?: item.str("reply") ?: item.str("body") ?: item.str("message") ?: run {
                committedSlots.remove(idx); return
            }
            val text = w.cleanText(rawText, 1500)
            if (text.isBlank()) { committedSlots.remove(idx); return }

            val bot = slot.existing?.let { e -> w.db.bots().get(e.id) }
                ?: w.insertBots(listOf(w.personas.fromJson(item, slot.newSeed, newLevel, s.internetAvatarShare, w.rnd, now, ownerProfileId = pid))).firstOrNull()
                ?: run { committedSlots.remove(idx); return }

            val replyTo = item.str("to") ?: item.str("reply_to")
            val parent = replyTo?.trim()?.toIntOrNull()?.let { createdBySlot[it] } ?: target
            val createdAt = if (realtime) {
                now - w.rnd.nextLong(0, 20_000L) + i * 1000L
            } else {
                (target.createdAt + (span * w.rnd.nextDouble(0.05, 0.95)).toLong()).coerceAtMost(now)
            }.coerceAtLeast(parent.createdAt + 1000L).coerceAtMost(now)
            val likes = (parent.likes * w.rnd.nextDouble(0.0, 0.12) + w.rnd.nextInt(0, 6)).toInt()
            val stats = intArrayOf(likes * w.rnd.nextInt(8, 25), likes, 0, (likes * 0.05).toInt())
            val reply = w.postEntity(bot, text, w.hashtags(text, emptyList()), parent.topic, createdAt, stats, parent)

            w.db.posts().insert(reply)
            w.db.posts().addGenerated(parent.id, 1)
            w.db.posts().syncReplyCounts(listOf(parent.id))
            w.db.bots().touch(listOf(bot.id), now)

            (item.str("img") ?: item.str("image_query"))?.let { q ->
                val preferGif = q.contains("gif", true) || q.contains("meme", true) || q.contains("reaction", true)
                w.attachTopicImageAsync(reply.id, q, preferGif = preferGif)
            }

            if (parent.authorKind == AuthorKind.USER) {
                w.db.bots().promote(reply.authorId, Persistence.REFERENCED)
                w.notifications.push(parent.profileId, NotifKind.REPLY, "reply:${reply.id}", parent.id, reply.id, listOf(reply.authorId))
            } else if (profile != null && reply.text.contains("@${profile.handle}", ignoreCase = true)) {
                w.db.bots().promote(reply.authorId, Persistence.REFERENCED)
                w.notifications.push(profile.id, NotifKind.MENTION, "mention:${reply.id}", parent.id, reply.id, listOf(reply.authorId))
            }

            created += reply
            createdBySlot[((item.int("s") ?: item.int("slot")) ?: (i + 1))] = reply
        }

        var raw: String
        if (s.fastMode) {
            val reader = StreamingJsonArrayReader()
            raw = w.ai.textStream(sysPrompt, userPrompt, json = true, maxTokens = tokens) { delta ->
                for (obj in reader.feed(delta)) {
                    commitReply(obj)
                }
            }
            if (created.size < slots.size && raw.isNotBlank()) {
                JsonExtract.items(raw, "replies").forEach { commitReply(it) }
            }
        } else {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens)
            JsonExtract.items(raw, "replies").forEach { commitReply(it) }
        }
        if (created.isEmpty()) {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens, temperature = 0.7f)
            val items = JsonExtract.items(raw, "replies")
            if (items.isEmpty()) throw IllegalStateException("Model returned no replies")
            items.forEach { commitReply(it) }
        }
        return created
    }

    private fun stanceAndLength(controversy: Float) = Pair(
        ContentPlanner.pickStance(w.rnd, controversy, w.settings.harshness),
        ContentPlanner.pickReplyLength(w.rnd, w.settings.lengthBias),
    )

    private fun shouldAttachReplyImage(): Boolean =
        w.settings.botImageShare > 0.01f && w.rnd.nextFloat() < (w.settings.botImageShare * 0.6f)

    /** Lazy discussion under any bot post, generated when the user opens the thread. */
    suspend fun threadReplies(postId: String, count: Int) {
        val target = w.db.posts().get(postId) ?: return
        val pid = ownerPidOf(target)
        val saved = w.db.bots().saved(pid).filter { it.id != target.authorId }.shuffled(w.rnd)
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
        writeReplies(target, slots.shuffled(w.rnd), level, allowNested = false, realtime = false)
    }

    /** Replies under the user's own post, scheduled by the promotion engine. */
    suspend fun userPostReplies(postId: String, count: Int, mentionIds: List<String>) {
        var target = w.db.posts().get(postId) ?: return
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
        val mentioned = w.db.bots().getMany(mentionIds)
        val saved = w.db.bots().saved(pid).filter { b -> b.id !in mentionIds }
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
        writeReplies(target, slots, Persistence.REFERENCED, allowNested = false, realtime = true)
    }

    /** The author (and sometimes others) answer the user's comment. */
    suspend fun replyBack(userReplyId: String, mentionIds: List<String>, authorForced: Boolean) {
        val reply = w.db.posts().get(userReplyId) ?: return
        val parent = reply.replyToId?.let { w.db.posts().get(it) }
        val slots = mutableListOf<ReplySlot>()
        val used = mutableSetOf<String>()
        val controversy = parent?.controversy ?: 4f
        if (parent != null && parent.authorKind == AuthorKind.BOT && (authorForced || parent.authorId in mentionIds)) {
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
        if (slots.isEmpty()) return
        val created = writeReplies(reply, slots, Persistence.REFERENCED, allowNested = false, realtime = true)
        for (r in created) {
            val bot = w.db.bots().get(r.authorId) ?: continue
            if (bot.persistence < Persistence.SAVED) continue
            val note = "User replied to you: \"${reply.text.take(80)}\"; you answered: \"${r.text.take(80)}\". " + bot.relationNote
            w.db.bots().setRelationNote(bot.id, note.take(400))
        }
    }
}
