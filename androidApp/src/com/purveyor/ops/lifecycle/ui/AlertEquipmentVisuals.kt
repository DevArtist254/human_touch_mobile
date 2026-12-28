package com.purveyor.ops.lifecycle.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.ui.PurveyorBrandColors
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * View modes for the alert card equipment graphic, matching the toggle in the Alerts card design.
 */
enum class AlertEquipmentViewMode(val label: String) {
    EQUIPMENT_VIEW("Equipment view"),
    INTERNAL_OVERVIEW("Internal overview"),
}

private enum class AlertVisualBadgeKind {
    CRITICAL_FAULT,
    WARNING_CHECK,
    INFO_STATUS,
    HEALTHY_OK,
}

/**
 * Animated Jetpack Compose Canvas equipment visual faithfully modeled on the SVG layer specs
 * in `animation assets/`:
 * - `automatic_heads/filtration/overview/` & `head_frames/` (viewBox 440×520)
 * - `automatic_heads/softening/overview/` (vessel + golden resin + side brine tank)
 * - `manual_valves/{filtration_valve,softening_valve}/positions/` (viewBox 400×400)
 * - `water_meter/base/meter.svg` (viewBox 400×400)
 */
@Composable
fun AlertEquipmentAnimatedVisual(
    prompt: AdminActionPrompt,
    viewMode: AlertEquipmentViewMode,
    modifier: Modifier = Modifier,
) {
    val badgeKind = when {
        prompt.status == AdminPromptStatus.RESOLVED -> AlertVisualBadgeKind.HEALTHY_OK
        prompt.severity == AdminPromptSeverity.CRITICAL -> AlertVisualBadgeKind.CRITICAL_FAULT
        prompt.severity == AdminPromptSeverity.WARNING -> AlertVisualBadgeKind.WARNING_CHECK
        else -> AlertVisualBadgeKind.INFO_STATUS
    }

    val isMeterAlert = prompt.promptReason == AdminPromptReason.METER_OR_FLOW_ANOMALY
    val isBackwashVisual = prompt.promptReason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH

    val lcdText = when {
        prompt.status == AdminPromptStatus.RESOLVED -> "SERV"
        prompt.promptReason == AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE -> "----"
        prompt.promptReason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH -> "SYNC"
        prompt.promptReason == AdminPromptReason.FILTER_CHANGE_DUE -> "CHG!"
        prompt.promptReason == AdminPromptReason.FILTER_CHANGE_WARNING -> "WARN"
        prompt.promptReason == AdminPromptReason.METER_OR_FLOW_ANOMALY -> "FLOW"
        else -> "----"
    }

    AnimatedContent(
        targetState = viewMode,
        transitionSpec = {
            fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(180))
        },
        modifier = modifier,
        label = "AlertEquipmentViewTransition",
    ) { mode ->
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                isMeterAlert && (mode == AlertEquipmentViewMode.EQUIPMENT_VIEW) -> {
                    AnimatedWaterMeterGraphic(
                        volumeM3 = prompt.evidenceSnapshot.confirmedVolumeM3,
                        flowLossPct = prompt.evidenceSnapshot.flowLossPct,
                        badgeKind = badgeKind,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                (prompt.headType == FilterHeadType.MANUAL) && (mode == AlertEquipmentViewMode.EQUIPMENT_VIEW) -> {
                    AnimatedManualValveGraphic(
                        isSoftener = prompt.technologyType == FilterTechnologyType.WATER_SOFTENER,
                        badgeKind = badgeKind,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    AnimatedFrpVesselGraphic(
                        technologyType = prompt.technologyType,
                        headType = prompt.headType,
                        viewMode = mode,
                        badgeKind = badgeKind,
                        lcdText = lcdText,
                        isBackwashVisual = isBackwashVisual,
                        isMeterFlowAnomaly = isMeterAlert,
                        capacityUsedPct = prompt.evidenceSnapshot.capacityUsedPct.toFloat(),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimatedFrpVesselGraphic(
    technologyType: FilterTechnologyType,
    headType: FilterHeadType,
    viewMode: AlertEquipmentViewMode,
    badgeKind: AlertVisualBadgeKind,
    lcdText: String,
    isBackwashVisual: Boolean,
    isMeterFlowAnomaly: Boolean,
    capacityUsedPct: Float,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "FrpVesselAnim")
    val flowPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isBackwashVisual) 1300 else 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "FlowPhase",
    )
    val pulsePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "AlertPulse",
    )
    val ripplePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "WaterRipple",
    )

    val isSoftener = technologyType == FilterTechnologyType.WATER_SOFTENER
    val isInternal = viewMode == AlertEquipmentViewMode.INTERNAL_OVERVIEW

    Canvas(modifier = modifier) {
        // Coordinate system mirrors `animation assets/automatic_heads/{filtration,softening}/overview/*.svg`
        // Softener includes side brine tank on x=16..150, while standard filtration focuses cleanly on vessel x=175..390.
        val vbLeft = if (isSoftener) 8f else 170f
        val vbWidth = if (isSoftener) 388f else 226f
        val vbHeight = 512f

        val scale = min(size.width / vbWidth, size.height / vbHeight)
        val offsetX = (size.width - vbWidth * scale) / 2f - vbLeft * scale
        val offsetY = (size.height - vbHeight * scale) / 2f

        fun sx(x: Float): Float = offsetX + x * scale
        fun sy(y: Float): Float = offsetY + y * scale
        fun sw(w: Float): Float = w * scale

        // 1. Optional Side Brine Tank & Draw Pipe for Water Softeners (from softening/overview/*.svg)
        if (isSoftener) {
            drawSoftenerBrineTank(
                sx = ::sx,
                sy = ::sy,
                sw = ::sw,
                isInternal = isInternal,
                ripplePhase = ripplePhase,
                flowPhase = flowPhase,
            )
        }

        // 2. Base Stand Trapezoid (M210 463 H350 L365 493 H195 Z)
        val basePath = Path().apply {
            moveTo(sx(210f), sy(463f))
            lineTo(sx(350f), sy(463f))
            lineTo(sx(366f), sy(496f))
            lineTo(sx(194f), sy(496f))
            close()
        }
        drawPath(
            path = basePath,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF3E4F61), Color(0xFF283442)),
                startY = sy(463f),
                endY = sy(496f),
            ),
        )

        // 3. Outer FRP Pressure Vessel Shell (rect x=190, y=105, w=180, h=365, rx=75)
        val vesselRect = Rect(sx(190f), sy(105f), sx(370f), sy(470f))
        val vesselCorner = CornerRadius(sw(74f), sw(74f))
        val vesselBrush = if (isInternal) {
            Brush.horizontalGradient(
                colors = listOf(Color(0xFFBAC6B0), Color(0xFFD5DFCB), Color(0xFFC2CEB8)),
                startX = vesselRect.left,
                endX = vesselRect.right,
            )
        } else {
            // Exterior opaque fiberglass shading with specular highlight
            Brush.horizontalGradient(
                colors = listOf(
                    Color(0xFFA7B49D),
                    Color(0xFFDDE6D3),
                    Color(0xFFEDF2E6),
                    Color(0xFFC8D3BE),
                    Color(0xFF97A48E),
                ),
                startX = vesselRect.left,
                endX = vesselRect.right,
            )
        }
        drawRoundRect(
            brush = vesselBrush,
            topLeft = vesselRect.topLeft,
            size = vesselRect.size,
            cornerRadius = vesselCorner,
        )
        drawRoundRect(
            color = Color(0xFF72816C),
            topLeft = vesselRect.topLeft,
            size = vesselRect.size,
            cornerRadius = vesselCorner,
            style = Stroke(width = sw(3f)),
        )

        if (isInternal) {
            // 4A. Internal Cutaway Chamber (rect x=218, y=125, w=124, h=323, rx=55)
            val chamberRect = Rect(sx(218f), sy(125f), sx(342f), sy(448f))
            val chamberPath = Path().apply {
                addRoundRect(
                    RoundRect(
                        rect = chamberRect,
                        cornerRadius = CornerRadius(sw(55f), sw(55f)),
                    ),
                )
            }

            // Aqua-tinted water chamber background
            drawPath(
                path = chamberPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFFAADDF0),
                        Color(0xFFBCE6F5),
                        Color(0xFF9FD6EC),
                    ),
                    startY = chamberRect.top,
                    endY = chamberRect.bottom,
                ),
            )

            clipPath(chamberPath) {
                // Subtle animated water wave shimmer near top of chamber
                val waveY = sy(150f)
                val wavePath = Path().apply {
                    moveTo(chamberRect.left, waveY)
                    val steps = 16
                    for (i in 0..steps) {
                        val frac = i / steps.toFloat()
                        val wx = chamberRect.left + frac * chamberRect.width
                        val wy = waveY + sin(ripplePhase + frac * 2f * PI.toFloat()) * sw(3.5f)
                        lineTo(wx, wy)
                    }
                    lineTo(chamberRect.right, chamberRect.top)
                    lineTo(chamberRect.left, chamberRect.top)
                    close()
                }
                drawPath(path = wavePath, color = Color(0xFFD6F3FB).copy(alpha = 0.55f))

                // Media Bed / Cartridge Element (expands upward during backwash state)
                val mediaTopY = if (isBackwashVisual) {
                    224f + sin(ripplePhase) * 4f
                } else {
                    256f
                }
                drawTechnologyMediaBed(
                    technologyType = technologyType,
                    sx = ::sx,
                    sy = ::sy,
                    sw = ::sw,
                    mediaTopY = mediaTopY,
                    flowPhase = flowPhase,
                    isBackwash = isBackwashVisual,
                )

                // Animated water flow arrows inside the chamber (`flow_down` / `flow_up` layers)
                drawAnimatedChamberFlowArrows(
                    sx = ::sx,
                    sy = ::sy,
                    sw = ::sw,
                    flowPhase = flowPhase,
                    isBackwash = isBackwashVisual,
                    isAnomaly = isMeterFlowAnomaly,
                    pulsePhase = pulsePhase,
                )
            }

            // Riser pipe (x=280, y=115..412, width=10)
            drawLine(
                color = Color(0xFFDCE3EB),
                start = Offset(sx(281.5f), sy(114f)),
                end = Offset(sx(281.5f), sy(412f)),
                strokeWidth = sw(10f),
            )
            drawLine(
                color = PurveyorBrandColors.SoftWhite,
                start = Offset(sx(279.5f), sy(114f)),
                end = Offset(sx(279.5f), sy(412f)),
                strokeWidth = sw(8.5f),
            )

            // Bottom Strainer (rect x=270, y=402, w=20, h=26, rx=4, fill #bca36b)
            drawRoundRect(
                color = Color(0xFFBCA36B),
                topLeft = Offset(sx(270f), sy(402f)),
                size = Size(sw(20f), sw(26f)),
                cornerRadius = CornerRadius(sw(4f), sw(4f)),
            )
            // Strainer slots
            for (slotY in listOf(408f, 414f, 420f)) {
                drawLine(
                    color = Color(0xFF7B6840),
                    start = Offset(sx(273f), sy(slotY)),
                    end = Offset(sx(287f), sy(slotY)),
                    strokeWidth = sw(1.8f),
                )
            }

            // Subtle inner cutaway rim
            drawPath(
                path = chamberPath,
                color = Color(0xFF7D8E79).copy(alpha = 0.45f),
                style = Stroke(width = sw(1.8f)),
            )
        } else {
            // 4B. Equipment View (Exterior opaque FRP vessel with fiberglass bands & telemetry plate)
            // Subtle horizontal winding bands
            for (bandY in listOf(188f, 276f, 364f)) {
                drawLine(
                    color = Color(0xFF8C9B84).copy(alpha = 0.35f),
                    start = Offset(sx(196f), sy(bandY)),
                    end = Offset(sx(364f), sy(bandY)),
                    strokeWidth = sw(2f),
                )
            }

            // Vertical pressure / capacity telemetry gauge strip on vessel exterior
            val barLeft = sx(224f)
            val barTop = sy(218f)
            val barW = sw(112f)
            val barH = sw(84f)
            drawRoundRect(
                color = PurveyorBrandColors.CharcoalPrimary.copy(alpha = 0.90f),
                topLeft = Offset(barLeft, barTop),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(sw(10f), sw(10f)),
            )
            drawRoundRect(
                color = PurveyorBrandColors.Aqua.copy(alpha = 0.55f),
                topLeft = Offset(barLeft, barTop),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(sw(10f), sw(10f)),
                style = Stroke(width = sw(2f)),
            )

            // Capacity fill progress bar inside nameplate
            val fillFrac = (capacityUsedPct / 100f).coerceIn(0.05f, 1f)
            val fillColor = when {
                fillFrac >= 0.85f -> PurveyorBrandColors.CrimsonFleet
                fillFrac >= 0.65f -> PurveyorBrandColors.Amber
                else -> PurveyorBrandColors.Aqua
            }
            val trackTop = barTop + sw(52f)
            val trackLeft = barLeft + sw(12f)
            val trackW = barW - sw(24f)
            val trackH = sw(10f)
            drawRoundRect(
                color = Color(0xFF3A434F),
                topLeft = Offset(trackLeft, trackTop),
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(sw(5f), sw(5f)),
            )
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(trackLeft, trackTop),
                size = Size(trackW * fillFrac, trackH),
                cornerRadius = CornerRadius(sw(5f), sw(5f)),
            )

            // Exterior label text
            drawContext.canvas.nativeCanvas.apply {
                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = PurveyorBrandColors.SoftWhite.toArgb()
                    textSize = sw(15f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = PurveyorBrandColors.Aqua.toArgb()
                    textSize = sw(11.5f)
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                val shortTech = when (technologyType) {
                    FilterTechnologyType.SAND_MULTIMEDIA -> "FRP SAND"
                    FilterTechnologyType.ACTIVATED_CARBON -> "FRP CARBON"
                    FilterTechnologyType.WATER_SOFTENER -> "SOFTENER"
                    FilterTechnologyType.IRON_MANGANESE -> "FE / MN"
                    FilterTechnologyType.RO_MEMBRANE -> "RO VESSEL"
                    FilterTechnologyType.SEDIMENT_CARTRIDGE -> "CARTRIDGE"
                }
                drawText(shortTech, sx(280f), barTop + sw(25f), titlePaint)
                drawText(
                    if (isBackwashVisual) "BACKWASH" else "LIFE ${capacityUsedPct.toInt().coerceIn(0, 100)}%",
                    sx(280f),
                    barTop + sw(43f),
                    subPaint,
                )
            }

            // Animated external side-flow pulse indicator on vessel shoulder
            val pulseAlpha = 0.25f + 0.55f * (0.5f + 0.5f * sin(ripplePhase))
            drawCircle(
                color = PurveyorBrandColors.Aqua.copy(alpha = pulseAlpha),
                radius = sw(6f),
                center = Offset(sx(280f), sy(340f)),
            )
        }

        // 5. Top Valve Assembly (Automatic Head or Manual Multi-Port Top)
        if (headType == FilterHeadType.AUTOMATIC) {
            drawAutomaticHeadAssembly(
                sx = ::sx,
                sy = ::sy,
                sw = ::sw,
                lcdText = lcdText,
                badgeKind = badgeKind,
                pulsePhase = pulsePhase,
                isBackwash = isBackwashVisual,
                isEquipmentCloseup = !isInternal,
            )
        } else {
            drawManualTopValveAssembly(
                sx = ::sx,
                sy = ::sy,
                sw = ::sw,
                pulsePhase = pulsePhase,
            )
        }

        // 6. Pulsing Severity Status Badge (top-right of head, matching 05_fault.svg & screenshot)
        drawSeverityBadge(
            center = Offset(sx(352f), sy(30f)),
            radius = sw(25f),
            badgeKind = badgeKind,
            pulsePhase = pulsePhase,
        )
    }
}

