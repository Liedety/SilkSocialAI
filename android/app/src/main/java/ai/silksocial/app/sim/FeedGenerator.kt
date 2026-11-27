package ai.silksocial.app.sim

import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.NewPersonaSlot
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.StreamingJsonArrayReader
import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.obj
import ai.silksocial.app.ai.str
import ai.silksocial.app.ai.strList
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.PollEntity
import ai.silksocial.app.data.db.PostEntity
import kotlinx.serialization.json.JsonObject
import kotlin.math.floor
import kotlin.math.pow

/** Generates feed pages with brand new personas (streamed incrementally!), and organic posts from saved personas. */
class FeedGenerator(private val w: World) {

    /**
     * One request creates [count] new personas, each with a post. [saved] marks the core world.
     * [prepend] puts the page on top of the feed (pull to refresh) instead of the bottom.
     * When [replaceFeed] is true, old posts in "For you" are cleared as soon as the first fresh post arrives.
     */
    suspend fun generatePage(count: Int, saved: Boolean, prepend: Boolean, replaceFeed: Boolean = false) {
        val s = w.settings
        val profile = w.activeProfile()
        val pid = profile?.id ?: s.activeProfileId
        val ctx = w.promptContext(profile, withAvoid = true)
        val seeds = Archetypes.pick(
            count = count,
            rnd = w.rnd,
            language = s.botLanguage,
            userTopics = ctx.userTopics.filter { it in Topics.all },
            personalization = s.personalization,
            hasUserBio = !profile?.bio.isNullOrBlank() || ctx.userTopics.isNotEmpty(),
        )
        // Only pull explicitly SAVED bots (people the user interacted with), never random EPHEMERAL ones,
        // and cap recurring slots strictly so fresh newcomers always dominate the feed.
        val savedPool = if (!saved) w.db.bots().random(pid, count, Persistence.SAVED) else emptyList()
        val recurringTarget = when {
            savedPool.isEmpty() -> 0
            count <= 3 -> if (w.rnd.nextFloat() < 0.35f) 1 else 0
            else -> (count * 0.2f).toInt().coerceIn(1, 2).coerceAtMost(savedPool.size)
        }
        val recurringBySlot = savedPool.take(recurringTarget).mapIndexed { idx, bot -> idx to bot }.toMap()

        val specsAndBots = seeds.mapIndexed { idx, seed ->
            val existingBot = recurringBySlot[idx]
            val spec = if (existingBot != null) {
                val arch = Archetypes.byId(existingBot.archetype)
                ContentPlanner.spec(
                    w.rnd, existingBot.interests.split(',').filter { it.isNotBlank() }.ifEmpty { seed.topics },
                    existingBot.archetype, arch?.lengthBias ?: 0f, s.lengthBias,
                    s.personalization, ctx.trends, ctx.userTopics,
                )
            } else {
                ContentPlanner.spec(
                    w.rnd, seed.topics, seed.archetype.id, seed.archetype.lengthBias, s.lengthBias,
                    s.personalization, ctx.trends, ctx.userTopics,
                )
            }
            Triple(seed, existingBot, spec)
        }
        val nonPollIdx = specsAndBots.indices.filter { specsAndBots[it].third.kind != PostKind.POLL }
        val exactPhotos = if (s.botImageShare > 0.01f) nonPollIdx.size * s.botImageShare else 0f
        val photoTarget = floor(exactPhotos).toInt() +
            if (exactPhotos > 0f && w.rnd.nextFloat() < (exactPhotos - floor(exactPhotos))) 1 else 0
        val photoIndices = nonPollIdx.shuffled(w.rnd).take(photoTarget).toSet()

        val slots = specsAndBots.mapIndexed { idx, (seed, existingBot, rawSpec) ->
            val isPhoto = idx in photoIndices
            val spec = if (isPhoto) rawSpec.copy(length = Length.SHORT) else rawSpec
            val existingPersona = existingBot?.let { w.existingPersona(it, withRecent = true) }
            NewPersonaSlot(seed, spec, attachImage = isPhoto, existing = existingPersona)
        }.shuffled(w.rnd)
        val sysPrompt = Prompts.system(ctx)
        val userPrompt = Prompts.feedPage(ctx, slots)
        val tokens = w.approxTokens(slots.mapNotNull { it.spec?.length }, 30)
        val now = System.currentTimeMillis()
        val level = if (saved) Persistence.SAVED else Persistence.EPHEMERAL
        val forceRuleAvatars = Prompts.rulesMentionAvatars(ctx.customRules)

        var clearedForReplace = false
        var streamedPosts = 0
        var attachedImages = 0
        var batchAvatarHint: String? = null
        val committedSlots = mutableSetOf<Int>()
        val avoidNames = w.takenNames(pid, listOfNotNull(profile?.name, profile?.handle))
        val avoidHandles = setOfNotNull(profile?.handle?.lowercase())
        var nextSlot = if (prepend) {
            (w.db.posts().minSlot(pid) ?: 1_000_000L) - 1
        } else {
            (w.db.posts().maxSlot(pid) ?: 1_000_000L) + 1
        }
        var itemIndex = 0

        suspend fun commitItem(item: JsonObject): PostEntity? {
            val idx = itemIndex++
            val slotIdx = (((item.int("s") ?: item.int("slot")) ?: (idx + 1)) - 1).coerceIn(0, slots.lastIndex)
            if (!committedSlots.add(slotIdx)) return null
            val slot = slots[slotIdx]
            val postObj = item.obj("post") ?: item
            val rawText = postObj.str("t") ?: postObj.str("text") ?: postObj.str("content") ?: postObj.str("body")
                ?: postObj.str("tweet") ?: postObj.str("message") ?: item.str("t") ?: item.str("text") ?: item.str("content")
                ?: run { committedSlots.remove(slotIdx); return null }
            val ownNames = listOfNotNull(slot.existing?.name, item.str("n"))
            val text = w.cleanText(rawText, slot.spec?.length?.maxChars?.times(2) ?: 2400, ownNames)
            val isPoll = slot.spec?.kind == PostKind.POLL
            if (!TextGuard.isValidPost(text, isPoll, ownNames)) { committedSlots.remove(slotIdx); return null }

            item.str("av")?.let { MediaSearch.cleanQuery(it, maxWords = 3) }?.takeIf { it.length >= 2 }?.let {
                batchAvatarHint = it
            }

            val existingId = item.str("id") ?: item.str("existing_id") ?: slot.existing?.id
            val existingBot = existingId?.let { w.db.bots().get(it) }
            val bot = if (existingBot != null) {
                w.db.bots().touch(listOf(existingBot.id), now)
                existingBot
            } else {
                val botDraft = w.personas.fromJson(
                    item, slot.seed, level, s.internetAvatarShare, w.rnd, now, ownerProfileId = pid,
                    avoidNames = avoidNames, avoidHandles = avoidHandles, language = s.botLanguage,
                    forceTopicAvatar = forceRuleAvatars, fallbackAvatarHint = batchAvatarHint,
                )
                w.insertBots(listOf(botDraft)).firstOrNull()?.also { avoidNames += NickPool.normalize(it.name) }
                    ?: run { committedSlots.remove(slotIdx); return null }
            }
            val tags = w.hashtags(text, postObj.strList("hashtags"))
            val ageMin = (w.rnd.nextDouble().pow(2.0) * 180).toLong()
            val createdAt = now - ageMin * 60_000L - w.rnd.nextLong(0, 59_000)
            val stats = EngagementPlanner.botPostStats(bot.followers, ageMin + 5, w.rnd, s.popularity)
            val topic = bot.interests.substringBefore(',').ifBlank { slot.seed.topics.firstOrNull() ?: "" }
            val post = w.postEntity(bot, text, tags, topic, createdAt, stats)

            if (replaceFeed && !clearedForReplace) {
                w.db.posts().clearFeedSlots(pid)
                clearedForReplace = true
                nextSlot = (w.db.posts().minSlot(pid) ?: 1_000_000L) - 1
            }

            w.db.posts().insert(post)
            w.pollFromJson(post.id, postObj, createdAt, stats[0])?.let { w.db.polls().insert(it) }
            w.db.posts().setSlot(post.id, nextSlot)
            if (prepend) nextSlot-- else nextSlot++

            val rawImg = postObj.str("img") ?: item.str("img") ?: postObj.str("image_query") ?: item.str("image_query")
            val imgQuery = rawImg?.let { MediaSearch.cleanQuery(it, maxWords = 4) }
            val shouldAttach = slot.attachImage && !imgQuery.isNullOrBlank() && !isPoll &&
                s.botImageShare > 0.01f && text.length <= 260 && ImageScoring.isConcreteQuery(imgQuery)
            if (shouldAttach) {
                attachedImages++
                val preferGif = imgQuery!!.contains("gif", true) || imgQuery.contains("reaction", true)
                w.attachTopicImageAsync(post.id, imgQuery, preferGif = preferGif)
            }
            streamedPosts++
            return post
        }

        var raw: String
        if (s.fastMode) {
            val reader = StreamingJsonArrayReader()
            raw = w.ai.textStream(sysPrompt, userPrompt, json = true, maxTokens = tokens) { delta ->
                val ready = reader.feed(delta)
                for (obj in ready) {
                    commitItem(obj)
                }
            }
            // Top up any items the incremental reader missed (e.g. unescaped quotes repaired by JsonExtract).
            if (streamedPosts < slots.size && raw.isNotBlank()) {
                JsonExtract.items(raw, "items").forEach { commitItem(it) }
            }
        } else {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens)
            JsonExtract.items(raw, "items").forEach { commitItem(it) }
        }

