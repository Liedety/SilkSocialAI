package ai.silksocial.app.sim

import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.obj
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.db.AvatarKind
import ai.silksocial.app.data.db.BotEntity
import ai.silksocial.app.data.db.BotDao
import ai.silksocial.app.data.db.Persistence
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.random.Random

/** Turns persona JSON from the model into unique, valid bot entities. */
class PersonaFactory(private val bots: BotDao) {

    companion object {
        private val handleRegex = Regex("[^a-z0-9_]")

        fun cleanHandle(raw: String?, fallbackName: String, rnd: Random): String {
            var h = (raw ?: "").lowercase().removePrefix("@").trim()
            h = transliterate(h).replace(handleRegex, "")
            if (h.length < 3) {
                h = transliterate(fallbackName.lowercase()).replace(' ', '_').replace(handleRegex, "")
            }
            if (h.length < 3) h = "user" + rnd.nextInt(1000, 99999)
            return h.take(15)
        }

        private val translit = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh",
            'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
            'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts",
            'ч' to "ch", 'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        )

        fun transliterate(s: String): String = buildString { s.forEach { c -> append(translit[c] ?: c.toString()) } }

        fun cleanFollowers(raw: Int?, reach: Int, rnd: Random): Int {
            val fallback = when (reach) {
                3 -> rnd.nextInt(20_000, 900_000)
                2 -> rnd.nextInt(1_500, 40_000)
                else -> rnd.nextInt(8, 1_200)
            }
            return (raw ?: fallback).coerceIn(0, 50_000_000)
        }

        /**
         * Builds a realistic @handle from a display name locally (the model no longer spends tokens on
         * handles, and small models can no longer copy the human's handle into every account).
         */
        fun handleFromNick(nick: String, rnd: Random): String {
            var base = transliterate(nick.lowercase().trim())
                .replace(Regex("[\\s\\-.]+"), "_")
                .replace(handleRegex, "")
                .replace(Regex("_+"), "_")
                .trim('_')
            if (base.length < 3) base = NickPool.latinWord(rnd)
            base = base.take(11).trimEnd('_')
            val digits = { n: Int -> (0 until n).joinToString("") { rnd.nextInt(0, 10).toString() } }
            val h = when (rnd.nextInt(10)) {
                0, 1, 2 -> base
                3, 4 -> base + digits(rnd.nextInt(2, 4))
                5 -> base + "_" + digits(rnd.nextInt(2, 4))
                6 -> base + "_" + listOf("x", "o", "uwu", "irl", "fm", "tv", "jpg", "exe").random(rnd)
                7 -> listOf("its", "the", "real", "not", "just").random(rnd) + base
                8 -> base.replace("_", "") + digits(2)
                else -> base + "0" + rnd.nextInt(1, 10)
            }
            val clean = h.replace(handleRegex, "").take(15)
            return if (clean.length >= 4) clean else (clean + digits(4 - clean.length + 1)).take(15)
        }
    }

