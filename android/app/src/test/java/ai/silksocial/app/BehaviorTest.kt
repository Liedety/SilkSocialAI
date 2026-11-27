package ai.silksocial.app

import ai.silksocial.app.ai.DmHistoryLine
import ai.silksocial.app.ai.ExistingPersona
import ai.silksocial.app.ai.NewPersonaSlot
import ai.silksocial.app.ai.PromptContext
import ai.silksocial.app.ai.Prompts
import ai.silksocial.app.ai.ReplySlot
import ai.silksocial.app.ai.ThreadLine
import ai.silksocial.app.data.repo.ImageRefererRegistry
import ai.silksocial.app.data.settings.AiMode
import ai.silksocial.app.data.settings.AppSettings
import ai.silksocial.app.sim.Archetypes
import ai.silksocial.app.sim.AvatarThemes
import ai.silksocial.app.sim.Curve
import ai.silksocial.app.sim.EngagementPlanner
import ai.silksocial.app.sim.ImageHit
import ai.silksocial.app.sim.ImageScoring
import ai.silksocial.app.sim.Intent
import ai.silksocial.app.sim.Intents
import ai.silksocial.app.sim.Length
import ai.silksocial.app.sim.MediaSearch
import ai.silksocial.app.sim.NickPool
import ai.silksocial.app.sim.PersonaFactory
import ai.silksocial.app.sim.PostKind
import ai.silksocial.app.sim.PostSpec
import ai.silksocial.app.sim.ReachPlan
import ai.silksocial.app.sim.Stance
import ai.silksocial.app.sim.TextGuard
import ai.silksocial.app.sim.TopicSource
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

class BehaviorTest {
    @Test
    fun streamingReaderIgnoresEchoedPromptLinesAndFences() {
        // Real Gemma 4 output: it echoed the slot lines before the JSON.
        val raw = "[PHOTO] name: nickname; photographer\n[PHOTO] name: other; nurse\n\n" +
            "{\"items\":[{\"s\":1,\"n\":\"ржавый тапок\",\"t\":\"тени в подъезде тоже устали\",\"img\":\"faded brick hall\"}," +
            "{\"s\":2,\"n\":\"аня\",\"t\":\"смена 24 часа\",\"img\":null}]}\n\nUSER: Write 3 timeline posts"
        val reader = ai.silksocial.app.ai.StreamingJsonArrayReader()
        val got = raw.chunked(7).flatMap { reader.feed(it) }
        assertEquals(2, got.size)
        assertEquals("ржавый тапок", got[0]["n"].toString().trim('"'))

        val fenced = "```json\n{\"replies\":[\n  {\"s\":1,\"n\":\"барсук\",\"t\":\"ну такое\"}\n]}\n```"
        val r2 = ai.silksocial.app.ai.StreamingJsonArrayReader()
        assertEquals(1, fenced.chunked(5).flatMap { r2.feed(it) }.size)
    }

    @Test
    fun detectsCallsToActionInRussianAndEnglish() {
        assertTrue(Intent.DM in Intents.detect("купил клаву, пишите в лс кто шарит"))
        assertTrue(Intent.DM in Intents.detect("Пишите мне, скучно"))
        assertTrue(Intent.DM in Intents.detect("жду в лс"))
        assertTrue(Intent.DM in Intents.detect("bored, dm me"))
        assertTrue(Intent.FOLLOW in Intents.detect("подпишитесь пожалуйста"))
        assertTrue(Intent.REPOST in Intents.detect("репостните, важно"))
        assertTrue(Intent.RECOMMEND in Intents.detect("посоветуйте что посмотреть вечером"))
        assertTrue(Intent.REPLY in Intents.detect("что думаете про новый айфон"))
        assertTrue(Intent.PHOTO in Intents.detect("скинь фотку своего кота"))
        assertTrue(Intents.detect("просто гуляю по парку").isEmpty())
        assertEquals(setOf(Intent.DM, Intent.FOLLOW), Intents.fromKeys(listOf("dm", " Follow ", "nonsense")))
        assertTrue(Intents.replyHint(setOf(Intent.DM)).contains("DMs"))
    }

