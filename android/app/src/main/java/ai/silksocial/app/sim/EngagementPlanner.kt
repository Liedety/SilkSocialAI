package ai.silksocial.app.sim

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

object Curve {
    /** Most growth right away, then decay. */
    const val FAST_DECAY = 0
    /** Logistic: the post takes off later. */
    const val SLOW_BURN = 1
}

data class PostSignals(
    val topics: List<String>,
    val hashtags: List<String>,
    val virality: Float,
    val controversy: Float,
    val hasImage: Boolean,
    val hasPoll: Boolean,
)

data class ReachPlan(
    val views: Int,
    val likes: Int,
    val reposts: Int,
    val replies: Int,
    val followers: Int,
    val votes: Int,
    val aiReplies: Int,
    val durationMs: Long,
    val curve: Int,
    val viral: Boolean,
)

data class ReachSettings(
    val popularity: Float,
    val viralChance: Float,
    val durationMs: Long,
    val maxAiReplies: Int,
)

/** Pure math of how a user post gathers its audience. Tested in EngagementPlannerTest. */
object EngagementPlanner {

    /** Share (0..1) of the world interested in these topics, plus trending hashtag overlap. */
    fun relevance(topics: List<String>, worldTopicShare: Map<String, Float>): Float {
        if (topics.isEmpty()) return 0.15f
        val best = topics.maxOf { worldTopicShare[it] ?: 0.05f }
        val sum = topics.sumOf { (worldTopicShare[it] ?: 0.05f).toDouble() }.toFloat()
        return (best * 0.6f + sum * 0.4f).coerceIn(0.05f, 1f)
    }

    fun trendBoost(hashtags: List<String>, trending: List<String>): Float {
        if (hashtags.isEmpty()) return 1f
        val overlap = hashtags.count { h -> trending.any { it.equals(h, ignoreCase = true) } }
        // Hashtags themselves help discovery a bit, trending ones help a lot.
        return 1f + 0.12f * hashtags.size.coerceAtMost(4) + 0.5f * overlap.coerceAtMost(2)
    }

    fun logNormal(rnd: Random, sigma: Double): Double {
        // Box-Muller
        val u1 = rnd.nextDouble().coerceAtLeast(1e-9)
        val u2 = rnd.nextDouble()
        val z = sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)
        return exp(sigma * z - sigma * sigma / 2)
    }

    fun plan(
        signals: PostSignals,
        followers: Int,
        relevance: Float,
        trendBoost: Float,
        settings: ReachSettings,
        rnd: Random,
    ): ReachPlan {
        val quality = (signals.virality / 10f).coerceIn(0f, 1f)
        val controversy = (signals.controversy / 10f).coerceIn(0f, 1f)
        val discoveryBase = 140.0
        val audience = followers * 0.35 + discoveryBase * (0.3 + relevance) * trendBoost
        val viral = rnd.nextDouble() < settings.viralChance * (0.4 + quality * 1.2 + controversy * 0.4)
        val viralMult = if (viral) rnd.nextDouble(8.0, 40.0) else 1.0
        val imageBoost = if (signals.hasImage) 1.25 else 1.0
        val mult = logNormal(rnd, 0.6) * viralMult * imageBoost * settings.popularity
        val views = max(3.0, audience * (0.6 + quality) * mult).roundToInt()
        val likeRate = 0.02 + 0.08 * quality + 0.02 * controversy
        val likes = (views * likeRate * logNormal(rnd, 0.25)).roundToInt()
        val replies = max(if (likes > 0) 1 else 0, (likes * (0.04 + 0.30 * controversy)).roundToInt())
        val reposts = (likes * (0.05 + 0.15 * quality)).roundToInt()
        val newFollowers = (likes * (0.01 + 0.06 * relevance) * (if (viral) 1.6 else 1.0)).roundToInt()
        val votes = if (signals.hasPoll) (views * (0.08 + 0.1 * quality)).roundToInt() else 0
        val aiReplies = replies.coerceAtMost(settings.maxAiReplies)
        val curve = if (viral && rnd.nextBoolean()) Curve.SLOW_BURN else Curve.FAST_DECAY
        val duration = if (viral) (settings.durationMs * 1.5).toLong() else settings.durationMs
        return ReachPlan(views, likes, reposts, replies, newFollowers, votes, aiReplies, duration, curve, viral)
    }

    /** Readers respond to explicit calls to action: "follow me" brings follows, "repost" reposts, questions replies. */
    fun applyIntents(plan: ReachPlan, intents: Set<Intent>, maxAiReplies: Int): ReachPlan {
        if (intents.isEmpty()) return plan
        var p = plan
        if (Intent.FOLLOW in intents) p = p.copy(followers = (p.followers * 1.8).roundToInt() + 1)
        if (Intent.REPOST in intents) p = p.copy(reposts = (p.reposts * 1.8).roundToInt() + 1)
        if (Intent.LIKE in intents) p = p.copy(likes = (p.likes * 1.3).roundToInt())
        if (Intent.REPLY in intents || Intent.RECOMMEND in intents || Intent.DM in intents) {
            val replies = (p.replies * 1.4).roundToInt() + 1
            p = p.copy(replies = replies, aiReplies = replies.coerceAtMost(maxAiReplies))
        }
        return p
    }

    /** Cumulative share (0..1) delivered by time [t] of total [duration]. */
    fun progress(curve: Int, t: Long, duration: Long): Double {
        if (duration <= 0 || t >= duration) return 1.0
        if (t <= 0) return 0.0
        val x = t.toDouble() / duration
        return when (curve) {
            Curve.SLOW_BURN -> {
                val k = 10.0
                val f = { v: Double -> 1.0 / (1.0 + exp(-k * (v - 0.45))) }
                ((f(x) - f(0.0)) / (f(1.0) - f(0.0))).coerceIn(0.0, 1.0)
            }
            else -> {
                val k = 4.0
                ((1 - exp(-k * x)) / (1 - exp(-k))).coerceIn(0.0, 1.0)
            }
        }
    }

    /** Integer amount due at [progress] given [target] and [given] so far. Never negative. */
    fun due(target: Int, given: Int, progress: Double): Int =
        max(0, (target * progress).roundToInt() - given)

    /** Static engagement for bot posts in the feed, based on author followers. */
    fun botPostStats(followers: Int, ageMinutes: Long, rnd: Random, popularity: Float): IntArray {
        val freshness = (1 - exp(-ageMinutes / 90.0)).coerceIn(0.05, 1.0)
        val base = (followers * 0.08 + 6) * logNormal(rnd, 0.9) * freshness * popularity.coerceAtLeast(0.2f)
        val viral = rnd.nextDouble() < 0.04
        val views = (base * (if (viral) rnd.nextDouble(10.0, 60.0) else 1.0) * rnd.nextDouble(8.0, 20.0)).roundToInt()
        val likes = (views * rnd.nextDouble(0.01, 0.09)).roundToInt()
        val replies = (likes * rnd.nextDouble(0.03, 0.25)).roundToInt()
        val reposts = (likes * rnd.nextDouble(0.02, 0.18)).roundToInt()
        return intArrayOf(views, likes, replies, reposts)
    }
}
