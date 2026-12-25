package com.purveyor.ops.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * Immutable, configuration-change-safe back stack for top-level workspace tabs.
 * Preserves cross-tab navigation history (e.g., Chat -> Job Card -> Back -> Chat)
 * and falls back to [home] before yielding Back to the Android OS.
 */
data class TabBackStack<T>(
    val home: T,
    val entries: List<T> = listOf(home),
) {
    val current: T
        get() = entries.lastOrNull() ?: home

    val previous: T?
        get() = if (entries.size > 1) entries[entries.size - 2] else if (current != home) home else null

    val canGoBack: Boolean
        get() = entries.size > 1 || current != home

    fun navigateTo(destination: T): TabBackStack<T> {
        if (destination == current) return this
        val nextEntries = (entries + destination).let { list ->
            if (list.size <= MAX_DEPTH) {
                list
            } else {
                listOf(home) + list.takeLast(MAX_DEPTH - 1)
            }
        }
        return copy(entries = nextEntries)
    }

    /**
     * Pops the top entry and returns the updated back stack, or `null` when already
     * at the root [home] tab (allowing the OS to exit/minimize the Activity).
     */
    fun popBack(): TabBackStack<T>? {
        if (entries.size > 1) {
            return copy(entries = entries.dropLast(1))
        }
        if (current != home) {
            return copy(entries = listOf(home))
        }
        return null
    }

    fun resetToHome(): TabBackStack<T> = TabBackStack(home = home, entries = listOf(home))

    fun serialize(nameOf: (T) -> String): String = entries.joinToString(",") { nameOf(it) }

    companion object {
        private const val MAX_DEPTH = 16

        fun <T> deserialize(
            serialized: String,
            home: T,
            parse: (String) -> T?,
        ): TabBackStack<T> {
            val parsed = serialized
                .split(',')
                .mapNotNull { token -> token.trim().takeIf { it.isNotEmpty() }?.let(parse) }
            val normalized = if (parsed.isEmpty()) listOf(home) else parsed
            return TabBackStack(home = home, entries = normalized)
        }
    }
}

/**
 * Lightweight, preview-safe wrapper around [NavigationBackHandler] with a dedicated
 * 1:1 [rememberNavigationEventState] for inline forms, overlays, and camera previews.
 */
@Composable
fun PurveyorBackHandler(
    isBackEnabled: Boolean,
    onBackCompleted: () -> Unit,
) {
    if (LocalNavigationEventDispatcherOwner.current == null) return
    val navigationState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = navigationState,
        isBackEnabled = isBackEnabled,
        onBackCompleted = onBackCompleted,
    )
}

/**
 * Wraps a navigable screen or detail page with native Android Predictive Back motion:
 * scales and translates the page horizontally following the user's edge-swipe gesture
 * (`EDGE_LEFT` / `EDGE_RIGHT`) before invoking [onBackCompleted].
 */
@Composable
fun PredictiveBackContainer(
    isBackEnabled: Boolean,
    onBackCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (LocalNavigationEventDispatcherOwner.current == null) {
        Box(modifier = modifier) { content() }
        return
    }

    val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    val transitionState = backState.transitionState
    val latestEvent = (transitionState as? NavigationEventTransitionState.InProgress)?.latestEvent
    val rawProgress = (latestEvent?.progress ?: 0f).coerceIn(0f, 1f)
    val swipeEdge = latestEvent?.swipeEdge ?: NavigationEvent.EDGE_LEFT

    val animatedScale by animateFloatAsState(
        targetValue = 1f - (rawProgress * 0.07f),
        label = "PredictiveBackScale",
    )
    val animatedAlpha by animateFloatAsState(
        targetValue = 1f - (rawProgress * 0.12f),
        label = "PredictiveBackAlpha",
    )
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val maxShiftDp = remember(windowInfo, density) {
        val widthDp = with(density) { windowInfo.containerSize.width.toDp() }
        ((widthDp.value / 14f) - 4f).coerceIn(14f, 44f)
    }
    val offsetX = when (swipeEdge) {
        NavigationEvent.EDGE_LEFT -> (rawProgress * maxShiftDp).dp
        NavigationEvent.EDGE_RIGHT -> (-rawProgress * maxShiftDp).dp
        else -> 0.dp
    }

    NavigationBackHandler(
        state = backState,
        isBackEnabled = isBackEnabled,
        onBackCompleted = onBackCompleted,
    )

    Box(
        modifier = modifier
            .offset(x = offsetX)
            .scale(animatedScale)
            .alpha(animatedAlpha),
    ) {
        content()
    }
}

