package ai.silksocial.app.sim

import kotlin.random.Random

/** Local nickname generator used when a model repeats a name or returns none (no tokens spent). */
object NickPool {
    private val firstRu = listOf(
        "Саша", "лена", "Артём", "Катя", "макс", "Дима", "Вика", "Кирилл", "настя", "Илья",
        "Полина", "даня", "Алина", "Егор", "Соня", "рома", "Лиза", "Никита", "Варя", "Денис",
        "Олег", "Таня", "Паша", "Юля", "Влад", "марина", "Тима", "Ксюша", "Женя", "Сергей",
        "Антон", "Аня", "миша", "Даша", "Костя", "Рита", "Глеб", "Лера", "Слава", "Яна",
        "Богдан", "Вероника", "Матвей", "Кира", "Арсений", "Степан", "Оксана", "Руслан", "Марк", "Диана",
    )
    private val firstMaleRu = listOf(
        "Андрей", "Алексей", "Павел", "Роман", "Игорь", "Денис", "Михаил", "Виктор", "Николай", "Артур",
        "Дмитрий", "Сергей", "Егор", "Антон", "Кирилл",
    )
    private val lastMaleRu = listOf(
        "Волков", "Морозов", "Смирнов", "Кузнецов", "Орлов", "Новиков", "Егоров", "Козлов", "Лебедев", "Громов",
        "Соколов", "Попов", "Петров", "Мельников", "Воронов",
    )
    private val firstFemaleRu = listOf(
        "Дарья", "Екатерина", "Анна", "Ольга", "Елена", "Ксения", "Алёна", "Мария", "Наталья", "Светлана",
        "Полина", "Алина", "Валерия", "София", "Виктория",
    )
    private val lastFemaleRu = listOf(
        "Соколова", "Белова", "Зайцева", "Попова", "Петрова", "Титова", "Фролова", "Крылова", "Орлова", "Морозова",
        "Волкова", "Смирнова", "Лебедева", "Ковалёва", "Андреева",
    )
    private val firstEn = listOf(
        "Alex", "maya", "Sam", "Chloe", "Liam", "Noah", "Hannah", "Ethan", "zoe", "Lucas",
        "Mia", "Owen", "Claire", "Jake", "Nora", "Ben", "Ella", "Ryan", "Grace", "leo",
        "max", "kate", "Jules", "Cole", "Evan", "Ruby", "Owen", "Lily", "Nathan", "Tessa",
    )
    private val lastEn = listOf(
        "Mercer", "Brooks", "Rivera", "Bennett", "Patel", "Chen", "Park", "Walsh", "Taylor", "Reed",
        "Hayes", "Kim", "Foster", "Ward", "Collins", "Price", "Turner", "Morgan", "Scott", "Ross",
    )
    private val latin = listOf(
        "kuro", "mira", "soren", "ren", "kai", "yumi", "lune", "milo", "ash", "dante",
        "nori", "vex", "kaito", "val", "noa", "aris", "theo", "rei", "kira", "finn",
        "jules", "ivy", "nova", "riley", "leo", "zoe", "aya", "axel", "tessa", "nico", "mika",
    )

    fun normalize(name: String): String = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    fun latinWord(rnd: Random): String = latin.random(rnd)

    private fun ruFullName(rnd: Random): String = if (rnd.nextBoolean()) {
        val f = firstMaleRu.random(rnd)
        val l = lastMaleRu.random(rnd)
        if (rnd.nextFloat() < 0.7f) "$f $l" else "$f ${l.first()}."
    } else {
        val f = firstFemaleRu.random(rnd)
        val l = lastFemaleRu.random(rnd)
        if (rnd.nextFloat() < 0.7f) "$f $l" else "$f ${l.first()}."
    }

    private fun enFullName(rnd: Random): String {
        val f = firstEn.random(rnd).replaceFirstChar { it.uppercaseChar() }
        val l = lastEn.random(rnd)
        return if (rnd.nextFloat() < 0.75f) "$f $l" else "$f ${l.first()}."
    }