    @Test
    fun textGuardCutsInventedTurnsAndRejectsGlitches() {
        assertEquals("ну латте наверное", TextGuard.clean("ну латте наверное\nUSER: kot: а ты любишь сладкое?"))
        assertEquals("привет", TextGuard.clean("you: привет"))
        assertEquals("кайф", TextGuard.clean("@soft_cat: кайф", ownNames = listOf("soft_cat")))
        assertEquals("ну короче: смотри", TextGuard.clean("ну короче: смотри"))
        assertEquals("цитата", TextGuard.clean("\"цитата\""))

        assertTrue(TextGuard.isValidReply("жиза", Length.VERY_SHORT))
        assertFalse(TextGuard.isValidReply("жиза", Length.MEDIUM))
        assertFalse(TextGuard.isValidReply("reply", Length.VERY_SHORT))
        assertFalse(TextGuard.isValidReply("", Length.SHORT))
        assertFalse(TextGuard.isValidReply("тихий омут", Length.SHORT, ownNames = listOf("тихий омут")))
        assertFalse(TextGuard.isValidReply("{\"t\":\"x\"}", Length.SHORT))
        assertTrue(TextGuard.isValidReply("ооо какие свичи стоят? звук наверное топ", Length.SHORT))

        assertFalse(TextGuard.isValidPost("ок"))
        assertTrue(TextGuard.isValidPost("сегодня опять не выспался, кофе не помогает"))
        assertTrue(TextGuard.isValidPost("кот или пёс?", isPoll = true))
        assertTrue(TextGuard.isValidDm("ага"))
        assertFalse(TextGuard.isValidDm("..."))
    }

    @Test
    fun handlesAreBuiltLocallyFromNicknames() {
        repeat(50) { seed ->
            val h = PersonaFactory.handleFromNick("тихий омут", Random(seed))
            assertTrue(h, h.matches(Regex("[a-z0-9_]{4,15}")))
            assertTrue(h, h.contains("tihiy") || h.contains("omut") || h.contains("tihiyomut"))
        }
        val weird = PersonaFactory.handleFromNick("!!", Random(1))
        assertTrue(weird, weird.matches(Regex("[a-z0-9_]{4,15}")))
    }

    @Test
    fun nickPoolGeneratesRealisticNamesWithoutGoofyFoodCombos() {
        val taken = mutableSetOf<String>()
        val banned = listOf("кабачок", "носок", "пельмень", "кефир", "тостер", "goblin", "potato")
        repeat(60) { i ->
            val n = NickPool.nick(Random(i), if (i < 40) "ru" else "en", taken)
            assertFalse(NickPool.normalize(n) in taken)
            assertTrue("unexpected goofy name: $n", banned.none { n.lowercase().contains(it) })
            taken += NickPool.normalize(n)
        }
        assertEquals("андрейволков", NickPool.normalize("Андрей Волков"))
    }

    @Test
    fun mediaSearchCleanQueryStripsCommasAndRejectsPlaceholders() {
        assertEquals(
            "orange cat beige curtains",
            MediaSearch.cleanQuery("orange cat, beige curtains, wooden floor", maxWords = 4),
        )
        assertEquals(
            "Anime girl pink",
            MediaSearch.cleanQuery("Anime girl, pink hair", maxWords = 3),
        )
        assertEquals("", MediaSearch.cleanQuery("2-4 word search query or null"))
        assertEquals("", MediaSearch.cleanQuery("3-5 english nouns"))
        assertEquals("", MediaSearch.cleanQuery("null"))
    }

    @Test
    fun imageScoringRejectsChartsBannersAndCatalogs() {
        val q = "dance floor party crowd"
        val chart = ImageHit("https://x.tn/ranking.png", "https://univ.tn/report", "World Rankings History Diagram", 1200, 900)
        val catalog = ImageHit("https://cdn.shop.com/p1.jpg", "https://www.amazon.com/dp/123", "LED dance floor for sale - buy now", 800, 800)
        val banner = ImageHit("https://a.com/b.jpg", "https://a.com/party", "dance party banner", 3000, 600)
        val good = ImageHit("https://i.pinimg.com/x.jpg", "https://pinterest.com/pin/1", "Crowd dancing at a party on the dance floor", 1200, 800)
        val offTopic = ImageHit("https://a.com/mixer.jpg", "https://a.com/kitchen", "Industrial dough mixer 40L", 900, 900)
        val ranked = ImageScoring.rank(q, listOf(chart, catalog, banner, offTopic, good))
        assertEquals(listOf(good), ranked)

        val avatarQ = "film camera aesthetic pfp"
        val square = ImageHit("https://i.pinimg.com/a.jpg", "https://pinterest.com/pin/2", "film camera aesthetic pfp", 600, 600)
        val wide = ImageHit("https://a.com/w.jpg", "https://a.com/cams", "film camera aesthetic wallpaper", 1920, 1080)
        assertEquals(listOf(square), ImageScoring.rank(avatarQ, listOf(wide, square), avatar = true))
    }

