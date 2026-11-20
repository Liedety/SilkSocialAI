package ai.silksocial.app

import ai.silksocial.app.ai.JsonExtract
import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.str
import ai.silksocial.app.ai.strList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class JsonExtractTest {
    @Test
    fun stripsThinkAndCodeFences() {
        val raw = """
            <think>Let me craft a realistic social post.</think>
            ```json
            {"topics": ["tech", "ai"], "virality": 8, "controversy": 4,}
            ```
        """.trimIndent()
        val obj = JsonExtract.firstObject(raw)
        assertNotNull(obj)
        assertEquals(listOf("tech", "ai"), obj!!.strList("topics"))
        assertEquals(8, obj.int("virality"))
        assertEquals(4, obj.int("controversy"))
    }

    @Test
    fun stripsGemmaChannelThought() {
        val raw = "<|channel>thought reasoning here<channel|>{\"posts\":[{\"id\":\"b1\",\"text\":\"hello\"}]}"
        val items = JsonExtract.items(raw, "posts")
        assertEquals(1, items.size)
        assertEquals("b1", items[0].str("id"))
        assertEquals("hello", items[0].str("text"))
    }

    @Test
    fun salvagesCompleteItemsFromTruncatedArray() {
        val truncated = """
            {"items":[
                {"slot":1,"name":"Anna","handle":"anna_k","post":{"text":"first post"}},
                {"slot":2,"name":"Max","handle":"max_dev","post":{"text":"second post"}},
                {"slot":3,"name":"Broken","handle":"cut_off","post":{"text":"incomp
        """.trimIndent()
        val items = JsonExtract.items(truncated, "items")
        assertEquals(2, items.size)
        assertEquals("anna_k", items[0].str("handle"))
        assertEquals("max_dev", items[1].str("handle"))
    }

    @Test
    fun handlesTopLevelArray() {
        val raw = """[{"slot":1,"text":"hi"},{"slot":2,"text":"yo"}]"""
        val items = JsonExtract.items(raw, "replies")
        assertEquals(2, items.size)
        assertEquals("yo", items[1].str("text"))
    }

    @Test
    fun handlesAlternateSingleKeyWrapperAndNestedWrapper() {
        val singleKey = """{"personas":[{"slot":1,"name":"Ivan","post":{"text":"privet"}}]}"""
        val items1 = JsonExtract.items(singleKey, "items")
        assertEquals(1, items1.size)
        assertEquals("Ivan", items1[0].str("name"))

        val nested = """{"result":{"posts":[{"id":"b1","content":"hello"}]}}"""
        val items2 = JsonExtract.items(nested, "items")
        assertEquals(1, items2.size)
        assertEquals("b1", items2[0].str("id"))

        val truncatedAlt = """{"personas":[{"slot":1,"name":"A"},{"slot":2,"name":"B","bio":"cut"""
        val items3 = JsonExtract.items(truncatedAlt, "items")
        assertEquals(1, items3.size)
        assertEquals("A", items3[0].str("name"))
    }

    @Test
    fun repairsLiteralNewlinesUnescapedRussianQuotesAndBadEscapes() {
        val messy = "{\"items\": [{\"slot\":1,\"name\":\"Валентина \"Валя\"\",\"handle\":\"valya_k\",\"bio\":\"люблю \"кино\", но не все\nвторая строка\",\"post\":{\"text\":\"привет\\! он сказал \"ну да\" и ушел\nчестно хз\"}}]}"
        val items = JsonExtract.items(messy, "items")
        assertEquals(1, items.size)
        assertEquals("valya_k", items[0].str("handle"))
        val post = items[0]["post"] as kotlinx.serialization.json.JsonObject
        assertNotNull(post.str("text"))
    }

    @Test
    fun salvagesSingleTruncatedItemWhenNothingElseClosed() {
        val cut = """{"items": [{"slot":1,"name":"Валентина","handle":"valya","post":{"text":"короткий пост про котов","hashtags":[]"""
        val items = JsonExtract.items(cut, "items")
        assertEquals(1, items.size)
        assertEquals("Валентина", items[0].str("name"))
    }
}
