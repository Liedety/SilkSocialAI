package ai.silksocial.app

import ai.silksocial.app.ai.ModelCatalogParser
import ai.silksocial.app.ai.StreamingJsonArrayReader
import ai.silksocial.app.ai.parseRetryAfterMs
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.settings.AppSettings
import ai.silksocial.app.sim.MediaSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogAndRetryTest {
    @Test
    fun filtersBatchAndNonTextOutputModels() {
        val payload = """
            {"data":[
                {"id":"deepseek/deepseek-v4-flash-0731:batch","name":"DeepSeek V4 Flash Batch","architecture":{"input_modalities":["text"],"output_modalities":["text"]}},
                {"id":"deepseek/deepseek-v4-flash-0731","name":"DeepSeek V4 Flash","architecture":{"input_modalities":["text"],"output_modalities":["text"]}},
                {"id":"google/gemma-4-31b-it:free","name":"Gemma 4 31B (free)","architecture":{"input_modalities":["text","image"],"output_modalities":["text"]}},
                {"id":"black-forest-labs/flux-pro","name":"Flux Pro","architecture":{"input_modalities":["text"],"output_modalities":["image"]}},
                {"id":"vendor/image-only-model","name":"Image Only","architecture":{"input_modalities":["text"],"output_modalities":["image"]}}
            ]}
        """.trimIndent()
        val models = ModelCatalogParser.parseOpenAiModels(payload)
        val ids = models.map { it.id }
        assertEquals(listOf("deepseek/deepseek-v4-flash-0731", "google/gemma-4-31b-it:free"), ids)
        assertTrue(ModelCatalogParser.isVision(models.first { it.id.contains("gemma-4") }))
    }

    @Test
    fun sanitizesBatchSuffixAndDetectsFreeModels() {
        assertEquals("deepseek/deepseek-v4-flash-0731", ModelCatalogParser.sanitizeChatModel("deepseek/deepseek-v4-flash-0731:batch"))
        assertEquals("google/gemma-4-31b-it:free", ModelCatalogParser.sanitizeChatModel("google/gemma-4-31b-it:free"))
        assertTrue(ModelCatalogParser.isFreeModel("google/gemma-4-31b-it:free"))
        assertFalse(ModelCatalogParser.isFreeModel("deepseek/deepseek-v4-flash-0731"))
    }

    @Test
    fun parsesRetryAfterSecondsHeader() {
        assertEquals(5_000L, parseRetryAfterMs("5"))
        assertEquals(2_500L, parseRetryAfterMs("2.5"))
        assertEquals(60_000L, parseRetryAfterMs("120"))
        assertEquals(1_000L, parseRetryAfterMs("0.2"))
        assertEquals(0L, parseRetryAfterMs(null))
        assertEquals(0L, parseRetryAfterMs("invalid"))
    }

    @Test
    fun streamingJsonArrayReaderEmitsItemsIncrementallyAndSkipsThink() {
        val reader = StreamingJsonArrayReader()
        assertTrue(reader.feed("<think>planning posts").isEmpty())
        assertTrue(reader.feed(" done</think>{\"items\":[").isEmpty())
        assertTrue(reader.feed("{\"slot\":1,\"name\":\"a\",\"post\":{\"text\":\"hi\"}").isEmpty())
        val first = reader.feed("},{\"slot\":2,")
        assertEquals(1, first.size)
        assertEquals("a", first[0].str("name"))
        val second = reader.feed("\"name\":\"b\",\"post\":{\"text\":\"yo\"}}]}")
        assertEquals(1, second.size)
        assertEquals("b", second[0].str("name"))
    }

    @Test
    fun mediaSearchParsesCustomSitesAndDomains() {
        val sites = MediaSearch.parseSites("unsplash.com, https://www.reddit.com/r/cats\nsafebooru.org; bad")
        assertEquals(listOf("unsplash.com", "https://www.reddit.com/r/cats", "safebooru.org"), sites)
        assertEquals("unsplash.com", MediaSearch.extractDomain(sites[0]))
        assertEquals("reddit.com", MediaSearch.extractDomain(sites[1]))
        assertFalse(MediaSearch.isDirectPageUrl(sites[0]))
        assertTrue(MediaSearch.isDirectPageUrl(sites[1]))
    }

    @Test
    fun settingsPersistIndependentlyPerAccount() {
        val acc1 = AppSettings(
            activeProfileId = 1,
            harshness = 3,
            customStyleRules = "write in lowercase",
            dmIncomingRate = 3,
            customImageSites = "reddit.com",
        )
        // Switching to brand-new account 2 saves acc1 and gives acc2 fresh defaults.
        val acc2 = acc1.switchToProfile(2, resetToDefaults = false)
        assertEquals(2L, acc2.activeProfileId)
        assertEquals(1, acc2.harshness)
        assertEquals("", acc2.customStyleRules)
        assertEquals(2, acc2.dmIncomingRate)
        assertEquals("", acc2.customImageSites)

        // Customize account 2 and switch back to account 1 -> acc1 settings are restored!
        val acc2Edited = acc2.copy(harshness = 0, customStyleRules = "be super kind", dmIncomingRate = 0)
        val backToAcc1 = acc2Edited.switchToProfile(1, resetToDefaults = false)
        assertEquals(1L, backToAcc1.activeProfileId)
        assertEquals(3, backToAcc1.harshness)
        assertEquals("write in lowercase", backToAcc1.customStyleRules)
        assertEquals(3, backToAcc1.dmIncomingRate)
        assertEquals("reddit.com", backToAcc1.customImageSites)

        // Switch back to account 2 -> acc2's custom settings are also preserved!
        val backToAcc2 = backToAcc1.switchToProfile(2, resetToDefaults = false)
        assertEquals(0, backToAcc2.harshness)
        assertEquals("be super kind", backToAcc2.customStyleRules)
        assertEquals(0, backToAcc2.dmIncomingRate)
    }
}
