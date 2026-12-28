package com.purveyor.ops.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PurveyorPullToRefreshTest {

    @Test
    fun radialPulseRefreshingWaveMatches1SecondStaggeredSvgKeyframes() {
        assertEquals(8, RadialPulseDotMath.DOT_COUNT)
        assertEquals(1000, RadialPulseDotMath.ANIMATION_DURATION_MS)

        // Dot 0 starts at r=0 at t=0, peaks at r=1.0 (SVG r=2) at t=1/3, returns to 0 at t=2/3 and rests to t=1.0
        assertEquals(0f, RadialPulseDotMath.refreshingDotScale(0, 0f), 0.001f)
        assertEquals(1f, RadialPulseDotMath.refreshingDotScale(0, 1f / 3f), 0.001f)
        assertEquals(0f, RadialPulseDotMath.refreshingDotScale(0, 2f / 3f), 0.001f)
        assertEquals(0f, RadialPulseDotMath.refreshingDotScale(0, 0.9f), 0.001f)

        // Dot 4 is staggered by 0.5s (4 * 0.125s), so its peak occurs at t = 0.5 + 1/3 = 5/6
        assertEquals(0f, RadialPulseDotMath.refreshingDotScale(4, 0.5f), 0.001f)
        assertEquals(1f, RadialPulseDotMath.refreshingDotScale(4, 0.5f + 1f / 3f), 0.001f)
        assertEquals(0f, RadialPulseDotMath.refreshingDotScale(4, 0.25f), 0.001f)
    }

    @Test
    fun pullDrivenDotScaleBloomsSequentiallyWithFingerProgress() {
        // At 0% pull, all dots are hidden
        for (i in 0 until RadialPulseDotMath.DOT_COUNT) {
            assertEquals(0f, RadialPulseDotMath.pullDrivenDotScale(i, 0f), 0.001f)
        }

        // At 35% pull, early dots are blooming while late dots remain smaller or hidden
        val dot0 = RadialPulseDotMath.pullDrivenDotScale(0, 0.35f)
        val dot7 = RadialPulseDotMath.pullDrivenDotScale(7, 0.35f)
        assertTrue(dot0 > 0.8f, "Lead dot should be nearly full at 35% pull (was $dot0)")
        assertEquals(0f, dot7, 0.001f, "Trailing dot should not have bloomed yet at 35% pull")

        // At 100% pull (threshold reached), every dot is fully bloomed
        for (i in 0 until RadialPulseDotMath.DOT_COUNT) {
            assertEquals(1f, RadialPulseDotMath.pullDrivenDotScale(i, 1f), 0.001f)
        }
    }

    @Test
    fun rubberBandOffsetStretchesPastThresholdWithDiminishingReturns() {
        assertEquals(0f, RubberBandSyncMath.rubberBandOffsetDp(0f), 0.001f)
        assertEquals(0f, RubberBandSyncMath.rubberBandOffsetDp(-0.5f), 0.001f)

        // Exact threshold match at distanceFraction = 1.0
        val atThreshold = RubberBandSyncMath.rubberBandOffsetDp(1f)
        assertEquals(RubberBandSyncMath.DEFAULT_THRESHOLD_DP, atThreshold, 0.01f)

        // Past the edge (1.5x and 2.5x) stretches further but asymptotically below maxStretchDp
        val at150 = RubberBandSyncMath.rubberBandOffsetDp(1.5f)
        val at250 = RubberBandSyncMath.rubberBandOffsetDp(2.5f)
        assertTrue(at150 > atThreshold, "Past-edge pull should displace further than threshold ($at150 > $atThreshold)")
        assertTrue(at250 > at150, "Deeper pull should continue stretching monotonically ($at250 > $at150)")
        assertTrue(
            at250 < RubberBandSyncMath.DEFAULT_MAX_STRETCH_DP,
            "Rubber-band curve should stay bounded below max stretch ($at250)",
        )

        // Slope past edge is stiffer than slope before threshold (diminishing returns)
        val gainFirstHalf = RubberBandSyncMath.rubberBandOffsetDp(0.5f) - RubberBandSyncMath.rubberBandOffsetDp(0f)
        val gainPastEdge = RubberBandSyncMath.rubberBandOffsetDp(1.5f) - atThreshold
        assertTrue(gainPastEdge < gainFirstHalf, "Tension past threshold should resist more than initial drag")
    }

    @Test
    fun elasticPillScaleAppliesVolumePreservingStretchPastEdge() {
        val half = RubberBandSyncMath.elasticPillScale(0.5f, isRefreshing = false)
        assertEquals(half.scaleX, half.scaleY, 0.001f)
        assertTrue(half.scaleX in 0.72f..1f)

        // Pulling past 1.0 stretches vertically and narrows slightly horizontally
        val over = RubberBandSyncMath.elasticPillScale(1.6f, isRefreshing = false)
        assertTrue(over.scaleY > 1f, "Past-edge pull should elongate pill vertically (was ${over.scaleY})")
        assertTrue(over.scaleX < 1f, "Past-edge pull should narrow pill slightly horizontally (was ${over.scaleX})")

        // While actively refreshing, pill rests cleanly at 1:1 scale
        val refreshing = RubberBandSyncMath.elasticPillScale(1.6f, isRefreshing = true)
        assertEquals(1f, refreshing.scaleX, 0.001f)
        assertEquals(1f, refreshing.scaleY, 0.001f)
    }
}
