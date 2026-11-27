package ai.silksocial.app.sim

/** Something the human explicitly asks readers to do in a post, reply or DM. */
enum class Intent(val key: String) {
    DM("dm"),
    FOLLOW("follow"),
    REPLY("reply"),
    REPOST("repost"),
    LIKE("like"),
    RECOMMEND("recommend"),
    PHOTO("photo"),
}

/**
 * Local, zero-token detection of calls to action (RU + EN), merged with what the analysis model
 * reports. Bots then actually act on them: write in DMs, follow, reply, repost or send a picture.
 */
object Intents {
    private val rules: List<Pair<Intent, Regex>> = listOf(
        Intent.DM to Regex(
            "(пиш|напиш|стуч|черкан|жду\\s+(?:вас\\s+)?(?:в|сообщ))[а-яё]*\\s*(?:мне\\s*)?(?:в\\s*)?(?:лс|личк|личн|директ|дм|dm|тг|телег)" +
                "|(?:в\\s*)?(?:лс|личку|директ)\\s*(?:пиш|жду|откры)" +
                "|пишите\\s+мне|напишите\\s+мне|пиши\\s+мне|напиши\\s+мне|кто\\s+хочет\\s+(?:пообщаться|познакомиться)" +
                "|\\b(?:dm|pm|message|text)\\s+me\\b|\\bhmu\\b|slide\\s+in(?:to)?\\s+(?:my\\s+)?dms?|my\\s+dms\\s+are\\s+open",
            RegexOption.IGNORE_CASE,
        ),
        Intent.FOLLOW to Regex(
            "подпиш(?:ись|итесь|ешься)|подписывайтесь|фолловь|зафоллов|\\bfollow\\s+(?:me|back)\\b|\\bf4f\\b",
            RegexOption.IGNORE_CASE,
        ),
        Intent.REPOST to Regex(
            "репост(?:ни|ните|ните пж|ьте)?\\b|ретвит|распространите|\\b(?:retweet|repost|rt)\\s*(?:pls|please|if)?\\b",
            RegexOption.IGNORE_CASE,
        ),
        Intent.LIKE to Regex(
            "(?:постав|жми|кин)[а-яё]*\\s+(?:лайк|сердеч)|лайкни|\\blike\\s+(?:if|this)\\b",
            RegexOption.IGNORE_CASE,
        ),
        Intent.RECOMMEND to Regex(
            "посоветуйте|подскажите|порекомендуйте|что\\s+посмотреть|что\\s+почитать|что\\s+послушать|какой\\s+выбрать|\\brecommend\\b|\\bsuggestions?\\b|what\\s+should\\s+i",
            RegexOption.IGNORE_CASE,
        ),
        Intent.REPLY to Regex(
            "что\\s+думаете|ваше\\s+мнение|пишите\\s+в\\s+комм|отпишитесь|расскажите|делитесь|а\\s+у\\s+вас|кто\\s+(?:ещё|еще|тоже)|как\\s+вам" +
                "|\\bthoughts\\?|what\\s+do\\s+you\\s+think|tell\\s+me|anyone\\s+else|drop\\s+(?:your|a)",
            RegexOption.IGNORE_CASE,
        ),
        Intent.PHOTO to Regex(
            "(?:скинь|кинь|пришли|покажи|отправь|скиньте|покажите)[а-яё]*\\s+(?:мне\\s+)?(?:фот|фотк|пикч|картин|селфи|мем|гиф)" +
                "|\\b(?:send|show)\\s+(?:me\\s+)?(?:a\\s+)?(?:pic|photo|selfie|meme)",
            RegexOption.IGNORE_CASE,
        ),
    )

    fun detect(text: String): Set<Intent> {
        if (text.isBlank()) return emptySet()
        val out = mutableSetOf<Intent>()
        for ((intent, regex) in rules) if (regex.containsMatchIn(text)) out += intent
        return out
    }

    fun fromKeys(keys: Collection<String>): Set<Intent> =
        keys.mapNotNull { k -> Intent.entries.firstOrNull { it.key == k.trim().lowercase() } }.toSet()

    fun toKeys(intents: Collection<Intent>): String = intents.joinToString(",") { it.key }

    fun parseKeys(raw: String?): Set<Intent> = fromKeys(raw?.split(',') ?: emptyList())

    /** Short English instruction for reply prompts describing what the human asked for. */
    fun replyHint(intents: Set<Intent>): String {
        if (intents.isEmpty()) return ""
        val parts = buildList {
            if (Intent.DM in intents) add("to message them privately (some repliers may say they wrote / will write in DMs)")
            if (Intent.RECOMMEND in intents) add("for recommendations (give concrete ones)")
            if (Intent.REPLY in intents) add("for opinions or stories (answer the question itself)")
            if (Intent.FOLLOW in intents) add("for follows (some may say they followed)")
            if (Intent.REPOST in intents) add("for reposts")
        }
        if (parts.isEmpty()) return ""
        return "The human asks readers ${parts.joinToString(", ")}. Repliers who feel like it actually do it."
    }
}
