package ai.silksocial.app

import ai.silksocial.app.ai.ModelCatalogParser
import ai.silksocial.app.ai.ProviderCatalog
import ai.silksocial.app.ai.RateLimiter
import ai.silksocial.app.sim.ContentPlanner
import ai.silksocial.app.sim.FeedRanker
import ai.silksocial.app.sim.InterestModel
import ai.silksocial.app.sim.Length
import ai.silksocial.app.sim.PersonaFactory
import ai.silksocial.app.sim.RankInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SimulationMathTest {
    @Test
    fun interestDecayAndCosine() {
        val halfLife = 3L * 24 * 3600 * 1000
        assertEquals(5f, InterestModel.decayed(10f, 0L, halfLife), 0.05f)
        val merged = InterestModel.merge(mapOf("ai" to 4f), listOf("#AI", "games"), 2f)
        assertEquals(6f, merged["ai"]!!, 1e-5f)
        assertEquals(2f, merged["games"]!!, 1e-5f)
        assertEquals(1f, InterestModel.cosine(mapOf("ai" to 1f, "tech" to 2f), mapOf("ai" to 2f, "tech" to 4f)), 1e-4f)
        assertEquals(0f, InterestModel.cosine(mapOf("ai" to 1f), mapOf("cats" to 1f)), 1e-4f)
    }

    @Test
    fun feedRankerPersonalizesAndDiversifiesAuthors() {
        val items = listOf(
            RankInput("p1", "a1", listOf("ai"), 60_000, 100, false),
            RankInput("p2", "a1", listOf("ai"), 60_000, 95, false),
            RankInput("p3", "a2", listOf("cats"), 60_000, 50, false),
            RankInput("p4", "a3", listOf("ai"), 60_000, 80, true),
        )
        val ranked = FeedRanker.rank(items, mapOf("ai" to 10f), personalization = 1f)
        assertEquals("p4", ranked[0]) // followed + relevant
        assertEquals("p1", ranked[1])
        assertEquals("p3", ranked[2]) // diversity pushes a1's second post down
        assertEquals("p2", ranked[3])
    }

    @Test
    fun contentPlannerLengthBiasShiftsDistribution() {
        val shortDraws = List(500) { ContentPlanner.pickLength(Random(it), -1f, 0f).ordinal }.average()
        val longDraws = List(500) { ContentPlanner.pickLength(Random(it), 1f, 0f).ordinal }.average()
        assertTrue("expected longDraws ($longDraws) > shortDraws ($shortDraws)", longDraws > shortDraws)
        val buckets = List(1000) { ContentPlanner.pickLength(Random(it), 0f, 0f) }.toSet()
        assertEquals(Length.entries.toSet(), buckets)
    }

    @Test
    fun rateLimiterEnforcesWindow() {
        var now = 1_000_000L
        val limiter = RateLimiter { now }
        assertEquals(0L, limiter.tryAcquire(2))
        assertEquals(0L, limiter.tryAcquire(2))
        val wait = limiter.tryAcquire(2)
        assertTrue(wait > 0L)
        now += RateLimiter.HOUR + 10
        assertEquals(0L, limiter.tryAcquire(2))
        assertEquals(0L, limiter.tryAcquire(0)) // unlimited
    }

    @Test
    fun normalizesLocalUrlsAndQrPayloads() {
        assertEquals("http://192.168.1.50:8095/v1", ProviderCatalog.normalizeLocalUrl("silksocial://pair?url=http://192.168.1.50:8095/v1"))
        assertEquals("http://192.168.1.50:8095/v1", ProviderCatalog.normalizeLocalUrl("silksocial://pair?url=http%3A%2F%2F192.168.1.50%3A8095%2Fv1"))
        assertEquals("http://192.168.1.50:8095/v1", ProviderCatalog.normalizeLocalUrl("192.168.1.50"))
        assertEquals("http://10.0.2.2:8095/v1", ProviderCatalog.normalizeLocalUrl("http://10.0.2.2:8095/"))
    }

    @Test
    fun parsesOpenRouterModelsAndVisionModalities() {
        val body = """
            {"data":[
                {"id":"text-only/model","name":"Text Only","architecture":{"input_modalities":["text"]},"context_length":32768},
                {"id":"multi/model","name":"Multi","architecture":{"input_modalities":["text","image"]},"context_length":128000},
                {"id":"openai/text-embedding-3-large","name":"Embed"},
                {"id":"openai/gpt-4o-mini","name":"GPT-4o Mini"}
            ]}
        """.trimIndent()
        val models = ModelCatalogParser.parseOpenAiModels(body)
        assertEquals(3, models.size)
        val byId = models.associateBy { it.id }
        assertFalse(ModelCatalogParser.isVision(byId["text-only/model"]!!))
        assertTrue(ModelCatalogParser.isVision(byId["multi/model"]!!))
        assertTrue(ModelCatalogParser.isVision(byId["openai/gpt-4o-mini"]!!))
    }

    @Test
    fun cleansCyrillicHandles() {
        val handle = PersonaFactory.cleanHandle("@Иван Петров!", "Иван", Random(1))
        assertEquals("ivanpetrov", handle)
    }

    @Test
    fun detectsReasoningModelsAndNormalizesCloudUrls() {
        assertTrue(ModelCatalogParser.isReasoning("deepseek-reasoner"))
        assertTrue(ModelCatalogParser.isReasoning("deepseek/deepseek-r1:free"))
        assertTrue(ModelCatalogParser.isReasoning("o3-mini"))
        assertFalse(ModelCatalogParser.isReasoning("deepseek-chat"))
        assertFalse(ModelCatalogParser.isReasoning("deepseek/deepseek-chat-v3"))

        assertEquals("https://api.deepseek.com/v1", ProviderCatalog.normalizeCloudBaseUrl("https://api.deepseek.com/v1/chat/completions"))
        assertEquals("https://api.deepseek.com/v1", ProviderCatalog.normalizeCloudBaseUrl("api.deepseek.com/v1/"))
    }

    @Test
    fun archetypesPickMatchesUserBioAndAssignsVoices() {
        val seeds = ai.silksocial.app.sim.Archetypes.pick(6, Random(42), "ru", listOf("music"), 0.6f, hasUserBio = true)
        assertEquals(6, seeds.size)
        assertTrue(seeds.any { it.matchUserBio })
        assertTrue(seeds.all { it.voice.isNotBlank() && it.nameStyle.isNotBlank() })
    }

    @Test
    fun audienceTemperatureShiftsReplyStances() {
        val kindTrolls = List(500) { ContentPlanner.pickStance(Random(it), 3f, 0) }
            .count { it == ai.silksocial.app.sim.Stance.TROLL }
        val toxicTrolls = List(500) { ContentPlanner.pickStance(Random(it), 3f, 3) }
            .count { it == ai.silksocial.app.sim.Stance.TROLL }
        val kindCompliments = List(500) { ContentPlanner.pickStance(Random(it), 2f, 0) }
            .count { it == ai.silksocial.app.sim.Stance.COMPLIMENT || it == ai.silksocial.app.sim.Stance.SUPPORT }
        val toxicCompliments = List(500) { ContentPlanner.pickStance(Random(it), 2f, 3) }
            .count { it == ai.silksocial.app.sim.Stance.COMPLIMENT || it == ai.silksocial.app.sim.Stance.SUPPORT }
        assertEquals(0, kindTrolls)
        assertTrue(toxicTrolls > 50)
        assertTrue(kindCompliments > toxicCompliments * 5)
    }

    @Test
    fun promptsInjectCustomRulesForSelectedShareAndAntiHallucination() {
        val ctx = ai.silksocial.app.ai.PromptContext(
            language = "ru", harshness = 1, emoji = false,
            customRules = "пишите коротко и без точек", customRulesShare = 0.5f,
        )
        val seeds = ai.silksocial.app.sim.Archetypes.pick(4, Random(1), "ru", emptyList(), 0.5f)
        val slots = seeds.map { ai.silksocial.app.ai.NewPersonaSlot(it, null) }
        val feedPrompt = ai.silksocial.app.ai.Prompts.feedPage(ctx, slots)
        assertTrue(feedPrompt.contains("пишите коротко и без точек"))
        assertEquals(2, feedPrompt.lines().count { it.trimStart().firstOrNull()?.isDigit() == true && it.contains("[USER RULES]") })

        val replySlots = seeds.map { ai.silksocial.app.ai.ReplySlot(null, it, ai.silksocial.app.sim.Stance.CASUAL_OPINION, ai.silksocial.app.sim.Length.SHORT, attachImage = true) }
        val thread = listOf(ai.silksocial.app.ai.ThreadLine("P1", "me", "Me", true, "гуляю", "image attached, visual contents unavailable"))
        val replyPrompt = ai.silksocial.app.ai.Prompts.threadReplies(ctx, thread, "P1", replySlots, false)
        assertTrue(replyPrompt.contains("NEVER invent"))
        assertTrue(replyPrompt.contains("пишите коротко и без точек"))
        assertTrue(replyPrompt.contains("\"img\""))

        // Global rules (share = 1.0) also apply to system prompt, DM replies, and DM openers.
        val globalCtx = ctx.copy(customRulesShare = 1.0f)
        assertTrue(ai.silksocial.app.ai.Prompts.system(globalCtx).contains("пишите коротко и без точек"))
        val bot = ai.silksocial.app.ai.ExistingPersona("b1", "neo", "Neo", "bio", "dry", "calm", "tech")
        assertTrue(ai.silksocial.app.ai.Prompts.dmReply(globalCtx, bot, emptyList(), allowImage = true).contains("пишите коротко и без точек"))
        assertTrue(ai.silksocial.app.ai.Prompts.dmOpener(globalCtx, bot, isFollower = false).contains("пишите коротко и без точек"))
    }

    @Test
    fun switchToProfileResetsBehaviorAndPreservesAiConfig() {
        val initial = ai.silksocial.app.data.settings.AppSettings(
            activeProfileId = 1L,
            aiMode = ai.silksocial.app.data.settings.AiMode.CLOUD,
            providerId = "deepseek",
            textModel = "deepseek-chat",
            harshness = 3,
            popularity = 8f,
            customStyleRules = "only caps",
            tokensTotal = 15000,
        )
        val switched = initial.switchToProfile(2L, resetToDefaults = true)
        assertEquals(2L, switched.activeProfileId)
        // AI config and token usage are preserved
        assertEquals("deepseek", switched.providerId)
        assertEquals("deepseek-chat", switched.textModel)
        assertEquals(15000L, switched.tokensTotal)
        // Behavior & custom rules are reset to clean defaults
        assertEquals(1, switched.harshness)
        assertEquals(1.0f, switched.popularity, 1e-4f)
        assertEquals("", switched.customStyleRules)
    }
}
