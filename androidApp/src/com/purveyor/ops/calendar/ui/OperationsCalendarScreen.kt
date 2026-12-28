package com.purveyor.ops.calendar.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.calendar.domain.CalendarDateUtils
import com.purveyor.ops.calendar.domain.CalendarDaySummary
import com.purveyor.ops.calendar.domain.CalendarEventCategory
import com.purveyor.ops.calendar.domain.CalendarEventItem
import com.purveyor.ops.calendar.domain.CalendarFilterCategory
import com.purveyor.ops.calendar.domain.CalendarSyncFlag
import com.purveyor.ops.calendar.domain.CalendarViewMode
import com.purveyor.ops.ui.PurveyorBrandColors
import java.util.Locale

private val TechCyan = PurveyorBrandColors.CyanDark
private val TechCyanSurface = PurveyorBrandColors.CyanSoftContainer
private val OperatorEmerald = PurveyorBrandColors.EmeraldDark
private val OperatorEmeraldSurface = PurveyorBrandColors.MintCard
private val AlertCrimson = PurveyorBrandColors.Crimson
private val AlertCrimsonSurface = PurveyorBrandColors.CrimsonSoft
private val OfflineAmber = PurveyorBrandColors.AmberInk
private val OfflineAmberSurface = PurveyorBrandColors.AmberSoft

private val WEEKDAY_HEADERS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

/**
 * Operations Calendar Overview screen showing Month / Week visual activity summaries across
 * Technicians and Operators with role-enforced asset scoping, offline-safe capture date plotting,
 * and tap-through navigation to Job Cards, Camera Volume Captures, and Admin Filter Prompts.
 */
