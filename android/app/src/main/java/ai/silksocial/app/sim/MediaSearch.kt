package ai.silksocial.app.sim

import ai.silksocial.app.ai.lenientJson
import ai.silksocial.app.data.repo.ImageRefererRegistry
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

/** One image search result with the metadata needed to judge relevance (title, source page, size). */
data class ImageHit(val url: String, val page: String = "", val title: String = "", val width: Int = 0, val height: Int = 0)

/** Local relevance scoring: keeps charts, banners, catalogs, sketch sheets and off-topic pictures out of posts and avatars. */
object ImageScoring {
    private val stopWords = setOf(
        "the", "and", "with", "for", "from", "into", "onto", "of", "on", "in", "at", "a", "an", "to", "by", "is", "are",
        "photo", "photos", "pic", "pics", "image", "images", "picture", "pictures", "shot", "real", "very", "some", "his", "her",
        "pfp", "icon", "avatar", "aesthetic", "gif", "meme", "reaction", "style", "vibe", "mood", "background",
    )

    private val abstractOnly = setOf(
        "vibe", "vibes", "mood", "feeling", "feelings", "thought", "thoughts", "drama", "opinion", "rant", "life",
        "story", "moment", "thing", "stuff", "random", "funny", "weird", "cool", "nice", "good", "bad", "tired",
        "happy", "sad", "bored", "crazy", "chaos", "chaotic", "energy", "aesthetic", "minimal",
    )

    /** Words in a title or page that mark text-heavy, multi-panel, sketch-sheet or commercial images. */
    private val textHeavy = listOf(
        "ranking", "rankings", "chart", "diagram", "infographic", "statistic", "graph", "table", "figure ", "template", "worksheet",
        "names", "parts name", "list of", "top 10", "top 5", "vs ", "how to", "guide", "tutorial", "step by step", "tips",
        "price", "buy ", "sale", "discount", "rental", "rent ", "for sale", "shop", "store", "product", "catalog", "catalogue",
        "wholesale", "supplier", "manufacturer", "pdf", "ppt", "slide", "presentation", "poster", "flyer", "banner", "logo",
        "vector", "clipart", "clip art", "illustration set", "icon set", "stock photo", "royalty free", "mockup", "quote", "quotes",
        "map of", "university", "report", "label", "specification", "datasheet", "brochure", "menu", "ticket", "event rental",
        "premium photo", "generative ai", "ai generated", "ai-generated", "download at", "stock image", "hi-res stock",
        "sketch sheet", "character sheet", "reference sheet", "model sheet", "turnaround", "expression sheet", "pose sheet",
        "collage", "coloring page", "printable", "watermark", "compilation", "grid",
    )
    private val commercialHosts = listOf(
        "amazon.", "ebay.", "aliexpress", "alibaba", "walmart", "ozon.", "wildberries", "etsy.", "temu.", "shein.",
        "made-in-china", "indiamart", "dhgate", "shutterstock", "istockphoto", "dreamstime", "123rf", "alamy",
        "depositphotos", "pngtree", "vecteezy", "freepik", "canva.", "slideshare", "scribd", "studocu",
        "stockcake", "stock.adobe", "gettyimages", "pond5", "bigstockphoto", "megapixl", "storyblocks",
        "wikihow", "slideserve", "prezi.", "chegg.", "quizlet.", "researchgate.", "semanticscholar.",
    )
    private val socialHosts = listOf(
        "pinterest", "pinimg", "reddit", "redd.it", "flickr", "unsplash", "pexels", "imgur", "tumblr", "instagram",
        "twimg", "x.com", "vk.com", "userapi", "deviantart", "artstation", "tenor", "giphy",
    )

