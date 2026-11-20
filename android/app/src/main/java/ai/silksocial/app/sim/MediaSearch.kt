package ai.silksocial.app.sim

import ai.silksocial.app.ai.lenientJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import kotlin.math.absoluteValue
import kotlin.random.Random

/** Mode for sourcing internet images attached by bots. */
object ImageSourceMode {
    /** Try user's custom sites first (if any), then fall back to Auto web + open APIs. */
    const val AUTO_AND_CUSTOM = 0
    /** Only fetch from the user's custom sites list. */
    const val CUSTOM_ONLY = 1
    /** Auto web search + Openverse/Wikimedia only (ignore custom list). */
    const val AUTO_ONLY = 2
}

data class MediaHit(val url: String, val previewUrl: String = url, val isGif: Boolean = false)

/**
 * Searches topic images and animated GIFs on the open internet without requiring API keys.
 * Supports Auto mode (Bing Images + Openverse + Wikimedia), custom domain lists (site: filtering
 * plus native JSON adapters for Reddit, Safebooru, Danbooru, Openverse, Wikimedia), direct page URL
 * image extraction, and animated GIF search (Tenor + Bing animated GIFs).
 */
class MediaSearch(private val http: OkHttpClient) {
    private val recentUrls = ArrayDeque<String>()

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val API_UA = "SilkSocialAI/0.2 (Android; media lookup)"

        private val murlRegex = Regex("""murl&quot;:&quot;(https?://[^&]+)&quot;""")
        private val tileRegex = Regex("""purl&quot;:&quot;(https?://[^&]+)&quot;.*?murl&quot;:&quot;(https?://[^&]+)&quot;""")
        private val tenorGifRegex = Regex("""https://media\.tenor\.com/[A-Za-z0-9_-]+/[^"'\s<>]+\.gif""")
        private val ogImageRegex = Regex("""(?i)<meta[^>]+property=["']og:image["'][^>]+content=["'](https?://[^"']+)["']""")
        private val imgSrcRegex = Regex("""(?i)<img[^>]+src=["'](https?://[^"']+\.(?:jpg|jpeg|png|webp|gif)(?:\?[^"']*)?)["']""")

        private val blockedHints = listOf(
            "favicon", "logo", "sprite", "icon", "placeholder", "1x1", "pixel", "avatar", "badge", ".svg", "doubleclick",
            "clipart", "diagram", "chart", "infographic", "worksheet", "vector", "shutterstock", "istockphoto",
            "dreamstime", "123rf", "alamy", "depositphotos", "stockphoto", "pngtree", "vecteezy", "freepik",
            "alibaba", "aliexpress", "ebay", "shopify", "product", "catalog",
        )

        private val nonPhotoKeywords = listOf(
            "anime", "manga", "art", "drawing", "illustration", "meme", "comic", "cartoon", "gif",
            "screenshot", "wallpaper", "aesthetic", "sketch", "painting", "cyberpunk", "render", "3d",
        )

        /** Parses user-entered sites (comma, space or newline separated) into normalized entries. */
        fun parseSites(raw: String): List<String> = raw
            .split(',', '\n', ';', ' ')
            .map { it.trim().trimEnd('/') }
            .filter { it.length >= 4 && it.contains('.') }
            .distinct()

        /** Extracts lowercase host domain from either "example.com" or "https://sub.example.com/path". */
        fun extractDomain(entry: String): String {
            val withScheme = if (entry.startsWith("http://", true) || entry.startsWith("https://", true)) entry else "https://$entry"
            val host = runCatching { URI(withScheme).host }.getOrNull() ?: entry.substringBefore('/')
            return host.lowercase().removePrefix("www.")
        }

        fun isDirectPageUrl(entry: String): Boolean {
            if (!entry.startsWith("http://", true) && !entry.startsWith("https://", true)) return false
            val path = runCatching { URI(entry).path }.getOrNull().orEmpty()
            return path.length > 1
        }