/**
 * Scopes a tab's nested navigation handlers to a child [NavigationEventDispatcherOwner]
 * linked to the parent dispatcher via [rememberNavigationEventDispatcherOwner].
 * Disabling [isSelected] automatically disables all nested child handlers.
 */
@Composable
fun ScopedTabNavigationContainer(
    isSelected: Boolean,
    content: @Composable () -> Unit,
) {
    if (LocalNavigationEventDispatcherOwner.current == null) {
        content()
        return
    }
    val childOwner = rememberNavigationEventDispatcherOwner(enabled = isSelected)
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides childOwner) {
        content()
    }
}

/**
 * Self-contained Material 3 24dp vector icons for native top-bar Back navigation
 * and bottom NavigationBar tabs without requiring extra icon-pack artifacts.
 */
object PurveyorNavIcons {

    val ArrowBack: ImageVector by lazy {
        materialIcon("PurveyorArrowBack") {
            moveTo(20f, 11f)
            horizontalLineTo(7.83f)
            lineToRelative(5.59f, -5.59f)
            lineTo(12f, 4f)
            lineToRelative(-8f, 8f)
            lineToRelative(8f, 8f)
            lineToRelative(1.41f, -1.41f)
            lineTo(7.83f, 13f)
            horizontalLineTo(20f)
            verticalLineToRelative(-2f)
            close()
        }
    }

