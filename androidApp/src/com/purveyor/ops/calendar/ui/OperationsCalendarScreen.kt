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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.purveyor.ops.calendar.domain.CalendarDateUtils
import com.purveyor.ops.calendar.domain.CalendarDaySummary
import com.purveyor.ops.calendar.domain.CalendarEventCategory
import com.purveyor.ops.calendar.domain.CalendarEventItem
import com.purveyor.ops.calendar.domain.CalendarFilterCategory
import com.purveyor.ops.calendar.domain.CalendarSyncFlag
import com.purveyor.ops.calendar.domain.CalendarViewMode
import java.util.Locale

private val TechBlue = Color(0xFF1565C0)
private val TechBlueSurface = Color(0xFFE3F2FD)
private val OperatorGreen = Color(0xFF2E7D32)
private val OperatorGreenSurface = Color(0xFFE8F5E9)
private val AlertAmber = Color(0xFFD84315)
private val AlertAmberSurface = Color(0xFFFBE9E7)
private val OfflineBadgeTint = Color(0xFF6A1B9A)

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
        // 1. Header & Period / View Switcher
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Operations Calendar",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        val scopeLabel = if (state.viewerRole.isSingleAssetScoped) {
                            "Scoped ${state.viewerRole.wireName} • Locked to ${state.scopedAssetId ?: "Asset"}"
                        } else {
                            "${state.viewerRole.wireName} View • ${if (state.selectedAssetFilter == "ALL") "All Assets" else state.selectedAssetFilter}"
                        }
                        Text(
                            text = scopeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { viewModel.jumpToToday() }) {
                        Text("Today")
                    }
                }

                // Month / Week Switcher + Period Navigation + Sync
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CalendarViewMode.entries.forEach { mode ->
                        val selected = state.viewMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setViewMode(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.refreshAsync(accessToken = accessToken, deviceId = deviceId) }) {
                        Text("Sync")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { viewModel.previousPeriod() }) {
                        Text("< Prev")
                    }
                    Text(
                        text = state.periodTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { viewModel.nextPeriod() }) {
                        Text("Next >")
                    }
                }

                // Activity Category Filter Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CalendarFilterCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = state.filterCategory == cat,
                            onClick = { viewModel.setFilterCategory(cat) },
                            label = { Text(cat.label) },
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
                            FilterChip(
                                selected = state.selectedAssetFilter == asset,
                                onClick = { viewModel.setAssetFilter(asset) },
                                label = { Text(if (asset == "ALL") "All Assets" else asset) },
                            )
                        }
                    }
                }

                state.statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.isOfflineFallback) AlertAmber else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 2. Color-Coded Legend + Collapsible Month / Week Grid
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LegendDotItem(color = TechBlue, label = "Tech Work")
                    LegendDotItem(color = OperatorGreen, label = "Operator m³/BW")
                    LegendDotItem(color = AlertAmber, label = "Alerts / Gaps")
                }

                HorizontalDivider()

                Row(modifier = Modifier.fillMaxWidth()) {
                    WEEKDAY_HEADERS.forEach { dayName ->
                        Text(
                            text = dayName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            text = "Activity Timeline — ${state.selectedDateIso} (${state.selectedDayEvents.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )

        if (state.selectedDayEvents.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "No recorded activity for ${state.selectedDateIso}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Select another highlighted date above or adjust your activity/asset filter.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        Text(text = label, style = MaterialTheme.typography.labelSmall)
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
        isSelected -> MaterialTheme.colorScheme.primaryContainer
        isToday -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        else -> Color.Transparent
    }
    val borderColor = when {
        isSelected -> MaterialTheme.colorScheme.primary
        isToday -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    }

    Column(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(BorderStroke(if (isSelected) 1.5.dp else 0.75.dp, borderColor), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = dayNumber,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (summary?.hasTechActivity == true) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(TechBlue))
            }
            if (summary?.hasOperatorActivity == true) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(OperatorGreen))
            }
            if (summary?.hasAlertsOrComplianceGap == true) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(AlertAmber))
            }
        }
    }
}

@Composable
private fun SelectedDaySummaryCard(summary: CalendarDaySummary) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                    text = "Day Rollup • ${summary.dateIso}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (summary.complianceGapFlag) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AlertAmberSurface,
                    ) {
                        Text(
                            text = "Compliance Gap / Review",
                            style = MaterialTheme.typography.labelSmall,
                            color = AlertAmber,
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
                    value = "${summary.techJobsCompletedCount} done • ${summary.techJobsScheduledCount} sched",
                    subtitle = "${String.format(Locale.US, "%.2f", summary.totalTechActiveHours)} active hrs",
                    accent = TechBlue,
                    surface = TechBlueSurface,
                    modifier = Modifier.weight(1f),
                )
                SummaryMetricPill(
                    title = "Operator Logs",
                    value = "${summary.operatorVolumeLogsCount} m³ • +${String.format(Locale.US, "%.1f", summary.totalDeltaVolumeM3)} m³",
                    subtitle = "${summary.backwashEventsCount} BW • ${summary.autoHeadChecksCompleted} Head",
                    accent = OperatorGreen,
                    surface = OperatorGreenSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            if (summary.alertsAndCallsDueCount > 0) {
                Text(
                    text = "${summary.alertsAndCallsDueCount} Filter-Change Prompt(s) / Admin Follow-Up(s) logged",
                    style = MaterialTheme.typography.labelMedium,
                    color = AlertAmber,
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
            Text(text = value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = Color(0xFF1A1A1A))
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = Color(0xFF444444))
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
        CalendarEventCategory.TECH_JOB_CARD -> TechBlueSurface to TechBlue
        CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
        CalendarEventCategory.BACKWASH_RECORD,
        CalendarEventCategory.AUTO_HEAD_CHECK,
        -> OperatorGreenSurface to OperatorGreen
        CalendarEventCategory.ADMIN_PROMPT_OR_CALL -> AlertAmberSurface to AlertAmber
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

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTapThrough),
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
                    Surface(shape = RoundedCornerShape(6.dp), color = badgeBg) {
                        Text(
                            text = event.eventCategory.badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeTextColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (event.syncFlag == CalendarSyncFlag.VERIFIED) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            OfflineBadgeTint.copy(alpha = 0.14f)
                        },
                    ) {
                        Text(
                            text = event.syncFlag.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (event.syncFlag == CalendarSyncFlag.VERIFIED) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                OfflineBadgeTint
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = event.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )

            Text(
                text = "${event.assetName} (${event.assetId}) • ${event.siteName.ifBlank { event.systemType }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = event.summaryMetrics,
                style = MaterialTheme.typography.bodyMedium,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${event.actorName} (${event.actorRole})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (canViewBilling && event.billableTotal != null) {
                    Text(
                        text = "Billable: KES ${String.format(Locale.US, "%,.2f", event.billableTotal)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = TechBlue,
                    )
                }
            }

            if (!event.thumbnailUrl.isNullOrBlank()) {
                Text(
                    text = "Photo Evidence Attached: ${event.thumbnailUrl}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OperatorGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(onClick = onTapThrough) {
                    Text(actionLabel)
                }
            }
        }
    }
}
