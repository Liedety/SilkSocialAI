package ai.silksocial.app.sim

import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotDao
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.repo.ImageRefererRegistry
import ai.silksocial.app.data.repo.MediaStore
import ai.silksocial.app.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import kotlin.math.absoluteValue
import kotlin.random.Random

/**
 * Finds avatar pictures on the open internet without API keys:
 * faces from randomuser.me portraits, topic/custom-rule avatars as square profile pictures via MediaSearch
 * (Bing/custom sites, ranked by relevance and shape). Saved personas get a local copy.
 */
class AvatarResolver(
    private val http: OkHttpClient,
    private val bots: BotDao,
    private val filesDir: File,
    private val mediaSearch: MediaSearch? = null,
    private val settings: SettingsRepository? = null,
) {
    companion object {
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun faceUrl(gender: String, seed: Long): String {
            val folder = if (gender.startsWith("f") || gender.startsWith("w")) "women" else "men"
            return "https://randomuser.me/api/portraits/$folder/${(seed % 100).absoluteValue}.jpg"
        }

        fun picsumUrl(seed: Long): String = "https://picsum.photos/seed/${seed.absoluteValue % 100000}/256"
    }

    /**
     * Resolves a topic or custom-rule avatar as a real profile picture (square, matching the persona).
     * When the first hint yields nothing and no explicit avatar rule overrides it, retries with a
     * persona theme; only falls back to generated pattern if internet resolution fails.
     */
    suspend fun resolveTopic(bot: BotEntity) {
        if (bot.avatarKind != AvatarKind.TOPIC || bot.avatarUrl != null) return
        val s = settings?.current
        val sourceMode = s?.imageSourceMode ?: ImageSourceMode.AUTO_AND_CUSTOM
        val customSites = s?.customImageSites ?: ""
        val rnd = Random(bot.avatarSeed)
        val hasRuleAvatars = Prompts.rulesMentionAvatars(s?.customStyleRules.orEmpty())
        val gender = if (bot.avatarSeed % 2L == 0L) "female" else "male"

        val ms = mediaSearch
        val localFolder = s?.localImageFolderUri ?: ""
        var url = ms?.let {
            runCatching { it.findAvatar(bot.avatarHint, sourceMode, customSites, rnd, localFolder) }.getOrNull()
        }
        if (url == null && !hasRuleAvatars && ms != null) {
            val altHint = AvatarThemes.queryFor(bot.archetype, gender, rnd)
            if (!altHint.equals(bot.avatarHint, ignoreCase = true)) {
                url = runCatching { ms.findAvatar(altHint, sourceMode, customSites, rnd, localFolder) }.getOrNull()
            }
        }
        if (url != null) {
            bots.setAvatarUrl(bot.id, url)
        } else if ((s?.internetAvatarShare ?: 0f) >= 0.85f && !hasRuleAvatars) {
            val face = faceUrl(gender, bot.avatarSeed)
            bots.get(bot.id)?.let { current -> bots.update(current.copy(avatarKind = AvatarKind.FACE, avatarUrl = face)) }
        } else {
            bots.get(bot.id)?.let { current -> bots.update(current.copy(avatarKind = AvatarKind.GENERATED)) }
        }
    }

    /**
     * One-time repair of avatars picked by the old topic-word search (banners, charts, sketches):
     * they get a persona-matching profile-picture query and are resolved again.
     */
    suspend fun upgradeLegacyTopicAvatars() = withContext(Dispatchers.IO) {
        val topicWords = Topics.all.map { it.replace('_', ' ') }.toSet() + "aesthetic minimal"
        repeat(10) {
            val batch = bots.legacyTopicAvatars(50)
            if (batch.isEmpty()) return@withContext
            for (bot in batch) {
                val hint = bot.avatarHint.trim()
                val newHint = if (hint.isBlank() || hint.lowercase() in topicWords) {
                    AvatarThemes.queryFor(bot.archetype, if (bot.avatarSeed % 2L == 0L) "female" else "male", Random(bot.avatarSeed))
                } else {
                    AvatarThemes.asAvatarQuery(hint)
                }.take(40).let { if (it.contains("pfp")) it else (it.take(35) + " pfp") }
                bot.avatarLocal?.let { runCatching { File(it).delete() } }
                val updated = bot.copy(avatarHint = newHint, avatarUrl = null, avatarLocal = null)
                bots.update(updated)
                runCatching { resolveTopic(updated) }
                if (updated.persistence >= ai.silksocial.app.data.db.Persistence.SAVED) runCatching { persist(updated.id) }
            }
        }
    }

    /** Downloads the current avatar to app storage so a saved persona keeps it forever. */
    suspend fun persist(botId: String) = withContext(Dispatchers.IO) {
        val bot = bots.get(botId) ?: return@withContext
        if (bot.avatarLocal != null) return@withContext
        val url = bot.avatarUrl ?: return@withContext
        if (MediaStore.isContentUri(url)) return@withContext
        runCatching {
            val dir = File(filesDir, "avatars").apply { mkdirs() }
            val file = File(dir, "${bot.id}.jpg")
            val req = Request.Builder().url(url)
                .header("User-Agent", UA)
                .apply { ImageRefererRegistry.refererFor(url)?.let { header("Referer", it) } }
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching
                resp.body?.byteStream()?.use { input -> file.outputStream().use { input.copyTo(it) } }
            }
            if (file.length() > 0) bots.setAvatarLocal(bot.id, file.absolutePath)
        }
    }

    fun deleteLocal(paths: List<String?>) {
        paths.filterNotNull().forEach { runCatching { File(it).delete() } }
    }
}
