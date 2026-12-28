package com.purveyor.ops.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import devartist.art.human_touch.R
import kotlin.math.roundToInt

/**
 * Purveyor Service Assistant visual theme tokens:
 * - Primary: Charcoal (`#262A30`) & Soft White (`#F7F8FA`)
 * - Secondary: Ocean Blue (`#0B5E8A`) & Aqua (`#14B5C4`)
 * - Success: Lime Green (`#6EC934`) & Forest Green (`#1D6B39`)
 * - Accent: Crimson Fleet (`#B81122`)
 */
object PurveyorBrandColors {
    // Primary: Charcoal & Soft White
    val CharcoalPrimary = Color(0xFF262A30)
    val CharcoalDeep = Color(0xFF1A1E24)
    val SoftWhite = Color(0xFFF7F8FA)
    val PureWhite = Color(0xFFFFFFFF)

    // Secondary: Ocean Blue & Aqua
    val OceanBlue = Color(0xFF0B5E8A)
    val OceanDeep = Color(0xFF06354F)
    val Aqua = Color(0xFF14B5C4)
    val AquaSoft = Color(0xFFDEF7FA)
    val AquaSubtitle = Color(0xFFD6F8FB)

    // Success: Lime Green & Forest Green
    val LimeGreen = Color(0xFF6EC934)
    val LimeSoft = Color(0xFFEAF8DE)
    val ForestGreen = Color(0xFF1D6B39)
    val ForestInk = Color(0xFF114424)

    // Accent: Crimson Fleet
    val CrimsonFleet = Color(0xFFB81122)
    val CrimsonFleetDark = Color(0xFF8E0C19)
    val CrimsonFleetSoft = Color(0xFFFDE8EB)
    val CrimsonFleetBlush = Color(0xFFF9D3D8)

    // Legacy & Semantic Token Aliases mapped to the updated brand palette
    val Cyan = Aqua
    val CyanDark = OceanBlue
    val CyanSoftContainer = AquaSoft
    val CyanInk = OceanDeep
    val CyanSubtitle = AquaSubtitle

    val Emerald = ForestGreen
    val EmeraldDark = ForestGreen
    val Amber = Color(0xFFD97706)
    val AmberSoft = Color(0xFFFEF3C7)
    val AmberInk = Color(0xFF92400E)
    val SoftCardSurface = Color(0xFFEEF1F5)
    val NeutralBorder = Color(0xFFD5DCE4)

    val Blush = CrimsonFleetBlush
    val BlushInk = CharcoalDeep
    val BlushSubtitle = Color(0xFF454C56)

    val Crimson = CrimsonFleet
    val CrimsonSoft = CrimsonFleetSoft
    val HeroStatusRed = CrimsonFleet

    val MintCard = LimeSoft
    val EngineLinkBlue = OceanBlue
    val EngineNavy = OceanBlue
    val NavInactiveBlue = CharcoalPrimary
    val TagPillSelected = Color(0xFFE4E8EE)
    val LoginHeroTop = Color(0xFF20252C)
    val LoginHeroBottom = Color(0xFF0B3F5E)
    val LoginSlateButton = CharcoalPrimary

    val Jet = CharcoalPrimary
    val Ink = CharcoalDeep
    val Charcoal = Color(0xFF3A404A)
    val Muted = Color(0xFF5A6370)
    val Hairline = Color(0xFF2E343D)
    val BorderLight = Color(0xFFDFE4EC)

    val Canvas = SoftWhite
    val SurfaceTint = Color(0xFFF0F3F7)
}