    /**
     * Creates a bot from [o]. Avatar sourcing follows [internetShare]; faces get a stable portrait URL,
     * topic avatars are resolved asynchronously by [AvatarResolver].
     */
    fun fromJson(
        o: JsonObject,
        seed: Archetypes.PersonaSeed?,
        persistence: Int,
        internetShare: Float,
        rnd: Random,
        now: Long,
        ownerProfileId: Long = 0,
        avoidNames: Set<String> = emptySet(),
        avoidHandles: Set<String> = emptySet(),
        language: String = "ru",
        forceTopicAvatar: Boolean = false,
        fallbackAvatarHint: String? = null,
    ): BotEntity {
        var name = (o.str("n") ?: o.str("name") ?: o.str("display_name") ?: "").trim().removePrefix("@").take(50)
        val badName = name.length < 2 || name.equals("nick", true) || name.equals("null", true) ||
            NickPool.normalize(name) in avoidNames
        if (badName) name = NickPool.nick(rnd, language, avoidNames)
        val modelHandle = (o.str("h") ?: o.str("handle") ?: o.str("username"))?.let { cleanHandle(it, name, rnd) }
        val handle = modelHandle?.takeIf { it.length >= 4 && it !in avoidHandles && it != "handle" } ?: handleFromNick(name, rnd)
        val customAv = o.str("av")?.let { MediaSearch.cleanQuery(it, maxWords = 3) }?.takeIf { it.length >= 2 }
        val avatar = o.obj("avatar")
        val useInternet = rnd.nextFloat() < internetShare
        var kind = when {
            customAv != null -> AvatarKind.TOPIC
            forceTopicAvatar && useInternet -> AvatarKind.TOPIC
            else -> avatar?.str("kind")?.lowercase()
        }
        val gender = avatar?.str("gender")?.lowercase() ?: if (rnd.nextBoolean()) "female" else "male"
        var keyword = customAv ?: (if (forceTopicAvatar) fallbackAvatarHint else null)
            ?: avatar?.str("keyword") ?: avatar?.str("query") ?: ""
        if (kind == null) {
            // Pick avatar locally to save LLM tokens on every feed/reply item.
            kind = if (useInternet) {
                if (rnd.nextFloat() < 0.62f) AvatarKind.FACE else AvatarKind.TOPIC
            } else {
                if (rnd.nextBoolean()) AvatarKind.GENERATED else AvatarKind.INITIALS
            }
        }
        if (kind !in listOf(AvatarKind.FACE, AvatarKind.TOPIC, AvatarKind.GENERATED, AvatarKind.INITIALS)) kind = AvatarKind.GENERATED
        if (customAv == null && !useInternet && (kind == AvatarKind.FACE || kind == AvatarKind.TOPIC)) {
            kind = if (rnd.nextBoolean()) AvatarKind.GENERATED else AvatarKind.INITIALS
        }
        if (kind == AvatarKind.TOPIC && keyword.isBlank()) {
            // A profile-picture style query matching who this persona is (never a bare topic word,
            // which returns banners, infographics and diagrams).
            keyword = AvatarThemes.queryFor(seed?.archetype?.id, gender, rnd)
        }
        val avatarSeed = rnd.nextLong()
        val hint = if (kind == AvatarKind.FACE) gender else if (kind == AvatarKind.TOPIC) AvatarThemes.asAvatarQuery(keyword) else keyword
        val url = if (kind == AvatarKind.FACE) AvatarResolver.faceUrl(gender, avatarSeed) else null
        val archetype = seed?.archetype
        val followers = cleanFollowers(o.int("followers"), archetype?.reach ?: 1, rnd)
        val verified = when {
            o["verified"] != null -> (o["verified"]?.toString() == "true") && followers > 5000
            else -> followers > 40_000 && rnd.nextFloat() < 0.35f
        }
        return BotEntity(
            id = "b_" + UUID.randomUUID().toString().replace("-", "").take(16),
            handle = handle,
            name = name,
            bio = (o.str("bio") ?: "").take(200),
            archetype = archetype?.id ?: "",
            interests = (seed?.topics ?: emptyList()).joinToString(","),
            tone = (o.str("tone") ?: seed?.voice ?: "").take(80),
            style = (o.str("style") ?: archetype?.description ?: "").take(120),
            location = (o.str("location") ?: seed?.place ?: "").take(40),
            activity = rnd.nextFloat().coerceIn(0.15f, 1f),
            followers = followers,
            following = rnd.nextInt(20, 900),
            verified = verified,
            avatarKind = kind,
            avatarHint = hint.take(40),
            avatarSeed = avatarSeed,
            avatarUrl = url,
            bannerSeed = rnd.nextLong(),
            persistence = persistence,
            createdAt = now,
            lastActiveAt = now,
            ownerProfileId = ownerProfileId,
        )
    }

    /** Makes handles unique against the database and the batch itself. */
    suspend fun dedupe(list: List<BotEntity>, rnd: Random): List<BotEntity> {
        if (list.isEmpty()) return list
        val taken = bots.existingHandles(list.map { it.handle }).toMutableSet()
        val out = mutableListOf<BotEntity>()
        for (b in list) {
            var h = b.handle
            var guard = 0
            while (h in taken && guard < 20) {
                h = (b.handle.take(11) + "_" + rnd.nextInt(10, 999)).take(15)
                guard++
            }
            if (bots.byHandle(h) != null) h = (b.handle.take(9) + rnd.nextInt(10000, 99999)).take(15)
            taken += h
            out += b.copy(handle = h)
        }
        return out
    }

    fun level(saved: Boolean) = if (saved) Persistence.SAVED else Persistence.EPHEMERAL
}