    fun tokens(query: String): List<String> = query.lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 3 && it !in stopWords }
        .distinct()

    /** True when the query names at least one concrete visual subject rather than pure abstract mood words. */
    fun isConcreteQuery(query: String): Boolean {
        val toks = tokens(query)
        if (toks.isEmpty()) return false
        return toks.any { it !in abstractOnly }
    }

    private fun matches(token: String, hay: String): Boolean =
        hay.contains(token) || (token.length >= 5 && hay.contains(token.take(4)))

    private fun qualityPenalty(hit: ImageHit, avatar: Boolean): Int {
        val title = hit.title.lowercase()
        val page = hit.page.lowercase()
        var p = 0
        textHeavy.forEach { if (title.contains(it) || page.contains(it.replace(' ', '-'))) p -= 4 }
        if (!avatar && (title.contains("wallpaper") || title.contains("wallpapers"))) p -= 3
        val host = (page.ifBlank { hit.url }).substringAfter("://").substringBefore('/')
        val urlHost = hit.url.substringAfter("://").substringBefore('/')
        if (commercialHosts.any { host.contains(it) || urlHost.contains(it) }) p -= 5
        if (hit.width > 0 && hit.height > 0) {
            val ratio = hit.width.toFloat() / hit.height
            if (avatar) {
                if (ratio !in 0.72f..1.38f) p -= 6
                if (minOf(hit.width, hit.height) < 160) p -= 4
            } else {
                if (ratio > 2.2f || ratio < 0.45f) p -= 5
                if (minOf(hit.width, hit.height) < 260) p -= 3
            }
        }
        return p
    }

    /** True if [hit] triggers any chart/banner/catalog/aspect-ratio quality penalty. */
    fun hasQualityPenalty(hit: ImageHit, avatar: Boolean = false): Boolean = qualityPenalty(hit, avatar) < 0

    /**
     * Evaluates [hit] against [query], returning (score, matchedQueryTokens).
     * Penalizes charts, diagrams, sketch sheets, banners, catalogs, stock sites and bad aspect ratios.
     */
    fun evaluate(query: String, hit: ImageHit, avatar: Boolean = false): Pair<Int, Int> {
        val title = hit.title.lowercase()
        val page = hit.page.lowercase()
        val file = hit.url.lowercase().substringAfterLast('/').substringBefore('?')
        val hay = "$title ${page.replace(Regex("[/_\\-.]"), " ")} ${file.replace(Regex("[_\\-.]"), " ")}"
        val toks = tokens(query)
        var matched = 0
        toks.forEach { if (matches(it, hay)) matched++ }
        val host = (page.ifBlank { hit.url }).substringAfter("://").substringBefore('/')
        val urlHost = hit.url.substringAfter("://").substringBefore('/')
        val socialBonus = if (socialHosts.any { host.contains(it) || urlHost.contains(it) }) 1 else 0
        val s = matched * 2 + qualityPenalty(hit, avatar) + socialBonus
        return s to matched
    }

    fun score(query: String, hit: ImageHit, avatar: Boolean = false): Int = evaluate(query, hit, avatar).first

    /** Minimum required matched tokens: >=2 for multi-word post queries, >=1 for avatars and 1-word queries. */
    fun minMatchedTokens(query: String, avatar: Boolean = false): Int {
        val n = tokens(query).size
        return when {
            n == 0 -> 0
            avatar -> 1
            else -> if (n >= 2) 2 else 1
        }
    }

    fun minScore(query: String, avatar: Boolean = false): Int = minMatchedTokens(query, avatar) * 2

    fun rank(query: String, hits: List<ImageHit>, avatar: Boolean = false): List<ImageHit> {
        val minTok = minMatchedTokens(query, avatar)
        val minSc = minScore(query, avatar)
        return hits.map { hit -> hit to evaluate(query, hit, avatar) }
            .filter { (_, res) -> res.first >= minSc && res.second >= minTok }
            .sortedByDescending { it.second.first }
            .map { it.first }
    }
}

/** Result of testing a custom website or local folder in Settings. */
data class SourceTestResult(
    val source: String,
    val count: Int,
    val method: String,
    val sampleUrls: List<String>,
    val note: String = "",
)

/**
 * Searches topic images and animated GIFs on the open internet without requiring API keys.
 * Supports Auto mode (Bing Images), custom websites (native booru/reddit/openverse/wikimedia adapters,
 * {query} search URL templates, Bing site: fallback, direct HTML scraping with relative/lazy/srcset
 * resolution, plus optional offscreen WebView JS extraction), optional local device folders, and GIF search.
 */