private val PurveyorLightColorScheme = lightColorScheme(
    primary = PurveyorBrandColors.CharcoalPrimary,
    onPrimary = PurveyorBrandColors.SoftWhite,
    primaryContainer = PurveyorBrandColors.SoftCardSurface,
    onPrimaryContainer = PurveyorBrandColors.CharcoalDeep,
    secondary = PurveyorBrandColors.OceanBlue,
    onSecondary = PurveyorBrandColors.SoftWhite,
    secondaryContainer = PurveyorBrandColors.AquaSoft,
    onSecondaryContainer = PurveyorBrandColors.OceanDeep,
    tertiary = PurveyorBrandColors.CrimsonFleet,
    onTertiary = PurveyorBrandColors.SoftWhite,
    tertiaryContainer = PurveyorBrandColors.CrimsonFleetSoft,
    onTertiaryContainer = PurveyorBrandColors.CrimsonFleetDark,
    background = PurveyorBrandColors.SoftWhite,
    onBackground = PurveyorBrandColors.CharcoalDeep,
    surface = PurveyorBrandColors.SoftWhite,
    onSurface = PurveyorBrandColors.CharcoalDeep,
    surfaceVariant = PurveyorBrandColors.SoftCardSurface,
    onSurfaceVariant = PurveyorBrandColors.Charcoal,
    surfaceContainerLowest = PurveyorBrandColors.PureWhite,
    surfaceContainerLow = PurveyorBrandColors.SoftWhite,
    surfaceContainer = PurveyorBrandColors.SoftCardSurface,
    surfaceContainerHigh = PurveyorBrandColors.PureWhite,
    outline = PurveyorBrandColors.NeutralBorder,
    outlineVariant = PurveyorBrandColors.BorderLight,
    error = PurveyorBrandColors.CrimsonFleet,
    onError = PurveyorBrandColors.SoftWhite,
    errorContainer = PurveyorBrandColors.CrimsonFleetSoft,
    onErrorContainer = PurveyorBrandColors.CrimsonFleetDark,
)

/**
 * System-wide Montserrat font family loaded asynchronously via Android Downloadable Fonts
 * (Google Play Services font provider) with preloading declared in AndroidManifest.xml.
 */
val PurveyorFontFamily: FontFamily = FontFamily(
    Font(
        resId = R.font.montserrat_regular,
        weight = FontWeight.Normal,
        loadingStrategy = FontLoadingStrategy.Async,
    ),
    Font(
        resId = R.font.montserrat_medium,
        weight = FontWeight.Medium,
        loadingStrategy = FontLoadingStrategy.Async,
    ),
    Font(
        resId = R.font.montserrat_semibold,
        weight = FontWeight.SemiBold,
        loadingStrategy = FontLoadingStrategy.Async,
    ),
    Font(
        resId = R.font.montserrat_bold,
        weight = FontWeight.Bold,
        loadingStrategy = FontLoadingStrategy.Async,
    ),
    Font(
        resId = R.font.montserrat_extrabold,
        weight = FontWeight.ExtraBold,
        loadingStrategy = FontLoadingStrategy.Async,
    ),
)

private val DefaultMaterialTypography = Typography()

val PurveyorTypography: Typography = Typography(
    displayLarge = DefaultMaterialTypography.displayLarge.copy(fontFamily = PurveyorFontFamily),
    displayMedium = DefaultMaterialTypography.displayMedium.copy(fontFamily = PurveyorFontFamily),
    displaySmall = DefaultMaterialTypography.displaySmall.copy(fontFamily = PurveyorFontFamily),
    headlineLarge = DefaultMaterialTypography.headlineLarge.copy(fontFamily = PurveyorFontFamily),
    headlineMedium = DefaultMaterialTypography.headlineMedium.copy(fontFamily = PurveyorFontFamily),
    headlineSmall = DefaultMaterialTypography.headlineSmall.copy(fontFamily = PurveyorFontFamily),
    titleLarge = DefaultMaterialTypography.titleLarge.copy(fontFamily = PurveyorFontFamily),
    titleMedium = DefaultMaterialTypography.titleMedium.copy(fontFamily = PurveyorFontFamily),
    titleSmall = DefaultMaterialTypography.titleSmall.copy(fontFamily = PurveyorFontFamily),
    bodyLarge = DefaultMaterialTypography.bodyLarge.copy(fontFamily = PurveyorFontFamily),
    bodyMedium = DefaultMaterialTypography.bodyMedium.copy(fontFamily = PurveyorFontFamily),
    bodySmall = DefaultMaterialTypography.bodySmall.copy(fontFamily = PurveyorFontFamily),
    labelLarge = DefaultMaterialTypography.labelLarge.copy(fontFamily = PurveyorFontFamily),
    labelMedium = DefaultMaterialTypography.labelMedium.copy(fontFamily = PurveyorFontFamily),
    labelSmall = DefaultMaterialTypography.labelSmall.copy(fontFamily = PurveyorFontFamily),
)

/**
 * Purveyor Design Standard: uniform 10.dp corner radius across cards, buttons, inputs, dialogs,
 * chips, and containers (circular badges/avatars remain circular).
 */
val PurveyorCornerRadius = 10.dp
val PurveyorStandardShape = RoundedCornerShape(PurveyorCornerRadius)

