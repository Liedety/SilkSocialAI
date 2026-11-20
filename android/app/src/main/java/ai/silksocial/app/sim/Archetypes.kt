package ai.silksocial.app.sim

import kotlin.random.Random

data class Archetype(
    val id: String,
    val description: String,
    val topics: List<String>,
    /** -1 prefers short posts, +1 prefers long posts. */
    val lengthBias: Float = 0f,
    /** Typical follower count order of magnitude: 1 small, 2 medium, 3 large. */
    val reach: Int = 1,
    val ages: IntRange = 17..30,
)

/**
 * Catalog that guarantees variety with modern 2025-2026 Twitter/X demographics
 * (predominantly Gen Z / young adults + realistic mix of older users) and distinct writing voices.
 */
object Archetypes {
    val all = listOf(
        Archetype("shitposter", "chronically online shitposter with absurd deadpan humor", listOf("memes", "internet", "humor"), -0.8f, 2, 16..25),
        Archetype("meme_account", "meme and viral clip curator", listOf("memes", "humor", "internet"), -0.7f, 3, 17..26),
        Archetype("gamer", "competitive gamer who tilts in ranked matches", listOf("games", "internet", "tech"), -0.4f, 1, 16..27),
        Archetype("indie_gamer", "indie/soulslike/RPG obsessive who writes passionate takes", listOf("games", "art", "music"), 0.2f, 1, 18..29),
        Archetype("anime_fan", "anime & manga fan posting screenshots and wild takes", listOf("anime", "art", "games", "memes"), -0.5f, 1, 15..25),
        Archetype("student", "exhausted university student surviving on energy drinks", listOf("education", "daily_life", "memes", "relationships"), -0.4f, 1, 18..23),
        Archetype("teen", "high schooler / teenager posting random thoughts and music", listOf("memes", "games", "music", "internet"), -0.7f, 1, 15..18),
        Archetype("programmer", "young software dev burned out on prod bugs and standups", listOf("programming", "tech", "ai", "work"), 0.0f, 1, 20..32),
        Archetype("ai_enthusiast", "AI tinkerer testing local models and benchmarks", listOf("ai", "tech", "programming"), 0.2f, 2, 19..33),
        Archetype("artist", "digital artist / illustrator complaining about commissions and art block", listOf("art", "design", "anime"), -0.2f, 1, 17..28),
        Archetype("musician", "bedroom producer / indie musician dropping tracks", listOf("music", "art", "daily_life"), -0.3f, 1, 17..29),
        Archetype("music_head", "music snob obsessed with underground albums and concerts", listOf("music", "internet", "drama"), -0.1f, 1, 18..28),
        Archetype("designer", "UI/graphic designer roasting bad interfaces", listOf("design", "tech", "art", "work"), -0.1f, 1, 20..31),
        Archetype("night_thinker", "insomniac posting 3am existential and brutally honest thoughts", listOf("daily_life", "psychology", "relationships", "philosophy"), 0.0f, 1, 18..28),
        Archetype("dating", "single person venting dryly about dating apps and situationships", listOf("relationships", "humor", "daily_life"), -0.1f, 1, 19..30),
        Archetype("gym_bro", "gym rat tracking macros and lifting PRs", listOf("fitness", "health", "food", "memes"), -0.3f, 2, 18..30),
        Archetype("fashion", "streetwear / archive fashion enthusiast", listOf("fashion", "beauty", "cities", "music"), -0.4f, 1, 17..27),
        Archetype("cinephile", "Letterboxd-style film obsessive with pretentious or unhinged movie takes", listOf("movies", "tv", "art"), 0.3f, 2, 19..33),
        Archetype("drama_watcher", "internet drama & beef commentator", listOf("drama", "internet", "memes"), -0.2f, 2, 18..28),
        Archetype("troll", "cynical provocateur and reply-guy troll", listOf("drama", "politics", "memes", "internet"), -0.6f, 1, 17..32),
        Archetype("streamer", "small Twitch/YouTube streamer", listOf("games", "internet", "humor"), -0.3f, 2, 18..28),
        Archetype("photographer", "film & street photographer", listOf("photo", "cities", "travel", "art"), -0.3f, 1, 19..32),
        Archetype("pet_owner", "cat or dog owner posting chaotic pet stories", listOf("pets", "daily_life", "humor"), -0.3f, 1, 18..38),
        Archetype("foodie", "late-night cook and street-food lover", listOf("food", "daily_life", "cities"), -0.1f, 1, 20..36),
        Archetype("car_guy", "JDM / car tuning & motorsport enthusiast", listOf("cars", "tech", "money"), -0.2f, 1, 19..35),
        Archetype("crypto", "degen crypto trader riding charts", listOf("crypto", "money", "economy", "memes"), -0.4f, 2, 19..33),
        Archetype("founder", "young startup founder shipping indie projects", listOf("business", "career", "ai", "tech"), 0.2f, 2, 21..35),
        Archetype("sports_fan", "passionate football / MMA / esports fan", listOf("sports", "drama", "news"), -0.4f, 1, 18..36),
        Archetype("book_lover", "reader obsessed with sci-fi, dark fantasy or classics", listOf("books", "philosophy", "daily_life"), 0.3f, 1, 18..38),
        Archetype("news_account", "fast breaking-news aggregator posting crisp headlines", listOf("news", "politics", "tech", "economy"), -0.4f, 3, 22..35),
        Archetype("journalist", "sharp journalist commenting on current events", listOf("news", "politics", "economy"), 0.3f, 2, 24..44),
        Archetype("scientist", "young researcher / PhD student explaining science bluntly", listOf("science", "space", "education"), 0.4f, 2, 23..42),
        Archetype("doctor", "resident doctor / ER medic with pitch-black humor", listOf("medicine", "health", "work"), 0.0f, 1, 24..42),
        Archetype("nurse", "night-shift nurse venting after 24h shifts", listOf("medicine", "work", "humor"), -0.2f, 1, 22..36),
        Archetype("psychologist", "skeptical therapist debunking pop-psychology myths", listOf("psychology", "relationships", "health"), 0.4f, 2, 25..42),
        Archetype("bartender", "barista / bartender with wild stories about customers", listOf("food", "humor", "daily_life", "cities"), 0.1f, 1, 19..32),
        Archetype("traveler", "budget traveler and expat", listOf("travel", "photo", "cities", "money"), 0.2f, 2, 21..35),
        Archetype("influencer", "lifestyle / beauty creator", listOf("fashion", "beauty", "travel", "internet"), -0.2f, 3, 18..28),
        Archetype("brand", "unhinged brand account acting like a Gen Z intern", listOf("business", "memes", "internet"), -0.5f, 3, 21..27),
        Archetype("comedian", "sharp dry-humor standup / writer", listOf("humor", "daily_life", "relationships"), -0.2f, 2, 21..36),
        Archetype("left", "young left-leaning political commentator", listOf("politics", "economy", "news"), 0.2f, 2, 19..34),
        Archetype("right", "right-leaning political commentator", listOf("politics", "economy", "news", "military"), 0.2f, 2, 21..45),
        Archetype("history_buff", "history nerd sharing weird historical facts", listOf("history", "military", "books"), 0.4f, 1, 20..44),
        Archetype("office", "young remote/office worker hating corporate buzzwords", listOf("work", "career", "daily_life", "money"), -0.2f, 1, 22..34),
        Archetype("worker", "blue-collar worker, blunt and no-nonsense", listOf("work", "money", "daily_life", "sports"), -0.4f, 1, 22..48),
        Archetype("driver", "night taxi / courier driver seeing crazy city life", listOf("cars", "cities", "daily_life", "humor"), -0.1f, 1, 22..46),
        Archetype("investor", "market analyst posting blunt economy takes", listOf("economy", "money", "business"), 0.2f, 2, 25..48),
        Archetype("parent", "tired young parent", listOf("parenting", "daily_life", "humor"), 0.0f, 1, 26..38),
        Archetype("astrologer", "tarot & astrology girly", listOf("religion", "relationships", "psychology"), -0.1f, 1, 18..30),
        Archetype("niche_peer", "person from the same niche, fandom or interest circle as the human user's bio", listOf("daily_life", "internet"), -0.1f, 1, 17..29),
    )

