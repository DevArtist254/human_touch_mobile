package com.purveyor.ops.ui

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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import devartist.art.human_touch.R

/**
 * Purveyor Service Assistant visual theme tokens extracted from the Asset Channels Figma design.
 */
object PurveyorBrandColors {
    val Cyan = Color(0xFF19A7BC)
    val CyanDark = Color(0xFF0E7D90)
    val CyanSoftContainer = Color(0xFFE6F4FA)
    val CyanInk = Color(0xFF0A2A38)
    val CyanSubtitle = Color(0xFFE6FAFF)

    val Emerald = Color(0xFF28C362)
    val EmeraldDark = Color(0xFF1B8A45)
    val Amber = Color(0xFFD97706)
    val AmberSoft = Color(0xFFFEF3C7)
    val AmberInk = Color(0xFF92400E)
    val SoftCardSurface = Color(0xFFF6F8FA)
    val NeutralBorder = Color(0xFFD6DDE5)

    val Blush = Color(0xFFFCD6E0)
    val BlushInk = Color(0xFF111827)
    val BlushSubtitle = Color(0xFF4B5563)

    val Crimson = Color(0xFFCC0A16)
    val CrimsonSoft = Color(0xFFFDE8EA)
    val HeroStatusRed = Color(0xFFDC2626)

    val MintCard = Color(0xFFE6F7E8)
    val EngineLinkBlue = Color(0xFF2563EB)
    val EngineNavy = Color(0xFF1E3A8A)
    val NavInactiveBlue = Color(0xFF111827)
    val TagPillSelected = Color(0xFFE5E7EB)
    val LoginHeroTop = Color(0xFF1B334B)
    val LoginHeroBottom = Color(0xFF0E2136)
    val LoginSlateButton = Color(0xFF6B7280)

    val Jet = Color(0xFF000000)
    val Ink = Color(0xFF111827)
    val Charcoal = Color(0xFF3F3F46)
    val Muted = Color(0xFF52525B)
    val Hairline = Color(0xFF1F2937)
    val BorderLight = Color(0xFFE4E4E7)

    val Canvas = Color(0xFFFFFFFF)
    val SurfaceTint = Color(0xFFF8FAFC)
}

private val PurveyorLightColorScheme = lightColorScheme(
    primary = PurveyorBrandColors.Cyan,
    onPrimary = Color.White,
    primaryContainer = PurveyorBrandColors.CyanSoftContainer,
    onPrimaryContainer = PurveyorBrandColors.CyanInk,
    secondary = PurveyorBrandColors.Emerald,
    onSecondary = Color.White,
    secondaryContainer = PurveyorBrandColors.MintCard,
    onSecondaryContainer = PurveyorBrandColors.EmeraldDark,
    tertiary = PurveyorBrandColors.Amber,
    onTertiary = Color.White,
    tertiaryContainer = PurveyorBrandColors.AmberSoft,
    onTertiaryContainer = PurveyorBrandColors.AmberInk,
    background = PurveyorBrandColors.Canvas,
    onBackground = PurveyorBrandColors.Ink,
    surface = PurveyorBrandColors.Canvas,
    onSurface = PurveyorBrandColors.Ink,
    surfaceVariant = PurveyorBrandColors.SoftCardSurface,
    onSurfaceVariant = PurveyorBrandColors.Charcoal,
    surfaceContainerLowest = PurveyorBrandColors.Canvas,
    surfaceContainerLow = PurveyorBrandColors.SoftCardSurface,
    surfaceContainer = PurveyorBrandColors.SoftCardSurface,
    surfaceContainerHigh = PurveyorBrandColors.Canvas,
    outline = PurveyorBrandColors.NeutralBorder,
    outlineVariant = PurveyorBrandColors.NeutralBorder,
    error = PurveyorBrandColors.Crimson,
    onError = Color.White,
    errorContainer = PurveyorBrandColors.CrimsonSoft,
    onErrorContainer = PurveyorBrandColors.Crimson,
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

@Composable
fun PurveyorTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PurveyorLightColorScheme,
        typography = PurveyorTypography,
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
            .clip(RoundedCornerShape(8.dp))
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
