package ai.silksocial.app

import ai.silksocial.app.sim.Curve
import ai.silksocial.app.sim.EngagementPlanner
import ai.silksocial.app.sim.PostSignals
import ai.silksocial.app.sim.ReachSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EngagementPlannerTest {
    @Test
    fun curvesAreMonotonicFromZeroToOne() {
        for (curve in listOf(Curve.FAST_DECAY, Curve.SLOW_BURN)) {
            assertEquals(0.0, EngagementPlanner.progress(curve, 0, 1000), 1e-6)
            assertEquals(1.0, EngagementPlanner.progress(curve, 1000, 1000), 1e-6)
            var prev = 0.0
            for (t in 1..1000 step 25) {
                val p = EngagementPlanner.progress(curve, t.toLong(), 1000)
                assertTrue("non-monotonic at $t: $p < $prev", p >= prev - 1e-9)
                prev = p
            }
        }
    }

    @Test
    fun fastDecayFrontLoadsMoreThanSlowBurn() {
        val fastEarly = EngagementPlanner.progress(Curve.FAST_DECAY, 200, 1000)
        val slowEarly = EngagementPlanner.progress(Curve.SLOW_BURN, 200, 1000)
        assertTrue("expected fastEarly ($fastEarly) > slowEarly ($slowEarly)", fastEarly > slowEarly)
    }

    @Test
    fun incrementalDeliveryMatchesTargetExactly() {
        for (curve in listOf(Curve.FAST_DECAY, Curve.SLOW_BURN)) {
            val target = 437
            var given = 0
            for (t in 0..300_000 step 7_000) {
                val p = EngagementPlanner.progress(curve, t.toLong(), 300_000)
                val delta = EngagementPlanner.due(target, given, p)
                assertTrue(delta >= 0)
                given += delta
            }
            given += EngagementPlanner.due(target, given, EngagementPlanner.progress(curve, 300_000, 300_000))
            assertEquals(target, given)
        }
    }

    @Test
    fun controversyIncreasesReplyRatioAndRespectsAiCap() {
        val settings = ReachSettings(popularity = 2f, viralChance = 0f, durationMs = 300_000, maxAiReplies = 12)
        val calm = PostSignals(listOf("tech"), listOf("kotlin"), virality = 7f, controversy = 1f, hasImage = false, hasPoll = false)
        val spicy = PostSignals(listOf("tech"), listOf("kotlin"), virality = 7f, controversy = 9f, hasImage = false, hasPoll = false)
        var calmRatio = 0.0
        var spicyRatio = 0.0
        val trials = 100
        for (i in 0 until trials) {
            val r1 = EngagementPlanner.plan(calm, 500, 0.5f, 1.2f, settings, Random(i))
            val r2 = EngagementPlanner.plan(spicy, 500, 0.5f, 1.2f, settings, Random(i))
            assertTrue(r1.aiReplies <= 12)
            assertTrue(r2.aiReplies <= 12)
            if (r1.likes > 0) calmRatio += r1.replies.toDouble() / r1.likes
            if (r2.likes > 0) spicyRatio += r2.replies.toDouble() / r2.likes
        }
        assertTrue("expected spicyRatio ($spicyRatio) > calmRatio ($calmRatio)", spicyRatio > calmRatio)
    }

    @Test
    fun relevanceAndTrendBoostScaleAudience() {
        val trend = EngagementPlanner.trendBoost(listOf("ai", "news"), listOf("ai", "crypto"))
        val plain = EngagementPlanner.trendBoost(emptyList(), listOf("ai", "crypto"))
        assertTrue(trend > plain)
    }
}