val PurveyorShapes: Shapes = Shapes(
    extraSmall = PurveyorStandardShape,
    small = PurveyorStandardShape,
    medium = PurveyorStandardShape,
    large = PurveyorStandardShape,
    extraLarge = PurveyorStandardShape,
)

@Composable
fun PurveyorTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PurveyorLightColorScheme,
        typography = PurveyorTypography,
        shapes = PurveyorShapes,
        content = content,
    )
}

data class PurveyorBottomTabItem(
    val label: String,
    val contentDescription: String,
    val icon: ImageVector,
    val selected: Boolean,
    val badgeCount: Int = 0,
    val onClick: () -> Unit,
)

/**
 * Edge-to-edge white bottom navigation bar with a full-bleed Purveyor Crimson (`#CC0A16`) active
 * tab block and crisp charcoal inactive icons, matching the Service Assistant Figma design.
 */
@Composable
fun PurveyorBottomBar(
    items: List<PurveyorBottomTabItem>,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = PurveyorBrandColors.Canvas,
        shadowElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(68.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val bgColor = if (item.selected) PurveyorBrandColors.Crimson else Color.Transparent
                val fgColor = if (item.selected) Color.White else PurveyorBrandColors.Ink
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(bgColor)
                        .clickable(role = Role.Tab, onClick = item.onClick)
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.contentDescription,
                            tint = fgColor,
                            modifier = Modifier.size(26.dp),
                        )
                        if (item.badgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (item.selected) Color.White else PurveyorBrandColors.Crimson)
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (item.badgeCount > 9) "9+" else item.badgeCount.toString(),
                                    color = if (item.selected) PurveyorBrandColors.Crimson else Color.White,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 10.sp,
                                )
                            }
                        }
                    }
                    Text(
                        text = item.label,
                        color = fgColor,
                        fontSize = 11.sp,
                        fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Compact jet-black rounded Sync tile with white cloud-sync glyph and label, matching the
 * top-right action inside the Purveyor Cyan hero card.
 */
@Composable
fun PurveyorCloudSyncTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Sync",
) {
    Box(
        modifier = modifier
            .widthIn(min = 66.dp)
            .clip(PurveyorStandardShape)
            .background(PurveyorBrandColors.Jet)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = PurveyorNavIcons.CloudSync,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Reusable KPI counter that counts smoothly from 0 (or previous value) to [count] and rolls
 * each changing digit upward (entering from below, exiting upward) using tabular lining figures
 * so horizontal alignment stays rock-steady during animation.
 */
@Composable
fun PurveyorAnimatedCounterText(
    count: Int,
    modifier: Modifier = Modifier,
    color: Color = PurveyorBrandColors.Ink,
    fontSize: TextUnit = 24.sp,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily? = PurveyorFontFamily,
    prefix: String = "",
    suffix: String = "",
    durationMs: Int = 600,
) {
    val animatedFloat = remember { Animatable(0f) }
    LaunchedEffect(count) {
        if ((count == 0) && (animatedFloat.value == 0f)) {
            animatedFloat.snapTo(0f)
        } else {
            animatedFloat.animateTo(
                targetValue = count.toFloat(),
                animationSpec = tween(
                    durationMillis = durationMs,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }

    val displayDigits = animatedFloat.value.roundToInt().toString()
    val tabularStyle = TextStyle(fontFeatureSettings = "tnum")

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prefix.isNotEmpty()) {
            Text(
                text = prefix,
                color = color,
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                style = tabularStyle,
                maxLines = 1,
                softWrap = false,
            )
        }
        displayDigits.forEachIndexed { index, digit ->
            key(displayDigits.length - index) {
                AnimatedContent(
                    targetState = digit,
                    transitionSpec = {
                        (slideInVertically(animationSpec = tween(140)) { fullHeight -> fullHeight } +
                            fadeIn(animationSpec = tween(110)))
                            .togetherWith(
                                slideOutVertically(animationSpec = tween(140)) { fullHeight -> -fullHeight } +
                                    fadeOut(animationSpec = tween(90)),
                            )
                            .using(SizeTransform(clip = true))
                    },
                    label = "PurveyorCounterDigit",
                ) { animatedDigit ->
                    Text(
                        text = animatedDigit.toString(),
                        color = color,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = fontWeight,
                        fontFamily = fontFamily,
                        style = tabularStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                color = color,
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                style = tabularStyle,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