@Composable
fun OperationsCalendarScreen(
    viewModel: CalendarViewModel,
    accessToken: String? = null,
    deviceId: String? = null,
    onOpenJobCard: (jobCardId: String) -> Unit = {},
    onOpenVolumeCapture: (assetId: String) -> Unit = {},
    onOpenAdminPrompt: (assetId: String, promptId: String) -> Unit = { _, _ -> },
) {
    val state by viewModel.uiState.collectAsState()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Purveyor Teal Header & Period / View Switcher
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Operations Calendar",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        val scopeLabel = if (state.viewerRole.isSingleAssetScoped) {
                            "Scoped ${state.viewerRole.wireName} · ${state.scopedAssetId ?: "Asset"}"
                        } else {
                            "${state.viewerRole.wireName} View · ${if (state.selectedAssetFilter == "ALL") "All Assets" else state.selectedAssetFilter}"
                        }
                        Text(
                            text = scopeLabel,
                            color = PurveyorBrandColors.CyanInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CalendarHeroPill(
                            label = "Today",
                            selected = true,
                            onClick = { viewModel.jumpToToday() },
                        )
                        CalendarHeroPill(
                            label = "Sync",
                            selected = false,
                            onClick = { viewModel.refreshAsync(accessToken = accessToken, deviceId = deviceId) },
                        )
                    }
                }

                // Month / Week Switcher + Period Navigation
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CalendarViewMode.entries.forEach { mode ->
                        CalendarHeroPill(
                            label = mode.label,
                            selected = state.viewMode == mode,
                            onClick = { viewModel.setViewMode(mode) },
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    CalendarHeroPill(label = "<", selected = false, onClick = { viewModel.previousPeriod() })
                    Text(
                        text = state.periodTitle,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    CalendarHeroPill(label = ">", selected = false, onClick = { viewModel.nextPeriod() })
                }

                // Activity Category Filter Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CalendarFilterCategory.entries.forEach { cat ->
                        CalendarHeroPill(
                            label = cat.label,
                            selected = state.filterCategory == cat,
                            onClick = { viewModel.setFilterCategory(cat) },
                        )
                    }
                }

                // Asset Filter Bar (hidden for single-asset QR Operator / Client sessions)
                if (!state.viewerRole.isSingleAssetScoped && state.availableAssets.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.availableAssets.forEach { asset ->
                            CalendarHeroPill(
                                label = if (asset == "ALL") "All Assets" else asset,
                                selected = state.selectedAssetFilter == asset,
                                onClick = { viewModel.setAssetFilter(asset) },
                            )
                        }
                    }
                }
            }
        }

        state.statusMessage?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = if (state.isOfflineFallback) OfflineAmberSurface else PurveyorBrandColors.CyanSoftContainer,
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (state.isOfflineFallback) OfflineAmber else PurveyorBrandColors.CyanInk,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        // 2. Color-Coded Legend + Month / Week Grid
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = Color.White,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LegendDotItem(color = TechCyan, label = "Tech Work")
                    LegendDotItem(color = PurveyorBrandColors.Emerald, label = "Operator m³/BW")
                    LegendDotItem(color = AlertCrimson, label = "Alerts / Gaps")
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)

                Row(modifier = Modifier.fillMaxWidth()) {
                    WEEKDAY_HEADERS.forEach { dayName ->
                        Text(
                            text = dayName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            color = PurveyorBrandColors.Muted,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val gridCells: List<String?> = when (state.viewMode) {
                    CalendarViewMode.MONTH -> CalendarDateUtils.monthGridCells(state.anchorDateIso)
                    CalendarViewMode.WEEK -> CalendarDateUtils.weekDatesContaining(state.anchorDateIso)
                }

                gridCells.chunked(7).forEach { weekRow ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        weekRow.forEach { dateIso ->
                            CalendarDayCell(
                                dateIso = dateIso,
                                isSelected = dateIso == state.selectedDateIso,
                                isToday = dateIso == state.todayDateIso,
                                summary = dateIso?.let { state.daySummariesByDate[it] },
                                onClick = { if (dateIso != null) viewModel.selectDate(dateIso) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // 3. Selected Day Summary Header
        SelectedDaySummaryCard(summary = state.selectedDaySummary)

        // 4. Chronological Split Activity Feed (TECH vs OPERATOR vs ALERT/CALL)
        Text(
            text = "Activity Timeline · ${state.selectedDateIso} (${state.selectedDayEvents.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = PurveyorBrandColors.Ink,
        )

        if (state.selectedDayEvents.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.SoftCardSurface,
                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "No recorded activity for ${state.selectedDateIso}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "Select another highlighted date above or adjust your activity/asset filter.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
            }
        } else {
            state.selectedDayEvents.forEach { event ->
                CalendarEventCard(
                    event = event,
                    canViewBilling = state.viewerRole.canViewBilling,
                    onTapThrough = {
                        when (event.eventCategory) {
                            CalendarEventCategory.TECH_JOB_CARD -> onOpenJobCard(event.linkedRecordId)
                            CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
                            CalendarEventCategory.BACKWASH_RECORD,
                            CalendarEventCategory.AUTO_HEAD_CHECK,
                            -> onOpenVolumeCapture(event.assetId)
                            CalendarEventCategory.ADMIN_PROMPT_OR_CALL ->
                                onOpenAdminPrompt(event.assetId, event.linkedRecordId)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun CalendarHeroPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) Color.White else Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        border = if (selected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.85f)),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) PurveyorBrandColors.CyanInk else Color.White,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun LegendDotItem(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = PurveyorBrandColors.Charcoal,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CalendarDayCell(
    dateIso: String?,
    isSelected: Boolean,
    isToday: Boolean,
    summary: CalendarDaySummary?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (dateIso == null) {
        Box(modifier = modifier.height(50.dp))
        return
    }
    val dayNumber = dateIso.substring(8, 10).toIntOrNull()?.toString() ?: ""
    val bgColor = when {
        isSelected -> PurveyorBrandColors.Cyan
        isToday -> PurveyorBrandColors.MintCard
        else -> Color.Transparent
    }
    val borderColor = when {
        isSelected -> PurveyorBrandColors.CyanDark
        isToday -> PurveyorBrandColors.Emerald
        else -> PurveyorBrandColors.NeutralBorder.copy(alpha = 0.65f)
    }

    Column(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(BorderStroke(if (isSelected) 1.5.dp else 0.75.dp, borderColor), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = dayNumber,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
            color = when {
                isSelected -> Color.White
                isToday -> PurveyorBrandColors.EmeraldDark
                else -> PurveyorBrandColors.Ink
            },
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (summary?.hasTechActivity == true) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) Color.White else TechCyan),
                )
            }
            if (summary?.hasOperatorActivity == true) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) PurveyorBrandColors.LimeGreen else PurveyorBrandColors.ForestGreen),
                )
            }
            if (summary?.hasAlertsOrComplianceGap == true) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) PurveyorBrandColors.CrimsonFleetBlush else AlertCrimson),
                )
            }
        }
    }
}