        private fun isGoodImageUrl(url: String): Boolean {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
            val low = url.lowercase()
            if (blockedHints.any { low.contains(it) }) return false
            return true
        }
    }

    @Synchronized
    private fun pickFresh(candidates: List<String>, rnd: Random): String? {
        val clean = candidates.map { it.replace("&amp;", "&").trim() }.filter(::isGoodImageUrl).distinct()
        if (clean.isEmpty()) return null
        val fresh = clean.filter { it !in recentUrls }
        val pool = (if (fresh.isNotEmpty()) fresh else clean).take(5)
        val chosen = pool[rnd.nextInt(pool.size).absoluteValue]
        recentUrls.addLast(chosen)
        while (recentUrls.size > 120) recentUrls.removeFirst()
        return chosen
    }

    private suspend fun getText(url: String, ua: String = DESKTOP_UA): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        }.getOrNull()
    }

    private suspend fun getJson(url: String, ua: String = API_UA) = getText(url, ua)?.let {
        runCatching { lenientJson.parseToJsonElement(it) }.getOrNull()
    }

    // ---- Source adapters -------------------------------------------------------------------

    suspend fun searchBingImages(query: String, siteDomain: String? = null, gifOnly: Boolean = false): List<String> {
        val fullQuery = if (!siteDomain.isNullOrBlank()) "site:$siteDomain $query" else query
        val q = URLEncoder.encode(fullQuery, "UTF-8")
        val lowQ = query.lowercase()
        val wantsPhotoFilter = !gifOnly && siteDomain.isNullOrBlank() && nonPhotoKeywords.none { lowQ.contains(it) }
        val qft = when {
            gifOnly -> "&qft=" + URLEncoder.encode("+filterui:photo-animatedgif", "UTF-8")
            wantsPhotoFilter -> "&qft=" + URLEncoder.encode("+filterui:photo-photo", "UTF-8")
            else -> ""
        }
        val html = getText("https://www.bing.com/images/async?q=$q$qft&first=1&count=24") ?: return emptyList()

        if (!siteDomain.isNullOrBlank()) {
            val domain = siteDomain.lowercase().removePrefix("www.")
            val matched = tileRegex.findAll(html).mapNotNull { m ->
                val purl = m.groupValues[1].lowercase()
                val murl = m.groupValues[2]
                if (purl.contains(domain) || murl.lowercase().contains(domain)) murl else null
            }.toList()
            if (matched.isNotEmpty()) return matched
        }

        val all = murlRegex.findAll(html).map { it.groupValues[1] }.toList()
        return if (gifOnly) all.filter { it.lowercase().contains(".gif") } else all
    }

    suspend fun searchOpenverse(query: String): List<String> {
        val q = URLEncoder.encode(query, "UTF-8")
        val root = getJson("https://api.openverse.org/v1/images/?q=$q&page_size=20") as? JsonObject ?: return emptyList()
        val arr = root["results"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            o["url"]?.jsonPrimitive?.contentOrNull ?: o["thumbnail"]?.jsonPrimitive?.contentOrNull
        }
    }

    suspend fun searchWikimedia(query: String): List<String> {
        val q = URLEncoder.encode("filetype:bitmap $query", "UTF-8")
        val root = getJson(
            "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6" +
                "&gsrlimit=16&gsrsearch=$q&prop=imageinfo&iiprop=url&iiurlwidth=960"
        ) as? JsonObject ?: return emptyList()
        val pages = (root["query"] as? JsonObject)?.get("pages") as? JsonObject ?: return emptyList()
        return pages.values.mapNotNull { el ->
            val info = (el as? JsonObject)?.get("imageinfo")?.jsonArray?.firstOrNull() as? JsonObject ?: return@mapNotNull null
            info["thumburl"]?.jsonPrimitive?.contentOrNull ?: info["url"]?.jsonPrimitive?.contentOrNull
        }
    }

    suspend fun searchReddit(query: String): List<String> {
        val q = URLEncoder.encode(query, "UTF-8")
        val root = getJson("https://www.reddit.com/search.json?q=$q&sort=relevance&limit=20&type=link") as? JsonObject
            ?: return emptyList()
        val children = (root["data"] as? JsonObject)?.get("children") as? JsonArray ?: return emptyList()
        return children.mapNotNull { el ->
            val d = (el as? JsonObject)?.get("data") as? JsonObject ?: return@mapNotNull null
            val direct = d["url_overridden_by_dest"]?.jsonPrimitive?.contentOrNull
            if (direct != null && Regex("""(?i)\.(jpg|jpeg|png|webp|gif)(\?.*)?$""").containsMatchIn(direct)) {
                return@mapNotNull direct
            }
            val preview = (d["preview"] as? JsonObject)?.get("images")?.jsonArray?.firstOrNull() as? JsonObject
            (preview?.get("source") as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull?.replace("&amp;", "&")
        }
    }

    suspend fun searchSafebooru(query: String): List<String> {
        val tags = URLEncoder.encode(query.trim().lowercase().replace(Regex("\\s+"), "+"), "UTF-8")
        val arr = getJson("https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1&limit=20&tags=$tags") as? JsonArray
            ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val dir = o["directory"]?.jsonPrimitive?.contentOrNull
            val img = o["image"]?.jsonPrimitive?.contentOrNull
            o["sample_url"]?.jsonPrimitive?.contentOrNull
                ?: o["file_url"]?.jsonPrimitive?.contentOrNull
                ?: if (dir != null && img != null) "https://safebooru.org/images/$dir/$img" else null
        }
    }

    suspend fun searchDanbooru(query: String): List<String> {
        val tags = URLEncoder.encode(query.trim().lowercase().split(Regex("\\s+")).take(2).joinToString(" "), "UTF-8")
        val arr = getJson("https://danbooru.donmai.us/posts.json?limit=20&tags=$tags") as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            o["large_file_url"]?.jsonPrimitive?.contentOrNull ?: o["file_url"]?.jsonPrimitive?.contentOrNull
        }
    }

    suspend fun scrapePageImages(pageUrl: String): List<String> {
        val html = getText(pageUrl) ?: return emptyList()
        val og = ogImageRegex.findAll(html).map { it.groupValues[1] }.toList()
        val imgs = imgSrcRegex.findAll(html).map { it.groupValues[1] }.toList()
        return (og + imgs).distinct()
    }

    private suspend fun searchCustomEntry(entry: String, query: String): List<String> {
        if (isDirectPageUrl(entry)) {
            val scraped = scrapePageImages(entry)
            if (scraped.isNotEmpty()) return scraped
        }
        val domain = extractDomain(entry)
        return when {
            domain.contains("reddit.com") -> searchReddit(query).ifEmpty { searchBingImages(query, domain) }
            domain.contains("safebooru.org") -> searchSafebooru(query).ifEmpty { searchBingImages(query, domain) }
            domain.contains("danbooru") -> searchDanbooru(query).ifEmpty { searchBingImages(query, domain) }
            domain.contains("openverse.org") -> searchOpenverse(query)
            domain.contains("wikimedia.org") -> searchWikimedia(query)
            else -> searchBingImages(query, domain)
        }
    }

    /** Finds a single topic-relevant image URL according to user's source settings. */
    suspend fun findTopicImage(
        query: String,
        sourceMode: Int,
        customSitesRaw: String,
        rnd: Random,
        preferGif: Boolean = false,
    ): String? {
        val q = query.trim().take(80)
        if (q.isBlank()) return null

        if (preferGif) {
            val gifs = searchGifs(q, limit = 16).map { it.url }
            pickFresh(gifs, rnd)?.let { return it }
        }

        val sites = parseSites(customSitesRaw)
        if (sourceMode != ImageSourceMode.AUTO_ONLY && sites.isNotEmpty()) {
            for (entry in sites.shuffled(rnd).take(3)) {
                val hits = runCatching { searchCustomEntry(entry, q) }.getOrDefault(emptyList())
                pickFresh(hits, rnd)?.let { return it }
            }
            if (sourceMode == ImageSourceMode.CUSTOM_ONLY) return null
        }

        // Auto mode: Bing Images first (natural social photos/memes/scenes), then Openverse, then Wikimedia.
        val web = runCatching { searchBingImages(q) }.getOrDefault(emptyList())
        pickFresh(web, rnd)?.let { return it }

        val ov = runCatching { searchOpenverse(q) }.getOrDefault(emptyList())
        pickFresh(ov, rnd)?.let { return it }

        val wm = runCatching { searchWikimedia(q) }.getOrDefault(emptyList())
        return pickFresh(wm, rnd)
    }

    /** Searches animated GIFs from Tenor web + Bing animated GIF filter (no API key needed). */
    suspend fun searchGifs(query: String, limit: Int = 24): List<MediaHit> {
        val q = query.trim().ifBlank { "reaction meme" }
        val out = LinkedHashSet<String>()

        // 1. Tenor web search (clean, fast CDN URLs)
        runCatching {
            val slug = q.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').ifBlank { "funny" }
            val html = getText("https://tenor.com/search/${URLEncoder.encode(slug, "UTF-8")}-gifs")
            if (html != null) {
                tenorGifRegex.findAll(html).forEach { m ->
                    if (out.size < limit) out += m.value
                }
            }
        }

        // 2. Bing animated GIF search (returns Giphy + Tenor + direct .gif URLs)
        if (out.size < limit) {
            runCatching {
                searchBingImages("$q gif", gifOnly = true).forEach { u ->
                    if (out.size < limit && isGoodImageUrl(u)) out += u
                }
            }
        }

        return out.take(limit).map { MediaHit(url = it, previewUrl = it, isGif = true) }
    }
}