private fun DrawScope.drawSoftenerBrineTank(
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    sw: (Float) -> Float,
    isInternal: Boolean,
    ripplePhase: Float,
    flowPhase: Float,
) {
    // Draw pipe connecting brine tank to head (M82 285 V100 H220)
    val pipePath = Path().apply {
        moveTo(sx(82f), sy(285f))
        lineTo(sx(82f), sy(94f))
        lineTo(sx(226f), sy(94f))
    }
    drawPath(
        path = pipePath,
        color = Color(0xFF475569),
        style = Stroke(width = sw(10f), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    // Animated Aqua brine pulse dot moving along draw pipe
    val t = flowPhase
    val dotOffset = if (t < 0.6f) {
        val u = t / 0.6f
        Offset(sx(82f), sy(275f - u * 181f))
    } else {
        val u = (t - 0.6f) / 0.4f
        Offset(sx(82f + u * 140f), sy(94f))
    }
    drawCircle(
        color = PurveyorBrandColors.Aqua.copy(alpha = 0.85f),
        radius = sw(3.5f),
        center = dotOffset,
    )

    // Brine Tank body (rect x=20, y=285, w=125, h=200, rx=15)
    drawRoundRect(
        color = Color(0xFFDDE7ED),
        topLeft = Offset(sx(20f), sy(285f)),
        size = Size(sw(125f), sw(204f)),
        cornerRadius = CornerRadius(sw(14f), sw(14f)),
    )
    drawRoundRect(
        color = Color(0xFF8AA2B0),
        topLeft = Offset(sx(20f), sy(285f)),
        size = Size(sw(125f), sw(204f)),
        cornerRadius = CornerRadius(sw(14f), sw(14f)),
        style = Stroke(width = sw(2.5f)),
    )

    if (isInternal) {
        // Internal brine solution + salt crystals
        val brineLevelOffset = sin(ripplePhase) * 3f
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFFCDEEF8), Color(0xFF8FD3E8)),
                startY = sy(342f + brineLevelOffset),
                endY = sy(478f),
            ),
            topLeft = Offset(sx(31f), sy(342f + brineLevelOffset)),
            size = Size(sw(103f), sw(136f - brineLevelOffset)),
            cornerRadius = CornerRadius(sw(8f), sw(8f)),
        )
        // Salt bed at bottom of brine tank
        drawRoundRect(
            color = PurveyorBrandColors.SoftWhite.copy(alpha = 0.88f),
            topLeft = Offset(sx(31f), sy(434f)),
            size = Size(sw(103f), sw(44f)),
            cornerRadius = CornerRadius(sw(8f), sw(8f)),
        )
    }

    // Curved Lid (M20 285 Q82 250 145 285 Z)
    val lidPath = Path().apply {
        moveTo(sx(20f), sy(286f))
        quadraticTo(sx(82f), sy(250f), sx(145f), sy(286f))
        close()
    }
    drawPath(path = lidPath, color = PurveyorBrandColors.OceanBlue)
}