    private fun cleanAlias(rnd: Random): String {
        val base = latin.random(rnd)
        return when (rnd.nextInt(5)) {
            0, 1, 2 -> base
            3 -> "${base}."
            else -> "${base}_${listOf("k", "dev", "tv", "x", "art").random(rnd)}"
        }
    }

    fun nick(rnd: Random, language: String, avoid: Set<String> = emptySet()): String {
        repeat(16) {
            val r = rnd.nextFloat()
            val n = if (language == "en") {
                when {
                    r < 0.40f -> firstEn.random(rnd)
                    r < 0.70f -> enFullName(rnd)
                    else -> cleanAlias(rnd)
                }
            } else {
                when {
                    r < 0.45f -> firstRu.random(rnd)
                    r < 0.70f -> ruFullName(rnd)
                    else -> cleanAlias(rnd)
                }
            }
            if (normalize(n) !in avoid) return n
        }
        return latin.random(rnd) + rnd.nextInt(10, 99)
    }
}

/**
 * Profile-picture search themes per archetype. Queries always ask for a "pfp"/avatar style image so
 * search engines return square portraits or aesthetic icons instead of banners, charts or catalogs.
 */
object AvatarThemes {
    private val byArchetype = mapOf(
        "gamer" to listOf("gamer pfp headphones", "anime gamer boy pfp", "gaming setup rgb pfp"),
        "indie_gamer" to listOf("hollow knight pfp", "pixel art character pfp", "dark souls knight pfp"),
        "anime_fan" to listOf("anime pfp", "anime girl icon pfp", "anime boy pfp aesthetic"),
        "artist" to listOf("artist sketchbook aesthetic pfp", "anime drawing pfp", "paint palette aesthetic pfp"),
        "musician" to listOf("guitar aesthetic pfp", "vinyl record aesthetic pfp", "music producer pfp"),
        "music_head" to listOf("vinyl record aesthetic pfp", "headphones aesthetic pfp", "concert crowd pfp"),
        "photographer" to listOf("film camera aesthetic pfp", "photographer selfie camera pfp", "street photography pfp"),
        "pet_owner" to listOf("cute cat pfp", "funny dog pfp", "orange cat pfp", "black cat pfp"),
        "car_guy" to listOf("jdm car pfp", "drift car night pfp", "bmw e30 pfp"),
        "gym_bro" to listOf("gym mirror selfie pfp", "gym aesthetic pfp", "bodybuilder pfp"),
        "fashion" to listOf("streetwear fit pfp", "fashion girl mirror selfie pfp", "archive fashion pfp"),
        "cinephile" to listOf("film still aesthetic pfp", "movie scene pfp", "cinema aesthetic pfp"),
        "programmer" to listOf("programmer cat pfp", "hacker anime pfp", "coding setup aesthetic pfp"),
        "ai_enthusiast" to listOf("cyberpunk anime pfp", "robot aesthetic pfp", "hacker anime pfp"),
        "designer" to listOf("minimal aesthetic pfp", "designer desk aesthetic pfp", "abstract gradient pfp"),
        "shitposter" to listOf("cursed cat pfp", "frog meme pfp", "funny meme pfp", "goofy cat pfp"),
        "meme_account" to listOf("meme face pfp", "funny meme pfp", "cursed image pfp"),
        "troll" to listOf("troll face pfp", "smug anime pfp", "cursed cat pfp"),
        "teen" to listOf("aesthetic pfp", "anime pfp", "cute cat pfp", "y2k aesthetic pfp"),
        "student" to listOf("tired student aesthetic pfp", "cute cat pfp", "coffee aesthetic pfp"),
        "night_thinker" to listOf("night sky aesthetic pfp", "moon aesthetic pfp", "dark aesthetic pfp"),
        "dating" to listOf("aesthetic mirror selfie pfp", "sad anime pfp", "aesthetic pfp"),
        "foodie" to listOf("ramen aesthetic pfp", "food aesthetic pfp", "chef cat pfp"),
        "bartender" to listOf("cocktail aesthetic pfp", "coffee latte art pfp", "bar aesthetic pfp"),
        "traveler" to listOf("travel selfie mountains pfp", "airplane window aesthetic pfp", "backpacker pfp"),
        "influencer" to listOf("aesthetic girl selfie pfp", "influencer selfie pfp", "aesthetic pfp"),
        "streamer" to listOf("streamer setup pfp", "vtuber pfp", "gamer headset pfp"),
        "crypto" to listOf("bored ape pfp", "nft pfp", "crypto laser eyes pfp"),
        "founder" to listOf("startup founder pfp", "minimal aesthetic pfp", "laptop coffee aesthetic pfp"),
        "sports_fan" to listOf("football fan pfp", "mma fighter pfp", "sports aesthetic pfp"),
        "book_lover" to listOf("books aesthetic pfp", "reading cat pfp", "dark academia pfp"),
        "history_buff" to listOf("roman statue pfp", "dark academia pfp", "knight armor pfp"),
        "scientist" to listOf("science aesthetic pfp", "space nebula pfp", "lab coat pfp"),
        "doctor" to listOf("doctor aesthetic pfp", "medical aesthetic pfp", "scrubs selfie pfp"),
        "nurse" to listOf("nurse aesthetic pfp", "scrubs selfie pfp", "tired nurse pfp"),
        "comedian" to listOf("funny face pfp", "microphone stand up pfp", "goofy cat pfp"),
        "astrologer" to listOf("tarot aesthetic pfp", "astrology aesthetic pfp", "moon witch aesthetic pfp"),
        "parent" to listOf("cute cat pfp", "sunset aesthetic pfp", "dog selfie pfp"),
        "office" to listOf("office cat pfp", "coffee aesthetic pfp", "tired office pfp"),
        "worker" to listOf("construction worker pfp", "truck aesthetic pfp", "dog pfp"),
        "driver" to listOf("car night drive pfp", "taxi night city pfp", "car interior aesthetic pfp"),
        "investor" to listOf("wall street aesthetic pfp", "suit man pfp", "minimal aesthetic pfp"),
        "news_account" to listOf("breaking news logo pfp", "news icon pfp"),
        "brand" to listOf("brand logo pfp", "minimal logo pfp"),
        "journalist" to listOf("journalist pfp", "microphone press pfp"),
        "psychologist" to listOf("calm aesthetic pfp", "minimal plant aesthetic pfp"),
        "left" to listOf("protest aesthetic pfp", "aesthetic pfp"),
        "right" to listOf("eagle pfp", "flag aesthetic pfp"),
    )

    private val generic = listOf(
        "aesthetic pfp", "cute cat pfp", "anime pfp", "sunset aesthetic pfp", "dark aesthetic pfp", "frog meme pfp",
        "mirror selfie pfp", "y2k aesthetic pfp", "black cat pfp", "nature aesthetic pfp",
    )

    fun queryFor(archetypeId: String?, gender: String, rnd: Random): String {
        val pool = byArchetype[archetypeId] ?: generic
        val base = if (rnd.nextFloat() < 0.85f) pool.random(rnd) else generic.random(rnd)
        val g = if (gender.startsWith("f") || gender.startsWith("w")) "girl" else "boy"
        return if (base.contains("selfie") && !base.contains("girl") && !base.contains("boy") && !base.contains("man")) "$g $base" else base
    }

    /** Ensures a free-form avatar keyword (from user rules) still searches for a profile picture. */
    fun asAvatarQuery(keyword: String): String {
        val k = keyword.trim()
        val low = k.lowercase()
        return if (low.contains("pfp") || low.contains("avatar") || low.contains("icon") || low.contains("profile picture")) k else "$k pfp"
    }
}
