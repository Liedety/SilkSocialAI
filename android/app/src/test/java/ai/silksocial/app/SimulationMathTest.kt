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
        assertEquals(2, feedPrompt.lines().count { it.trimStart().firstOrNull()?.isDigit() == true && it.contains("[RULES]") })

        val replySlots = seeds.map { ai.silksocial.app.ai.ReplySlot(null, it, ai.silksocial.app.sim.Stance.CASUAL_OPINION, ai.silksocial.app.sim.Length.SHORT, attachImage = true) }
        val thread = listOf(ai.silksocial.app.ai.ThreadLine("P1", "me", "Me", true, "гуляю", "a park at sunset"))
        val replyPrompt = ai.silksocial.app.ai.Prompts.threadReplies(ctx, thread, "P1", replySlots, false)
        assertTrue(replyPrompt.contains("do not invent", ignoreCase = true))
        assertTrue(replyPrompt.contains("Nobody describes", ignoreCase = true))
        assertTrue(replyPrompt.contains("пишите коротко и без точек"))
        assertTrue(replyPrompt.contains("\"img\""))

        // Global rules (share = 1.0) are injected directly into every user prompt (critical for small local models)
        // with a short priority notice in the system prompt and no conflicting random professions on [RULES] slots.
        val globalCtx = ctx.copy(customRulesShare = 1.0f)
        val sysPrompt = ai.silksocial.app.ai.Prompts.system(globalCtx)
        assertTrue(sysPrompt.contains("MANDATORY USER RULES"))
        // System prompt must NOT prime feed generation with reply-specific wording.
        assertFalse(sysPrompt.contains("most replies are short"))
        val globalFeed = ai.silksocial.app.ai.Prompts.feedPage(globalCtx, slots)
        assertTrue(globalFeed.contains("пишите коротко и без точек"))
        assertTrue(globalFeed.contains("persona & topic MUST obey MANDATORY USER RULES"))
        assertTrue(globalFeed.contains("standalone timeline posts"))
        assertTrue(globalFeed.contains("NEVER sound like a reply"))
        assertTrue(globalFeed.contains("NO commas"))
        assertEquals(4, globalFeed.lines().count { it.trimStart().firstOrNull()?.isDigit() == true && it.contains("[RULES]") })
        val bot = ai.silksocial.app.ai.ExistingPersona("b1", "neo", "Neo", "bio", "dry", "calm", "tech")
        val opener = ai.silksocial.app.ai.Prompts.dmOpener(globalCtx, bot, ai.silksocial.app.ai.DmReason.POST_ASKED_DM, "пишите мне в лс")
        assertTrue(opener.contains("пишите коротко и без точек"))
        assertTrue(opener.contains("пишите мне в лс"))
        assertTrue(opener.contains("Never comment on their profile"))
        val dm = ai.silksocial.app.ai.Prompts.dmReply(globalCtx, bot, listOf(ai.silksocial.app.ai.DmHistoryLine(true, "привет")), allowImage = false)
        assertTrue(dm.contains("пишите коротко и без точек"))

        val proactive = ai.silksocial.app.ai.Prompts.dmProactive(
            ctx = globalCtx,
            bot = bot,
            history = listOf(ai.silksocial.app.ai.DmHistoryLine(true, "прошел игру вчера")),
            userLatestPost = "устал на работе",
            allowImage = true,
            nudge = "continue earlier chat",
        )
        assertTrue(proactive.contains("пишите коротко и без точек"))
        assertTrue(proactive.contains("прошел игру вчера"))
        assertTrue(proactive.contains("устал на работе"))
        assertTrue(proactive.contains("Never comment on their profile"))
    }

    @Test
    fun feedPromptsPersonalizeFromBioWithoutQuotingHumansPosts() {
        val ctx = ai.silksocial.app.ai.PromptContext(
            language = "ru", harshness = 1, emoji = false, userName = "Котик", userHandle = "kot",
            userBio = "люблю клавиатуры", userTopics = listOf("tech", "games"),
            userRecentPosts = listOf("купил новую клаву с белыми кейкапами"),
            personalization = 0.8f,
        )
        val seeds = ai.silksocial.app.sim.Archetypes.pick(4, Random(3), "ru", listOf("tech"), 0.8f, hasUserBio = true)
        val prompt = ai.silksocial.app.ai.Prompts.feedPage(ctx, seeds.map { ai.silksocial.app.ai.NewPersonaSlot(it, null) })
        assertFalse(prompt.contains("купил новую клаву"))
        assertTrue(prompt.contains("FEED NICHE"))
        assertTrue(prompt.contains("люблю клавиатуры"))
        assertTrue(prompt.contains("[NICHE]"))
        assertFalse(prompt.contains("\"h\""))
        assertTrue(ai.silksocial.app.ai.Prompts.system(ctx).contains("Never write messages for the human"))

        // With personalization turned off, neither bio nor niche slots appear.
        val unpersonalized = ctx.copy(personalization = 0f)
        val plainSeeds = ai.silksocial.app.sim.Archetypes.pick(4, Random(3), "ru", listOf("tech"), 0f, hasUserBio = true)
        val plainPrompt = ai.silksocial.app.ai.Prompts.feedPage(unpersonalized, plainSeeds.map { ai.silksocial.app.ai.NewPersonaSlot(it, null) })
        assertFalse(plainPrompt.contains("FEED NICHE"))
        assertFalse(plainPrompt.contains("люблю клавиатуры"))
        assertFalse(plainPrompt.contains("[NICHE]"))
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
