package ai.silksocial.app.sim

import kotlin.math.exp
import kotlin.random.Random

enum class Length(val hint: String, val maxChars: Int) {
    VERY_SHORT("VERY SHORT: 1-40 characters (a reaction, a few words)", 60),
    SHORT("SHORT: 40-140 characters (one thought)", 180),
    MEDIUM("MEDIUM: 140-350 characters (2-4 sentences)", 450),
    LONG("LONG: 350-900 characters (a story or argument, can have paragraphs)", 1100),
    VERY_LONG("VERY LONG: 900-1800 characters (a longread or a mini thread with several paragraphs)", 2000),
}

enum class PostKind(val hint: String) {
    OPINION("an opinion"),
    HOT_TAKE("a provocative hot take"),
    QUESTION("a question to followers"),
    JOKE("a joke or a funny observation"),
    STORY("a personal story from life"),
    NEWS("news or an update about something that happened"),
    RANT("a rant or complaint"),
    ADVICE("advice or a life hack"),
    TREND("a reaction to a current trend"),
    OBSERVATION("a random everyday observation"),
    SHITPOST("an absurd shitpost"),
    POLL("a poll with 2-4 options"),
    ANNOUNCEMENT("an announcement about their own life or project"),
    CONFESSION("a confession or an unpopular opinion"),
}

enum class Stance(val hint: String) {
    COMPLIMENT("gives a simple, natural compliment or warm impression about the post/photo/person (e.g. 'мило выглядишь', 'крутой вайб', 'красиво вышло', 'огонь')"),
    CASUAL_OPINION("shares a plain, direct personal opinion on the post without overthinking or lecturing"),
    AGREE("resonates with the post's mood and adds a sharp relatable thought"),
    DISAGREE("pushes back or disagrees candidly (if the post is personal/photo, gives an honest blunt take instead of arguing randomly)"),
    JOKE("matches the post's vibe with dry modern irony or plays along with the bit (if the post is genuinely sad/serious, switches to quiet comfort instead of cringe joking)"),
    QUESTION("asks a concrete, natural follow-up question about a specific detail in the post"),
    SUPPORT("backs the author naturally without sounding cheesy or therapist-like"),
    TROLL("sarcastic dunk, edgy tease or dismissive reply matching internet banter"),
    STORY("drops a short matching personal experience in the same mood"),
    CORRECT("nitpicks a detail or adds a 'well actually' / context note"),
    REACTION("very short impulsive reaction fitting the exact mood of the post"),
}

enum class TopicSource { PERSONA, TREND, USER_INTEREST, EVENT }

data class PostSpec(
    val kind: PostKind,
    val length: Length,
    val topic: String,
    val source: TopicSource,
)

/** Local (non-AI) planner that gives every post a shape, so the feed is varied by design. */
object ContentPlanner {
    private val baseLengthWeights = doubleArrayOf(25.0, 35.0, 25.0, 12.0, 3.0)

    fun lengthWeights(bias: Float): DoubleArray {
        val b = bias.coerceIn(-1.5f, 1.5f).toDouble()
        return DoubleArray(5) { i -> baseLengthWeights[i] * exp(b * (i - 1.5) * 0.9) }
    }

    fun pickLength(rnd: Random, globalBias: Float, personaBias: Float): Length {
        val w = lengthWeights(globalBias + personaBias * 0.6f)
        return Length.entries[weighted(rnd, w)]
    }

    private val kindWeights = mapOf(
        PostKind.OPINION to 14.0, PostKind.HOT_TAKE to 9.0, PostKind.QUESTION to 8.0, PostKind.JOKE to 11.0,
        PostKind.STORY to 9.0, PostKind.NEWS to 6.0, PostKind.RANT to 8.0, PostKind.ADVICE to 5.0,
        PostKind.TREND to 6.0, PostKind.OBSERVATION to 10.0, PostKind.SHITPOST to 6.0, PostKind.POLL to 3.0,
        PostKind.ANNOUNCEMENT to 3.0, PostKind.CONFESSION to 4.0,
    )

    fun pickKind(rnd: Random, archetype: String? = null): PostKind {
        val weights = kindWeights.toMutableMap()
        when (archetype) {
            "news_account", "journalist" -> weights[PostKind.NEWS] = 40.0
            "meme_account", "troll", "teen" -> { weights[PostKind.SHITPOST] = 25.0; weights[PostKind.JOKE] = 25.0 }
            "philosopher", "psychologist" -> weights[PostKind.ADVICE] = 18.0
            "brand" -> weights[PostKind.ANNOUNCEMENT] = 20.0
        }
        val keys = weights.keys.toList()
        return keys[weighted(rnd, keys.map { weights.getValue(it) }.toDoubleArray())]
    }

    fun pickSource(rnd: Random, personalization: Float, hasTrends: Boolean, hasUserTopics: Boolean): TopicSource {
        val w = doubleArrayOf(
            45.0,
            if (hasTrends) 25.0 else 0.0,
            if (hasUserTopics) 40.0 * personalization else 0.0,
            10.0,
        )
        return TopicSource.entries[weighted(rnd, w)]
    }