@Composable
private fun SelectedDaySummaryCard(summary: CalendarDaySummary) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SoftCardSurface,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Day Rollup · ${summary.dateIso}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                if (summary.complianceGapFlag) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = AlertCrimsonSurface,
                    ) {
                        Text(
                            text = "Compliance Gap / Review",
                            style = MaterialTheme.typography.labelSmall,
                            color = AlertCrimson,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SummaryMetricPill(
                    title = "Tech Work",
                    value = "${summary.techJobsCompletedCount} done · ${summary.techJobsScheduledCount} sched",
                    subtitle = "${String.format(Locale.US, "%.2f", summary.totalTechActiveHours)} active hrs",
                    accent = TechCyan,
                    surface = TechCyanSurface,
                    modifier = Modifier.weight(1f),
                )
                SummaryMetricPill(
                    title = "Operator Logs",
                    value = "${summary.operatorVolumeLogsCount} m³ · +${String.format(Locale.US, "%.1f", summary.totalDeltaVolumeM3)} m³",
                    subtitle = "${summary.backwashEventsCount} BW · ${summary.autoHeadChecksCompleted} Head",
                    accent = OperatorEmerald,
                    surface = OperatorEmeraldSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            if (summary.alertsAndCallsDueCount > 0) {
                Text(
                    text = "${summary.alertsAndCallsDueCount} Filter-Change Prompt(s) / Admin Follow-Up(s) logged",
                    style = MaterialTheme.typography.labelMedium,
                    color = AlertCrimson,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SummaryMetricPill(
    title: String,
    value: String,
    subtitle: String,
    accent: Color,
    surface: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = surface,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.Bold)
            Text(text = value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = PurveyorBrandColors.Ink)
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = PurveyorBrandColors.Charcoal)
        }
    }
}

@Composable
private fun CalendarEventCard(
    event: CalendarEventItem,
    canViewBilling: Boolean,
    onTapThrough: () -> Unit,
) {
    val (badgeBg, badgeTextColor) = when (event.eventCategory) {
        CalendarEventCategory.TECH_JOB_CARD -> TechCyanSurface to TechCyan
        CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
        CalendarEventCategory.BACKWASH_RECORD,
        CalendarEventCategory.AUTO_HEAD_CHECK,
        -> OperatorEmeraldSurface to OperatorEmerald
        CalendarEventCategory.ADMIN_PROMPT_OR_CALL -> AlertCrimsonSurface to AlertCrimson
    }
    val ctaColor = when (event.eventCategory) {
        CalendarEventCategory.TECH_JOB_CARD -> PurveyorBrandColors.Cyan
        CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
        CalendarEventCategory.BACKWASH_RECORD,
        CalendarEventCategory.AUTO_HEAD_CHECK,
        -> PurveyorBrandColors.Emerald
        CalendarEventCategory.ADMIN_PROMPT_OR_CALL -> PurveyorBrandColors.Crimson
    }

    val timeLabel = if (event.occurredAtIsoUtc.length >= 16) {
        "${event.occurredAtIsoUtc.substring(11, 16)} UTC"
    } else {
        event.occurredAtIsoUtc
    }

    val actionLabel = when (event.eventCategory) {
        CalendarEventCategory.TECH_JOB_CARD -> "Open Job Card"
        CalendarEventCategory.OPERATOR_VOLUME_CAPTURE -> "Open Volume Capture"
        CalendarEventCategory.BACKWASH_RECORD,
        CalendarEventCategory.AUTO_HEAD_CHECK,
        -> "Inspect Asset Logs"
        CalendarEventCategory.ADMIN_PROMPT_OR_CALL -> "Open Admin Prompt"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onTapThrough),
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(shape = RoundedCornerShape(10.dp), color = badgeBg) {
                        Text(
                            text = event.eventCategory.badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeTextColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (event.syncFlag == CalendarSyncFlag.VERIFIED) {
                            PurveyorBrandColors.SoftCardSurface
                        } else {
                            OfflineAmberSurface
                        },
                    ) {
                        Text(
                            text = event.syncFlag.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (event.syncFlag == CalendarSyncFlag.VERIFIED) {
                                PurveyorBrandColors.Muted
                            } else {
                                OfflineAmber
                            },
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = PurveyorBrandColors.Muted,
                )
            }

            Text(
                text = event.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = PurveyorBrandColors.Ink,
            )

            Text(
                text = "${event.assetName} (${event.assetId}) · ${event.siteName.ifBlank { event.systemType }}",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = event.summaryMetrics,
                style = MaterialTheme.typography.bodyMedium,
                color = PurveyorBrandColors.Charcoal,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${event.actorName} (${event.actorRole})",
                    style = MaterialTheme.typography.labelSmall,
                    color = PurveyorBrandColors.Muted,
                )
                if (canViewBilling && event.billableTotal != null) {
                    Text(
                        text = "Billable: KES ${String.format(Locale.US, "%,.2f", event.billableTotal)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = TechCyan,
                    )
                }
            }

            if (!event.thumbnailUrl.isNullOrBlank()) {
                Text(
                    text = "Photo Evidence Attached: ${event.thumbnailUrl}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OperatorEmerald,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(
                    onClick = onTapThrough,
                    colors = ButtonDefaults.buttonColors(containerColor = ctaColor),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(actionLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
