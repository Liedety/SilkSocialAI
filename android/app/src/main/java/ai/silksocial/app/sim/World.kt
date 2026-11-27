package ai.silksocial.app.sim

import ai.silksocial.app.ai.AiGateway
import ai.silksocial.app.ai.ExistingPersona
import ai.silksocial.app.ai.PromptContext
import ai.silksocial.app.ai.ThreadLine
import ai.silksocial.app.ai.strList
import ai.silksocial.app.data.db.AppDatabase
import ai.silksocial.app.data.db.AuthorKind
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.InterestEntity
import ai.silksocial.app.data.db.PollEntity
import ai.silksocial.app.data.db.PostEntity
import ai.silksocial.app.data.db.UserProfileEntity
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.data.repo.NotificationRepository
import ai.silksocial.app.data.settings.AppSettings
import ai.silksocial.app.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.random.Random

/** Shared dependencies and helpers for all simulation components. */
class World(
    val db: AppDatabase,
    val settingsRepo: SettingsRepository,
    val ai: AiGateway,
    val personas: PersonaFactory,
    val avatars: AvatarResolver,
    val media: MediaStore,
    val mediaSearch: MediaSearch,
    val notifications: NotificationRepository,
    val scope: CoroutineScope,
) {
    val rnd: Random = Random(System.nanoTime())
    val settings: AppSettings get() = settingsRepo.current

    private val mediaJob = SupervisorJob()
    val mediaScope = CoroutineScope(mediaJob + Dispatchers.IO)

    /** Cancels all in-flight background image & avatar lookups and waits briefly so nothing stale writes back during reset. */
    suspend fun cancelBackgroundMedia() {
        val jobs = mediaJob.children.toList()
        mediaJob.cancelChildren()
        if (jobs.isNotEmpty()) {
            withTimeoutOrNull(1_500L) { jobs.joinAll() }
        }
    }

    private var trendCache: List<String> = emptyList()
    private var trendAt = 0L
    private var trendPid = -1L

    fun invalidateTrends() {
        trendAt = 0L
        trendCache = emptyList()
        trendPid = -1L
    }

    suspend fun activeProfile(): UserProfileEntity? {
        val id = settings.activeProfileId
        return db.profiles().get(id) ?: db.profiles().all().firstOrNull()
    }

    suspend fun trends(pid: Long = settings.activeProfileId, limit: Int = 6): List<String> {
        val now = System.currentTimeMillis()
        if (pid == trendPid && now - trendAt < 60_000 && trendCache.isNotEmpty()) return trendCache.take(limit)
        val counts = mutableMapOf<String, Int>()
        db.posts().hashtagsSince(pid, now - 24 * 3600_000L).forEach { line ->
            line.split(',').map { it.trim().lowercase() }.filter { it.length >= 2 }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        trendCache = counts.entries.filter { it.value >= 2 }.sortedByDescending { it.value }.map { it.key }.take(12)
        trendAt = now
        trendPid = pid
        return trendCache.take(limit)
    }

    /** Current interest weights of a profile (decayed to now). */
    suspend fun interests(profileId: Long): Map<String, Float> {
        val now = System.currentTimeMillis()
        return db.interests().all(profileId).associate { it.tag to InterestModel.decayed(it.weight, it.updatedAt, now) }
    }

    suspend fun addInterests(profileId: Long, tags: Collection<String>, weight: Float) {
        if (profileId == 0L || tags.isEmpty()) return
        val now = System.currentTimeMillis()
        val merged = InterestModel.merge(interests(profileId), tags, weight)
        val touched = tags.map { it.lowercase().trim().removePrefix("#") }.toSet()
        db.interests().upsert(merged.filterKeys { it in touched }.map { (k, v) -> InterestEntity(profileId, k, v, now) })
    }

    /** Taxonomy topics plus hashtags the profile cares about, strongest first. */
    suspend fun userTopics(profile: UserProfileEntity?): List<String> {
        if (profile == null) return emptyList()
        val fromInterests = interests(profile.id).entries.sortedByDescending { it.value }.map { it.key }.take(8)
        return (fromInterests + Topics.classify(profile.bio)).distinct().take(8)
    }

    suspend fun promptContext(profile: UserProfileEntity?, withAvoid: Boolean = false): PromptContext {
        val s = settings
        val pid = profile?.id ?: s.activeProfileId
        val avoid = if (withAvoid) {
            db.posts().randomRecentBotRoots(pid, System.currentTimeMillis() - 6 * 3600_000L, 6).map { it.text.take(60).replace('\n', ' ') }
        } else emptyList()
        return PromptContext(
            language = s.botLanguage,
            harshness = s.harshness,
            emoji = s.botEmoji,
            userName = profile?.name ?: "",
            userHandle = profile?.handle ?: "",
            userBio = profile?.bio ?: "",
            userTopics = userTopics(profile),
            trends = trends(pid),
            avoidThemes = avoid,
            customRules = s.customStyleRules.trim(),
            customRulesShare = s.customRulesShare,
            personalization = s.personalization,
            botImageShare = s.botImageShare,
            worldEvent = s.worldEvent.trim(),
        )
    }

    /** Launches a background internet image lookup and attaches the found picture to [postId]. */
    fun attachTopicImageAsync(postId: String, query: String?, preferGif: Boolean = false) {
        val q = query?.trim() ?: return
        if (q.isBlank() || q.equals("null", true) || !ImageScoring.isConcreteQuery(q)) return
        val s = settings
        if (s.botImageShare <= 0.01f) return
        mediaScope.launch {
            val url = runCatching {
                mediaSearch.findTopicImage(
                    query = q,
                    sourceMode = s.imageSourceMode,
                    customSitesRaw = s.customImageSites,
                    rnd = rnd,
                    preferGif = preferGif,
                    localFolderUri = s.localImageFolderUri,
                )
            }.getOrNull()
            if (!url.isNullOrBlank()) {
                db.posts().setImagePath(postId, url, q)
            }
        }
    }

    suspend fun existingPersona(bot: BotEntity, withRecent: Boolean = true): ExistingPersona = ExistingPersona(
        id = bot.id,
        handle = bot.handle,
        name = bot.name,
        bio = bot.bio,
        style = bot.style,
        tone = bot.tone,
        interests = bot.interests,
        relationNote = bot.relationNote,
        recentPosts = if (withRecent) db.posts().recentByBot(bot.id, 2).map { it.text } else emptyList(),
        customPrompt = bot.customPrompt,
    )

    fun newPostId() = "p_" + UUID.randomUUID().toString().replace("-", "").take(18)

    /** Extracts hashtags from [text] and merges them with model provided [tags]. */
    fun hashtags(text: String, tags: List<String>): List<String> {
        val inText = Regex("#([\\p{L}\\p{N}_]{2,40})").findAll(text).map { it.groupValues[1].lowercase() }.toList()
        return (inText + tags.map { it.removePrefix("#").lowercase().replace(' ', '_') })
            .filter { it.length in 2..40 }.distinct().take(6)
    }

    /** Removes wrapping quotes, copied "name:" labels and invented chat turns models sometimes add. */
    fun cleanText(raw: String, maxChars: Int = 2400, ownNames: Collection<String> = emptyList()): String =
        TextGuard.clean(raw, maxChars, ownNames)

    /** Normalized display names already used in this profile's world (to stop the same nick everywhere). */
    suspend fun takenNames(pid: Long, extra: Collection<String> = emptyList()): MutableSet<String> {
        val out = db.bots().recentNames(pid, 400).map { NickPool.normalize(it) }.toMutableSet()
        extra.forEach { if (it.isNotBlank()) out += NickPool.normalize(it) }
        out.remove("")
        return out
    }

    suspend fun insertBots(list: List<BotEntity>): List<BotEntity> {
        val unique = personas.dedupe(list, rnd)
        val results = db.bots().insertAll(unique)
        val inserted = unique.filterIndexed { i, _ -> results.getOrNull(i)?.let { it > 0 } ?: false }
        inserted.filter { it.avatarKind == AvatarKind.TOPIC }.forEach { b ->
            mediaScope.launch { runCatching { avatars.resolveTopic(b) } }
        }
        return inserted
    }

    fun pollFromJson(postId: String, o: JsonObject?, createdAt: Long, views: Int): PollEntity? {
        val opts = (o?.strList("p")?.takeIf { it.isNotEmpty() } ?: o?.strList("poll"))
            ?.map { it.take(40) }?.filter { it.isNotBlank() }?.take(4) ?: return null
        if (opts.size < 2) return null
        val total = (views * rnd.nextDouble(0.05, 0.2)).toInt().coerceAtLeast(rnd.nextInt(3, 40))
        val raw = opts.map { rnd.nextDouble(0.2, 1.0) }
        val sum = raw.sum()
        val votes = raw.map { (it / sum * total).toInt() }
        return PollEntity(postId, opts.joinToString("\n"), votes.joinToString(","), createdAt + 24 * 3600_000L)
    }

    /** The chain from the root down to [post] used as prompt context. */
    suspend fun threadLines(post: PostEntity, maxDepth: Int = 6): List<Pair<PostEntity, ThreadLine>> {
        val chain = ArrayDeque<PostEntity>()
        var cur: PostEntity? = post
        var guard = 0
        while (cur != null && guard < 30) {
            chain.addFirst(cur)
            cur = cur.replyToId?.let { db.posts().get(it) }
            guard++
        }
        val trimmed = if (chain.size > maxDepth) listOf(chain.first()) + chain.toList().takeLast(maxDepth - 1) else chain.toList()
        return trimmed.mapIndexed { i, p -> p to lineFor(p, "P${i + 1}") }
    }

    suspend fun lineFor(p: PostEntity, label: String): ThreadLine {
        val poll = db.polls().get(p.id)?.optionList() ?: emptyList()
        return if (p.authorKind == AuthorKind.USER) {
            val u = db.profiles().get(p.profileId)
            val img = when {
                !p.imageDescription.isNullOrBlank() -> p.imageDescription
                p.imagePath != null -> "image attached, visual contents unavailable — DO NOT guess or invent anything on the photo or its background"
                else -> null
            }
            ThreadLine(label, u?.handle ?: "user", u?.name ?: "user", true, p.text, img, poll)
        } else {
            val b = db.bots().get(p.authorId)
            ThreadLine(label, b?.handle ?: "user", b?.name ?: "user", false, p.text, p.imageDescription, poll)
        }
    }

    fun approxTokens(lengths: List<Length>, perItemOverhead: Int): Int =
        (lengths.sumOf { it.maxChars } + lengths.size * perItemOverhead + 350).coerceIn(900, 8192)

    fun postEntity(
        bot: BotEntity,
        text: String,
        tags: List<String>,
        topic: String,
        createdAt: Long,
        stats: IntArray,
        replyTo: PostEntity? = null,
        quotedPostId: String? = null,
    ) = PostEntity(
        id = newPostId(),
        authorKind = AuthorKind.BOT,
        authorId = bot.id,
        text = text,
        replyToId = replyTo?.id,
        rootId = replyTo?.let { it.rootId ?: it.id },
        hashtags = tags.joinToString(","),
        topic = topic,
        createdAt = createdAt,
        views = stats[0],
        likes = stats[1],
        replies = stats[2],
        reposts = stats[3],
        feedProfileId = if (replyTo != null && replyTo.feedProfileId > 0) replyTo.feedProfileId else bot.ownerProfileId,
        quotedPostId = quotedPostId,
    )
}