class MediaSearch(
    private val http: OkHttpClient,
    private val webScraper: WebPageScraper? = null,
    private val localFolderProvider: ((String) -> List<String>)? = null,
    private val blockedUrlsFile: java.io.File? = null,
) {
    private val recentUrls = ArrayDeque<String>()
    private val blockedUrls = LinkedHashSet<String>()

    init {
        runCatching {
            blockedUrlsFile?.takeIf { it.exists() }?.readLines()?.forEach { line ->
                val u = line.trim()
                if (u.isNotBlank() && blockedUrls.size < 1000) blockedUrls.add(u)
            }
        }
    }

    private fun persistBlockedUrls() {
        val f = blockedUrlsFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(blockedUrls.joinToString("\n"))
        }
    }

    /** Marks a remote URL as rejected by the user so future searches skip it across restarts. */
    @Synchronized
    fun blockUrl(rawUrl: String) {
        val clean = rawUrl.replace("&amp;", "&").trim()
        if (clean.isBlank()) return
        blockedUrls.add(clean)
        while (blockedUrls.size > 1000) {
            val oldest = blockedUrls.firstOrNull() ?: break
            blockedUrls.remove(oldest)
        }
        persistBlockedUrls()
    }

    @Synchronized
    fun isBlocked(rawUrl: String): Boolean {
        val clean = rawUrl.replace("&amp;", "&").trim()
        return clean in blockedUrls
    }

    @Synchronized
    fun clearBlockedUrls() {
        blockedUrls.clear()
        runCatching { blockedUrlsFile?.delete() }
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val API_UA = "SilkSocialAI/0.2 (Android; media lookup)"

        private val murlRegex = Regex("""murl&quot;:&quot;(https?://[^&]+)&quot;""")
        private val tenorGifRegex = Regex("""https://media\.tenor\.com/[A-Za-z0-9_-]+/[^"'\s<>]+\.gif""")
        private val metaTagRegex = Regex("""(?is)<meta\s+([^>]+)>""")
        private val imgTagRegex = Regex("""(?is)<img\s+([^>]+)>""")
        private val sourceTagRegex = Regex("""(?is)<source\s+([^>]+)>""")
        private val anchorHrefRegex = Regex("""(?is)<a\b[^>]*\bhref\s*=\s*["']([^"']+\.(?:jpg|jpeg|png|webp|gif)(?:\?[^"']*)?)["'][^>]*>""")
        private val jsonImageUrlRegex = Regex("""(?i)"(?:contentUrl|image|thumbnailUrl|file_url|large_file_url|sample_url)"\s*:\s*"(https?:[^"]+\.(?:jpg|jpeg|png|webp|gif)(?:[^"]*))"""")
        private val attrRegex = Regex("""([a-zA-Z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
        private val nonImageExts = Regex("""(?i)\.(?:svg|ico|css|js|html?|php|woff2?)(?:\?.*)?$""")

        private val commonBlockedHints = listOf(
            "favicon", "logo", "sprite", "placeholder", "1x1", "pixel", "badge", ".svg", "doubleclick",
            "clipart", "diagram", "chart", "infographic", "worksheet", "vector", "shutterstock", "istockphoto",
            "dreamstime", "123rf", "alamy", "depositphotos", "stockphoto", "pngtree", "vecteezy", "freepik",
            "alibaba", "aliexpress", "ebay", "shopify", "product", "catalog",
            "embed.pixiv.net", "i.pximg.net", "lookaside.", "fbsbx.com", "scontent-",
        )
        private val postOnlyBlockedHints = listOf("avatar", "icon")

        private val nonPhotoKeywords = listOf(
            "anime", "manga", "art", "drawing", "illustration", "meme", "comic", "cartoon", "gif",
            "screenshot", "wallpaper", "aesthetic", "sketch", "painting", "cyberpunk", "render", "3d",
            "game", "gaming", "genshin", "elden", "minecraft", "stardew", "honkai", "starfield", "furry",
            "pixel", "neon", "retro", "synthwave", "sci-fi", "fantasy", "mech", "cyborg", "samurai",
            "slime", "boss", "dungeon", "rpg", "fanart", "chibi", "vtuber", "titan", "shonen", "nebula", "nebulae",
        )

        private val placeholderPhrases = listOf(
            "search query", "english nouns", "english words", "or null", "avatar query", "image query",
        )

        /**
         * Normalizes an LLM-emitted search query: rejects placeholder prompt text, removes commas/brackets
         * (converting comma-lists into a crisp <= [maxWords] search query so Bing works cleanly).
         */
        fun cleanQuery(raw: String, maxWords: Int = 4): String {
            val trimmed = raw.trim().trim('"', '\'', '`', '[', ']')
            val low = trimmed.lowercase()
            if (trimmed.isBlank() || low in setOf("null", "none", "n/a") || placeholderPhrases.any { low.contains(it) }) {
                return ""
            }
            val segments = if (trimmed.contains(',') || trimmed.contains(';')) {
                trimmed.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                listOf(trimmed)
            }
            val words = mutableListOf<String>()
            for (seg in segments.take(2)) {
                val segWords = seg.replace(Regex("[^\\p{L}\\p{N}\\s-]"), " ")
                    .trim()
                    .split(Regex("\\s+"))
                    .filter { it.length >= 2 }
                for (w in segWords) {
                    if (words.size >= maxWords) break
                    if (words.none { it.equals(w, ignoreCase = true) }) words += w
                }
                if (words.size >= maxWords) break
            }
            return words.joinToString(" ").take(80).trim()
        }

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
            if (isSearchTemplate(entry)) return false
            val path = runCatching { URI(entry).path }.getOrNull().orEmpty()
            return path.length > 1
        }

        fun isSearchTemplate(entry: String): Boolean =
            entry.contains("{query}", true) || entry.contains("{tags}", true) || entry.contains("{q}", true)

        /** Expands a `{query}`, `{q}`, or `{tags}` custom site search template with URL-encoded query terms. */
        fun expandTemplate(template: String, query: String): String {
            val base = if (template.startsWith("http://", true) || template.startsWith("https://", true)) template else "https://$template"
            val q = cleanQuery(query, maxWords = 4).ifBlank { query.trim().take(40) }
            val encoded = URLEncoder.encode(q, "UTF-8")
            val tags = URLEncoder.encode(q.lowercase().split(Regex("\\s+")).take(3).joinToString(" "), "UTF-8")
            return base
                .replace(Regex("""\{query\}""", RegexOption.IGNORE_CASE), encoded)
                .replace(Regex("""\{q\}""", RegexOption.IGNORE_CASE), encoded)
                .replace(Regex("""\{tags\}""", RegexOption.IGNORE_CASE), tags)
        }

        private fun resolveHttpUrl(raw: String, baseUrl: String): String? {
            val cleaned = raw.replace("&amp;", "&").trim()
            if (cleaned.isBlank() || cleaned.startsWith("data:", true) || cleaned.startsWith("blob:", true) || cleaned.startsWith("javascript:", true)) {
                return null
            }
            val resolved = runCatching { URI(baseUrl).resolve(cleaned).toString() }.getOrNull() ?: return null
            if (!resolved.startsWith("http://", true) && !resolved.startsWith("https://", true)) return null
            if (nonImageExts.containsMatchIn(resolved)) return null
            return resolved
        }

        private fun parseAttrs(raw: String): Map<String, String> {
            val out = mutableMapOf<String, String>()
            attrRegex.findAll(raw).forEach { m ->
                val k = m.groupValues[1].lowercase()
                val v = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
                if (v.isNotBlank()) out[k] = v
            }
            return out
        }

        private fun bestSrcsetUrl(srcset: String): String? {
            var bestUrl: String? = null
            var bestScore = -1.0
            srcset.split(',').forEach { entry ->
                val parts = entry.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val u = parts.firstOrNull() ?: return@forEach
                val desc = parts.getOrNull(1)?.lowercase() ?: ""
                val score = when {
                    desc.endsWith("w") -> desc.dropLast(1).toDoubleOrNull() ?: 100.0
                    desc.endsWith("x") -> (desc.dropLast(1).toDoubleOrNull() ?: 1.0) * 1000.0
                    else -> 100.0
                }
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = u
                }
            }
            return bestUrl
        }

        /**
         * Rich HTML image extractor: resolves relative/protocol-relative URLs, lazy attributes (`data-src`,
         * `data-original`, `srcset`), `og:image`/`twitter:image`, direct image anchors, and JSON-LD fields,
         * while registering source page `Referer` for hotlink-protected CDNs.
         */
        fun extractImagesFromHtml(html: String, baseUrl: String): List<ImageHit> {
            val seen = LinkedHashSet<String>()
            val out = mutableListOf<ImageHit>()

            fun addHit(rawUrl: String?, title: String = "", w: Int = 0, h: Int = 0) {
                val url = rawUrl?.let { resolveHttpUrl(it, baseUrl) } ?: return
                if (url in seen) return
                val low = url.lowercase()
                if (listOf("favicon", "logo", "sprite", "1x1", "pixel", "badge", "doubleclick").any { low.contains(it) }) return
                if ((w in 1..119) || (h in 1..119)) return
                seen += url
                ImageRefererRegistry.register(url, baseUrl)
                out += ImageHit(url = url, page = baseUrl, title = title.take(120), width = w, height = h)
            }

            metaTagRegex.findAll(html).forEach { m ->
                val attrs = parseAttrs(m.groupValues[1])
                val prop = (attrs["property"] ?: attrs["name"] ?: "").lowercase()
                if (prop in setOf("og:image", "og:image:url", "twitter:image", "twitter:image:src")) {
                    addHit(attrs["content"])
                }
            }
            imgTagRegex.findAll(html).forEach { m ->
                val attrs = parseAttrs(m.groupValues[1])
                val alt = attrs["alt"] ?: attrs["title"] ?: ""
                val w = attrs["width"]?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                val h = attrs["height"]?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                val raw = attrs["data-src"] ?: attrs["data-original"] ?: attrs["data-lazy-src"] ?: attrs["data-url"]
                    ?: attrs["srcset"]?.let(::bestSrcsetUrl) ?: attrs["data-srcset"]?.let(::bestSrcsetUrl) ?: attrs["src"]
                addHit(raw, alt, w, h)
            }
            sourceTagRegex.findAll(html).forEach { m ->
                val attrs = parseAttrs(m.groupValues[1])
                addHit((attrs["srcset"] ?: attrs["data-srcset"])?.let(::bestSrcsetUrl))
            }
            anchorHrefRegex.findAll(html).forEach { m ->
                addHit(m.groupValues[1])
            }
            jsonImageUrlRegex.findAll(html).forEach { m ->
                addHit(m.groupValues[1].replace("\\/", "/"))
            }
            return out
        }

        internal fun isGoodImageUrl(url: String, avatar: Boolean = false): Boolean {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true) && !url.startsWith("content://", true)) {
                return false
            }
            if (url.startsWith("content://", true)) return true
            val low = url.lowercase()
            if (commonBlockedHints.any { low.contains(it) }) return false
            if (!avatar && postOnlyBlockedHints.any { low.contains(it) }) return false
            return true
        }
    }

    @Synchronized
    private fun pickFresh(candidates: List<String>, rnd: Random, avatar: Boolean = false): String? {
        val clean = candidates.map { it.replace("&amp;", "&").trim() }
            .filter { isGoodImageUrl(it, avatar) && it !in blockedUrls }
            .distinct()
        if (clean.isEmpty()) return null
        val fresh = clean.filter { it !in recentUrls }
        val pool = (if (fresh.isNotEmpty()) fresh else clean).take(8)
        val chosen = pool[rnd.nextInt(pool.size).absoluteValue]
        recentUrls.addLast(chosen)
        while (recentUrls.size > 160) recentUrls.removeFirst()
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

    suspend fun searchBingImages(query: String, siteDomain: String? = null, gifOnly: Boolean = false): List<String> =
        searchBingHits(query, siteDomain, gifOnly).map { it.url }

    private fun unescapeHtml(s: String) = s.replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")

    private val tileMetaRegex = Regex("""class="iusc"[^>]*?\sm="([^"]+)"""")
    private val expwRegex = Regex("""expw=(\d+)""")
    private val exphRegex = Regex("""exph=(\d+)""")

    /** Bing image results with title, source page and size (parsed from the async results HTML). */
    suspend fun searchBingHits(query: String, siteDomain: String? = null, gifOnly: Boolean = false, photoFilter: Boolean = true): List<ImageHit> {
        val fullQuery = if (!siteDomain.isNullOrBlank()) "site:$siteDomain $query" else query
        val q = URLEncoder.encode(fullQuery, "UTF-8")
        val lowQ = query.lowercase()
        val wantsPhotoFilter = photoFilter && !gifOnly && siteDomain.isNullOrBlank() && nonPhotoKeywords.none { lowQ.contains(it) }
        val qft = when {
            gifOnly -> "&qft=" + URLEncoder.encode("+filterui:photo-animatedgif", "UTF-8")
            wantsPhotoFilter -> "&qft=" + URLEncoder.encode("+filterui:photo-photo", "UTF-8")
            else -> ""
        }
        val html = getText("https://www.bing.com/images/async?q=$q$qft&first=1&count=30") ?: return emptyList()
        val hits = mutableListOf<ImageHit>()
        val starts = tileMetaRegex.findAll(html).toList()
        starts.forEachIndexed { i, m ->
            val meta = runCatching { lenientJson.parseToJsonElement(unescapeHtml(m.groupValues[1])) as? JsonObject }.getOrNull() ?: return@forEachIndexed
            val murl = meta["murl"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
            val segEnd = if (i + 1 < starts.size) starts[i + 1].range.first else minOf(html.length, m.range.last + 3000)
            val seg = html.substring(m.range.last.coerceAtMost(segEnd), segEnd)
            hits += ImageHit(
                url = murl,
                page = meta["purl"]?.jsonPrimitive?.contentOrNull ?: "",
                title = meta["t"]?.jsonPrimitive?.contentOrNull ?: (meta["desc"]?.jsonPrimitive?.contentOrNull ?: ""),
                width = expwRegex.find(seg)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                height = exphRegex.find(seg)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            )
        }
        if (hits.isEmpty()) {
            // Older markup: plain murl list without metadata.
            murlRegex.findAll(html).forEach { hits += ImageHit(it.groupValues[1]) }
        }
        val filtered = if (!siteDomain.isNullOrBlank()) {
            val domain = siteDomain.lowercase().removePrefix("www.")
            hits.filter { it.page.lowercase().contains(domain) || it.url.lowercase().contains(domain) }.ifEmpty { hits }
        } else hits
        return if (gifOnly) filtered.filter { it.url.lowercase().contains(".gif") } else filtered
    }

    suspend fun searchOpenverse(query: String): List<String> = searchOpenverseHits(query).map { it.url }

    suspend fun searchOpenverseHits(query: String): List<ImageHit> {
        val q = URLEncoder.encode(query, "UTF-8")
        val root = getJson("https://api.openverse.org/v1/images/?q=$q&page_size=20") as? JsonObject ?: return emptyList()
        val arr = root["results"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: o["thumbnail"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ImageHit(
                url = url,
                page = o["foreign_landing_url"]?.jsonPrimitive?.contentOrNull ?: "",
                title = o["title"]?.jsonPrimitive?.contentOrNull ?: "",
                width = o["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                height = o["height"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
            )
        }
    }

    suspend fun searchWikimedia(query: String): List<String> = searchWikimediaHits(query).map { it.url }

    suspend fun searchWikimediaHits(query: String): List<ImageHit> {
        val q = URLEncoder.encode("filetype:bitmap $query", "UTF-8")
        val root = getJson(
            "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6" +
                "&gsrlimit=16&gsrsearch=$q&prop=imageinfo&iiprop=url|size&iiurlwidth=960"
        ) as? JsonObject ?: return emptyList()
        val pages = (root["query"] as? JsonObject)?.get("pages") as? JsonObject ?: return emptyList()
        return pages.values.mapNotNull { el ->
            val page = el as? JsonObject ?: return@mapNotNull null
            val info = page["imageinfo"]?.jsonArray?.firstOrNull() as? JsonObject ?: return@mapNotNull null
            val url = info["thumburl"]?.jsonPrimitive?.contentOrNull ?: info["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ImageHit(
                url = url,
                title = page["title"]?.jsonPrimitive?.contentOrNull ?: "",
                width = info["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                height = info["height"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
            )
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

    suspend fun searchGelbooruApi(host: String, query: String): List<String> {
        val tags = URLEncoder.encode(query.trim().lowercase().replace(Regex("\\s+"), "+"), "UTF-8")
        val arr = getJson("https://$host/index.php?page=dapi&s=post&q=index&json=1&limit=20&tags=$tags") as? JsonArray
            ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val dir = o["directory"]?.jsonPrimitive?.contentOrNull
            val img = o["image"]?.jsonPrimitive?.contentOrNull
            o["sample_url"]?.jsonPrimitive?.contentOrNull
                ?: o["file_url"]?.jsonPrimitive?.contentOrNull
                ?: if (dir != null && img != null) "https://$host/images/$dir/$img" else null
        }
    }

    suspend fun searchSafebooru(query: String): List<String> = searchGelbooruApi("safebooru.org", query)

    suspend fun searchDanbooruApi(host: String, query: String): List<String> {
        val tags = URLEncoder.encode(query.trim().lowercase().split(Regex("\\s+")).take(2).joinToString(" "), "UTF-8")
        val arr = getJson("https://$host/posts.json?limit=20&tags=$tags") as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            o["large_file_url"]?.jsonPrimitive?.contentOrNull ?: o["file_url"]?.jsonPrimitive?.contentOrNull
        }
    }

    suspend fun searchDanbooru(query: String): List<String> = searchDanbooruApi("danbooru.donmai.us", query)

    suspend fun searchMoebooruApi(host: String, query: String): List<String> {
        val tags = URLEncoder.encode(query.trim().lowercase().split(Regex("\\s+")).take(3).joinToString("+"), "UTF-8")
        val arr = getJson("https://$host/post.json?limit=20&tags=$tags") as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            o["sample_url"]?.jsonPrimitive?.contentOrNull ?: o["file_url"]?.jsonPrimitive?.contentOrNull
        }
    }

    suspend fun scrapePageImages(pageUrl: String): List<String> = scrapePageHits(pageUrl).first.map { it.url }

    /** Fetches static HTML images first, falling back to offscreen WebView rendering for JS-heavy pages. */
    suspend fun scrapePageHits(pageUrl: String): Pair<List<ImageHit>, String> {
        val html = getText(pageUrl)
        val staticHits = if (html != null) extractImagesFromHtml(html, pageUrl) else emptyList()
        if (staticHits.size >= 2) return staticHits to "HTML"
        val scraper = webScraper
        if (scraper != null) {
            val jsHits = runCatching { scraper.scrapeImages(pageUrl) }.getOrDefault(emptyList())
            if (jsHits.isNotEmpty()) {
                val combined = (staticHits + jsHits).distinctBy { it.url }
                return combined to "WebView"
            }
        }
        return staticHits to "HTML"
    }

    private suspend fun searchCustomEntry(entry: String, query: String, avatar: Boolean = false): Pair<List<ImageHit>, String> {
        if (isSearchTemplate(entry)) {
            return scrapePageHits(expandTemplate(entry, query))
        }
        if (isDirectPageUrl(entry)) {
            return scrapePageHits(entry)
        }
        val domain = extractDomain(entry)
        fun List<String>.hits() = map { ImageHit(it, page = "https://$domain/").also { h -> ImageRefererRegistry.register(h.url, h.page) } }
        return when {
            domain.contains("reddit.com") -> {
                val r = searchReddit(query).hits()
                if (r.isNotEmpty()) r to "Reddit API" else searchBingHits(query, domain, photoFilter = false) to "Bing site:"
            }
            domain in setOf("safebooru.org", "gelbooru.com", "tbib.org", "xbooru.com") -> {
                val b = searchGelbooruApi(domain, query).hits()
                if (b.isNotEmpty()) b to "Booru API" else searchBingHits(query, domain, photoFilter = false) to "Bing site:"
            }
            domain.contains("danbooru") || domain.contains("aibooru") || domain == "e926.net" -> {
                val b = searchDanbooruApi(domain, query).hits()
                if (b.isNotEmpty()) b to "Danbooru API" else searchBingHits(query, domain, photoFilter = false) to "Bing site:"
            }
            domain == "yande.re" || domain.startsWith("konachan.") -> {
                val b = searchMoebooruApi(domain, query).hits()
                if (b.isNotEmpty()) b to "Moebooru API" else searchBingHits(query, domain, photoFilter = false) to "Bing site:"
            }
            domain.contains("openverse.org") -> searchOpenverseHits(query) to "Openverse API"
            domain.contains("wikimedia.org") -> searchWikimediaHits(query) to "Wikimedia API"
            else -> {
                val bing = searchBingHits(query, domain, photoFilter = false)
                val usableBing = bing.filter { isGoodImageUrl(it.url, avatar) && !ImageScoring.hasQualityPenalty(it, avatar) }
                if (usableBing.size >= 2) {
                    bing to "Bing site:"
                } else {
                    val direct = scrapePageHits("https://$domain/")
                    if (direct.first.isNotEmpty()) direct else bing to "Bing site:"
                }
            }
        }
    }

    @Synchronized
    fun clearHistory() {
        recentUrls.clear()
    }

    /** Picks from the top-scoring hits (within 2 points of best, fresh first) so pictures stay varied even across resets. */
    @Synchronized
    private fun pickRanked(
        query: String,
        hits: List<ImageHit>,
        rnd: Random,
        avatar: Boolean,
        allowCleanFallback: Boolean = false,
    ): String? {
        val minTok = ImageScoring.minMatchedTokens(query, avatar)
        val minSc = ImageScoring.minScore(query, avatar)
        val allEvaluated = hits
            .map { it.copy(url = it.url.replace("&amp;", "&").trim()) }
            .filter { isGoodImageUrl(it.url, avatar) && it.url !in blockedUrls }
            .map { it to ImageScoring.evaluate(query, it, avatar) }
        val strict = allEvaluated
            .filter { (_, res) -> res.first >= minSc && res.second >= minTok }
            .sortedByDescending { it.second.first }
        val scored = if (strict.isNotEmpty()) {
            strict
        } else if (allowCleanFallback) {
            if (avatar) {
                allEvaluated.take(15)
                    .filter { (hit, res) -> !ImageScoring.hasQualityPenalty(hit, avatar = true) && res.first >= 0 }
                    .sortedByDescending { it.second.first }
            } else {
                allEvaluated.take(15)
                    .filter { (hit, res) -> !ImageScoring.hasQualityPenalty(hit, avatar = false) && res.second >= 1 && res.first >= 2 }
                    .sortedByDescending { it.second.first }
            }
        } else {
            emptyList()
        }
        if (scored.isEmpty()) return null
        val bestScore = scored.first().second.first
        val topUrls = scored
            .filter { it.second.first >= bestScore - 2 }
            .map { it.first.url.replace("&amp;", "&").trim() }
            .distinct()
        val fresh = topUrls.filter { it !in recentUrls }
        val poolLimit = if (avatar) 15 else 8
        val pool = (if (fresh.isNotEmpty()) fresh else topUrls).take(poolLimit)
        val chosen = pool[rnd.nextInt(pool.size).absoluteValue]
        recentUrls.addLast(chosen)
        while (recentUrls.size > 160) recentUrls.removeFirst()
        return chosen
    }

    private suspend fun pickFromCustomSources(
        query: String,
        sourceMode: Int,
        customSitesRaw: String,
        localFolderUri: String,
        rnd: Random,
        avatar: Boolean,
        maxSites: Int,
    ): String? {
        if (sourceMode == ImageSourceMode.AUTO_ONLY) return null
        val sites = parseSites(customSitesRaw)
        val hasLocal = localFolderUri.isNotBlank() && localFolderProvider != null
        val localFirst = hasLocal && (sites.isEmpty() || rnd.nextInt(sites.size + 1) == 0)
        if (localFirst) {
            val localUris = runCatching { localFolderProvider!!.invoke(localFolderUri) }.getOrDefault(emptyList())
            pickFresh(localUris, rnd, avatar)?.let { return it }
        }
        for (entry in sites.shuffled(rnd).take(maxSites)) {
            val (hits, _) = runCatching { searchCustomEntry(entry, query, avatar) }.getOrDefault(emptyList<ImageHit>() to "")
            val ok = hits.filter { !ImageScoring.hasQualityPenalty(it, avatar = avatar) }
            pickFresh(ok.map { it.url }, rnd, avatar)?.let { return it }
        }
        if (hasLocal && !localFirst) {
            val localUris = runCatching { localFolderProvider!!.invoke(localFolderUri) }.getOrDefault(emptyList())
            pickFresh(localUris, rnd, avatar)?.let { return it }
        }
        return null
    }

    /** Tests each configured custom site and/or local folder so the user can see live results in Settings. */
    suspend fun testCustomSources(
        customSitesRaw: String,
        localFolderUri: String,
        sampleQuery: String = "cat",
    ): List<SourceTestResult> {
        val out = mutableListOf<SourceTestResult>()
        val sites = parseSites(customSitesRaw)
        for (entry in sites.take(6)) {
            val (hits, method) = runCatching { searchCustomEntry(entry, sampleQuery, avatar = false) }
                .getOrDefault(emptyList<ImageHit>() to "Error")
            val good = hits.map { it.url.replace("&amp;", "&").trim() }.filter { isGoodImageUrl(it, avatar = true) }.distinct()
            out += SourceTestResult(
                source = entry,
                count = good.size,
                method = method,
                sampleUrls = good.take(4),
                note = if (good.isEmpty()) "0" else "",
            )
        }
        val provider = localFolderProvider
        if (localFolderUri.isNotBlank() && provider != null) {
            val files = runCatching { provider.invoke(localFolderUri) }.getOrDefault(emptyList())
            out += SourceTestResult(
                source = "Local folder",
                count = files.size,
                method = "SAF",
                sampleUrls = files.take(4),
            )
        }
        return out
    }

    /**
     * Finds a single topic-relevant image URL according to user's source settings, or null when no
     * result clearly matches the query (a post without a picture beats a post with a random one).
     */
    suspend fun findTopicImage(
        query: String,
        sourceMode: Int,
        customSitesRaw: String,
        rnd: Random,
        preferGif: Boolean = false,
        localFolderUri: String = "",
    ): String? {
        val q = cleanQuery(query, maxWords = 4)
        if (q.isBlank()) return null

        if (preferGif) {
            val gifs = searchGifs(q, limit = 16).map { it.url }
            pickFresh(gifs, rnd)?.let { return it }
        }

        pickFromCustomSources(q, sourceMode, customSitesRaw, localFolderUri, rnd, avatar = false, maxSites = 3)?.let { return it }
        if (sourceMode == ImageSourceMode.CUSTOM_ONLY) return null

        // Skip abstract-only mood queries that only produce stock/diagram junk on web search.
        if (!ImageScoring.isConcreteQuery(q)) return null

        // Auto mode: Bing Images only (strict multi-word relevance first, then clean shortened retry).
        val web = runCatching { searchBingHits(q) }.getOrDefault(emptyList())
        pickRanked(q, web, rnd, avatar = false, allowCleanFallback = false)?.let { return it }

        val shortQ = ImageScoring.tokens(q).take(2).joinToString(" ")
        if (shortQ.isNotBlank() && ImageScoring.isConcreteQuery(shortQ)) {
            val web2 = if (!shortQ.equals(q, ignoreCase = true)) {
                runCatching { searchBingHits(shortQ, photoFilter = false) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            if (web2.isNotEmpty()) {
                pickRanked(shortQ, web2, rnd, avatar = false, allowCleanFallback = true)?.let { return it }
            }
        }
        return pickRanked(q, web, rnd, avatar = false, allowCleanFallback = true)
    }

    /** Finds a square-ish profile picture for [query] (an avatar theme such as "film camera aesthetic pfp"). */
    suspend fun findAvatar(
        query: String,
        sourceMode: Int,
        customSitesRaw: String,
        rnd: Random,
        localFolderUri: String = "",
    ): String? {
        val base = cleanQuery(query, maxWords = 3).ifBlank { query.trim().take(60) }
        if (base.isBlank()) return null

        // Custom sites and local folders are queried WITHOUT appending "pfp" so non-English / niche sites match naturally.
        pickFromCustomSources(base, sourceMode, customSitesRaw, localFolderUri, rnd, avatar = true, maxSites = 2)?.let { return it }
        if (sourceMode == ImageSourceMode.CUSTOM_ONLY) return null

        val q = AvatarThemes.asAvatarQuery(base)
        val web = runCatching { searchBingHits(q, photoFilter = false) }.getOrDefault(emptyList())
        pickRanked(q, web, rnd, avatar = true, allowCleanFallback = true)?.let { return it }

        val toks = ImageScoring.tokens(base)
        if (toks.size >= 2) {
            val shortQ = toks.take(2).joinToString(" ") + " pfp"
            val web2 = runCatching { searchBingHits(shortQ, photoFilter = false) }.getOrDefault(emptyList())
            pickRanked(shortQ, web2, rnd, avatar = true, allowCleanFallback = true)?.let { return it }
        }
        return null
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