    @Test
    fun imageScoringRequiresMultiWordMatchAndRejectsSketchSheetsAndAbstractQueries() {
        assertFalse(ImageScoring.isConcreteQuery("tired mood vibe"))
        assertFalse(ImageScoring.isConcreteQuery("chaotic energy aesthetic"))
        assertTrue(ImageScoring.isConcreteQuery("black cat sleeping laptop"))
        assertTrue(ImageScoring.isConcreteQuery("rainy neon street tokyo"))

        // Single-word coincidence on a multi-word post query must be rejected.
        val q = "rainy street neon lights"
        val oneWord = ImageHit("https://i.pinimg.com/1.jpg", "https://pinterest.com/pin/1", "Street view map", 1000, 800)
        val multiWord = ImageHit("https://i.pinimg.com/2.jpg", "https://pinterest.com/pin/2", "Rainy night street with neon", 1000, 800)
        assertEquals(listOf(multiWord), ImageScoring.rank(q, listOf(oneWord, multiWord)))

        // Sketch sheets / reference sheets / collages must be rejected for avatars, while Pinterest pfp pins pass.
        val avQ = "anime fox girl pfp"
        val sketchSheet = ImageHit("https://i.pinimg.com/s.jpg", "https://pinterest.com/pin/s", "anime fox girl character sheet turnaround", 800, 800)
        val collage = ImageHit("https://i.pinimg.com/c.jpg", "https://pinterest.com/pin/c", "anime fox girl collage grid", 800, 800)
        val cleanPfp = ImageHit("https://i.pinimg.com/ok.jpg", "https://pinterest.com/pin/ok", "cute anime fox girl pfp ideas", 736, 736)
        assertEquals(listOf(cleanPfp), ImageScoring.rank(avQ, listOf(sketchSheet, collage, cleanPfp), avatar = true))

        // Avatar CDN URLs containing "avatar" or "icon" must be allowed for avatars, while blocked for regular post images.
        assertTrue(MediaSearch.isGoodImageUrl("https://avatarfiles.alphacoders.com/318/318731.png", avatar = true))
        assertFalse(MediaSearch.isGoodImageUrl("https://avatarfiles.alphacoders.com/318/318731.png", avatar = false))
    }

    @Test
    fun promptsDetectsAvatarRulesAccurately() {
        assertTrue(Prompts.rulesMentionAvatars("У всех аватарки с аниме персонажами"))
        assertTrue(Prompts.rulesMentionAvatars("авы с котами"))
        assertTrue(Prompts.rulesMentionAvatars("use anime girl pfp avatars"))
        assertFalse(Prompts.rulesMentionAvatars("пишите коротко и про игры"))
    }

    @Test
    fun avatarThemesAlwaysAskForProfilePictures() {
        repeat(30) { i ->
            val q = AvatarThemes.queryFor(listOf("gamer", "pet_owner", "photographer", null, "unknown").random(Random(i)), "female", Random(i))
            assertTrue(q, q.contains("pfp"))
        }
        assertEquals("anime girl pfp", AvatarThemes.asAvatarQuery("anime girl"))
        assertEquals("cat avatar", AvatarThemes.asAvatarQuery("cat avatar"))
    }

    @Test
    fun callsToActionChangeTheAudience() {
        val base = ReachPlan(views = 1000, likes = 50, reposts = 5, replies = 6, followers = 4, votes = 0, aiReplies = 6,
            durationMs = 60_000, curve = Curve.FAST_DECAY, viral = false)
        val p = EngagementPlanner.applyIntents(base, setOf(Intent.FOLLOW, Intent.REPOST, Intent.DM), maxAiReplies = 8)
        assertTrue(p.followers > base.followers)
        assertTrue(p.reposts > base.reposts)
        assertTrue(p.replies > base.replies)
        assertTrue(p.aiReplies <= 8)
        assertEquals(base, EngagementPlanner.applyIntents(base, emptySet(), 8))
    }

