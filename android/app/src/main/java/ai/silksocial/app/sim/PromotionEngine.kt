package ai.silksocial.app.sim

import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.float
import ai.silksocial.app.ai.strList
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.BotFollowerEntity
import ai.silksocial.app.data.db.NotifKind
import ai.silksocial.app.data.db.Persistence
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.PromotionEntity
import ai.silksocial.app.data.db.TaskKind
import ai.silksocial.app.data.settings.AiPurpose
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.roundToInt

/** Analyzes user posts and delivers their audience over time (views, likes, replies, followers). */
class PromotionEngine(private val w: World, private val queue: TaskQueue, private val actions: BotActions? = null) {

    suspend fun describeImage(postId: String) {
        val post = w.db.posts().get(postId) ?: return
        val path = post.imagePath
        if (path != null && w.ai.visionAvailable()) {
            val b64 = w.media.base64ForVision(path)
            if (b64 != null) {
                val text = w.ai.vision(Prompts.visionSystem(w.settings.botLanguage), Prompts.VISION_USER, b64)
                val clean = JsonExtract.clean(text).take(800)
                if (clean.isNotBlank()) w.db.posts().setImageDescription(postId, clean)
            }
        }
        queue.enqueue(TaskKind.RATE_POST, "rate:$postId", priority = 80) { put("postId", postId) }
    }

    /** Scores the post with the model (falls back to local heuristics after failures) and starts promotion. */
    suspend fun ratePost(postId: String, attempts: Int) {
        val post = w.db.posts().get(postId) ?: return
        val profile = w.db.profiles().get(post.profileId) ?: return
        val poll = w.db.polls().get(postId)
        val options = poll?.optionList() ?: emptyList()
        var topics: List<String>
        var virality: Float
        var controversy: Float
        var split: List<Float> = emptyList()
        val intents = Intents.detect(post.text).toMutableSet()
        try {
            val raw = w.ai.text(
                "You are an analytics model. Output only JSON.",
                Prompts.ratePost(post.text, post.imageDescription, options, profile.bio, profile.followers),
                json = true, maxTokens = 220, temperature = 0.3f, purpose = AiPurpose.ANALYSIS,
            )
            val o = JsonExtract.firstObject(raw) ?: throw IllegalStateException("No JSON")
            topics = Topics.sanitize(o.strList("topics"))
            virality = (o.float("virality") ?: 5f).coerceIn(0f, 10f)
            controversy = (o.float("controversy") ?: 3f).coerceIn(0f, 10f)
            split = o.strList("poll_split").mapNotNull { it.replace(',', '.').toFloatOrNull() }
            intents += Intents.fromKeys(o.strList("asks"))
        } catch (e: Exception) {
            if (attempts < 2) throw e
            topics = Topics.classify(post.text + " " + post.hashtags.replace(',', ' '))
            virality = w.rnd.nextDouble(3.0, 7.0).toFloat()
            controversy = w.rnd.nextDouble(1.0, 6.0).toFloat()
        }
        if (topics.isEmpty()) topics = Topics.classify(post.text + " " + profile.bio).ifEmpty { listOf("daily_life") }
        w.db.posts().setScores(postId, virality, controversy, topics.joinToString(","))
        w.addInterests(profile.id, topics, InterestModel.W_OWN_TOPIC)
        if (poll != null && options.isNotEmpty()) {
            val normalized = normalizeSplit(split, options.size)
            w.db.polls().update(poll.copy(split = normalized.joinToString(",")))
        }
        start(
            post.copy(virality = virality, controversy = controversy, topic = topics.joinToString(",")),
            profile.followers, poll != null, mentionIdsOf(post), intents,
        )
    }

    private fun normalizeSplit(split: List<Float>, n: Int): List<Float> {
        val base = if (split.size == n && split.all { it >= 0 } && split.sum() > 0) split else List(n) { w.rnd.nextDouble(0.3, 1.0).toFloat() }
        val sum = base.sum()
        return base.map { it / sum }
    }

    private suspend fun mentionIdsOf(post: PostEntity): List<String> =
        Regex("@([A-Za-z0-9_]{3,15})").findAll(post.text).toList().mapNotNull { m -> w.db.bots().byHandle(m.groupValues[1])?.id }

