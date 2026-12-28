package com.purveyor.ops.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Exact math for the 8-dot 1-second radial pulsing SVG spinner:
 * - ViewBox: 24 × 24, center (12, 12), orbit radius 10 (dot center at (12, 2) rotated by 45° × i).
 * - Period: 1000 ms, staggered by 125 ms (0.125s) per dot.
 * - Keyframes: `values="0;2;0;0"` across 3 equal segments with `keySplines="0.2 0.2 0.4 0.8"`.
 */
object RadialPulseDotMath {
    const val DOT_COUNT: Int = 8
    const val ANIMATION_DURATION_MS: Int = 1000
    const val VIEWBOX_SIZE: Float = 24f
    const val ORBIT_RADIUS_VIEWBOX: Float = 10f
    const val MAX_DOT_RADIUS_VIEWBOX: Float = 2f

    private val svgSplineEasing = CubicBezierEasing(0.2f, 0.2f, 0.4f, 0.8f)

    /**
     * Computes normalized dot radius (`0f..1f`, corresponding to SVG `r` in `0..2`) for dot [dotIndex]
     * at normalized cycle phase [cyclePhase] (`0f..1f` over 1 second).
     */
    fun refreshingDotScale(dotIndex: Int, cyclePhase: Float): Float {
        val stagger = (dotIndex % DOT_COUNT) / DOT_COUNT.toFloat()
        val shifted = ((cyclePhase - stagger) % 1f + 1f) % 1f
        val oneThird = 1f / 3f
        val twoThirds = 2f / 3f
        return when {
            shifted < oneThird -> svgSplineEasing.transform(shifted * 3f)
            shifted < twoThirds -> 1f - svgSplineEasing.transform((shifted - oneThird) * 3f)
            else -> 0f
        }.coerceIn(0f, 1f)
    }

    /**
     * Computes normalized dot radius (`0f..1f`) driven directly by pull-to-refresh finger progress
     * [pullProgress] (`0f..1f`). Dots bloom sequentially clockwise as the user pulls from 0% to 100%,
     * creating tactile finger-tethered motion before releasing into the 1-second infinite pulse wave.
     */
    fun pullDrivenDotScale(dotIndex: Int, pullProgress: Float): Float {
        val p = pullProgress.coerceIn(0f, 1f)
        if (p <= 0.02f) return 0f
        val slotStart = (dotIndex % DOT_COUNT) * 0.085f
        val slotSpan = 0.32f
        val local = ((p - slotStart) / slotSpan).coerceIn(0f, 1f)
        return svgSplineEasing.transform(local).coerceIn(0f, 1f)
    }

    /**
     * Computes dot angle in degrees matching SVG `rotate(45 * i, 12, 12)` starting at 12 o'clock (-90°).
     */
    fun dotAngleRadians(dotIndex: Int): Double {
        val deg = -90.0 + (dotIndex % DOT_COUNT) * 45.0
        return deg * (PI / 180.0)
    }
}

/**
 * Non-linear rubber-band elasticity math for pulling content past the top edge to trigger sync.
 *
 * Uses a smooth hyperbolic resistance curve `M * (1 - 1 / (1 + k * d))` where `k = threshold / (M - threshold)`:
 * - At `distanceFraction = 0.0` → `0.dp`
 * - At `distanceFraction = 1.0` (sync trigger threshold) → `thresholdDp` (`80.dp`)
 * - For `distanceFraction > 1.0` (past the edge) → stretches asymptotically toward `maxStretchDp`
 *   with progressively firmer rubber-band tension.
 */
object RubberBandSyncMath {
    const val DEFAULT_THRESHOLD_DP: Float = 80f
    const val DEFAULT_MAX_STRETCH_DP: Float = 148f
    const val REFRESH_RESTING_OFFSET_DP: Float = 68f

