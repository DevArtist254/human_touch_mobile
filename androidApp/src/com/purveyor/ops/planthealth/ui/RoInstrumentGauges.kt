package com.purveyor.ops.planthealth.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Config specs mirrored directly from `animation assets/` JSON manifests:
 * - `pressure_gauges/10_bar/config/gauge.json` & `pressure_gauges/20_bar/config/gauge.json`
 * - `flow_meters/{1,2,5,10,14,20,30}_gpm/config/meter.json`
 * - `chemical_tank/config/tank.json`
 * - `ro_controller/asset_manifest.json`
 */
object RoInstrumentSpecs {
    const val LPH_PER_GPM: Double = 227.1247

    data class PressureGaugeSpec(
        val minBar: Float,
        val maxBar: Float,
        val majorStep: Int,
        val minorTicksPerMajor: Int,
        val startAngleDeg: Float = -135f,
        val endAngleDeg: Float = 135f,
        val unit: String = "bar",
    )

    val GAUGE_10_BAR = PressureGaugeSpec(
        minBar = 0f,
        maxBar = 10f,
        majorStep = 1,
        minorTicksPerMajor = 5,
    )

    val GAUGE_20_BAR = PressureGaugeSpec(
        minBar = 0f,
        maxBar = 20f,
        majorStep = 1,
        minorTicksPerMajor = 5,
    )

    data class FlowMeterSpec(
        val capacityGpm: Float,
        val stepGpm: Float,
        val viewBoxWidth: Float = 240f,
        val viewBoxHeight: Float = 520f,
        val floatReferenceY: Float = 440f,
        val floatTopY: Float = 90f,
    ) {
        val label: String get() = "${capacityGpm.roundToInt()} GPM"
        val travelY: Float get() = floatReferenceY - floatTopY
    }

    val FLOW_5_GPM = FlowMeterSpec(capacityGpm = 5f, stepGpm = 0.5f)
    val FLOW_10_GPM = FlowMeterSpec(capacityGpm = 10f, stepGpm = 1f)
    val FLOW_20_GPM = FlowMeterSpec(capacityGpm = 20f, stepGpm = 2f)

    fun flowSpecForRatedLph(ratedLph: Double): FlowMeterSpec {
        val ratedGpm = ratedLph / LPH_PER_GPM
        return when {
            ratedGpm <= 5.2 -> FLOW_5_GPM
            ratedGpm <= 10.5 -> FLOW_10_GPM
            else -> FLOW_20_GPM
        }
    }

    object ChemicalTank {
        const val VIEW_BOX_W = 300f
        const val VIEW_BOX_H = 400f
        const val LIQUID_BOTTOM_Y = 350f
        const val LIQUID_TRAVEL = 270f
        const val DEFAULT_CAPACITY_LITERS = 50.0
    }
}

object InstrumentPalette {
    val TealHero = Color(0xFF14B5C4)
    val TealDark = Color(0xFF0B5E8A)
    val SliderTrackBorder = Color(0xFF454D58)
    val SliderFill = Color(0xFF14B5C4)
    val SliderFillGreen = Color(0xFF6EC934)
    val GaugeBezel = Color(0xFF5A6370)
    val GaugeBezelStroke = Color(0xFF262A30)
    val GaugeFace = Color(0xFFF7F8FA)
    val GaugeInnerStroke = Color(0xFFD5DCE4)
    val GaugeInk = Color(0xFF1A1E24)
    val GaugeNeedle = Color(0xFFB81122)
    val GaugeHub = Color(0xFF262A30)
    val RotameterBody = Color(0xFFDEF7FA)
    val RotameterTube = Color(0xFFC2EFF5)
    val RotameterCap = Color(0xFF262A30)
    val ControllerFrame = Color(0xFF262A30)
    val ControllerBorder = Color(0xFF8A94A0)
    val ControllerLcdRed = Color(0xFFE03142)
    val ControllerDigitDark = Color(0xFF8E0C19)
    val ControllerDigitGhost = Color(0xFFCF2B3B)
    val LedGreen = Color(0xFF6EC934)
    val LedRed = Color(0xFFB81122)
    val LedOff = Color(0xFFDCE7EE)
    val TankLiquidHealthy = Color(0xFF86D952)
    val TankLiquidLow = Color(0xFFF59E0B)
    val TankLiquidCritical = Color(0xFFB81122)
    val TankFaultBanner = Color(0xFF8E0C19)
    val ActionGreen = Color(0xFF1D6B39)
    val ActionAmber = Color(0xFFD97706)
    val ActionRed = Color(0xFFB81122)
}