        if (streamedPosts == 0) {
            raw = w.ai.text(sysPrompt, userPrompt, json = true, maxTokens = tokens, temperature = 0.7f)
            val items = JsonExtract.items(raw, "items")
            if (items.isEmpty()) throw IllegalStateException("Model returned no items: ${raw.take(200)}")
            items.forEach { commitItem(it) }
        }

        if (streamedPosts == 0) throw IllegalStateException("Model returned items without post text: ${raw.take(200)}")

        // Mix in at most 1 unseen organic post from saved personas (skip during full refresh).
        if (!replaceFeed && w.rnd.nextFloat() < 0.4f) {
            val organic = w.db.posts().randomRecentBotRoots(pid, now - 12 * 3600_000L, 12)
                .filter { it.feedSlot == null && it.seenAt == null }
                .take(1)
            if (organic.isNotEmpty()) {
                assignSlots(pid, organic.map { it.id }, prepend)
            }
        }
    }

    suspend fun assignSlots(pid: Long, orderedIds: List<String>, prepend: Boolean) {
        if (orderedIds.isEmpty()) return
        val dao = w.db.posts()
        if (prepend) {
            var slot = (dao.minSlot(pid) ?: 1_000_000L) - 1
            orderedIds.asReversed().forEach { id -> dao.setSlot(id, slot); slot-- }
        } else {
            var slot = (dao.maxSlot(pid) ?: 1_000_000L) + 1
            orderedIds.forEach { id -> dao.setSlot(id, slot); slot++ }
        }
    }

    /** New posts from existing personas: followed ones for the Following tab, or random saved ones. */
    suspend fun organicPosts(bots: List<BotEntity>, intoFeed: Boolean) {
        if (bots.isEmpty()) return
        val s = w.settings
        val profile = w.activeProfile()
        val ctx = w.promptContext(profile)
        val pairs = bots.map { b ->
            val arch = Archetypes.byId(b.archetype)
            w.existingPersona(b) to ContentPlanner.spec(
                w.rnd, b.interests.split(',').filter { it.isNotBlank() }, b.archetype, arch?.lengthBias ?: 0f,
                s.lengthBias, s.personalization * 0.5f, ctx.trends, ctx.userTopics,
            )
        }
        val imgIdx = pairs.indices.filter { idx ->
            pairs[idx].second.kind != PostKind.POLL && s.botImageShare > 0.01f && w.rnd.nextFloat() < s.botImageShare
        }.toSet()
        val raw = w.ai.text(
            Prompts.system(ctx), Prompts.organicPosts(ctx, pairs, imgIdx), json = true,
            maxTokens = w.approxTokens(pairs.map { it.second.length }, 60),
        )
        val items = JsonExtract.items(raw, "posts")
        if (items.isEmpty()) throw IllegalStateException("Model returned no posts")
        val now = System.currentTimeMillis()
        val byId = bots.associateBy { it.id }
        val posts = mutableListOf<PostEntity>()
        val polls = mutableListOf<PollEntity>()
        items.forEachIndexed { i, item ->
            val bot = item.str("id")?.let { byId[it] } ?: bots.getOrNull(i) ?: return@forEachIndexed
            if (posts.any { it.authorId == bot.id }) return@forEachIndexed
            val rawText = item.str("t") ?: item.str("text") ?: item.str("content") ?: item.str("body") ?: item.str("message") ?: return@forEachIndexed
            val text = w.cleanText(rawText, ownNames = listOf(bot.name, bot.handle))
            if (!TextGuard.isValidPost(text, ownNames = listOf(bot.name, bot.handle))) return@forEachIndexed
            val tags = w.hashtags(text, item.strList("hashtags"))
            val createdAt = now - w.rnd.nextLong(0, 20 * 60_000L)
            val stats = EngagementPlanner.botPostStats(bot.followers, 3, w.rnd, s.popularity)
            val post = w.postEntity(bot, text, tags, bot.interests.substringBefore(','), createdAt, stats)
            posts += post
            w.pollFromJson(post.id, item, createdAt, stats[0])?.let { polls += it }
            val wantedImage = bots.indexOf(bot).let { it >= 0 && it in imgIdx }
            (item.str("img") ?: item.str("image_query"))
                ?.let { MediaSearch.cleanQuery(it, maxWords = 4) }
                ?.takeIf { wantedImage && it.isNotBlank() && text.length <= 260 && ImageScoring.isConcreteQuery(it) }
                ?.let { q ->
                    w.attachTopicImageAsync(post.id, q, preferGif = q.contains("gif", true))
                }
        }
        w.db.posts().insertAll(posts)
        if (polls.isNotEmpty()) w.db.polls().insertAll(polls)
        w.db.bots().touch(bots.map { it.id }, now)
        val pid = bots.firstOrNull()?.ownerProfileId?.takeIf { it > 0 } ?: profile?.id ?: s.activeProfileId
        if (intoFeed) assignSlots(pid, posts.map { it.id }, prepend = true)
    }

    fun isUserPost(p: PostEntity) = p.authorKind == AuthorKind.USER
}
