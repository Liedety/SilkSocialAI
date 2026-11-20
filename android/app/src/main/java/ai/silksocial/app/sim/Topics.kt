package ai.silksocial.app.sim

/** Fixed topic taxonomy used to match posts, personas and user interests independently of language. */
object Topics {
    val all = listOf(
        "tech", "ai", "programming", "games", "anime", "movies", "tv", "music", "books", "art", "photo",
        "design", "science", "space", "medicine", "psychology", "education", "politics", "economy", "crypto",
        "business", "career", "sports", "fitness", "food", "travel", "cars", "fashion", "beauty", "pets",
        "nature", "history", "philosophy", "religion", "humor", "memes", "relationships", "parenting",
        "daily_life", "news", "cities", "work", "money", "health", "internet", "drama", "military", "law",
    )

    private val keywords: Map<String, List<String>> = mapOf(
        "tech" to listOf("tech", "гаджет", "смартфон", "iphone", "android", "техн", "ноутбук", "пк", "pc"),
        "ai" to listOf("нейросет", "ии", "ai", "gpt", "llm", "machine learning", "нейронк", "chatgpt", "claude", "gemini"),
        "programming" to listOf("код", "програм", "dev", "kotlin", "python", "java", "javascript", "rust", "frontend", "backend", "баг", "git"),
        "games" to listOf("игр", "game", "gaming", "steam", "playstation", "xbox", "nintendo", "геймер", "катк", "dota", "cs2", "minecraft"),
        "anime" to listOf("аниме", "anime", "манга", "manga", "вайфу", "waifu", "отаку"),
        "movies" to listOf("кино", "фильм", "movie", "film", "режисс", "актер", "актёр", "премьер"),
        "tv" to listOf("сериал", "series", "netflix", "шоу", "серия"),
        "music" to listOf("музык", "music", "трек", "альбом", "концерт", "рэп", "рок", "песн", "spotify"),
        "books" to listOf("книг", "book", "читаю", "роман", "литерат", "писател"),
        "art" to listOf("арт", "art", "рисую", "рисун", "художник", "живопис", "скетч"),
        "photo" to listOf("фото", "photo", "камера", "снимок", "объектив"),
        "design" to listOf("дизайн", "design", "ui", "ux", "figma", "шрифт"),
        "science" to listOf("наук", "science", "физик", "хими", "биолог", "исследован"),
        "space" to listOf("космос", "space", "nasa", "spacex", "марс", "ракет", "астроном"),
        "medicine" to listOf("медицин", "врач", "больниц", "doctor", "medic", "лечени"),
        "psychology" to listOf("психолог", "терапи", "тревожн", "депресс", "психик", "therapy"),
        "education" to listOf("учеб", "универ", "студент", "школ", "экзамен", "сессия", "study", "student"),
        "politics" to listOf("полит", "выбор", "депутат", "президент", "закон", "politic", "election", "госдум"),
        "economy" to listOf("эконом", "инфляц", "курс", "рубл", "доллар", "economy", "цены"),
        "crypto" to listOf("крипт", "crypto", "bitcoin", "биткоин", "btc", "eth", "nft", "блокчейн"),
        "business" to listOf("бизнес", "стартап", "startup", "business", "предприним", "маркетинг"),
        "career" to listOf("карьер", "собеседован", "резюме", "career", "hr", "вакансi", "вакансия", "оффер"),
        "sports" to listOf("спорт", "футбол", "хоккей", "матч", "football", "nba", "ufc", "бокс", "sport"),
        "fitness" to listOf("зал", "трениров", "фитнес", "gym", "fitness", "качал", "бег", "пробежк"),
        "food" to listOf("еда", "готов", "рецепт", "food", "кофе", "пицц", "ресторан", "вкусн", "борщ"),
        "travel" to listOf("путешеств", "travel", "отпуск", "поездк", "самолет", "самолёт", "отель", "туризм"),
        "cars" to listOf("машин", "авто", "car", "тачк", "bmw", "тесла", "tesla", "двигател"),
        "fashion" to listOf("мода", "fashion", "одежд", "стиль", "кроссовк", "outfit", "лук"),
        "beauty" to listOf("макияж", "косметик", "beauty", "уход за кож", "makeup"),
        "pets" to listOf("кот", "кошк", "собак", "пес", "пёс", "питом", "cat", "dog", "pet", "щенок", "котик"),
        "nature" to listOf("природ", "лес", "горы", "nature", "экологи", "климат", "море"),
        "history" to listOf("истори", "history", "средневек", "империя", "война 18", "древн"),
        "philosophy" to listOf("философ", "смысл жизни", "philosophy", "экзистенц", "стоиц", "ницше"),
        "religion" to listOf("религ", "церк", "бог", "вера", "religion", "god"),
        "humor" to listOf("юмор", "шутк", "смешн", "lol", "ахах", "ржу", "funny"),
        "memes" to listOf("мем", "meme", "кринж", "база", "rofl"),
        "relationships" to listOf("отношени", "свидан", "девушк", "парень", "любовь", "dating", "бывш", "тиндер"),
        "parenting" to listOf("ребен", "ребён", "дети", "мама", "папа", "декрет", "parent", "kids"),
        "daily_life" to listOf("утро", "день", "жизнь", "сегодня", "быт", "life", "погода", "выходн"),
        "news" to listOf("новост", "news", "срочно", "breaking", "сообщают"),
        "cities" to listOf("город", "москв", "питер", "city", "метро", "район"),
        "work" to listOf("работ", "офис", "начальник", "коллег", "дедлайн", "work", "удаленк", "зарплат"),
        "money" to listOf("деньг", "money", "зарплат", "кредит", "ипотек", "инвест", "сбережен"),
        "health" to listOf("здоров", "health", "сон", "болею", "диет", "витамин"),
        "internet" to listOf("интернет", "соцсет", "twitter", "твиттер", "тикток", "tiktok", "youtube", "блогер", "стрим"),
        "drama" to listOf("драма", "скандал", "срач", "отмен", "drama", "beef"),
        "military" to listOf("армия", "военн", "military", "танк", "авиаци"),
        "law" to listOf("юрист", "суд", "law", "адвокат", "иск"),
    )

    /** Lightweight local classifier for bios and hashtags; LLM refines topics of posts. */
    fun classify(text: String, limit: Int = 5): List<String> {
        val lower = text.lowercase()
        return keywords.mapNotNull { (topic, words) ->
            val hits = words.count { w -> Regex("(^|[^\\p{L}])" + Regex.escape(w)).containsMatchIn(lower) }
            if (hits > 0) topic to hits else null
        }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    fun sanitize(list: List<String>): List<String> =
        list.map { it.lowercase().trim().replace(' ', '_') }.filter { it in all }.distinct()
}