/**
 * Animated analog pressure gauge matching `animation assets/pressure_gauges/{10_bar,20_bar}`.
 * Uses spring needle physics (`-135°..+135°`) and crisp un-wrapped radial numbers.
 */
@Composable
fun RoPressureGauge(
    valueBar: Float,
    spec: RoInstrumentSpecs.PressureGaugeSpec,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
    isNoData: Boolean = false,
    isDamaged: Boolean = false,
) {
    val clamped = valueBar.coerceIn(spec.minBar, spec.maxBar)
    val fraction = if (spec.maxBar > spec.minBar) {
        (clamped - spec.minBar) / (spec.maxBar - spec.minBar)
    } else {
        0f
    }
    val targetAngle = spec.startAngleDeg + fraction * (spec.endAngleDeg - spec.startAngleDeg)
    val animatedAngle by animateFloatAsState(
        targetValue = if (isNoData) spec.startAngleDeg else targetAngle,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "pressure_gauge_needle",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val scale = this.size.minDimension / 400f
            val center = Offset(this.size.width / 2f, this.size.height / 2f)

            // Outer metallic bezel & face matching base/gauge.svg
            drawCircle(
                color = InstrumentPalette.GaugeBezel,
                radius = 192f * scale,
                center = center,
            )
            drawCircle(
                color = InstrumentPalette.GaugeBezelStroke,
                radius = 192f * scale,
                center = center,
                style = Stroke(width = 5f * scale),
            )
            drawCircle(
                color = InstrumentPalette.GaugeFace,
                radius = 177f * scale,
                center = center,
            )
            drawCircle(
                color = InstrumentPalette.GaugeInnerStroke,
                radius = 177f * scale,
                center = center,
                style = Stroke(width = 5f * scale),
            )

            // Radial major & minor ticks (-135° to +135° where 0° = 12 o'clock)
            val totalMajors = ((spec.maxBar - spec.minBar) / spec.majorStep).roundToInt().coerceAtLeast(1)
            val totalSteps = totalMajors * spec.minorTicksPerMajor
            val sweepDeg = spec.endAngleDeg - spec.startAngleDeg

            val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = InstrumentPalette.GaugeInk.toArgb()
                textAlign = Paint.Align.CENTER
                textSize = (if (spec.maxBar > 12f) 17f else 22f) * scale
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = InstrumentPalette.GaugeInk.toArgb()
                textAlign = Paint.Align.CENTER
                textSize = 23f * scale
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }

            for (step in 0..totalSteps) {
                val isMajor = step % spec.minorTicksPerMajor == 0
                val degFromTop = spec.startAngleDeg + (step.toFloat() / totalSteps.toFloat()) * sweepDeg
                val rad = ((degFromTop - 90f) * PI / 180.0)
                val cosA = cos(rad).toFloat()
                val sinA = sin(rad).toFloat()

                val outerR = 164f * scale
                val innerR = (if (isMajor) 144f else 155f) * scale
                drawLine(
                    color = InstrumentPalette.GaugeInk,
                    start = Offset(center.x + outerR * cosA, center.y + outerR * sinA),
                    end = Offset(center.x + innerR * cosA, center.y + innerR * sinA),
                    strokeWidth = (if (isMajor) 3.2f else 1.2f) * scale,
                    cap = StrokeCap.Round,
                )

                if (isMajor) {
                    val tickVal = spec.minBar.roundToInt() + (step / spec.minorTicksPerMajor) * spec.majorStep
                    val showLabel = if (spec.maxBar > 12f) tickVal % 2 == 0 else true
                    if (showLabel) {
                        val labelR = (if (spec.maxBar > 12f) 120f else 118f) * scale
                        val lx = center.x + labelR * cosA
                        val ly = center.y + labelR * sinA + (numberPaint.textSize * 0.36f)
                        drawContext.canvas.nativeCanvas.drawText(tickVal.toString(), lx, ly, numberPaint)
                    }
                }
            }

            // Crisp single-line "bar" unit label (fixes SVG "ba\nr" wrap)
            drawContext.canvas.nativeCanvas.drawText(
                spec.unit,
                center.x,
                center.y + 76f * scale,
                unitPaint,
            )

            // Animated red tapered needle matching layers/needle.svg
            if (!isNoData) {
                rotate(degrees = animatedAngle, pivot = center) {
                    val needlePath = Path().apply {
                        moveTo(center.x - 6f * scale, center.y + 24f * scale)
                        lineTo(center.x - 3f * scale, center.y - 135f * scale)
                        lineTo(center.x, center.y - 150f * scale)
                        lineTo(center.x + 3f * scale, center.y - 135f * scale)
                        lineTo(center.x + 6f * scale, center.y + 24f * scale)
                        close()
                    }
                    drawPath(path = needlePath, color = InstrumentPalette.GaugeNeedle)
                }
            }

            // Center hub cap
            drawCircle(
                color = InstrumentPalette.GaugeHub,
                radius = 13f * scale,
                center = center,
            )

            // Optional damaged crack lines (states/damaged_example.svg)
            if (isDamaged) {
                val crackPath = Path().apply {
                    moveTo(center.x - 95f * scale, center.y - 110f * scale)
                    lineTo(center.x - 18f * scale, center.y - 22f * scale)
                    lineTo(center.x + 42f * scale, center.y + 8f * scale)
                    lineTo(center.x + 115f * scale, center.y + 92f * scale)
                }
                drawPath(
                    path = crackPath,
                    color = InstrumentPalette.GaugeInk.copy(alpha = 0.55f),
                    style = Stroke(width = 2.5f * scale),
                )
            }
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = InstrumentPalette.GaugeInk,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Animated vertical rotameter flow meter matching `animation assets/flow_meters/{capacity}_gpm/`.
 * Translates metallic float smoothly from `floatReferenceY` (440) to `floatTopY` (90).
 */
@Composable
fun RoFlowRotameter(
    flowGpm: Float,
    spec: RoInstrumentSpecs.FlowMeterSpec,
    label: String,
    modifier: Modifier = Modifier,
    height: Dp = 205.dp,
) {
    val clampedGpm = flowGpm.coerceIn(0f, spec.capacityGpm)
    val isOverrange = flowGpm > spec.capacityGpm * 1.02f
    val animatedGpm by animateFloatAsState(
        targetValue = clampedGpm,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "rotameter_float",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "rotameter_bubbles")
    val bubblePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bubble_phase",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(
            modifier = Modifier
                .height(height)
                .aspectRatio(spec.viewBoxWidth / spec.viewBoxHeight),
        ) {
            val sx = size.width / spec.viewBoxWidth
            val sy = size.height / spec.viewBoxHeight
            val s = min(sx, sy)

            // Outer clear acrylic housing (base/meter.svg)
            drawRoundRect(
                color = if (isOverrange) Color(0xFFFEE2E2) else InstrumentPalette.RotameterBody.copy(alpha = 0.72f),
                topLeft = Offset(55f * sx, 36f * sy),
                size = Size(130f * sx, 448f * sy),
                cornerRadius = CornerRadius(12f * s, 12f * s),
            )
            drawRoundRect(
                color = if (isOverrange) InstrumentPalette.ActionRed else Color(0xFF52677A),
                topLeft = Offset(55f * sx, 36f * sy),
                size = Size(130f * sx, 448f * sy),
                cornerRadius = CornerRadius(12f * s, 12f * s),
                style = Stroke(width = 3f * s),
            )

            // Inner bore & tapered measuring tube
            drawRoundRect(
                color = InstrumentPalette.RotameterTube.copy(alpha = 0.45f),
                topLeft = Offset(83f * sx, 65f * sy),
                size = Size(74f * sx, 390f * sy),
                cornerRadius = CornerRadius(18f * s, 18f * s),
            )
            val taperedPath = Path().apply {
                moveTo(91f * sx, 75f * sy)
                lineTo(105f * sx, 445f * sy)
                lineTo(135f * sx, 445f * sy)
                lineTo(149f * sx, 75f * sy)
                close()
            }
            drawPath(taperedPath, color = Color.White.copy(alpha = 0.65f))
            drawPath(taperedPath, color = Color(0xFF94B7C9), style = Stroke(width = 1.5f * s))

            // Top & bottom dark fittings
            drawRoundRect(
                color = InstrumentPalette.RotameterCap,
                topLeft = Offset(80f * sx, 10f * sy),
                size = Size(80f * sx, 35f * sy),
                cornerRadius = CornerRadius(5f * s, 5f * s),
            )
            drawRoundRect(
                color = InstrumentPalette.RotameterCap,
                topLeft = Offset(80f * sx, 475f * sy),
                size = Size(80f * sx, 35f * sy),
                cornerRadius = CornerRadius(5f * s, 5f * s),
            )

            // Subtle rising water bubbles inside tube when flowing
            val floatY = spec.floatReferenceY - spec.travelY * (animatedGpm / spec.capacityGpm)
            if (animatedGpm > 0.05f) {
                for (i in 0..3) {
                    val phase = (bubblePhase + i * 0.25f) % 1f
                    val by = (440f - phase * (440f - floatY.coerceAtLeast(95f))) * sy
                    val bx = (114f + (i % 3 - 1) * 8f) * sx
                    drawCircle(
                        color = InstrumentPalette.TealHero.copy(alpha = 0.35f * (1f - phase)),
                        radius = 3.2f * s,
                        center = Offset(bx, by),
                    )
                }
            }

            // Scale ticks & labels
            val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = InstrumentPalette.GaugeInk.toArgb()
                textAlign = Paint.Align.LEFT
                textSize = 11.5f * s
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = InstrumentPalette.GaugeInk.toArgb()
                textAlign = Paint.Align.CENTER
                textSize = 13f * s
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            drawContext.canvas.nativeCanvas.drawText(spec.label, 120f * sx, 59f * sy, headerPaint)

            val stepCount = (spec.capacityGpm / spec.stepGpm).roundToInt().coerceAtLeast(1)
            for (i in 0..stepCount) {
                val valGpm = i * spec.stepGpm
                val ty = (spec.floatReferenceY - spec.travelY * (valGpm / spec.capacityGpm)) * sy
                drawLine(
                    color = InstrumentPalette.GaugeBezelStroke,
                    start = Offset(158f * sx, ty),
                    end = Offset(170f * sx, ty),
                    strokeWidth = 1.6f * s,
                )
                val text = if (valGpm % 1f == 0f) valGpm.roundToInt().toString() else String.format(Locale.US, "%.1f", valGpm)
                drawContext.canvas.nativeCanvas.drawText(text, 174f * sx, ty + 3.5f * s, tickPaint)
            }

            // Animated metallic float matching layers/float.svg
            val floatPath = Path().apply {
                moveTo(94f * sx, (floatY - 7f) * sy)
                lineTo(146f * sx, (floatY - 7f) * sy)
                lineTo(139f * sx, (floatY + 7f) * sy)
                lineTo(101f * sx, (floatY + 7f) * sy)
                close()
            }
            drawPath(floatPath, color = InstrumentPalette.GaugeBezel)
            drawPath(floatPath, color = InstrumentPalette.GaugeBezelStroke, style = Stroke(width = 2f * s))
            drawLine(
                color = Color(0xFFE2E8F0),
                start = Offset(99f * sx, (floatY - 4f) * sy),
                end = Offset(141f * sx, (floatY - 4f) * sy),
                strokeWidth = 2f * s,
            )
        }

        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = InstrumentPalette.GaugeInk,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Digital RO Conductivity Controller panel matching `animation assets/ro_controller/asset_manifest.json`
 * and Screens 5 & 6 (dark bezel, red 7-segment LED display, live status & HIGH alarm LEDs).
 */
@Composable
fun RoConductivityController(
    displayValue: String,
    caption: String,
    isHighAlarm: Boolean,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "ro_controller_led")
    val highLedAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "high_led_blink",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(212.dp),
        color = InstrumentPalette.ControllerFrame,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(3.dp, InstrumentPalette.ControllerBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Left LEDs: cm-1, HIGH
                Column(
                    verticalArrangement = Arrangement.spacedBy(26.dp),
                    modifier = Modifier.width(64.dp),
                ) {
                    ControllerLedRow(
                        label = "cm⁻¹",
                        ledColor = InstrumentPalette.LedOff,
                    )
                    ControllerLedRow(
                        label = "HIGH",
                        ledColor = if (isHighAlarm) {
                            InstrumentPalette.LedRed.copy(alpha = highLedAlpha)
                        } else {
                            InstrumentPalette.LedOff
                        },
                    )
                }

                // Glowing red 7-segment LCD screen
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(84.dp)
                        .padding(horizontal = 6.dp)
                        .background(InstrumentPalette.ControllerLcdRed)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    SevenSegmentDisplay(
                        text = displayValue.ifBlank { "---" },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Right LEDs: uS/cm (active green), ppm, °C
                Column(
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.width(74.dp),
                ) {
                    ControllerLedRow(label = "uS/cm", ledColor = InstrumentPalette.LedGreen)
                    ControllerLedRow(label = "ppm", ledColor = InstrumentPalette.LedOff)
                    ControllerLedRow(label = "°C", ledColor = InstrumentPalette.LedOff)
                }
            }

            Text(
                text = caption,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun ControllerLedRow(
    label: String,
    ledColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(11.dp)
                .clip(CircleShape)
                .background(ledColor),
        )
        Text(
            text = label,
            color = Color(0xFFE2E8F0),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SevenSegmentDisplay(
    text: String,
    modifier: Modifier = Modifier,
) {
    val sanitized = text.trim().take(6)
    Canvas(modifier = modifier) {
        val digitCount = sanitized.count { it != '.' }.coerceAtLeast(3)
        val dotCount = sanitized.count { it == '.' }
        val slotWidth = (size.width / (digitCount + dotCount * 0.35f)).coerceAtMost(size.height * 0.65f)
        val digitW = slotWidth * 0.78f
        val digitH = size.height * 0.86f
        val totalDrawWidth = digitCount * slotWidth + dotCount * (slotWidth * 0.32f)
        var cursorX = (size.width - totalDrawWidth).coerceAtLeast(0f)
        val topY = (size.height - digitH) / 2f

        sanitized.forEach { ch ->
            if (ch == '.') {
                val dotSize = digitW * 0.22f
                drawRect(
                    color = InstrumentPalette.ControllerDigitDark,
                    topLeft = Offset(cursorX, topY + digitH - dotSize),
                    size = Size(dotSize, dotSize),
                )
                cursorX += slotWidth * 0.32f
            } else {
                drawSevenSegmentChar(
                    ch = ch,
                    left = cursorX,
                    top = topY,
                    width = digitW,
                    height = digitH,
                )
                cursorX += slotWidth
            }
        }
    }
}

private fun DrawScope.drawSevenSegmentChar(
    ch: Char,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
) {
    // Segments: a=0(top), b=1(topRight), c=2(botRight), d=3(bot), e=4(botLeft), f=5(topLeft), g=6(mid)
    val mask = when (ch) {
        '0' -> 0b0111111
        '1' -> 0b0000110
        '2' -> 0b1011011
        '3' -> 0b1001111
        '4' -> 0b1100110
        '5' -> 0b1101101
        '6' -> 0b1111101
        '7' -> 0b0000111
        '8' -> 0b1111111
        '9' -> 0b1101111
        '-' -> 0b1000000
        else -> 0b0000000
    }
    val thick = (width * 0.22f).coerceAtLeast(4f)
    val gap = thick * 0.22f
    val halfH = height / 2f

    fun segColor(bit: Int): Color =
        if ((mask and (1 shl bit)) != 0) InstrumentPalette.ControllerDigitDark else InstrumentPalette.ControllerDigitGhost

    // a (top)
    drawRect(segColor(0), Offset(left + thick * 0.5f, top), Size(width - thick, thick))
    // b (top-right)
    drawRect(segColor(1), Offset(left + width - thick, top + thick * 0.5f + gap), Size(thick, halfH - thick - gap))
    // c (bottom-right)
    drawRect(segColor(2), Offset(left + width - thick, top + halfH + gap), Size(thick, halfH - thick * 0.5f - gap))
    // d (bottom)
    drawRect(segColor(3), Offset(left + thick * 0.5f, top + height - thick), Size(width - thick, thick))
    // e (bottom-left)
    drawRect(segColor(4), Offset(left, top + halfH + gap), Size(thick, halfH - thick * 0.5f - gap))
    // f (top-left)
    drawRect(segColor(5), Offset(left, top + thick * 0.5f + gap), Size(thick, halfH - thick - gap))
    // g (middle)
    drawRect(segColor(6), Offset(left + thick * 0.5f, top + halfH - thick * 0.5f), Size(width - thick, thick))
}

/**
 * Animated Chemical Tank + Dosing Pump matching `animation assets/chemical_tank/`
 * (`base/tank.svg`, `config/tank.json`, `layers/liquid.svg`, `pump_running.svg`, `states/pump_fault.svg`).
 */
@Composable
fun RoChemicalTankGauge(
    levelPct: Float,
    pumpState: DosingPumpState,
    modifier: Modifier = Modifier,
    height: Dp = 205.dp,
) {
    val clampedPct = levelPct.coerceIn(0f, 100f)
    val animatedPct by animateFloatAsState(
        targetValue = clampedPct,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "chem_tank_level",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "chem_tank_anim")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "tank_wave",
    )
    val ledPulse by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pump_led_pulse",
    )

    val liquidColor = when {
        animatedPct <= 15f -> InstrumentPalette.TankLiquidCritical
        animatedPct <= 25f -> InstrumentPalette.TankLiquidLow
        else -> InstrumentPalette.TankLiquidHealthy
    }

    Canvas(
        modifier = modifier
            .height(height)
            .aspectRatio(RoInstrumentSpecs.ChemicalTank.VIEW_BOX_W / RoInstrumentSpecs.ChemicalTank.VIEW_BOX_H),
    ) {
        val sx = size.width / RoInstrumentSpecs.ChemicalTank.VIEW_BOX_W
        val sy = size.height / RoInstrumentSpecs.ChemicalTank.VIEW_BOX_H
        val s = min(sx, sy)

        // Tank body background
        drawRoundRect(
            color = Color(0xFFE2E8F0).copy(alpha = 0.45f),
            topLeft = Offset(65f * sx, 60f * sy),
            size = Size(170f * sx, 300f * sy),
            cornerRadius = CornerRadius(24f * s, 24f * s),
        )

        // Clipped liquid inside tank matching layers/liquid.svg & config/tank.json
        val tankClip = Path().apply {
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    rect = Rect(70f * sx, 65f * sy, 230f * sx, 355f * sy),
                    cornerRadius = CornerRadius(20f * s, 20f * s),
                ),
            )
        }
        val liquidTopY = (RoInstrumentSpecs.ChemicalTank.LIQUID_BOTTOM_Y -
            (RoInstrumentSpecs.ChemicalTank.LIQUID_TRAVEL * (animatedPct / 100f))) * sy
        val bottomY = 355f * sy

        if (animatedPct > 0.5f) {
            clipPath(tankClip) {
                val wavePath = Path().apply {
                    moveTo(70f * sx, bottomY)
                    lineTo(70f * sx, liquidTopY)
                    val steps = 16
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps.toFloat()
                        val wx = (70f + t * 160f) * sx
                        val amp = if (pumpState == DosingPumpState.RUNNING) 3.5f * sy else 1.2f * sy
                        val wy = liquidTopY + sin(t * 2f * PI + wavePhase).toFloat() * amp
                        lineTo(wx, wy)
                    }
                    lineTo(230f * sx, bottomY)
                    close()
                }
                drawPath(path = wavePath, color = liquidColor.copy(alpha = 0.78f))
            }
        }

        // Tank border, top cap, suction pipe, pump block (base/tank.svg)
        drawRoundRect(
            color = Color(0xFF475569),
            topLeft = Offset(65f * sx, 60f * sy),
            size = Size(170f * sx, 300f * sy),
            cornerRadius = CornerRadius(24f * s, 24f * s),
            style = Stroke(width = 4f * s),
        )
        drawRoundRect(
            color = Color(0xFF334155),
            topLeft = Offset(105f * sx, 35f * sy),
            size = Size(90f * sx, 28f * sy),
            cornerRadius = CornerRadius(5f * s, 5f * s),
        )
        val pipePath = Path().apply {
            moveTo(150f * sx, 35f * sy)
            lineTo(150f * sx, 15f * sy)
            lineTo(265f * sx, 15f * sy)
            lineTo(265f * sx, 95f * sy)
        }
        drawPath(pipePath, color = Color(0xFF475569), style = Stroke(width = 6f * s))
        drawRoundRect(
            color = Color(0xFF334155),
            topLeft = Offset(245f * sx, 95f * sy),
            size = Size(40f * sx, 45f * sy),
            cornerRadius = CornerRadius(5f * s, 5f * s),
        )

        // Pump status LED on pump head (layers/pump_running.svg / pump_off.svg)
        val pumpLedColor = when (pumpState) {
            DosingPumpState.RUNNING -> InstrumentPalette.LedGreen.copy(alpha = ledPulse)
            DosingPumpState.STOPPED -> Color(0xFF94A3B8)
            DosingPumpState.FAULT -> InstrumentPalette.LedRed.copy(alpha = ledPulse)
        }
        drawCircle(
            color = pumpLedColor,
            radius = 9.5f * s,
            center = Offset(265f * sx, 117f * sy),
        )

        // Graduation ticks & percentage labels (0%..100%)
        val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color(0xFF334155).toArgb()
            textAlign = Paint.Align.LEFT
            textSize = 10.5f * s
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        for (pct in 0..100 step 10) {
            val ty = (340f - pct * 2.6f) * sy
            drawLine(
                color = Color(0xFF475569),
                start = Offset(190f * sx, ty),
                end = Offset(204f * sx, ty),
                strokeWidth = 1.4f * s,
            )
            drawContext.canvas.nativeCanvas.drawText("$pct%", 207f * sx, ty + 3.5f * s, scalePaint)
        }

        // Fault banner matching states/pump_fault.svg
        if (pumpState == DosingPumpState.FAULT) {
            drawRoundRect(
                color = InstrumentPalette.TankFaultBanner,
                topLeft = Offset(72f * sx, 178f * sy),
                size = Size(156f * sx, 36f * sy),
                cornerRadius = CornerRadius(5f * s, 5f * s),
            )
            val faultPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textAlign = Paint.Align.CENTER
                textSize = 12.5f * s
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            drawContext.canvas.nativeCanvas.drawText("DOSING FAULT", 150f * sx, 200f * sy, faultPaint)
        }
    }
}

