package ai.silksocial.app.sim

/**
 * Local cleanup and sanity checks for model text, so glitches (empty answers, a lone word instead of
 * a reply, placeholders, invented "USER:" turns, a persona's own name as the text) never reach the feed.
 */
object TextGuard {
    private val placeholders = setOf(
        "reply", "post", "text", "post text", "nick", "name", "handle", "message", "null", "none", "...", "…",
        "ответ", "текст", "пост", "сообщение", "реплика", "имя", "ник", "текст поста", "your reply",
    )

    /** A line where the model starts writing someone else's turn. */
    private val roleLeak = Regex(
        "(?:^|\\n)[ \\t]*(?:USER|User|HUMAN|Human|ASSISTANT|Assistant|SYSTEM|them|Them)[ \\t]*(?:\\([^)\\n]{0,40}\\))?[ \\t]*:",
    )
    private val leadingLabel = Regex("^(?:@?[\\p{L}\\p{N}_ .\\-]{1,24}|you|You|я|Я)\\s*(?:\\([^)]{0,30}\\))?\\s*:\\s+")

    fun clean(raw: String, maxChars: Int = 2400, ownNames: Collection<String> = emptyList()): String {
        var t = raw.replace("\\n", "\n").trim()
        roleLeak.find(t)?.let { m -> if (m.range.first > 0) t = t.substring(0, m.range.first).trim() else t = t.substring(m.range.last + 1).trim() }
        if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"')) || (t.startsWith('«') && t.endsWith('»')))) {
            t = t.substring(1, t.length - 1).trim()
        }
        // "nick: text" / "@handle: text" / "you: text" prefixes copied from the prompt format.
        val label = leadingLabel.find(t)
        if (label != null) {
            val head = label.value.substringBefore(':').trim().removePrefix("@").lowercase()
            val isOwn = ownNames.any { it.isNotBlank() && it.lowercase().removePrefix("@") == head }
            if (isOwn || head in setOf("you", "я") || label.value.trimStart().startsWith("@")) t = t.substring(label.range.last + 1).trim()
        }
        return t.take(maxChars).trim()
    }

    private fun letters(t: String) = t.count { it.isLetter() }

    private fun words(t: String) = t.split(Regex("\\s+")).count { w -> w.any { it.isLetter() } }

    private fun isPlaceholder(t: String) = t.lowercase().trim().trim('.', '!', '?', '"', '\'') in placeholders

    private fun hasEmoji(t: String) = t.codePoints().anyMatch { Character.getType(it) == Character.OTHER_SYMBOL.toInt() || it in 0x1F300..0x1FAFF }

    /** A reply is valid if it has real content; a lone word is only accepted when a tiny reaction was asked for. */
    fun isValidReply(text: String, length: Length, ownNames: Collection<String> = emptyList()): Boolean {
        val t = text.trim()
        if (t.isEmpty() || isPlaceholder(t)) return false
        if (ownNames.any { it.isNotBlank() && it.equals(t.removePrefix("@"), ignoreCase = true) }) return false
        if (letters(t) < 2 && !hasEmoji(t)) return false
        if (t.startsWith("{") || t.startsWith("[")) return false
        if (words(t) <= 1 && length.ordinal >= Length.SHORT.ordinal && t.length < 14) return false
        return true
    }

    fun isValidPost(text: String, isPoll: Boolean = false, ownNames: Collection<String> = emptyList()): Boolean {
        val t = text.trim()
        if (t.isEmpty() || isPlaceholder(t)) return false
        if (ownNames.any { it.isNotBlank() && it.equals(t.removePrefix("@"), ignoreCase = true) }) return false
        if (t.startsWith("{") || t.startsWith("[")) return false
        return letters(t) >= (if (isPoll) 3 else 8)
    }

    fun isValidDm(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || isPlaceholder(t)) return false
        if (t.startsWith("{") || t.startsWith("[")) return false
        return letters(t) >= 2 || hasEmoji(t)
    }
}