    /**
     * Computes the rubber-band content displacement in dp for a given [distanceFraction] (`>= 0f`).
     */
    fun rubberBandOffsetDp(
        distanceFraction: Float,
        thresholdDp: Float = DEFAULT_THRESHOLD_DP,
        maxStretchDp: Float = DEFAULT_MAX_STRETCH_DP,
    ): Float {
        if (distanceFraction <= 0f) return 0f
        val safeMax = maxStretchDp.coerceAtLeast(thresholdDp + 1f)
        val k = thresholdDp / (safeMax - thresholdDp)
        return safeMax * (1f - 1f / (1f + k * distanceFraction))
    }

    data class ElasticPillScale(
        val scaleX: Float,
        val scaleY: Float,
    )

    /**
     * Computes volume-preserving `(scaleX, scaleY)` squash-and-stretch factors for the sync pill
     * as the user pulls into and past the edge (`distanceFraction > 1f`).
     */
    fun elasticPillScale(
        distanceFraction: Float,
        isRefreshing: Boolean,
    ): ElasticPillScale {
        if (isRefreshing) return ElasticPillScale(1f, 1f)
        val d = distanceFraction.coerceAtLeast(0f)
        if (d <= 1f) {
            val baseScale = 0.72f + (0.28f * d)
            return ElasticPillScale(baseScale, baseScale)
        }
        val overshoot = (d - 1f).coerceIn(0f, 1.2f)
        val scaleY = 1f + (overshoot * 0.13f)
        val scaleX = 1f - (overshoot * 0.055f)
        return ElasticPillScale(scaleX, scaleY)
    }

    /**
     * Computes indicator visibility alpha (`0f..1f`) from [distanceFraction] and [isRefreshing].
     */
    fun indicatorAlpha(distanceFraction: Float, isRefreshing: Boolean): Float {
        if (isRefreshing) return 1f
        return (distanceFraction / 0.35f).coerceIn(0f, 1f)
    }
}

/**
 * Pure Jetpack Compose rendering of the 8-dot 1-second radial pulsing SVG indicator.
 *
 * - When [isRefreshing] is `true`, runs the exact 1000ms staggered cubic-bezier (`0.2, 0.2, 0.4, 0.8`)
 *   radial pulse loop (`values="0;2;0;0"`).
 * - When [isRefreshing] is `false`, binds each dot's bloom and subtle ring rotation directly to
 *   normalized [pullProgress] (`0f..1f`) so motion stays tethered to the user's finger.
 */
@Composable
fun RadialPulseRefreshSpinner(
    isRefreshing: Boolean,
    pullProgress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 24.dp,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "purveyor_radial_pulse")
    val animatedPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = RadialPulseDotMath.ANIMATION_DURATION_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "purveyor_radial_pulse_phase",
    )

    val clampedPull = pullProgress.coerceIn(0f, 1f)
    val overshootPull = (pullProgress - 1f).coerceAtLeast(0f)
    val dragRotationDeg = if (isRefreshing) 0f else (clampedPull * 45f) + (overshootPull * 35f)

    Canvas(modifier = modifier.size(size)) {
        val scale = this.size.minDimension / RadialPulseDotMath.VIEWBOX_SIZE
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val orbitRadius = RadialPulseDotMath.ORBIT_RADIUS_VIEWBOX * scale
        val maxDotRadius = RadialPulseDotMath.MAX_DOT_RADIUS_VIEWBOX * scale

        rotate(degrees = dragRotationDeg, pivot = center) {
            for (i in 0 until RadialPulseDotMath.DOT_COUNT) {
                val dotFactor = if (isRefreshing) {
                    RadialPulseDotMath.refreshingDotScale(dotIndex = i, cyclePhase = animatedPhase)
                } else {
                    RadialPulseDotMath.pullDrivenDotScale(dotIndex = i, pullProgress = clampedPull)
                }
                if (dotFactor > 0.01f) {
                    val angleRad = RadialPulseDotMath.dotAngleRadians(i)
                    val cx = center.x + (orbitRadius * cos(angleRad)).toFloat()
                    val cy = center.y + (orbitRadius * sin(angleRad)).toFloat()
                    val dotAlpha = if (isRefreshing) {
                        0.35f + 0.65f * dotFactor
                    } else {
                        (0.25f + 0.75f * dotFactor) * clampedPull.coerceIn(0.2f, 1f)
                    }
                    drawCircle(
                        color = color.copy(alpha = dotAlpha),
                        radius = maxDotRadius * dotFactor,
                        center = Offset(cx, cy),
                    )
                }
            }
        }
    }
}

