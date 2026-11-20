package ai.silksocial.app.sim

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** Weights of interest signals; weights decay with a half-life so the profile adapts. */
object InterestModel {
    const val W_OWN_HASHTAG = 3f
    const val W_OWN_TOPIC = 2.5f
    const val W_BIO = 2f
    const val W_REPLY = 2f
    const val W_LIKE = 1.5f
    const val W_REPOST = 1.8f
    const val W_FOLLOW = 2f
    private const val HALF_LIFE_MS = 3L * 24 * 3600 * 1000

    fun decayed(weight: Float, updatedAt: Long, now: Long): Float {
        val dt = (now - updatedAt).coerceAtLeast(0)
        return (weight * exp(-ln(2.0) * dt / HALF_LIFE_MS)).toFloat()
    }

    /** Merge [tags] with [delta] into existing weights (already decayed to now). */
    fun merge(existing: Map<String, Float>, tags: Collection<String>, delta: Float): Map<String, Float> {
        val out = existing.toMutableMap()
        tags.map { it.lowercase().trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct().forEach { t ->
            out[t] = ((out[t] ?: 0f) + delta).coerceAtMost(50f)
        }
        return out
    }

    fun cosine(a: Map<String, Float>, b: Map<String, Float>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var dot = 0.0
        a.forEach { (k, v) -> b[k]?.let { dot += v * it } }
        val na = sqrt(a.values.sumOf { (it * it).toDouble() })
        val nb = sqrt(b.values.sumOf { (it * it).toDouble() })
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (na * nb)).toFloat()
    }
}

data class RankInput(
    val id: String,
    val authorId: String,
    val tags: List<String>,
    val ageMs: Long,
    val engagement: Int,
    val followedAuthor: Boolean,
)

object FeedRanker {
    fun recencyDecay(ageMs: Long): Double {
        val hours = ageMs / 3_600_000.0
        return 1.0 / Math.pow(1.0 + hours / 2.0, 1.2)
    }

    /**
     * Orders candidates: recency x engagement x personal relevance, with a penalty for
     * consecutive posts by the same author.
     */
    fun rank(items: List<RankInput>, interests: Map<String, Float>, personalization: Float): List<String> {
        val scored = items.map { item ->
            val vec = item.tags.associate { it.lowercase() to 1f }
            val rel = InterestModel.cosine(vec, interests)
            val score = recencyDecay(item.ageMs) *
                ln(2.0 + item.engagement) *
                (1.0 + personalization * 2.0 * rel) *
                (if (item.followedAuthor) 1.6 else 1.0)
            item to score
        }.sortedByDescending { it.second }.toMutableList()
        val result = mutableListOf<String>()
        val recentAuthors = ArrayDeque<String>()
        while (scored.isNotEmpty()) {
            val idx = scored.indexOfFirst { it.first.authorId !in recentAuthors }.let { if (it < 0) 0 else it }
            val (item, _) = scored.removeAt(idx)
            result += item.id
            recentAuthors.addLast(item.authorId)
            if (recentAuthors.size > 3) recentAuthors.removeFirst()
        }
        return result
    }
}