    @Test
    fun aiRoutesSurviveSerialization() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val s = AppSettings(aiMode = AiMode.CLOUD, aiRoutes = mapOf("replies" to AiMode.LOCAL, "vision" to AiMode.CLOUD))
        val back = json.decodeFromString(AppSettings.serializer(), json.encodeToString(AppSettings.serializer(), s))
        assertEquals(AiMode.LOCAL, back.aiRoutes["replies"])
        assertEquals(AiMode.CLOUD, back.aiRoutes["vision"])
        // Old settings without routes still load.
        val old = json.decodeFromString(AppSettings.serializer(), """{"aiMode":"LOCAL"}""")
        assertTrue(old.aiRoutes.isEmpty())
    }

    @Test
    fun searchTemplatesDetectAndExpandCorrectly() {
        assertTrue(MediaSearch.isSearchTemplate("https://site.example/search?q={query}"))
        assertTrue(MediaSearch.isSearchTemplate("site.example/?s={q}"))
        assertTrue(MediaSearch.isSearchTemplate("booru.example/posts?tags={tags}"))
        assertFalse(MediaSearch.isSearchTemplate("unsplash.com"))

        val url1 = MediaSearch.expandTemplate("https://site.example/search?q={query}", "rainy neon street")
        assertEquals("https://site.example/search?q=rainy+neon+street", url1)

        val url2 = MediaSearch.expandTemplate("site.example/?t={TAGS}", "pixel cat")
        assertEquals("https://site.example/?t=pixel+cat", url2)
    }

    @Test
    fun htmlImageExtractorFindsMetaRelativeLazySrcsetAndJsonLd() {
        val html = """
            <html>
              <head>
                <meta property="og:image" content="https://img.example.org/og_cover_photo.jpg">
                <script type="application/ld+json">{"@type":"ImageObject","image":"https://img.example.org/jsonld_shot.png"}</script>
              </head>
              <body>
                <img src="/favicon.ico" width="16" height="16">
                <img src="/assets/logo-small.png" width="48" height="48">
                <img src="/gallery/cyber_city.jpg" alt="neon skyline" width="800" height="600">
                <img data-src="https://img.example.org/lazy_artwork.webp" alt="anime illustration">
                <img srcset="https://img.example.org/small.jpg 200w, https://img.example.org/large_scene.jpg 1200w" width="900">
              </body>
            </html>
        """.trimIndent()
        val hits = MediaSearch.extractImagesFromHtml(html, "https://site.example.org/search?q=neon")
        val urls = hits.map { it.url }
        assertTrue(urls.contains("https://img.example.org/og_cover_photo.jpg"))
        assertTrue(urls.contains("https://img.example.org/jsonld_shot.png"))
        assertTrue(urls.contains("https://site.example.org/gallery/cyber_city.jpg"))
        assertTrue(urls.contains("https://img.example.org/lazy_artwork.webp"))
        assertTrue(urls.contains("https://img.example.org/large_scene.jpg"))
        assertFalse(urls.any { it.contains("favicon") || it.contains("logo") })
    }

    @Test
    fun refererRegistryTracksOriginAndPageReferer() {
        val img = "https://cdn.gallery.test/i/12345.jpg"
        val page = "https://gallery.test/post/12345"
        ImageRefererRegistry.register(img, page)
        assertEquals(page, ImageRefererRegistry.refererFor(img))
        assertEquals("https://other.test/", ImageRefererRegistry.refererFor("https://other.test/pic.png"))
    }

    @Test
    fun promptsInjectWorldEventCustomPromptQuoteAndGroupChat() {
        val ctx = PromptContext(
            language = "en",
            harshness = 1,
            emoji = false,
            userName = "Alex",
            userHandle = "alex_u",
            worldEvent = "Major solar storm knocking out satellite internet",
        )
        val seed = Archetypes.pick(1, Random(7), "en", listOf("tech"), 0.5f, false).first()
        val feedPrompt = Prompts.feedPage(ctx, listOf(NewPersonaSlot(seed, spec = null)))
        assertTrue(feedPrompt.contains("Major solar storm knocking out satellite internet"))

        val bot = ExistingPersona(
            id = "b_1",
            handle = "kai_dev",
            name = "Kai",
            bio = "Systems hacker",
            style = "dry",
            tone = "sharp",
            interests = "linux,rust",
            customPrompt = "Always insists everything worked fine on his ThinkPad.",
        )
        val partner = ExistingPersona(
            id = "b_2",
            handle = "mira_ux",
            name = "Mira",
            bio = "Designer",
            style = "casual",
            tone = "warm",
            interests = "design,coffee",
        )
        val threadPrompt = Prompts.threadReplies(
            ctx = ctx,
            thread = listOf(ThreadLine("p", "alex_u", "Alex", true, "Wi-Fi just died again")),
            targetLabel = "p",
            slots = listOf(
                ReplySlot(existing = bot, newSeed = null, stance = Stance.JOKE, length = Length.SHORT),
                ReplySlot(existing = partner, newSeed = null, stance = Stance.AGREE, length = Length.SHORT),
                ReplySlot(existing = null, newSeed = seed, stance = Stance.DISAGREE, length = Length.SHORT),
            ),
            allowNested = true,
        )
        assertTrue(threadPrompt.contains("ThinkPad"))
        assertTrue(threadPrompt.contains("\"to\":"))

        val quotePrompt = Prompts.quotePost(ctx, bot, "Alex", "alex_u", "Migrating to BSD tonight", Stance.QUESTION)
        assertTrue(quotePrompt.contains("@alex_u"))
        assertTrue(quotePrompt.contains("Migrating to BSD tonight"))
        assertTrue(quotePrompt.contains("\"t\""))

        val groupPrompt = Prompts.groupChatReply(
            ctx = ctx,
            groupTitle = "Late Night Club",
            members = listOf(bot, partner),
            history = listOf(
                DmHistoryLine(fromUser = true, text = "agree with this", replyToSnippet = "reboot it", sharedPostSummary = "@alex_u: post text"),
            ),
            allowImage = true,
            proactive = false,
        )
        assertTrue(groupPrompt.contains("Late Night Club"))
        assertTrue(groupPrompt.contains("b_1"))
        assertTrue(groupPrompt.contains("b_2"))
        assertTrue(groupPrompt.contains("reboot it"))
        assertTrue(groupPrompt.contains("@alex_u: post text"))
        assertTrue(groupPrompt.contains("turns"))
    }

    @Test
    fun blockedUrlsPersistReloadAndClear() {
        val dir = Files.createTempDirectory("blocked_urls_test").toFile()
        val blockFile = dir.resolve("blocked_images.txt")
        val client = OkHttpClient()
        try {
            val first = MediaSearch(client, blockedUrlsFile = blockFile)
            first.blockUrl("https://cdn.example.org/bad_chart.png?w=600&amp;h=400")
            assertTrue(first.isBlocked("https://cdn.example.org/bad_chart.png?w=600&h=400"))
            assertFalse(first.isBlocked("https://cdn.example.org/good_cat.jpg"))

            val reloaded = MediaSearch(client, blockedUrlsFile = blockFile)
            assertTrue(reloaded.isBlocked("https://cdn.example.org/bad_chart.png?w=600&h=400"))

            reloaded.clearBlockedUrls()
            assertFalse(reloaded.isBlocked("https://cdn.example.org/bad_chart.png?w=600&h=400"))
            assertFalse(blockFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun photoSlotsUsePhotoPostShapeWithoutConflictingTextKinds() {
        val ctx = PromptContext(language = "ru", harshness = 1, emoji = false)
        val seeds = Archetypes.pick(2, Random(11), "ru", listOf("coffee", "art"), 0.5f, false)
        val photoSlot = NewPersonaSlot(
            seed = seeds[0],
            spec = PostSpec(PostKind.RANT, Length.SHORT, "coffee", TopicSource.PERSONA),
            attachImage = true,
        )
        val textSlot = NewPersonaSlot(
            seed = seeds[1],
            spec = PostSpec(PostKind.RANT, Length.MEDIUM, "gaming", TopicSource.PERSONA),
            attachImage = false,
        )
        val prompt = Prompts.feedPage(ctx, listOf(photoSlot, textSlot))
        val photoLine = prompt.lines().first { it.contains("[PHOTO]") }
        assertTrue(photoLine.contains("PHOTO POST"))
        assertFalse(photoLine.contains("rant"))
        assertTrue(prompt.contains("photo-first visual posts"))
        assertTrue(prompt.contains("Non-[PHOTO] slots MUST set \"img\":null"))
    }
}
