package ai.silksocial.app.sim

import ai.silksocial.app.ai.lenientJson
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotDao
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import kotlin.math.absoluteValue
import kotlin.random.Random

/**
 * Finds avatar pictures on the open internet without API keys:
 * faces from randomuser.me portraits, topic/custom-rule avatars via MediaSearch (Bing/custom sites/Openverse/Wikimedia),
 * picsum.photos as the last network fallback. Saved personas get a local copy.
 */
class AvatarResolver(
    private val http: OkHttpClient,
    private val bots: BotDao,
    private val filesDir: File,
    private val mediaSearch: MediaSearch? = null,
    private val settings: SettingsRepository? = null,
) {
    companion object {
        private const val UA = "SilkSocialAI/0.1 (Android; avatar lookup)"

        fun faceUrl(gender: String, seed: Long): String {
            val folder = if (gender.startsWith("f") || gender.startsWith("w")) "women" else "men"
            return "https://randomuser.me/api/portraits/$folder/${(seed % 100).absoluteValue}.jpg"
        }

        fun picsumUrl(seed: Long): String = "https://picsum.photos/seed/${seed.absoluteValue % 100000}/256"
    }

    private suspend fun getJson(url: String): JsonObject? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url).header("User-Agent", UA).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                lenientJson.parseToJsonElement(resp.body?.string() ?: "").jsonObject
            }
        }.getOrNull()
    }

    private suspend fun openverse(keyword: String, seed: Long): String? {
        val q = URLEncoder.encode(keyword, "UTF-8")
        val root = getJson("https://api.openverse.org/v1/images/?q=$q&page_size=20") ?: return null
        val results = root["results"]?.jsonArray ?: return null
        if (results.isEmpty()) return null
        val item = results[(seed % results.size).toInt().absoluteValue].jsonObject
        return item["thumbnail"]?.jsonPrimitive?.contentOrNull ?: item["url"]?.jsonPrimitive?.contentOrNull
    }

    private suspend fun wikimedia(keyword: String, seed: Long): String? {
        val q = URLEncoder.encode("filetype:bitmap $keyword", "UTF-8")
        val root = getJson(
            "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6" +
                "&gsrlimit=15&gsrsearch=$q&prop=imageinfo&iiprop=url&iiurlwidth=256"
        ) ?: return null
        val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject?.values?.toList() ?: return null
        if (pages.isEmpty()) return null
        val page = pages[(seed % pages.size).toInt().absoluteValue].jsonObject
        val info = page["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        return info["thumburl"]?.jsonPrimitive?.contentOrNull ?: info["url"]?.jsonPrimitive?.contentOrNull
    }

    /** Resolves a topic or custom-rule avatar URL and stores it on the bot. */
    suspend fun resolveTopic(bot: BotEntity) {
        if (bot.avatarKind != AvatarKind.TOPIC || bot.avatarUrl != null) return
        val s = settings?.current
        val fromSearch = mediaSearch?.let { ms ->
            runCatching {
                ms.findTopicImage(
                    query = bot.avatarHint,
                    sourceMode = s?.imageSourceMode ?: ImageSourceMode.AUTO_AND_CUSTOM,
                    customSitesRaw = s?.customImageSites ?: "",
                    rnd = Random(bot.avatarSeed),
                )
            }.getOrNull()
        }
        val url = fromSearch
            ?: openverse(bot.avatarHint, bot.avatarSeed)
            ?: wikimedia(bot.avatarHint, bot.avatarSeed)
            ?: picsumUrl(bot.avatarSeed)
        bots.setAvatarUrl(bot.id, url)
    }

    /** Downloads the current avatar to app storage so a saved persona keeps it forever. */
    suspend fun persist(botId: String) = withContext(Dispatchers.IO) {
        val bot = bots.get(botId) ?: return@withContext
        if (bot.avatarLocal != null) return@withContext
        val url = bot.avatarUrl ?: return@withContext
        runCatching {
            val dir = File(filesDir, "avatars").apply { mkdirs() }
            val file = File(dir, "${bot.id}.jpg")
            val req = Request.Builder().url(url).header("User-Agent", UA).build()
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