private fun DrawScope.drawTechnologyMediaBed(
    technologyType: FilterTechnologyType,
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    sw: (Float) -> Float,
    mediaTopY: Float,
    flowPhase: Float,
    isBackwash: Boolean,
) {
    val bedBottomY = 448f
    when (technologyType) {
        FilterTechnologyType.SAND_MULTIMEDIA,
        FilterTechnologyType.IRON_MANGANESE,
        -> {
            // Stratified warm sand/multimedia bed matching screenshot + multimedia depth filtration
            val topColor = if (technologyType == FilterTechnologyType.IRON_MANGANESE) {
                Color(0xFF7D5A48)
            } else {
                Color(0xFF9F845D)
            }
            val midColor = if (technologyType == FilterTechnologyType.IRON_MANGANESE) {
                Color(0xFF5D4337)
            } else {
                Color(0xFF8A714E)
            }
            val bottomColor = Color(0xFF6B583E)

            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(topColor, midColor, bottomColor),
                    startY = sy(mediaTopY),
                    endY = sy(bedBottomY),
                ),
                topLeft = Offset(sx(216f), sy(mediaTopY)),
                size = Size(sw(128f), sy(bedBottomY) - sy(mediaTopY)),
            )

            // Top crust highlight line
            drawLine(
                color = Color(0xFFCBB48C),
                start = Offset(sx(218f), sy(mediaTopY + 1.5f)),
                end = Offset(sx(342f), sy(mediaTopY + 1.5f)),
                strokeWidth = sw(3f),
            )

            // Layered diagonal/granular sand texture lines (like the screenshot)
            val grainColorLight = Color(0xFFCBB68E).copy(alpha = 0.50f)
            val grainColorDark = Color(0xFF53432E).copy(alpha = 0.45f)
            val drift = if (isBackwash) -flowPhase * 14f else flowPhase * 5f
            for (col in 0..8) {
                val gx = 224f + col * 14f
                drawLine(
                    color = if (col % 2 == 0) grainColorLight else grainColorDark,
                    start = Offset(sx(gx + 3f), sy(mediaTopY + 8f)),
                    end = Offset(sx(gx - 5f), sy(bedBottomY - 6f)),
                    strokeWidth = sw(2.2f),
                )
            }
            // Granule speckles
            for (row in 0..6) {
                for (col in 0..6) {
                    val px = 226f + col * 18f + ((row % 2) * 7f)
                    val py = mediaTopY + 12f + row * 26f + (drift % 12f)
                    if (py in (mediaTopY + 4f)..(bedBottomY - 6f)) {
                        drawCircle(
                            color = if ((row + col) % 2 == 0) grainColorLight else grainColorDark,
                            radius = sw(2.2f),
                            center = Offset(sx(px), sy(py)),
                        )
                    }
                }
            }
        }

        FilterTechnologyType.ACTIVATED_CARBON -> {
            // Charcoal granular carbon bed matching `filtration/overview/*.svg` (#343b43 + #606a73)
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF3E4650), Color(0xFF282E36)),
                    startY = sy(mediaTopY),
                    endY = sy(bedBottomY),
                ),
                topLeft = Offset(sx(216f), sy(mediaTopY)),
                size = Size(sw(128f), sy(bedBottomY) - sy(mediaTopY)),
            )
            val drift = if (isBackwash) -flowPhase * 18f else 0f
            for (row in 0..7) {
                for (col in 0..6) {
                    val px = 225f + col * 18f + ((row % 2) * 6f)
                    val py = mediaTopY + 10f + row * 24f + (drift % 14f)
                    if (py in (mediaTopY + 4f)..(bedBottomY - 6f)) {
                        drawCircle(
                            color = if ((row + col) % 2 == 0) Color(0xFF606A73) else Color(0xFF4C555E),
                            radius = sw(3.4f),
                            center = Offset(sx(px), sy(py)),
                        )
                    }
                }
            }
        }

        FilterTechnologyType.WATER_SOFTENER -> {
            // Golden ion-exchange resin bed matching `softening/overview/*.svg` (#dca735 + #f7ce67)
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFE5B43F), Color(0xFFCA9425)),
                    startY = sy(mediaTopY),
                    endY = sy(bedBottomY),
                ),
                topLeft = Offset(sx(216f), sy(mediaTopY)),
                size = Size(sw(128f), sy(bedBottomY) - sy(mediaTopY)),
            )
            val drift = if (isBackwash) -flowPhase * 16f else sin(flowPhase * 2f * PI.toFloat()) * 2.5f
            for (row in 0..7) {
                for (col in 0..6) {
                    val px = 226f + col * 18f + ((row % 2) * 6f)
                    val py = mediaTopY + 10f + row * 24f + (drift % 12f)
                    if (py in (mediaTopY + 4f)..(bedBottomY - 6f)) {
                        drawCircle(
                            color = if ((row + col) % 2 == 0) Color(0xFFF7CE67) else Color(0xFFE7B644),
                            radius = sw(3.5f),
                            center = Offset(sx(px), sy(py)),
                        )
                    }
                }
            }
        }

        FilterTechnologyType.RO_MEMBRANE,
        FilterTechnologyType.SEDIMENT_CARTRIDGE,
        -> {
            // Pleated cartridge / spiral-wound RO membrane element centered inside chamber
            val elemLeft = sx(240f)
            val elemTop = sy(175f)
            val elemW = sw(80f)
            val elemH = sw(225f)
            val baseColor = if (technologyType == FilterTechnologyType.RO_MEMBRANE) {
                Color(0xFF2F6F95)
            } else {
                Color(0xFFE8EEF2)
            }
            drawRoundRect(
                color = baseColor,
                topLeft = Offset(elemLeft, elemTop),
                size = Size(elemW, elemH),
                cornerRadius = CornerRadius(sw(8f), sw(8f)),
            )
            // Pleats / membrane wrap bands
            val pleatColor = if (technologyType == FilterTechnologyType.RO_MEMBRANE) {
                PurveyorBrandColors.Aqua.copy(alpha = 0.6f)
            } else {
                Color(0xFF9FB0BF)
            }
            for (i in 1..6) {
                val px = elemLeft + elemW * (i / 7f)
                drawLine(
                    color = pleatColor,
                    start = Offset(px, elemTop + sw(10f)),
                    end = Offset(px, elemTop + elemH - sw(10f)),
                    strokeWidth = sw(2f),
                )
            }
            // End caps
            drawRoundRect(
                color = PurveyorBrandColors.OceanBlue,
                topLeft = Offset(elemLeft - sw(2f), elemTop),
                size = Size(elemW + sw(4f), sw(14f)),
                cornerRadius = CornerRadius(sw(4f), sw(4f)),
            )
            drawRoundRect(
                color = PurveyorBrandColors.OceanBlue,
                topLeft = Offset(elemLeft - sw(2f), elemTop + elemH - sw(14f)),
                size = Size(elemW + sw(4f), sw(14f)),
                cornerRadius = CornerRadius(sw(4f), sw(4f)),
            )
        }
    }
}