    private val voices = listOf(
        "all lowercase, dry deadpan irony, no period at the end, minimal punctuation",
        "modern Gen Z internet voice, casual slang naturally (not forced), punchy",
        "tired 2am stream of consciousness, blunt, lowercase, slightly chaotic",
        "short sharp punchline, sarcastic, zero filler words",
        "blunt conversational voice, talks like texting a friend, skips greetings",
        "unhinged passionate rant, occasional CAPS for emphasis, expressive",
        "chill minimalist observer, concise and understated",
        "skeptical contrarian, sharp and slightly toxic",
        "nerdy hyper-specific about details, authentic enthusiasm without corporate cringe",
        "chaotic ironic humor, self-deprecating, abrupt ending",
        "dry cynical realist, matter-of-fact tone",
        "articulate and witty, modern essay-tweet style, no boomer/millennial cliches",
    )

    private val placesRu = listOf(
        "Москва", "Санкт-Петербург", "Казань", "Новосибирск", "Екатеринбург", "Нижний Новгород", "Краснодар",
        "Самара", "Ростов-на-Дону", "Владивосток", "Калининград", "Пермь", "Воронеж", "Томск", "Сочи",
        "Минск", "Алматы", "Астана", "Тбилиси", "Ереван", "Берлин", "Прага", "Белград", "Уфа", "Тюмень",
        "Челябинск", "Красноярск", "Ярославль",
    )
    private val placesEn = listOf(
        "New York", "London", "Los Angeles", "Toronto", "Berlin", "Sydney", "Austin", "Chicago", "Dublin",
        "Manchester", "Seattle", "Miami", "Melbourne", "Amsterdam", "Lisbon", "Tokyo", "Denver", "Atlanta",
    )

