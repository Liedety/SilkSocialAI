package ai.silksocial.app.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Tolerant extraction of JSON from model output: strips reasoning blocks and code fences,
 * escapes raw newlines/control chars, repairs invalid escapes and unescaped inner quotes,
 * removes trailing commas, and salvages complete items from truncated arrays.
 */
object JsonExtract {
    private val thinkRegex = Regex("(?is)<think>.*?</think>|<\\|channel\\|?>thought.*?<channel\\|>|<reasoning>.*?</reasoning>")
    private val openThinkRegex = Regex("(?is)^\\s*<think>.*?(?=[\\[{])")
    private val fenceRegex = Regex("(?i)```(?:json)?")
    private val listAliases = listOf("items", "posts", "personas", "users", "replies", "data", "results", "list", "entries")

    fun clean(raw: String): String {
        var s = raw.replace(thinkRegex, "")
        s = s.replace(openThinkRegex, "")
        s = s.replace(fenceRegex, "")
        return s.trim()
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun matchesWord(s: String, idx: Int, word: String): Boolean {
        if (!s.regionMatches(idx, word, 0, word.length)) return false
        val end = idx + word.length
        return end >= s.length || (!s[end].isLetterOrDigit() && s[end] != '_')
    }

    /** True if the quote at [quoteIdx] plausibly closes a JSON key or string value. */
    private fun looksLikeClosingQuote(s: String, quoteIdx: Int): Boolean {
        var j = quoteIdx + 1
        while (j < s.length && s[j].isWhitespace()) j++
        if (j >= s.length) return true
        return when (s[j]) {
            ':', '}', ']' -> true
            ',' -> {
                var k = j + 1
                while (k < s.length && s[k].isWhitespace()) k++
                if (k >= s.length) return true
                val c = s[k]
                c == '"' || c == '{' || c == '[' || c == '}' || c == ']' || c == '-' || c in '0'..'9' ||
                    matchesWord(s, k, "true") || matchesWord(s, k, "false") || matchesWord(s, k, "null")
            }
            else -> false
        }
    }

    /**
     * Repairs common LLM JSON flaws: literal newlines/tabs/control chars inside strings,
     * invalid backslash escapes (like \' or \!), unescaped interior double quotes,
     * and trailing commas before } or ].
     */
    fun repair(s: String): String {
        val out = StringBuilder(s.length + 32)
        var inString = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                when {
                    c == '\\' -> {
                        if (i + 1 >= s.length) {
                            out.append("\\\\")
                            i++
                        } else {
                            val next = s[i + 1]
                            when {
                                next in "\"\\/bfnrt" -> {
                                    out.append('\\').append(next)
                                    i += 2
                                }
                                next == 'u' && i + 5 < s.length && (2..5).all { isHex(s[i + it]) } -> {
                                    out.append(s, i, i + 6)
                                    i += 6
                                }
                                next == '\'' -> {
                                    out.append('\'')
                                    i += 2
                                }
                                else -> {
                                    out.append("\\\\").append(next)
                                    i += 2
                                }
                            }
                        }
                    }
                    c == '"' -> {
                        if (looksLikeClosingQuote(s, i)) {
                            inString = false
                            out.append('"')
                        } else {
                            out.append("\\\"")
                        }
                        i++
                    }
                    c == '\n' -> { out.append("\\n"); i++ }
                    c == '\r' -> { out.append("\\r"); i++ }
                    c == '\t' -> { out.append("\\t"); i++ }
                    c.code < 0x20 -> { i++ }
                    else -> { out.append(c); i++ }
                }
            } else {
                when {
                    c == '"' -> {
                        inString = true
                        out.append('"')
                        i++
                    }
                    c == ',' -> {
                        var j = i + 1
                        while (j < s.length && s[j].isWhitespace()) j++
                        if (j < s.length && (s[j] == '}' || s[j] == ']')) {
                            i++ // drop trailing comma
                        } else {
                            out.append(',')
                            i++
                        }
                    }
                    else -> { out.append(c); i++ }
                }
            }
        }
        return out.toString()
    }

    fun parse(text: String): JsonElement? =
        runCatching { lenientJson.parseToJsonElement(text) }.getOrNull()
            ?: runCatching { lenientJson.parseToJsonElement(repair(text)) }.getOrNull()

    /** Returns the end index (exclusive) of the balanced value starting at [start], or -1. */
    private fun balancedEnd(s: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until s.length) {
            val c = s[i]
            if (inString) {
                if (escape) escape = false
                else if (c == '\\') escape = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
        }
        return -1
    }

    /** First complete JSON object in the text. */
    fun firstObject(raw: String): JsonObject? {
        val repaired = repair(clean(raw))
        var idx = repaired.indexOf('{')
        while (idx >= 0) {
            val end = balancedEnd(repaired, idx)
            if (end > 0) {
                val obj = parse(repaired.substring(idx, end)) as? JsonObject
                if (obj != null) return obj
            }
            idx = repaired.indexOf('{', idx + 1)
        }
        return null
    }

    /** Complete objects that are direct children of the array starting at [arrayStart]. */
    private fun salvageArray(s: String, arrayStart: Int): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        var i = arrayStart + 1
        while (i < s.length) {
            val c = s[i]
            if (c == ']') break
            if (c == '{') {
                val end = balancedEnd(s, i)
                if (end < 0) {
                    // Try closing a truncated trailing item if we have nothing yet.
                    if (result.isEmpty()) closeTruncatedObject(s.substring(i))?.let { result.add(it) }
                    break
                }
                (parse(s.substring(i, end)) as? JsonObject)?.let { result.add(it) }
                i = end
                continue
            }
            i++
        }
        return result
    }

    /** Best-effort closure of a single truncated JSON object so partial output isn't completely lost. */
    private fun closeTruncatedObject(fragment: String): JsonObject? {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escape = false
        for (c in fragment) {
            if (inString) {
                if (escape) escape = false
                else if (c == '\\') escape = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> stack.addLast('}')
                    '[' -> stack.addLast(']')
                    '}', ']' -> if (stack.isNotEmpty() && stack.last() == c) stack.removeLast()
                }
            }
        }
        var candidate = fragment.trimEnd()
        if (inString) {
            if (candidate.endsWith('\\')) candidate = candidate.dropLast(1)
            candidate += "\""
        }
        candidate = candidate.trimEnd(',', ':', ' ', '\t', '\n', '\r')
        val closing = buildString {
            while (stack.isNotEmpty()) append(stack.removeLast())
        }
        return parse(candidate + closing) as? JsonObject
    }

    /**
     * Items of the array stored under [key] (or any array wrapper / top-level array).
     * Works on malformed and truncated output: every recoverable item is returned.
     */
    fun items(raw: String, key: String): List<JsonObject> {
        val s = repair(clean(raw))
        val whole = firstObject(s)
        if (whole != null) {
            (whole[key] as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }?.let { return it }
            for (alias in listAliases) {
                (whole[alias] as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            whole.values.firstNotNullOfOrNull { v ->
                (v as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }
            }?.let { return it }
            whole.values.filterIsInstance<JsonObject>().forEach { sub ->
                (sub[key] as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }?.let { return it }
                sub.values.firstNotNullOfOrNull { v ->
                    (v as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }
                }?.let { return it }
            }
        }
        val keyIdx = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\[").find(s)
        if (keyIdx != null) {
            salvageArray(s, keyIdx.range.last).takeIf { it.isNotEmpty() }?.let { return it }
        }
        for (m in Regex("\"[A-Za-z0-9_]+\"\\s*:\\s*\\[").findAll(s)) {
            salvageArray(s, m.range.last).takeIf { it.isNotEmpty() }?.let { return it }
        }
        val arrIdx = s.indexOf('[')
        val objIdx = s.indexOf('{')
        if (arrIdx >= 0 && (objIdx < 0 || arrIdx < objIdx)) {
            val end = balancedEnd(s, arrIdx)
            if (end > 0) (parse(s.substring(arrIdx, end)) as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            salvageArray(s, arrIdx).takeIf { it.isNotEmpty() }?.let { return it }
        }
        if (whole != null && whole.size > 1 && listOf("text", "content", "body", "post", "handle", "name").any { whole[it] != null }) {
            return listOf(whole)
        }
        return emptyList()
    }
}

fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

fun JsonObject.int(key: String): Int? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.intOrNull ?: p.doubleOrNull?.toInt() ?: p.contentOrNull?.filter { it.isDigit() }?.toIntOrNull()
}

fun JsonObject.float(key: String): Float? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.doubleOrNull?.toFloat() ?: p.contentOrNull?.replace(',', '.')?.toFloatOrNull()
}

fun JsonObject.strList(key: String): List<String> = when (val v = this[key]) {
    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
    is JsonPrimitive -> v.contentOrNull?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    else -> emptyList()
}

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/**
 * Incrementally extracts complete JSON objects from the first JSON array in a streamed LLM response.
 * Each item is emitted the instant its closing '}' arrives, letting feed posts and replies appear
 * one by one in 1-3 seconds instead of waiting for the entire batch to finish.
 */
class StreamingJsonArrayReader {
    private val buf = StringBuilder()
    private var scanPos = 0
    private var inArray = false
    private var outerInString = false
    private var outerEscape = false
    private var objStart = -1
    private var depth = 0
    private var inString = false
    private var escape = false

    /**
     * A '[' only opens the item array when it is a JSON value (after ':' or at the very start), so a
     * model echoing prompt lines like "[PHOTO] name: ..." before the JSON does not derail streaming.
     */
    private fun isJsonArrayStart(raw: String, pos: Int): Boolean {
        var i = pos - 1
        while (i >= 0 && raw[i].isWhitespace()) i--
        if (i < 0) return true
        if (raw[i] == ':') return true
        val before = raw.substring(0, i + 1)
        return before.endsWith("```json") || before.endsWith("```")
    }

    fun feed(delta: String): List<JsonObject> {
        if (delta.isEmpty()) return emptyList()
        buf.append(delta)
        val raw = buf.toString()
        // Wait while an unclosed <think> or <|channel>thought block is still streaming.
        if (!inArray) {
            val lower = raw.lowercase()
            val openThink = lower.lastIndexOf("<think>")
            val closeThink = lower.lastIndexOf("</think>")
            if (openThink >= 0 && closeThink < openThink) return emptyList()
            val openChan = lower.lastIndexOf("<|channel>thought")
            val closeChan = lower.lastIndexOf("<channel|>")
            if (openChan >= 0 && closeChan < openChan) return emptyList()
            if (closeThink > scanPos) scanPos = closeThink + "</think>".length
            if (closeChan > scanPos) scanPos = closeChan + "<channel|>".length
        }

        val emitted = mutableListOf<JsonObject>()
        while (scanPos < raw.length) {
            val c = raw[scanPos]
            if (!inArray) {
                if (outerInString) {
                    if (outerEscape) outerEscape = false
                    else if (c == '\\') outerEscape = true
                    else if (c == '"') outerInString = false
                } else {
                    if (c == '"') outerInString = true
                    else if (c == '[' && isJsonArrayStart(raw, scanPos)) inArray = true
                }
                scanPos++
                continue
            }
            if (objStart < 0) {
                when (c) {
                    '{' -> {
                        objStart = scanPos
                        depth = 1
                        inString = false
                        escape = false
                    }
                    ']' -> {
                        inArray = false
                    }
                }
                scanPos++
                continue
            }
            // Inside an array element object starting at objStart.
            if (inString) {
                if (escape) escape = false
                else if (c == '\\') escape = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            val snippet = raw.substring(objStart, scanPos + 1)
                            (JsonExtract.parse(snippet) as? JsonObject)?.let { emitted += it }
                            objStart = -1
                        }
                    }
                }
            }
            scanPos++
        }
        return emitted
    }

    fun fullText(): String = buf.toString()
}
