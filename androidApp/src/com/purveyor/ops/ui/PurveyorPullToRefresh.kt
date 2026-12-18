package com.purveyor.ops.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    val dragRotationDeg = if (isRefreshing) 0f else clampedPull * 45f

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
 * Material 3 [PullToRefreshBox] wrapper using [rememberPullToRefreshState] and the custom
 * finger-driven + 1-second radial pulsing SVG indicator.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurveyorPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    state: PullToRefreshState = rememberPullToRefreshState(),
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = PullToRefreshDefaults.indicatorContainerColor,
    indicatorShape: Shape = PullToRefreshDefaults.indicatorShape,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
        state = state,
        contentAlignment = contentAlignment,
        indicator = {
            PurveyorPullToRefreshIndicator(
                state = state,
                isRefreshing = isRefreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = containerColor,
                indicatorColor = indicatorColor,
                shape = indicatorShape,
            )
        },
        content = content,
    )
}

/**
 * Material 3 indicator container built on [PullToRefreshDefaults.IndicatorBox] that maps
 * [PullToRefreshState.distanceFraction] (`0f..1f`) into our custom [RadialPulseRefreshSpinner].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurveyorPullToRefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
    containerColor: Color = PullToRefreshDefaults.indicatorContainerColor,
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
    shape: Shape = PullToRefreshDefaults.indicatorShape,
    maxDistance: Dp = PullToRefreshDefaults.IndicatorMaxDistance,
) {
    PullToRefreshDefaults.IndicatorBox(
        state = state,
        isRefreshing = isRefreshing,
        modifier = modifier,
        maxDistance = maxDistance,
        shape = shape,
        containerColor = containerColor,
    ) {
        RadialPulseRefreshSpinner(
            isRefreshing = isRefreshing,
            pullProgress = state.distanceFraction.coerceIn(0f, 1f),
            color = indicatorColor,
            size = 24.dp,
        )
    }
}

@Preview(name = "Pull-to-Refresh Motion States")
@Composable
fun PurveyorPullToRefreshStatesPreview() {
    MaterialTheme {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val samples = listOf(
                Triple("Pull 30%", false, 0.30f),
                Triple("Pull 65%", false, 0.65f),
                Triple("Pull 100%", false, 1.00f),
                Triple("1s Pulse", true, 1.00f),
            )
            samples.forEach { sample ->
                val label = sample.first
                val refreshing = sample.second
                val progress = sample.third
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shadowElevation = 3.dp,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            RadialPulseRefreshSpinner(
                                isRefreshing = refreshing,
                                pullProgress = progress,
                                color = MaterialTheme.colorScheme.primary,
                                size = 24.dp,
                            )
                        }
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