/**
 * Circular Life Margin ring displayed at the bottom-center of each wizard step.
 */
@Composable
fun LifeMarginRing(
    lifeMarginPct: Int,
    metricTitle: String,
    metricValue: String,
    estimatedRemainingLabel: String,
    modifier: Modifier = Modifier,
) {
    val clamped = lifeMarginPct.coerceIn(0, 100)
    val accent = when {
        clamped <= 20 -> InstrumentPalette.ActionRed
        clamped <= 40 -> InstrumentPalette.ActionAmber
        else -> InstrumentPalette.ActionGreen
    }
    val sweep by animateFloatAsState(
        targetValue = (clamped / 100f) * 360f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "life_margin_sweep",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier = Modifier.size(68.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 7.dp.toPx()
                val inset = strokeW / 2f
                val arcSize = Size(size.width - strokeW, size.height - strokeW)
                drawArc(
                    color = Color(0xFFD1D5DB),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = sweep.coerceAtLeast(8f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$clamped %",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Life Margin",
                    color = Color(0xFF475569),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Text(
            text = metricTitle,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = InstrumentPalette.GaugeInk,
            textAlign = TextAlign.Center,
        )
        Text(
            text = metricValue,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = InstrumentPalette.GaugeInk,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Estimated time remaining",
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF475569),
            textAlign = TextAlign.Center,
        )
        Text(
            text = estimatedRemainingLabel,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Custom cyan-filled capsule slider + inline underlined numeric input matching Mockups 2–4 & 7.
 */
@Composable
fun InstrumentCapsuleSlider(
    label: String,
    valueText: String,
    onValueTextChange: (String) -> Unit,
    numericValue: Float,
    minValue: Float,
    maxValue: Float,
    stepDecimals: Int = 1,
    placeholder: String,
    fillColor: Color = InstrumentPalette.SliderFill,
    modifier: Modifier = Modifier,
) {
    val clampedFraction = if (maxValue > minValue) {
        ((numericValue - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
    } else {
        0f
    }
    var trackWidthPx by remember { mutableFloatStateOf(1f) }

    fun updateFromOffset(x: Float) {
        val ratio = (x / trackWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val raw = minValue + ratio * (maxValue - minValue)
        val formatted = if (stepDecimals == 0) {
            raw.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.${stepDecimals}f", raw)
        }
        onValueTextChange(formatted)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = InstrumentPalette.GaugeInk,
            )
            Column(modifier = Modifier.width(142.dp)) {
                BasicTextField(
                    value = valueText,
                    onValueChange = onValueTextChange,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = TextStyle(
                        color = InstrumentPalette.GaugeInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.End,
                    ),
                    cursorBrush = SolidColor(InstrumentPalette.TealHero),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            if (valueText.isBlank()) {
                                Text(
                                    text = placeholder,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color(0xFF94A3B8)),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clip(RoundedCornerShape(10.dp))
                .border(1.2.dp, InstrumentPalette.SliderTrackBorder, RoundedCornerShape(10.dp))
                .background(Color.White)
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(minValue, maxValue, stepDecimals) {
                    detectTapGestures { offset -> updateFromOffset(offset.x) }
                }
                .pointerInput(minValue, maxValue, stepDecimals) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        updateFromOffset(change.position.x)
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clampedFraction)
                    .height(22.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(fillColor),
            )
        }
    }
}