    private val nickStyles = listOf(
        "casual internet nickname or lowercase wordplay (NOT a real passport name; e.g. 'вечно сонный', 'кислый кефир', 'недосып', 'сырный соус', 'voidcat', 'dusk', 'mori')",
        "short 1-word alias or stylized online handle (NOT a real full name; e.g. 'kuro', 'мята', 'хруст', 'sable', 'пепел', 'n0va', 'тень', 'lofi')",
        "ironic/funny lowercase display name or short phrase (NOT a real name; e.g. 'чай без сахара', 'сплю на ходу', 'баг в проде', 'не трогай', 'ночной дожор', '3am goblin')",
        "aesthetic/subculture nickname (NOT a real name; e.g. 'лунный кот', 'ветер в голове', 'sora', 'plum', 'снег в июле', 'rainy', 'тихий омут')",
        "weird meme or random object nickname (NOT a real name; e.g. 'табуретка', 'картошка фри', 'лампочка', 'кефир 1%', 'сухарик', 'toast')",
    )

    private val formalArchetypes = setOf("journalist", "scientist", "doctor", "psychologist", "founder", "investor", "news_account", "brand")

    private fun pickNameStyle(arch: Archetype, rnd: Random): String {
        if (arch.id == "news_account" || arch.id == "brand") {
            return "short catchy channel/page/brand name (NOT a person's name)"
        }
        val r = rnd.nextFloat()
        return when {
            arch.id in formalArchetypes && r < 0.55f -> "real name or first name with a niche handle"
            r < 0.78f -> nickStyles[rnd.nextInt(nickStyles.size)]
            r < 0.93f -> "just a casual lowercase first name or short diminutive with an unrelated internet @handle (NO last name; e.g. 'аня', 'саша', 'димка', 'лера', 'kate', 'max')"
            else -> "real first name (last name optional)"
        }
    }

    data class PersonaSeed(
        val archetype: Archetype,
        val age: Int,
        val place: String,
        val topics: List<String>,
        val voice: String,
        val nameStyle: String = "",
        val matchUserBio: Boolean = false,
    )

    /**
     * Picks [count] distinct personas. When [hasUserBio] is true and [personalization] > 0,
     * a realistic slice of slots is explicitly matched to the user's bio / niche so the feed
     * reflects their actual description, not just broad fixed tags.
     */
    fun pick(
        count: Int,
        rnd: Random,
        language: String,
        userTopics: List<String>,
        personalization: Float,
        hasUserBio: Boolean = false,
    ): List<PersonaSeed> {
        val places = if (language == "en") placesEn else placesRu
        val nicheArch = all.first { it.id == "niche_peer" }
        val standard = all.filter { it.id != "niche_peer" }
        val relevant = standard.filter { a -> a.topics.any { it in userTopics } }
        val used = mutableSetOf<String>()

        // Guarantee at least 1-2 bio-matched personas per page when user wrote a bio and personalization is active.
        val bioMatchTarget = if (hasUserBio && personalization >= 0.25f) {
            ((count * personalization * 0.55f).toInt()).coerceIn(1, (count + 1) / 2)
        } else 0
        val bioIndices = (0 until count).shuffled(rnd).take(bioMatchTarget).toSet()

        return List(count) { idx ->
            val matchBio = idx in bioIndices
            val voice = voices[rnd.nextInt(voices.size)]
            val place = places[rnd.nextInt(places.size)]
            if (matchBio) {
                val baseArch = if (relevant.isNotEmpty() && rnd.nextFloat() < 0.55f) {
                    relevant.filter { it.id !in used }.ifEmpty { relevant }.let { it[rnd.nextInt(it.size)] }
                } else {
                    nicheArch
                }
                if (baseArch.id != "niche_peer") used += baseArch.id
                val topics = (userTopics.shuffled(rnd).take(2) + baseArch.topics.take(2)).distinct().ifEmpty { listOf("daily_life") }
                PersonaSeed(
                    archetype = baseArch,
                    age = rnd.nextInt(baseArch.ages.first, baseArch.ages.last + 1),
                    place = place,
                    topics = topics,
                    voice = voice,
                    nameStyle = pickNameStyle(baseArch, rnd),
                    matchUserBio = true,
                )
            } else {
                val useRelevant = relevant.isNotEmpty() && rnd.nextFloat() < personalization * 0.5f
                val pool = (if (useRelevant) relevant else standard).filter { it.id !in used }.ifEmpty { standard }
                val a = pool[rnd.nextInt(pool.size)]
                used += a.id
                val extra = Topics.all[rnd.nextInt(Topics.all.size)]
                val topics = (a.topics.shuffled(rnd).take(3) + if (rnd.nextFloat() < 0.35f) listOf(extra) else emptyList()).distinct()
                PersonaSeed(a, rnd.nextInt(a.ages.first, a.ages.last + 1), place, topics, voice, pickNameStyle(a, rnd), matchUserBio = false)
            }
        }
    }

    fun byId(id: String): Archetype? = all.firstOrNull { it.id == id }
}