/**
 * Rubber-band pull-to-sync container built on Material 3 [Modifier.pullToRefresh].
 *
 * Pulling past the top edge smoothly displaces the screen content downward along a non-linear
 * rubber-band curve, bows an elastic top arch, stretches the sync pill with tactile haptic detent
 * at threshold (`distanceFraction >= 1f`), and springs back with damped bounce on release or
 * sync completion.
 */
@Composable
fun PurveyorPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    state: PullToRefreshState = rememberPullToRefreshState(),
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = PurveyorBrandColors.Canvas,
    indicatorShape: Shape = PurveyorStandardShape,
    contentAlignment: Alignment = Alignment.TopStart,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val hapticFeedback = LocalHapticFeedback.current
    val refreshRestingOffsetPx = with(density) { RubberBandSyncMath.REFRESH_RESTING_OFFSET_DP.dp.toPx() }
    val contentOffsetPx = remember { Animatable(0f) }

    val isActivelyDragging by remember(state, isRefreshing) {
        derivedStateOf { !isRefreshing && !state.isAnimating && (state.distanceFraction > 0f) }
    }

    var thresholdHapticTriggered by remember { mutableStateOf(false) }

    LaunchedEffect(isRefreshing, isActivelyDragging) {
        when {
            isRefreshing -> {
                thresholdHapticTriggered = false
                contentOffsetPx.animateTo(
                    targetValue = refreshRestingOffsetPx,
                    animationSpec = spring(
                        dampingRatio = 0.54f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }

            isActivelyDragging -> {
                snapshotFlow { state.distanceFraction }.collect { fraction ->
                    if ((fraction >= 1f) && !thresholdHapticTriggered) {
                        thresholdHapticTriggered = true
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } else if (fraction < 0.85f) {
                        thresholdHapticTriggered = false
                    }
                    val rubberBandDp = RubberBandSyncMath.rubberBandOffsetDp(fraction)
                    val targetPx = with(density) { rubberBandDp.dp.toPx() }
                    contentOffsetPx.snapTo(targetPx)
                }
            }

            else -> {
                thresholdHapticTriggered = false
                if (contentOffsetPx.value > 0.5f) {
                    contentOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = 0.72f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                } else {
                    contentOffsetPx.snapTo(0f)
                }
            }
        }
    }

    val currentOffsetPx = contentOffsetPx.value.coerceAtLeast(0f)

    Box(
        modifier = modifier
            .clipToBounds()
            .pullToRefresh(
                isRefreshing = isRefreshing,
                state = state,
                enabled = enabled,
                threshold = PullToRefreshDefaults.PositionalThreshold,
                onRefresh = onRefresh,
            ),
        contentAlignment = contentAlignment,
    ) {
        // Elastic rubber-band arch + sync pill revealed above the pulled-down content
        if ((currentOffsetPx > 0.5f) || isRefreshing) {
            RubberBandSyncHeader(
                offsetPx = currentOffsetPx,
                distanceFraction = state.distanceFraction,
                isRefreshing = isRefreshing,
                indicatorColor = indicatorColor,
                containerColor = containerColor,
                shape = indicatorShape,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
            )
        }

        // Screen content translated smoothly downward past the top edge
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = currentOffsetPx
                },
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}

@Composable
private fun RubberBandSyncHeader(
    offsetPx: Float,
    distanceFraction: Float,
    isRefreshing: Boolean,
    indicatorColor: Color,
    containerColor: Color,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val headerHeightDp = with(density) { offsetPx.toDp() }
    val pastThreshold = isRefreshing || (distanceFraction >= 1f)
    val pillScale = RubberBandSyncMath.elasticPillScale(
        distanceFraction = distanceFraction,
        isRefreshing = isRefreshing,
    )
    val effectiveAlpha = if (isRefreshing) {
        (offsetPx / with(density) { 28.dp.toPx() }).coerceIn(0f, 1f)
    } else {
        RubberBandSyncMath.indicatorAlpha(distanceFraction = distanceFraction, isRefreshing = false)
    }

    val statusLabel = when {
        isRefreshing -> "Syncing…"
        distanceFraction >= 1f -> "Release to sync"
        else -> "Pull to sync"
    }
    val borderColor = if (pastThreshold) {
        indicatorColor.copy(alpha = 0.55f)
    } else {
        PurveyorBrandColors.NeutralBorder
    }
    val labelColor = if (pastThreshold) indicatorColor else PurveyorBrandColors.Charcoal

    Box(
        modifier = modifier.height(headerHeightDp),
        contentAlignment = Alignment.Center,
    ) {
        // Elastic membrane arch bowing downward as the user stretches past the top edge
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (h > 1f) {
                val edgeBase = (h * 0.28f).coerceAtMost(h)
                val bowPeak = h.coerceAtLeast(edgeBase)
                val archPath = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w, 0f)
                    lineTo(w, edgeBase)
                    quadraticTo(w * 0.5f, bowPeak * 1.12f, 0f, edgeBase)
                    close()
                }
                val tintAlpha = if (pastThreshold) 0.14f else 0.08f
                drawPath(
                    path = archPath,
                    color = indicatorColor.copy(alpha = tintAlpha * effectiveAlpha),
                )
            }
        }

        // Rubber-band sync pill with radial pulse spinner
        Surface(
            modifier = Modifier.graphicsLayer {
                alpha = effectiveAlpha
                scaleX = pillScale.scaleX
                scaleY = pillScale.scaleY
            },
            shape = shape,
            color = containerColor,
            shadowElevation = if (pastThreshold) 4.dp else 2.dp,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadialPulseRefreshSpinner(
                    isRefreshing = isRefreshing,
                    pullProgress = distanceFraction.coerceAtLeast(0f),
                    color = indicatorColor,
                    size = 20.dp,
                )
                Text(
                    text = statusLabel,
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = labelColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Preview(name = "Rubber-Band Pull-to-Sync States", showBackground = true)
@Composable
fun PurveyorPullToRefreshStatesPreview() {
    PurveyorTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val samples = listOf(
                Triple("Pull 45%", false, 0.45f),
                Triple("Threshold 100%", false, 1.00f),
                Triple("Rubber-band 165%", false, 1.65f),
                Triple("Syncing (1s Pulse)", true, 1.00f),
            )
            samples.forEach { sample ->
                val caption = sample.first
                val refreshing = sample.second
                val fraction = sample.third
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val previewOffsetDp = if (refreshing) {
                        RubberBandSyncMath.REFRESH_RESTING_OFFSET_DP
                    } else {
                        RubberBandSyncMath.rubberBandOffsetDp(fraction)
                    }
                    val density = LocalDensity.current
                    Surface(
                        shape = PurveyorStandardShape,
                        color = PurveyorBrandColors.SurfaceTint,
                        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RubberBandSyncHeader(
                            offsetPx = with(density) { previewOffsetDp.dp.toPx() },
                            distanceFraction = fraction,
                            isRefreshing = refreshing,
                            indicatorColor = PurveyorBrandColors.Cyan,
                            containerColor = PurveyorBrandColors.Canvas,
                            shape = PurveyorStandardShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