    /** Bold geometric outlined arrowhead back icon matching the Service Assistant top bar. */
    val BackChevron: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorBackChevron",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 12f)
                lineTo(19f, 5f)
                lineTo(15.5f, 12f)
                lineTo(19f, 19f)
                close()
                moveTo(4f, 12f)
                lineTo(15.5f, 12f)
            }
        }.build()
    }

    /** Crisp outlined cloud with sync arrows matching the jet-black Sync action tile. */
    val CloudSync: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorCloudSync",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Cloud outline
                moveTo(6.5f, 18f)
                horizontalLineTo(18f)
                arcToRelative(4f, 4f, 0f, false, false, 0.7f, -7.94f)
                arcToRelative(5.5f, 5.5f, 0f, false, false, -10.55f, -1.56f)
                arcToRelative(4f, 4f, 0f, false, false, -1.65f, 9.5f)
                close()
                // Upper sync arc
                moveTo(9.5f, 13.2f)
                arcToRelative(2.6f, 2.6f, 0f, false, true, 4.6f, -1.2f)
                // Upper arrowhead
                moveTo(14.3f, 10.6f)
                lineTo(14.3f, 12.2f)
                lineTo(12.7f, 12.2f)
                // Lower sync arc
                moveTo(14.5f, 14.3f)
                arcToRelative(2.6f, 2.6f, 0f, false, true, -4.6f, 1.2f)
                // Lower arrowhead
                moveTo(9.7f, 16.9f)
                lineTo(9.7f, 15.3f)
                lineTo(11.3f, 15.3f)
            }
        }.build()
    }

    /** Outlined paper-plane send icon with upload accent matching the crimson Send button. */
    val SendPlane: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorSendPlane",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Paper plane contour angled up-right
                moveTo(3f, 10.5f)
                lineTo(20.5f, 3.5f)
                lineTo(13.5f, 20.5f)
                lineTo(10.5f, 13.5f)
                close()
                moveTo(20.5f, 3.5f)
                lineTo(10.5f, 13.5f)
            }
            path(
                fill = SolidColor(Color.Black),
            ) {
                // Accent badge circle at bottom-right
                moveTo(18.5f, 15.2f)
                arcToRelative(3.3f, 3.3f, 0f, true, false, 0.01f, 0f)
                close()
            }
        }.build()
    }

    val Jobs: ImageVector by lazy {
        materialIcon("PurveyorJobs") {
            moveTo(19f, 3f)
            horizontalLineToRelative(-4.18f)
            curveTo(14.4f, 1.84f, 13.3f, 1f, 12f, 1f)
            reflectiveCurveToRelative(-2.4f, 0.84f, -2.82f, 2f)
            horizontalLineTo(5f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(14f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(5f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(12f, 3f)
            curveToRelative(0.55f, 0f, 1f, 0.45f, 1f, 1f)
            reflectiveCurveToRelative(-0.45f, 1f, -1f, 1f)
            reflectiveCurveToRelative(-1f, -0.45f, -1f, -1f)
            reflectiveCurveToRelative(0.45f, -1f, 1f, -1f)
            close()
            moveTo(7f, 8f)
            horizontalLineToRelative(10f)
            verticalLineToRelative(2f)
            horizontalLineTo(7f)
            verticalLineTo(8f)
            close()
            moveTo(7f, 12f)
            horizontalLineToRelative(10f)
            verticalLineToRelative(2f)
            horizontalLineTo(7f)
            verticalLineTo(12f)
            close()
            moveTo(7f, 16f)
            horizontalLineToRelative(7f)
            verticalLineToRelative(2f)
            horizontalLineTo(7f)
            verticalLineTo(16f)
            close()
        }
    }

    val Chat: ImageVector by lazy {
        materialIcon("PurveyorChat") {
            moveTo(20f, 2f)
            horizontalLineTo(4f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(18f)
            lineToRelative(4f, -4f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(4f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(6f, 9f)
            horizontalLineToRelative(12f)
            verticalLineToRelative(2f)
            horizontalLineTo(6f)
            verticalLineTo(9f)
            close()
            moveTo(6f, 12f)
            horizontalLineToRelative(8f)
            verticalLineToRelative(2f)
            horizontalLineTo(6f)
            verticalLineTo(12f)
            close()
            moveTo(6f, 6f)
            horizontalLineToRelative(12f)
            verticalLineToRelative(2f)
            horizontalLineTo(6f)
            verticalLineTo(6f)
            close()
        }
    }

    val Inventory: ImageVector by lazy {
        materialIcon("PurveyorInventory") {
            moveTo(20f, 6f)
            horizontalLineToRelative(-4f)
            verticalLineTo(4f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            horizontalLineToRelative(-4f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(2f)
            horizontalLineTo(4f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(11f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(16f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(8f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(10f, 4f)
            horizontalLineToRelative(4f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-4f)
            verticalLineTo(4f)
            close()
        }
    }

    val Calendar: ImageVector by lazy {
        materialIcon("PurveyorCalendar") {
            moveTo(19f, 4f)
            horizontalLineToRelative(-1f)
            verticalLineTo(2f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(2f)
            horizontalLineTo(8f)
            verticalLineTo(2f)
            horizontalLineTo(6f)
            verticalLineToRelative(2f)
            horizontalLineTo(5f)
            curveToRelative(-1.11f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(3f, 20f)
            curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(6f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(19f, 20f)
            horizontalLineTo(5f)
            verticalLineTo(10f)
            horizontalLineToRelative(14f)
            verticalLineToRelative(10f)
            close()
        }
    }

    val Meter: ImageVector by lazy {
        materialIcon("PurveyorMeter") {
            moveTo(12f, 4f)
            curveTo(7.03f, 4f, 3f, 8.03f, 3f, 13f)
            curveToRelative(0f, 2.76f, 1.24f, 5.23f, 3.2f, 6.88f)
            lineToRelative(1.41f, -1.41f)
            curveTo(6.02f, 17.16f, 5f, 15.2f, 5f, 13f)
            curveToRelative(0f, -3.86f, 3.14f, -7f, 7f, -7f)
            reflectiveCurveToRelative(7f, 3.14f, 7f, 7f)
            curveToRelative(0f, 2.2f, -1.02f, 4.16f, -2.61f, 5.47f)
            lineToRelative(1.41f, 1.41f)
            curveTo(19.76f, 18.23f, 21f, 15.76f, 21f, 13f)
            curveToRelative(0f, -4.97f, -4.03f, -9f, -9f, -9f)
            close()
            moveTo(12f, 11f)
            lineToRelative(4.24f, -2.83f)
            lineToRelative(-2.83f, 4.24f)
            curveToRelative(-0.39f, 0.59f, -1.18f, 0.75f, -1.77f, 0.36f)
            curveToRelative(-0.59f, -0.39f, -0.75f, -1.18f, -0.36f, -1.77f)
            close()
        }
    }

    val Alerts: ImageVector by lazy {
        materialIcon("PurveyorAlerts") {
            moveTo(1f, 21f)
            horizontalLineToRelative(22f)
            lineTo(12f, 2f)
            lineTo(1f, 21f)
            close()
            moveTo(13f, 18f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            close()
            moveTo(13f, 14f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(-4f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(4f)
            close()
        }
    }

    val Checks: ImageVector by lazy {
        materialIcon("PurveyorChecks") {
            moveTo(19f, 3f)
            horizontalLineTo(5f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(14f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(5f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(10f, 17f)
            lineToRelative(-5f, -5f)
            lineToRelative(1.41f, -1.41f)
            lineTo(10f, 14.17f)
            lineToRelative(7.59f, -7.59f)
            lineTo(19f, 8f)
            lineToRelative(-9f, 9f)
            close()
        }
    }

    val NotificationsBell: ImageVector by lazy {
        materialIcon("PurveyorNotificationsBell") {
            moveTo(12f, 22f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            horizontalLineToRelative(-4f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            close()
            moveTo(18f, 16f)
            verticalLineToRelative(-5f)
            curveToRelative(0f, -3.07f, -1.63f, -5.64f, -4.5f, -6.32f)
            verticalLineTo(4f)
            curveToRelative(0f, -0.83f, -0.67f, -1.5f, -1.5f, -1.5f)
            reflectiveCurveTo(10.5f, 3.17f, 10.5f, 4f)
            verticalLineToRelative(0.68f)
            curveTo(7.64f, 5.36f, 6f, 7.92f, 6f, 11f)
            verticalLineToRelative(5f)
            lineToRelative(-2f, 2f)
            verticalLineToRelative(1f)
            horizontalLineToRelative(16f)
            verticalLineToRelative(-1f)
            lineToRelative(-2f, -2f)
            close()
        }
    }

    val CheckMark: ImageVector by lazy {
        materialIcon("PurveyorCheckMark") {
            moveTo(9f, 16.17f)
            lineTo(4.83f, 12f)
            lineToRelative(-1.42f, 1.41f)
            lineTo(9f, 19f)
            lineTo(21f, 7f)
            lineToRelative(-1.41f, -1.41f)
            close()
        }
    }

    val PlantHealth: ImageVector by lazy {
        materialIcon("PurveyorPlantHealth") {
            moveTo(19f, 3f)
            horizontalLineTo(5f)
            curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(14f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineTo(5f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
            moveTo(19f, 19f)
            horizontalLineTo(5f)
            verticalLineTo(5f)
            horizontalLineToRelative(14f)
            verticalLineToRelative(14f)
            close()
            moveTo(7f, 13f)
            horizontalLineToRelative(2.3f)
            lineToRelative(1.7f, -4f)
            lineToRelative(2.1f, 7f)
            lineToRelative(1.6f, -3f)
            horizontalLineTo(17f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(-3.4f)
            lineToRelative(-0.6f, 1.1f)
            lineToRelative(-2f, -6.6f)
            lineToRelative(-2.9f, 6.5f)
            horizontalLineTo(7f)
            close()
        }
    }

    private inline fun materialIcon(
        name: String,
        block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black), pathBuilder = block)
    }.build()
}