private fun DrawScope.drawAnimatedChamberFlowArrows(
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    sw: (Float) -> Float,
    flowPhase: Float,
    isBackwash: Boolean,
    isAnomaly: Boolean,
    pulsePhase: Float,
) {
    val arrowColor = when {
        isAnomaly -> PurveyorBrandColors.CrimsonFleet.copy(alpha = 0.45f + 0.4f * pulsePhase)
        isBackwash -> PurveyorBrandColors.Aqua.copy(alpha = 0.85f)
        else -> PurveyorBrandColors.OceanBlue.copy(alpha = 0.72f)
    }

    val columns = listOf(244f, 316f)
    val travelSpan = 86f
    val shift = if (isBackwash) (1f - flowPhase) * travelSpan else flowPhase * travelSpan

    columns.forEach { cx ->
        val y1 = 148f + (shift % travelSpan)
        val y2 = 148f + ((shift + travelSpan * 0.5f) % travelSpan)
        listOf(y1, y2).forEach { cy ->
            val fade = (1f - kotlin.math.abs((cy - 191f) / 48f)).coerceIn(0.2f, 1f)
            val color = arrowColor.copy(alpha = arrowColor.alpha * fade)
            val tipY = if (isBackwash) cy - 11f else cy + 11f
            val tailY = if (isBackwash) cy + 11f else cy - 11f
            drawLine(
                color = color,
                start = Offset(sx(cx), sy(tailY)),
                end = Offset(sx(cx), sy(tipY)),
                strokeWidth = sw(3.5f),
                cap = StrokeCap.Round,
            )
            val headDelta = if (isBackwash) 7f else -7f
            drawLine(
                color = color,
                start = Offset(sx(cx - 6f), sy(tipY + headDelta)),
                end = Offset(sx(cx), sy(tipY)),
                strokeWidth = sw(3.2f),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(sx(cx + 6f), sy(tipY + headDelta)),
                end = Offset(sx(cx), sy(tipY)),
                strokeWidth = sw(3.2f),
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun DrawScope.drawAutomaticHeadAssembly(
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    sw: (Float) -> Float,
    lcdText: String,
    badgeKind: AlertVisualBadgeKind,
    pulsePhase: Float,
    isBackwash: Boolean,
    isEquipmentCloseup: Boolean,
) {
    // Optional backwash drain pipe stub when in backwash visual
    if (isBackwash) {
        val drainPath = Path().apply {
            moveTo(sx(340f), sy(64f))
            lineTo(sx(378f), sy(64f))
            lineTo(sx(378f), sy(148f))
        }
        drawPath(
            path = drainPath,
            color = Color(0xFF475569),
            style = Stroke(width = sw(11f), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    // Collar connecting head to FRP tank neck (rect x=245, y=87, w=70, h=24)
    drawRoundRect(
        color = Color(0xFF202B38),
        topLeft = Offset(sx(245f), sy(85f)),
        size = Size(sw(70f), sw(24f)),
        cornerRadius = CornerRadius(sw(4f), sw(4f)),
    )

    // Head housing (rect x=220, y=12, w=120, h=75, rx=12)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF334254), Color(0xFF222D3B)),
            startY = sy(12f),
            endY = sy(87f),
        ),
        topLeft = Offset(sx(220f), sy(12f)),
        size = Size(sw(120f), sw(75f)),
        cornerRadius = CornerRadius(sw(12f), sw(12f)),
    )
    if (isEquipmentCloseup) {
        drawRoundRect(
            color = PurveyorBrandColors.Aqua.copy(alpha = 0.50f),
            topLeft = Offset(sx(220f), sy(12f)),
            size = Size(sw(120f), sw(75f)),
            cornerRadius = CornerRadius(sw(12f), sw(12f)),
            style = Stroke(width = sw(2f)),
        )
    }

    // LCD display (rect x=232, y=22, w=96, h=32, rx=4, fill #b9d6ce)
    val lcdBg = when (badgeKind) {
        AlertVisualBadgeKind.CRITICAL_FAULT -> Color(0xFFC5DDD6)
        AlertVisualBadgeKind.WARNING_CHECK -> Color(0xFFCFDCD2)
        else -> Color(0xFFB9D6CE)
    }
    drawRoundRect(
        color = lcdBg,
        topLeft = Offset(sx(232f), sy(22f)),
        size = Size(sw(96f), sw(32f)),
        cornerRadius = CornerRadius(sw(4f), sw(4f)),
    )

    // Live blinking LCD text
    val textAlpha = if (badgeKind == AlertVisualBadgeKind.CRITICAL_FAULT) {
        (0.45f + 0.55f * pulsePhase)
    } else {
        0.92f
    }
    drawContext.canvas.nativeCanvas.apply {
        val lcdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color(0xFF1A252E).copy(alpha = textAlpha).toArgb()
            textSize = sw(16f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        drawText(lcdText, sx(280f), sy(43.5f), lcdPaint)
    }

    // 4 Tactile Control Buttons (cx=244, 268, 292, 316, cy=69, r=6)
    val activeLedColor = when (badgeKind) {
        AlertVisualBadgeKind.CRITICAL_FAULT -> PurveyorBrandColors.CrimsonFleet
        AlertVisualBadgeKind.WARNING_CHECK -> PurveyorBrandColors.Amber
        AlertVisualBadgeKind.HEALTHY_OK -> PurveyorBrandColors.LimeGreen
        AlertVisualBadgeKind.INFO_STATUS -> PurveyorBrandColors.Aqua
    }
    val btnCenters = listOf(244f, 268f, 292f, 316f)
    btnCenters.forEachIndexed { idx, cx ->
        val isStatusBtn = idx == 3
        val btnColor = if (isStatusBtn) {
            activeLedColor.copy(alpha = 0.65f + 0.35f * pulsePhase)
        } else {
            Color(0xFFC4CFD8)
        }
        drawCircle(
            color = btnColor,
            radius = sw(5.8f),
            center = Offset(sx(cx), sy(69f)),
        )
    }
}

private fun DrawScope.drawManualTopValveAssembly(
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    sw: (Float) -> Float,
    pulsePhase: Float,
) {
    // Collar
    drawRoundRect(
        color = Color(0xFF263342),
        topLeft = Offset(sx(248f), sy(84f)),
        size = Size(sw(64f), sw(24f)),
        cornerRadius = CornerRadius(sw(4f), sw(4f)),
    )
    // Valve drum body
    drawRoundRect(
        color = Color(0xFF334354),
        topLeft = Offset(sx(230f), sy(44f)),
        size = Size(sw(100f), sw(44f)),
        cornerRadius = CornerRadius(sw(10f), sw(10f)),
    )
    // Animated manual handle lever sticking upward/angled
    val handleTipX = 280f + (pulsePhase - 0.5f) * 14f
    drawLine(
        color = PurveyorBrandColors.OceanBlue,
        start = Offset(sx(280f), sy(46f)),
        end = Offset(sx(handleTipX), sy(18f)),
        strokeWidth = sw(11f),
        cap = StrokeCap.Round,
    )
    drawCircle(
        color = PurveyorBrandColors.SoftWhite,
        radius = sw(6f),
        center = Offset(sx(280f), sy(46f)),
    )
}

/**
 * Animated Multi-Port Manual Valve Dial matching `animation assets/manual_valves/{filtration,softening}/positions/`.
 */
@Composable
private fun AnimatedManualValveGraphic(
    isSoftener: Boolean,
    badgeKind: AlertVisualBadgeKind,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "ManualValveAnim")
    val handleSweep by infinite.animateFloat(
        initialValue = -8f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ValveHandleSweep",
    )
    val pulsePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ValvePulse",
    )

    Canvas(modifier = modifier) {
        val vb = 400f
        val scale = min(size.width / vb, size.height / vb)
        val ox = (size.width - vb * scale) / 2f
        val oy = (size.height - vb * scale) / 2f
        fun sx(x: Float) = ox + x * scale
        fun sy(y: Float) = oy + y * scale
        fun sw(w: Float) = w * scale

        val center = Offset(sx(200f), sy(200f))

        // Horizontal manifold pipe (y=174..226)
        drawRect(
            color = Color(0xFF475569),
            topLeft = Offset(sx(12f), sy(174f)),
            size = Size(sw(376f), sw(52f)),
        )

        // Outer valve body dial (r=154)
        drawCircle(
            color = Color(0xFF263342),
            radius = sw(154f),
            center = center,
        )
        drawCircle(
            color = PurveyorBrandColors.OceanBlue,
            radius = sw(154f),
            center = center,
            style = Stroke(width = sw(5f)),
        )

        // Inner white dial plate (r=112)
        drawCircle(
            color = Color(0xFFE5ECF2),
            radius = sw(112f),
            center = center,
        )

        // Position notch dots around perimeter
        val notches = if (isSoftener) {
            listOf(0f, 72f, 144f, 216f, 288f)
        } else {
            listOf(0f, 120f, 240f)
        }
        notches.forEachIndexed { idx, deg ->
            val rad = (deg - 90f) * (PI / 180.0)
            val nx = 200f + (132f * cos(rad)).toFloat()
            val ny = 200f + (132f * sin(rad)).toFloat()
            drawCircle(
                color = if (idx == 0) PurveyorBrandColors.Aqua else Color(0xFF8EA0B5),
                radius = sw(if (idx == 0) 8f else 5.5f),
                center = Offset(sx(nx), sy(ny)),
            )
        }

        // Rotating manual lever handle (rect x=185, y=90, w=30, h=124, rx=10)
        rotate(degrees = handleSweep, pivot = center) {
            drawRoundRect(
                color = PurveyorBrandColors.CharcoalPrimary,
                topLeft = Offset(sx(185f), sy(86f)),
                size = Size(sw(30f), sw(126f)),
                cornerRadius = CornerRadius(sw(10f), sw(10f)),
            )
            // Handle grip accent
            drawRoundRect(
                color = PurveyorBrandColors.Aqua,
                topLeft = Offset(sx(193f), sy(96f)),
                size = Size(sw(14f), sw(34f)),
                cornerRadius = CornerRadius(sw(6f), sw(6f)),
            )
        }

        // Center hub (r=24)
        drawCircle(
            color = PurveyorBrandColors.OceanBlue,
            radius = sw(24f),
            center = center,
        )
        drawCircle(
            color = PurveyorBrandColors.SoftWhite,
            radius = sw(9f),
            center = center,
        )

        // Mode label at bottom of dial
        drawContext.canvas.nativeCanvas.apply {
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PurveyorBrandColors.CharcoalDeep.toArgb()
                textSize = sw(22f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            drawText(if (isSoftener) "5-WAY" else "3-WAY", sx(200f), sy(272f), labelPaint)
        }

        // Pulsing status badge at top-right
        drawSeverityBadge(
            center = Offset(sx(326f), sy(74f)),
            radius = sw(34f),
            badgeKind = badgeKind,
            pulsePhase = pulsePhase,
        )
    }
}

/**
 * Animated Water Meter matching `animation assets/water_meter/base/meter.svg` for
 * `METER_OR_FLOW_ANOMALY` alerts.
 */
@Composable
private fun AnimatedWaterMeterGraphic(
    volumeM3: Double,
    flowLossPct: Double,
    badgeKind: AlertVisualBadgeKind,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "WaterMeterAnim")
    val rotorAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (flowLossPct > 25.0) 3600 else 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "MeterRotor",
    )
    val pulsePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "MeterPulse",
    )

    val registerFormatted = String.format(Locale.US, "%06.1f", volumeM3.coerceIn(0.0, 99999.9))

    Canvas(modifier = modifier) {
        val vb = 400f
        val scale = min(size.width / vb, size.height / vb)
        val ox = (size.width - vb * scale) / 2f
        val oy = (size.height - vb * scale) / 2f
        fun sx(x: Float) = ox + x * scale
        fun sy(y: Float) = oy + y * scale
        fun sw(w: Float) = w * scale

        val center = Offset(sx(200f), sy(200f))

        // Brass inline pipe (from meter.svg #a98a46)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFFC4A762), Color(0xFF96783A)),
                startY = sy(172f),
                endY = sy(228f),
            ),
            topLeft = Offset(sx(10f), sy(172f)),
            size = Size(sw(380f), sw(56f)),
        )

        // Ocean Blue outer bezel (r=160)
        drawCircle(
            color = PurveyorBrandColors.OceanBlue,
            radius = sw(160f),
            center = center,
        )
        drawCircle(
            color = PurveyorBrandColors.Aqua.copy(alpha = 0.65f),
            radius = sw(160f),
            center = center,
            style = Stroke(width = sw(5f)),
        )

        // Soft White dial face (r=136)
        drawCircle(
            color = PurveyorBrandColors.SoftWhite,
            radius = sw(136f),
            center = center,
        )

        // Dark digital register window (x=82, y=148, w=236, h=52)
        drawRoundRect(
            color = PurveyorBrandColors.CharcoalDeep,
            topLeft = Offset(sx(82f), sy(148f)),
            size = Size(sw(236f), sw(52f)),
            cornerRadius = CornerRadius(sw(8f), sw(8f)),
        )

        // Register reading digits
        drawContext.canvas.nativeCanvas.apply {
            val regPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PurveyorBrandColors.SoftWhite.toArgb()
                textSize = sw(32f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PurveyorBrandColors.OceanBlue.toArgb()
                textSize = sw(19f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            drawText(registerFormatted, sx(200f), sy(185f), regPaint)
            drawText("m³ FLOW", sx(200f), sy(128f), unitPaint)
        }

        // Spinning fractional flow rotor at bottom of dial
        val rotorCenter = Offset(sx(200f), sy(262f))
        drawCircle(
            color = PurveyorBrandColors.AquaSoft,
            radius = sw(32f),
            center = rotorCenter,
        )
        rotate(degrees = rotorAngle, pivot = rotorCenter) {
            for (blade in 0..3) {
                val rad = blade * (PI / 2.0)
                val bx = rotorCenter.x + (sw(22f) * cos(rad)).toFloat()
                val by = rotorCenter.y + (sw(22f) * sin(rad)).toFloat()
                drawLine(
                    color = if (blade == 0) PurveyorBrandColors.CrimsonFleet else PurveyorBrandColors.OceanBlue,
                    start = rotorCenter,
                    end = Offset(bx, by),
                    strokeWidth = sw(6f),
                    cap = StrokeCap.Round,
                )
            }
        }
        drawCircle(
            color = PurveyorBrandColors.CharcoalPrimary,
            radius = sw(7f),
            center = rotorCenter,
        )

        // Pulsing status badge
        drawSeverityBadge(
            center = Offset(sx(324f), sy(72f)),
            radius = sw(34f),
            badgeKind = badgeKind,
            pulsePhase = pulsePhase,
        )
    }
}

private fun DrawScope.drawSeverityBadge(
    center: Offset,
    radius: Float,
    badgeKind: AlertVisualBadgeKind,
    pulsePhase: Float,
) {
    val fillColor = when (badgeKind) {
        AlertVisualBadgeKind.CRITICAL_FAULT -> PurveyorBrandColors.CrimsonFleet
        AlertVisualBadgeKind.WARNING_CHECK -> PurveyorBrandColors.Amber
        AlertVisualBadgeKind.INFO_STATUS -> PurveyorBrandColors.OceanBlue
        AlertVisualBadgeKind.HEALTHY_OK -> PurveyorBrandColors.LimeGreen
    }

    // Expanding outer halo pulse
    val haloRadius = radius * (1.12f + 0.32f * pulsePhase)
    val haloAlpha = (0.42f * (1f - pulsePhase)).coerceIn(0f, 0.45f)
    drawCircle(
        color = fillColor.copy(alpha = haloAlpha),
        radius = haloRadius,
        center = center,
    )

    // Crisp white outer ring + badge circle
    drawCircle(
        color = PurveyorBrandColors.SoftWhite,
        radius = radius * 1.08f,
        center = center,
    )
    drawCircle(
        color = fillColor,
        radius = radius * 0.94f,
        center = center,
    )

    when (badgeKind) {
        AlertVisualBadgeKind.CRITICAL_FAULT,
        AlertVisualBadgeKind.WARNING_CHECK,
        -> {
            // Crisp white exclamation mark `!`
            drawLine(
                color = PurveyorBrandColors.SoftWhite,
                start = Offset(center.x, center.y - radius * 0.46f),
                end = Offset(center.x, center.y + radius * 0.12f),
                strokeWidth = radius * 0.24f,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = PurveyorBrandColors.SoftWhite,
                radius = radius * 0.14f,
                center = Offset(center.x, center.y + radius * 0.44f),
            )
        }

        AlertVisualBadgeKind.INFO_STATUS -> {
            drawCircle(
                color = PurveyorBrandColors.SoftWhite,
                radius = radius * 0.13f,
                center = Offset(center.x, center.y - radius * 0.36f),
            )
            drawLine(
                color = PurveyorBrandColors.SoftWhite,
                start = Offset(center.x, center.y - radius * 0.08f),
                end = Offset(center.x, center.y + radius * 0.44f),
                strokeWidth = radius * 0.22f,
                cap = StrokeCap.Round,
            )
        }

        AlertVisualBadgeKind.HEALTHY_OK -> {
            val checkPath = Path().apply {
                moveTo(center.x - radius * 0.38f, center.y + radius * 0.02f)
                lineTo(center.x - radius * 0.10f, center.y + radius * 0.32f)
                lineTo(center.x + radius * 0.40f, center.y - radius * 0.28f)
            }
            drawPath(
                path = checkPath,
                color = PurveyorBrandColors.CharcoalDeep,
                style = Stroke(width = radius * 0.22f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