    /** Share of this profile's world (saved personas plus recent ones) interested in each topic. */
    private suspend fun worldTopicShare(pid: Long): Map<String, Float> {
        val bots = w.db.bots().recent(pid, 300)
        if (bots.isEmpty()) return emptyMap()
        val counts = mutableMapOf<String, Int>()
        bots.forEach { b -> b.interests.split(',').filter { it.isNotBlank() }.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        return counts.mapValues { (it.value.toFloat() / bots.size * 2.5f).coerceAtMost(1f) }
    }

    private suspend fun start(post: PostEntity, followers: Int, hasPoll: Boolean, mentions: List<String>, intents: Set<Intent> = emptySet()) {
        val s = w.settings
        val topics = post.topic.split(',').filter { it.isNotBlank() }
        val tags = post.hashtags.split(',').filter { it.isNotBlank() }
        val base = EngagementPlanner.plan(
            PostSignals(topics, tags, post.virality, post.controversy, post.imagePath != null, hasPoll),
            followers,
            EngagementPlanner.relevance(topics, worldTopicShare(post.profileId)),
            EngagementPlanner.trendBoost(tags, w.trends(post.profileId, 10)),
            ReachSettings(s.popularity, s.viralChance, s.promotionDurationSec * 1000L, s.maxAiRepliesPerPost),
            w.rnd,
        )
        // People do what the post asks for: more follows, reposts, likes or replies.
        val plan = EngagementPlanner.applyIntents(base, intents, s.maxAiRepliesPerPost)
        w.db.promotions().insert(PromotionEntity(
            postId = post.id, profileId = post.profileId, startedAt = System.currentTimeMillis(),
            durationMs = plan.durationMs, curve = plan.curve, targetViews = plan.views, targetLikes = plan.likes,
            targetReposts = plan.reposts, targetReplies = plan.replies, targetFollowers = plan.followers,
            targetVotes = plan.votes, aiReplies = plan.aiReplies.coerceAtLeast(mentions.size),
            relevanceTags = topics.joinToString(","), viral = plan.viral,
        ))
        actions?.onUserPostIntents(post, intents, plan.likes, plan.durationMs)
        if (mentions.isNotEmpty()) {
            queue.enqueue(TaskKind.USER_POST_REPLIES, "upr:${post.id}:m", priority = 70) {
                put("postId", post.id); put("count", mentions.size)
                putJsonArray("mentions") { mentions.forEach { add(JsonPrimitive(it)) } }
            }
            val p = w.db.promotions().get(post.id)
            if (p != null) w.db.promotions().update(p.copy(aiRepliesRequested = mentions.size))
        }
    }

    /** Small audience for a user's reply in someone's thread. */
    suspend fun startReplyPromotion(reply: PostEntity, followers: Int) {
        val s = w.settings
        val parent = reply.replyToId?.let { w.db.posts().get(it) }
        val plan = EngagementPlanner.plan(
            PostSignals(emptyList(), emptyList(), w.rnd.nextDouble(3.0, 7.0).toFloat(), parent?.controversy ?: 3f, reply.imagePath != null, false),
            (followers * 0.3).toInt() + (parent?.likes ?: 0) / 4,
            0.2f, 1f,
            ReachSettings(s.popularity * 0.5f, s.viralChance * 0.3f, (s.promotionDurationSec * 1000L * 0.6).toLong(), 0),
            w.rnd,
        )
        w.db.promotions().insert(PromotionEntity(
            postId = reply.id, profileId = reply.profileId, startedAt = System.currentTimeMillis(),
            durationMs = plan.durationMs, curve = plan.curve, targetViews = plan.views, targetLikes = plan.likes,
            targetReposts = plan.reposts / 2, targetReplies = 0, targetFollowers = plan.followers / 2, aiReplies = 0,
        ))
    }

    private suspend fun pickActors(pid: Long, n: Int, topics: List<String>): List<BotEntity> {
        if (n <= 0) return emptyList()
        val pool = w.db.bots().random(pid, 60)
        val relevant = pool.filter { b -> b.interests.split(',').any { it in topics } }
        val chosen = (relevant.shuffled(w.rnd) + pool.shuffled(w.rnd)).distinct().take(n)
        return chosen
    }

    /** Delivers what is due for every active promotion. Pure numbers, no AI calls. */
    suspend fun advance(now: Long) {
        for (p in w.db.promotions().active()) {
            val post = w.db.posts().get(p.postId)
            if (post == null) { w.db.promotions().update(p.copy(done = true)); continue }
            val progress = EngagementPlanner.progress(p.curve, now - p.startedAt, p.durationMs)
            val dViews = EngagementPlanner.due(p.targetViews, p.givenViews, progress)
            val dLikes = EngagementPlanner.due(p.targetLikes, p.givenLikes, progress)
            val dReposts = EngagementPlanner.due(p.targetReposts, p.givenReposts, progress)
            val dReplies = EngagementPlanner.due(p.targetReplies, p.givenReplies, progress)
            val dFollowers = EngagementPlanner.due(p.targetFollowers, p.givenFollowers, progress)
            val dVotes = EngagementPlanner.due(p.targetVotes, p.givenVotes, progress)
            val topics = p.relevanceTags.split(',').filter { it.isNotBlank() }

            if (dViews + dLikes + dReposts + dReplies > 0) {
                w.db.posts().addCounters(p.postId, likes = dLikes, reposts = dReposts, replies = dReplies, views = dViews)
            }
            if (dLikes > 0) {
                val actors = pickActors(p.profileId, if (dLikes >= 2) 2 else 1, topics)
                actors.forEach { w.db.bots().promote(it.id, Persistence.REFERENCED, now) }
                w.notifications.push(p.profileId, NotifKind.LIKE, "like:${p.postId}", p.postId, null, actors.map { it.id }, dLikes)
            }
            if (dReposts > 0) {
                val actors = pickActors(p.profileId, 1, topics)
                actors.forEach { w.db.bots().promote(it.id, Persistence.REFERENCED, now) }
                w.notifications.push(p.profileId, NotifKind.REPOST, "repost:${p.postId}", p.postId, null, actors.map { it.id }, dReposts)
            }
            if (dFollowers > 0) {
                w.db.profiles().addFollowers(p.profileId, dFollowers)
                val named = pickActors(p.profileId, (dFollowers.coerceAtMost(3) * 0.7).roundToInt().coerceAtLeast(1), topics)
                named.forEach {
                    w.db.bots().promote(it.id, Persistence.REFERENCED, now)
                    w.db.botFollowers().insert(BotFollowerEntity(p.profileId, it.id))
                }
                val hourKey = now / 3_600_000L
                w.notifications.push(p.profileId, NotifKind.FOLLOW, "follow:$hourKey", null, null, named.map { it.id }, dFollowers)
            }
            if (dVotes > 0) deliverVotes(p.postId, dVotes)

            var requested = p.aiRepliesRequested
            // Self-heal: reply tasks that were dropped (failed too often, cleared on a reset) are requested again
            // instead of counting as delivered forever, so replies under the user's posts never silently stop.
            if (requested > 0 && post.authorKind == AuthorKind.USER) {
                val real = w.db.posts().replyCount(p.postId)
                val pending = queue.existsPrefix("upr:${p.postId}:") || queue.existsPrefix("thread:${p.postId}:")
                if (!pending && real < requested && requested - real >= 2) requested = real
            }
            if (p.aiReplies > requested) {
                val want = (p.aiReplies * EngagementPlanner.progress(p.curve, now - p.startedAt, (p.durationMs * 0.8).toLong())).roundToInt()
                val diff = want - requested
                val batch = if (progress >= 1.0) diff else if (diff >= 3) diff.coerceAtMost(5) else 0
                if (batch > 0) {
                    val ok = queue.enqueue(TaskKind.USER_POST_REPLIES, "upr:${p.postId}:$requested", priority = 60) {
                        put("postId", p.postId); put("count", batch)
                    }
                    if (ok) requested += batch
                }
            }
            if (post.authorKind == AuthorKind.USER && post.replyToId == null && progress >= 0.35 &&
                (p.targetReposts >= 2 || post.controversy >= 5f) && w.rnd.nextFloat() < 0.30f
            ) {
                queue.enqueue(TaskKind.QUOTE_USER_POST, "quote:${p.postId}", priority = 55) { put("postId", p.postId) }
            }
            val done = progress >= 1.0 && requested >= p.aiReplies
            w.db.promotions().update(p.copy(
                givenViews = p.givenViews + dViews, givenLikes = p.givenLikes + dLikes, givenReposts = p.givenReposts + dReposts,
                givenReplies = p.givenReplies + dReplies, givenFollowers = p.givenFollowers + dFollowers,
                givenVotes = p.givenVotes + dVotes, aiRepliesRequested = requested, done = done,
            ))
            val poll = w.db.polls().get(p.postId)
            if (done && poll != null && now >= poll.endsAt && post.authorKind == AuthorKind.USER) {
                w.notifications.push(p.profileId, NotifKind.POLL, "poll:${p.postId}", p.postId)
            }
        }
    }

    private suspend fun deliverVotes(postId: String, n: Int) {
        val poll = w.db.polls().get(postId) ?: return
        val options = poll.optionList()
        if (options.isEmpty()) return
        val split = poll.split.split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == options.size }
            ?: List(options.size) { 1f / options.size }
        val votes = poll.voteList().toMutableList().also { while (it.size < options.size) it += 0 }
        repeat(n) {
            val noisy = split.map { (it * w.rnd.nextDouble(0.7, 1.3)).coerceAtLeast(0.001) }.toDoubleArray()
            votes[ContentPlanner.weighted(w.rnd, noisy)]++
        }
        w.db.polls().update(poll.copy(votes = votes.joinToString(",")))
    }
}