    fun spec(
        rnd: Random,
        personaTopics: List<String>,
        archetype: String?,
        personaBias: Float,
        globalBias: Float,
        personalization: Float,
        trends: List<String>,
        userTopics: List<String>,
    ): PostSpec {
        val source = pickSource(rnd, personalization, trends.isNotEmpty(), userTopics.isNotEmpty())
        val topic = when (source) {
            TopicSource.PERSONA -> personaTopics.randomOrNull(rnd) ?: Topics.all.random(rnd)
            TopicSource.TREND -> "#" + trends.random(rnd)
            TopicSource.USER_INTEREST -> userTopics.random(rnd)
            TopicSource.EVENT -> "something that just happened in the world or in their life"
        }
        val kind = pickKind(rnd, archetype)
        var length = pickLength(rnd, globalBias, personaBias)
        if (kind == PostKind.POLL && length.ordinal > Length.MEDIUM.ordinal) length = Length.SHORT
        return PostSpec(kind, length, topic, source)
    }

    /**
     * Picks a reply angle based on post controversy and audience temperature:
     * 0 = Kind, 1 = Balanced, 2 = Spicy, 3 = Toxic.
     */
    fun pickStance(rnd: Random, controversy: Float, audienceTemp: Int): Stance {
        val c = (controversy / 10f).coerceIn(0f, 1f).toDouble()
        val temp = audienceTemp.coerceIn(0, 3)
        val w = when (temp) {
            0 -> mapOf( // Kind
                Stance.COMPLIMENT to 26.0 * (1 - c * 0.4),
                Stance.SUPPORT to 20.0 * (1 - c * 0.3),
                Stance.CASUAL_OPINION to 18.0,
                Stance.AGREE to 16.0,
                Stance.REACTION to 14.0,
                Stance.QUESTION to 10.0,
                Stance.STORY to 8.0,
                Stance.JOKE to 8.0,
                Stance.DISAGREE to 2.0 + 4.0 * c,
                Stance.CORRECT to 1.0,
                Stance.TROLL to 0.0,
            )
            2 -> mapOf( // Spicy
                Stance.CASUAL_OPINION to 16.0,
                Stance.DISAGREE to 14.0 + 18.0 * c,
                Stance.TROLL to 8.0 + 10.0 * c,
                Stance.JOKE to 14.0,
                Stance.REACTION to 12.0,
                Stance.AGREE to 10.0 * (1 - c * 0.4),
                Stance.CORRECT to 8.0 + 6.0 * c,
                Stance.COMPLIMENT to 6.0 * (1 - c * 0.6),
                Stance.QUESTION to 6.0,
                Stance.STORY to 5.0,
                Stance.SUPPORT to 4.0 * (1 - c * 0.5),
            )
            3 -> mapOf( // Toxic
                Stance.TROLL to 24.0 + 14.0 * c,
                Stance.DISAGREE to 20.0 + 18.0 * c,
                Stance.JOKE to 14.0,
                Stance.CORRECT to 10.0 + 6.0 * c,
                Stance.CASUAL_OPINION to 10.0,
                Stance.REACTION to 10.0,
                Stance.AGREE to 5.0,
                Stance.QUESTION to 3.0,
                Stance.STORY to 2.0,
                Stance.COMPLIMENT to 1.0,
                Stance.SUPPORT to 1.0,
            )
            else -> mapOf( // 1 = Balanced
                Stance.CASUAL_OPINION to 18.0,
                Stance.COMPLIMENT to 14.0 * (1 - c * 0.5),
                Stance.REACTION to 14.0,
                Stance.AGREE to 14.0 * (1 - c * 0.4),
                Stance.JOKE to 12.0,
                Stance.SUPPORT to 10.0 * (1 - c * 0.5),
                Stance.QUESTION to 9.0,
                Stance.DISAGREE to 5.0 + 18.0 * c,
                Stance.STORY to 7.0,
                Stance.CORRECT to 3.0 + 5.0 * c,
                Stance.TROLL to 2.0 + 6.0 * c,
            )
        }
        val keys = w.keys.toList()
        return keys[weighted(rnd, keys.map { w.getValue(it) }.toDoubleArray())]
    }

    /** Replies are usually short: reactions dominate. */
    fun pickReplyLength(rnd: Random, globalBias: Float): Length {
        val w = doubleArrayOf(38.0, 40.0, 17.0, 5.0, 0.0)
        val b = globalBias.coerceIn(-1f, 1f).toDouble()
        val adjusted = DoubleArray(5) { i -> w[i] * exp(b * (i - 1.2) * 0.8) }
        return Length.entries[weighted(rnd, adjusted)]
    }

    fun weighted(rnd: Random, weights: DoubleArray): Int {
        val total = weights.sum()
        if (total <= 0) return 0
        var r = rnd.nextDouble() * total
        for (i in weights.indices) {
            r -= weights[i]
            if (r <= 0) return i
        }
        return weights.lastIndex
    }
}
