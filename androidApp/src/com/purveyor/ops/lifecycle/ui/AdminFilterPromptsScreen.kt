package com.purveyor.ops.lifecycle.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.FilterDecisionAction
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.RecoveryStatus
import com.purveyor.ops.time.IsoUtcTime
import com.purveyor.ops.ui.PurveyorAnimatedCounterText
import com.purveyor.ops.ui.PurveyorBrandColors
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val AlertCardBg = Color(0xFF171B21)
private val AlertCardElevated = Color(0xFF242A33)
private val AlertCardBorder = Color(0xFF2D343F)
private val AlertCardDivider = Color(0xFF2A313C)
private val AlertLabelMuted = Color(0xFF94A0B0)
private val AlertSubtitleMuted = Color(0xFFB4BECA)
private val AlertCriticalBright = Color(0xFFF87171)
private val AlertWarningBright = Color(0xFFFBBF24)
private val AlertAmberSchedule = Color(0xFFE58E26)

/**
 * Filter-Change Decision & Action Prompts screen.
 * Displays animated equipment visuals (`Equipment view` / `Internal overview` modeled from
 * `animation assets/`) alongside live telemetry, auto-head verification, volume RUL, and PRI
 * recovery evidence on high-contrast Charcoal & Soft White cards.
 *
 * In [isTechnicianMode] (default on field devices), alerts are dispatched as billable Work Done items
 * from the Operations Dashboard and clear automatically when the technician completes them with
 * after-work photo proof on Step 5/7 — preventing unilateral local job card creation or unverified resolution.
 */
@Composable
fun AdminFilterPromptsScreen(
    viewModel: AdminFilterPromptsViewModel,
    onOpenReplacementJobCard: (JobCard) -> Unit,
    onInspectMeterReading: (assetId: String) -> Unit,
    isTechnicianMode: Boolean = true,
    onOpenLinkedJobCard: (jobCardId: String) -> Unit = {},
    onRequestDispatchInChat: ((AdminActionPrompt) -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        // Primary Charcoal & Ocean Blue/Aqua Hero KPI Header
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.CharcoalDeep,
            border = BorderStroke(1.dp, AlertCardBorder),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Filter-Change & System Alerts",
                            color = PurveyorBrandColors.SoftWhite,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        val headerSubtitle = when {
                            state.isUnassignedRestrictionActive ->
                                "Assigned-asset alerts only · No active asset assignment"
                            state.restrictToAssignedAssets && state.assetId.isBlank() && state.assignedAssetIds.isNotEmpty() ->
                                "Assigned Assets (${state.assignedAssetIds.size}): ${state.assignedAssetIds.joinToString(", ")}"
                            state.assetId.isNotBlank() ->
                                "Asset: ${state.assetId} · Volume RUL & Backwash PRI engine"
                            else ->
                                "Volume RUL & Backwash PRI decision engine"
                        }
                        Text(
                            text = headerSubtitle,
                            color = PurveyorBrandColors.AquaSubtitle.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                // Telemetry KPI strip in Charcoal & Soft White with upward-rolling counters
                Surface(
                    color = PurveyorBrandColors.CharcoalPrimary,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AlertCardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text("CRITICAL", color = AlertLabelMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            PurveyorAnimatedCounterText(
                                count = state.openCriticalCount,
                                color = if (state.openCriticalCount > 0) AlertCriticalBright else PurveyorBrandColors.SoftWhite,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                        Column {
                            Text("WARNING", color = AlertLabelMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            PurveyorAnimatedCounterText(
                                count = state.openWarningCount,
                                color = if (state.openWarningCount > 0) AlertWarningBright else PurveyorBrandColors.SoftWhite,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                        Column {
                            Text("UNITS SCORED", color = AlertLabelMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            PurveyorAnimatedCounterText(
                                count = state.latestEvaluations.size,
                                color = PurveyorBrandColors.LimeGreen,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                    }
                }

                if (!state.isUnassignedRestrictionActive) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Show Resolved",
                                color = PurveyorBrandColors.SoftWhite,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Switch(
                                checked = state.showResolved,
                                onCheckedChange = viewModel::toggleShowResolved,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = PurveyorBrandColors.SoftWhite,
                                    checkedTrackColor = PurveyorBrandColors.Aqua,
                                    uncheckedThumbColor = AlertSubtitleMuted,
                                    uncheckedTrackColor = AlertCardElevated,
                                    uncheckedBorderColor = AlertCardBorder,
                                ),
                            )
                        }
                        Surface(
                            color = PurveyorBrandColors.OceanBlue,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, PurveyorBrandColors.Aqua.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.evaluateAndRefresh(state.assetId) },
                        ) {
                            Text(
                                text = "Re-Evaluate Units",
                                color = PurveyorBrandColors.SoftWhite,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        // Assigned Asset Quick-Filter Chips
        if (state.restrictToAssignedAssets && state.assignedAssetIds.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.assetId.isBlank(),
                    onClick = { viewModel.selectAssignedAsset(null) },
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("All Assigned (${state.assignedAssetIds.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = PurveyorBrandColors.OceanBlue,
                        selectedLabelColor = PurveyorBrandColors.SoftWhite,
                        containerColor = PurveyorBrandColors.SoftCardSurface,
                        labelColor = PurveyorBrandColors.CharcoalPrimary,
                    ),
                )
                state.assignedAssetIds.forEach { assignedId ->
                    FilterChip(
                        selected = state.assetId == assignedId,
                        onClick = { viewModel.selectAssignedAsset(assignedId) },
                        shape = RoundedCornerShape(10.dp),
                        label = { Text(assignedId) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PurveyorBrandColors.OceanBlue,
                            selectedLabelColor = PurveyorBrandColors.SoftWhite,
                            containerColor = PurveyorBrandColors.SoftCardSurface,
                            labelColor = PurveyorBrandColors.CharcoalPrimary,
                        ),
                    )
                }
            }
        }

        state.statusBanner?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.AquaSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.Aqua.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = PurveyorBrandColors.OceanDeep,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        // Primary Actionable Alert Cards (Animated Equipment Diagnostics)
        if (state.isUnassignedRestrictionActive) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = AlertCardBg,
                border = BorderStroke(1.dp, AlertCardBorder),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "No Assigned Asset Alerts",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.SoftWhite,
                    )
                    Text(
                        text = "You can only view filter and system alerts for assets with an active Job Card assigned to you. Alerts will appear here automatically once Dispatch assigns you to an asset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AlertSubtitleMuted,
                    )
                }
            }
        } else if (state.prompts.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.LimeSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.ForestGreen.copy(alpha = 0.40f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "All Filter Units Healthy",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.ForestGreen,
                    )
                    Text(
                        text = "No open Filter Alerts for ${state.assetId.ifBlank { "your assigned assets" }}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.ForestInk,
                    )
                }
            }
        } else {
            state.prompts.forEach { prompt ->
                AdminPromptCard(
                    prompt = prompt,
                    isTechnicianMode = isTechnicianMode,
                    onOpenLinkedJobCard = {
                        prompt.linkedJobCardId?.let(onOpenLinkedJobCard)
                    },
                    onCreateReplacementJobCard = {
                        val draft = viewModel.createReplacementJobCard(prompt.promptId)
                        if (draft != null) {
                            onOpenReplacementJobCard(draft)
                        }
                    },
                    onRequestDispatchInChat = onRequestDispatchInChat?.let { cb -> { cb(prompt) } },
                    onInspectMeter = { onInspectMeterReading(prompt.assetId) },
                    onAcknowledge = { viewModel.acknowledgePrompt(prompt.promptId) },
                    onResolve = { viewModel.resolvePrompt(prompt.promptId) },
                )
            }
        }

        // Combined Evaluation Summary per Filter Unit (Severity-Coded Matrix)
        if (state.latestEvaluations.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = AlertCardBg,
                border = BorderStroke(1.dp, AlertCardBorder),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Unit Decision Matrix (Volume + Backwash PRI)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.SoftWhite,
                    )
                    state.latestEvaluations.forEachIndexed { idx, eval ->
                        val topSeverity = eval.activePrompts
                            .filter { it.status != AdminPromptStatus.RESOLVED }
                            .maxByOrNull { it.severity.rank }
                            ?.severity
                        val (titleColor, pillBg, pillLabel) = when {
                            topSeverity == AdminPromptSeverity.CRITICAL ||
                                eval.decisionAction == FilterDecisionAction.REPLACE_FILTER -> Triple(
                                AlertCriticalBright,
                                PurveyorBrandColors.CrimsonFleet.copy(alpha = 0.24f),
                                "CRITICAL",
                            )
                            topSeverity == AdminPromptSeverity.WARNING ||
                                eval.decisionAction == FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING ||
                                eval.decisionAction == FilterDecisionAction.PLAN_FILTER_REPLACEMENT ||
                                eval.decisionAction == FilterDecisionAction.INSPECT_METER_READING -> Triple(
                                AlertWarningBright,
                                PurveyorBrandColors.Amber.copy(alpha = 0.22f),
                                "ACTION DUE",
                            )
                            else -> Triple(
                                PurveyorBrandColors.LimeGreen,
                                PurveyorBrandColors.ForestGreen.copy(alpha = 0.30f),
                                "HEALTHY",
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = "${eval.unitName} [${eval.technologyType.label} · ${eval.headType.label}]",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = PurveyorBrandColors.SoftWhite,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                Surface(
                                    color = pillBg,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, titleColor.copy(alpha = 0.40f)),
                                ) {
                                    Text(
                                        text = pillLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = titleColor,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                text = "Decision: ${eval.decisionAction.label} — ${eval.rationale}",
                                style = MaterialTheme.typography.bodySmall,
                                color = AlertSubtitleMuted,
                            )
                        }
                        if (idx < state.latestEvaluations.lastIndex) {
                            HorizontalDivider(color = AlertCardDivider)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminPromptCard(
    prompt: AdminActionPrompt,
    isTechnicianMode: Boolean,
    onOpenLinkedJobCard: () -> Unit,
    onCreateReplacementJobCard: () -> Unit,
    onRequestDispatchInChat: (() -> Unit)?,
    onInspectMeter: () -> Unit,
    onAcknowledge: () -> Unit,
    onResolve: () -> Unit,
) {
    var viewMode by remember(prompt.promptId) {
        mutableStateOf(AlertEquipmentViewMode.INTERNAL_OVERVIEW)
    }

    val isResolved = prompt.status == AdminPromptStatus.RESOLVED
    val severityStyle = when {
        isResolved -> AlertSeverityStyle(
            pillLabel = "Resolved",
            pillBg = PurveyorBrandColors.ForestGreen.copy(alpha = 0.30f),
            pillText = PurveyorBrandColors.LimeGreen,
            cardAccentBorder = PurveyorBrandColors.ForestGreen.copy(alpha = 0.50f),
        )
        prompt.severity == AdminPromptSeverity.CRITICAL -> AlertSeverityStyle(
            pillLabel = "Critical",
            pillBg = PurveyorBrandColors.CrimsonFleet.copy(alpha = 0.25f),
            pillText = AlertCriticalBright,
            cardAccentBorder = PurveyorBrandColors.CrimsonFleet.copy(alpha = 0.45f),
        )
        prompt.severity == AdminPromptSeverity.WARNING -> AlertSeverityStyle(
            pillLabel = "Warning",
            pillBg = PurveyorBrandColors.Amber.copy(alpha = 0.22f),
            pillText = AlertWarningBright,
            cardAccentBorder = PurveyorBrandColors.Amber.copy(alpha = 0.45f),
        )
        else -> AlertSeverityStyle(
            pillLabel = "Info",
            pillBg = PurveyorBrandColors.OceanBlue.copy(alpha = 0.32f),
            pillText = PurveyorBrandColors.Aqua,
            cardAccentBorder = PurveyorBrandColors.Aqua.copy(alpha = 0.40f),
        )
    }
    val (pillLabel, pillBg, pillText, cardAccentBorder) = severityStyle

    val ev = prompt.evidenceSnapshot
    val daysSinceCheck = computeDaysSinceLastCheck(
        lastCheckedIso = ev.autoHeadLastCheckedAtIsoUtc,
        referenceIso = ev.capturedAtIsoUtc,
    )
    val inspectionIntervalDays = ev.autoHeadRecommendedSchedule?.intervalDays ?: 7

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = AlertCardBg,
        border = BorderStroke(1.dp, cardAccentBorder),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Header: Asset ID, Filter Unit ID, Technology · Vessel/Head + Severity Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = prompt.assetId,
                        color = PurveyorBrandColors.SoftWhite,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = prompt.filterUnitId,
                        color = AlertSubtitleMuted,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildEquipmentSubtitle(prompt),
                        color = AlertLabelMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        color = pillBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, pillText.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = pillLabel,
                            color = pillText,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    if (prompt.occurrenceCount > 1) {
                        Text(
                            text = "${prompt.status.label} · ×${prompt.occurrenceCount}",
                            color = AlertLabelMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // 2. View Mode Toggle: Equipment view | Internal overview
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlertEquipmentViewMode.entries.forEach { mode ->
                    val selected = viewMode == mode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) AlertCardElevated else Color.Transparent)
                            .then(
                                if (selected) {
                                    Modifier.border(
                                        width = 1.dp,
                                        color = PurveyorBrandColors.Aqua.copy(alpha = 0.35f),
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { viewMode = mode }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mode.label,
                            color = if (selected) PurveyorBrandColors.SoftWhite else AlertLabelMuted,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
            }

            // 3. Split Hero Row: Left Animated Equipment Visual + Right Telemetry Column
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Animated Equipment Visual from `animation assets/`
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(216.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AlertEquipmentAnimatedVisual(
                        prompt = prompt,
                        viewMode = viewMode,
                        modifier = Modifier.fillMaxWidth().height(212.dp),
                    )
                }

                // Right Stacked Telemetry Metrics
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Top 3 Alert-Specific Diagnostics
                    when (prompt.promptReason) {
                        AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE,
                        AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH,
                        -> {
                            val verificationText = when {
                                isResolved -> "Verified"
                                prompt.promptReason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH -> "Mismatch"
                                else -> "Overdue"
                            }
                            AlertMetricItem(
                                label = "Auto-head verification",
                                value = verificationText,
                                valueColor = pillText,
                                isHeroValue = true,
                            )
                            AlertMetricItem(
                                label = "Days since last check",
                                value = daysSinceCheck?.let { "${fmt1(it)} days" } ?: "Never checked",
                                valueColor = if (isResolved) PurveyorBrandColors.LimeGreen else pillText,
                                isEmphasis = true,
                            )
                            AlertMetricItem(
                                label = "Inspection interval",
                                value = "$inspectionIntervalDays days",
                                valueColor = PurveyorBrandColors.SoftWhite,
                            )
                        }

                        AdminPromptReason.FILTER_CHANGE_DUE,
                        AdminPromptReason.FILTER_CHANGE_WARNING,
                        -> {
                            val conditionText = when {
                                isResolved -> "Replaced"
                                prompt.promptReason == AdminPromptReason.FILTER_CHANGE_DUE -> "Replace Due"
                                else -> "Plan Change"
                            }
                            AlertMetricItem(
                                label = "Media condition",
                                value = conditionText,
                                valueColor = pillText,
                                isHeroValue = true,
                            )
                            AlertMetricItem(
                                label = "Capacity used",
                                value = "${fmt1(ev.capacityUsedPct)}%",
                                valueColor = if (isResolved) PurveyorBrandColors.LimeGreen else pillText,
                                isEmphasis = true,
                            )
                            AlertMetricItem(
                                label = "Replacement part",
                                value = ev.replacementPartItemCode,
                                valueColor = PurveyorBrandColors.SoftWhite,
                            )
                        }

                        AdminPromptReason.METER_OR_FLOW_ANOMALY -> {
                            AlertMetricItem(
                                label = "Flow & meter check",
                                value = if (isResolved) "Verified" else "Anomaly",
                                valueColor = pillText,
                                isHeroValue = true,
                            )
                            AlertMetricItem(
                                label = "Flow loss",
                                value = "${fmt1(ev.flowLossPct)}%",
                                valueColor = if (isResolved) PurveyorBrandColors.LimeGreen else pillText,
                                isEmphasis = true,
                            )
                            AlertMetricItem(
                                label = "Derived flow rate",
                                value = ev.derivedFlowRateM3h?.let { "${fmt2(it)} m³/h" } ?: "Unverified",
                                valueColor = PurveyorBrandColors.SoftWhite,
                            )
                        }
                    }

                    HorizontalDivider(color = AlertCardDivider)

                    // Bottom 3 Hydraulic & Operating Metrics
                    val deltaPVal = ev.latestDeltaPBar ?: 0.0
                    val deltaPColor = when {
                        deltaPVal >= ev.maxDeltaPBar -> AlertCriticalBright
                        deltaPVal >= ev.maxDeltaPBar * 0.8 -> AlertWarningBright
                        else -> PurveyorBrandColors.SoftWhite
                    }
                    AlertMetricItem(
                        label = "Pressure differential",
                        value = "${fmt2(deltaPVal)} bar",
                        valueColor = deltaPColor,
                    )

                    val operatingCycleText = when {
                        prompt.promptReason == AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE && !isResolved -> "Unverified"
                        prompt.promptReason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH && !isResolved -> "Schedule Drift"
                        ev.backwashCycleCount == 0 -> "Unverified"
                        else -> "Service (${ev.backwashCycleCount} cyc)"
                    }
                    AlertMetricItem(
                        label = "Operating cycle",
                        value = operatingCycleText,
                        valueColor = PurveyorBrandColors.SoftWhite,
                    )

                    if (prompt.headType == FilterHeadType.AUTOMATIC) {
                        val cfgSchedule = ev.autoHeadConfiguredSchedule?.label ?: "Unset"
                        AlertMetricItem(
                            label = "Configured schedule",
                            value = cfgSchedule,
                            valueColor = if (ev.autoHeadConfiguredSchedule == null) {
                                AlertAmberSchedule
                            } else {
                                PurveyorBrandColors.Aqua
                            },
                        )
                    } else {
                        AlertMetricItem(
                            label = "Flow loss",
                            value = "${fmt1(ev.flowLossPct)}%",
                            valueColor = if (ev.flowLossPct >= 20.0) AlertAmberSchedule else PurveyorBrandColors.Aqua,
                        )
                    }
                }
            }

            HorizontalDivider(color = AlertCardDivider)

            // 4. 2x2 KPI Telemetry Grid + Recovery Status Caption
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AlertKpiCell(
                        label = "Recorded volume",
                        value = "${fmtComma2(ev.confirmedVolumeM3)} m³",
                        modifier = Modifier.weight(1f),
                    )
                    AlertKpiCell(
                        label = "Remaining useful life",
                        value = "${fmtCommaWhole(ev.estimatedRulM3)} m³",
                        subValue = ev.estimatedRulDays?.let { "~${fmt1(it)} days left" },
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AlertKpiCell(
                        label = "PRI",
                        value = ev.latestPriScore?.let { fmt2(it) } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                    AlertKpiCell(
                        label = "Recorded cycles",
                        value = ev.backwashCycleCount.toString(),
                        modifier = Modifier.weight(1f),
                    )
                }

                val (recoveryLabel, recoveryColor) = when (ev.recoveryStatus) {
                    RecoveryStatus.HEALTHY -> "Reported healthy recovery" to PurveyorBrandColors.LimeGreen
                    RecoveryStatus.LOW_RECOVERY -> "Low post-maintenance recovery" to AlertWarningBright
                    RecoveryStatus.IRREVERSIBLE_EXHAUSTION -> "Irreversible media exhaustion" to AlertCriticalBright
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = recoveryLabel,
                        color = recoveryColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    formatReadableIsoTimestamp(ev.capturedAtIsoUtc)?.let { ts ->
                        Text(
                            text = ts,
                            color = AlertLabelMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                }
            }

            HorizontalDivider(color = AlertCardDivider)

            // 5. Alert Callout Strip (Triangle Icon + Title + Concise Description)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                AlertWarningTriangleIcon(
                    tint = pillText,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = prompt.title,
                        color = PurveyorBrandColors.SoftWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = prompt.summary,
                        color = AlertSubtitleMuted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            // 6. Full-Width Action Buttons (Soft White Primary + Dark Outlined Secondary, 10.dp radius)
            if (!isResolved) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isTechnicianMode) {
                        if (!prompt.linkedJobCardId.isNullOrBlank()) {
                            Button(
                                onClick = onOpenLinkedJobCard,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PurveyorBrandColors.ForestGreen,
                                    contentColor = PurveyorBrandColors.SoftWhite,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                Text(
                                    text = "Open Linked Job Card (${prompt.linkedJobCardId})",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else {
                            if (prompt.quickActionType == AdminQuickActionType.INSPECT_METER_READING) {
                                Button(
                                    onClick = onInspectMeter,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.SoftWhite,
                                        contentColor = PurveyorBrandColors.CharcoalDeep,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Text(
                                        text = prompt.quickActionType.buttonLabel,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            } else if (onRequestDispatchInChat != null) {
                                Button(
                                    onClick = onRequestDispatchInChat,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.SoftWhite,
                                        contentColor = PurveyorBrandColors.CharcoalDeep,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        SendPaperPlaneIcon(
                                            tint = PurveyorBrandColors.CharcoalDeep,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = "Notify Dispatch in Asset Chat",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }

                        if (prompt.status == AdminPromptStatus.OPEN) {
                            OutlinedButton(
                                onClick = onAcknowledge,
                                border = BorderStroke(1.dp, Color(0xFF3E4652)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = Color(0xFF1E232B),
                                    contentColor = PurveyorBrandColors.SoftWhite,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                            ) {
                                Text(
                                    text = "Acknowledge Alert",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else if (prompt.status == AdminPromptStatus.ACKNOWLEDGED) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = PurveyorBrandColors.ForestGreen.copy(alpha = 0.24f),
                                border = BorderStroke(1.dp, PurveyorBrandColors.LimeGreen.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = "Alert Acknowledged · Awaiting Dispatch Work Done completion",
                                    color = PurveyorBrandColors.LimeGreen,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                )
                            }
                        }

                        if (prompt.linkedJobCardId.isNullOrBlank()) {
                            Text(
                                text = "Dispatched from Dashboard as a billable Work Done item — clears automatically with Step 5/7 after-work photo proof.",
                                color = AlertLabelMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    } else {
                        // Admin Mode Actions
                        when (prompt.quickActionType) {
                            AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                            AdminQuickActionType.ASSIGN_TECHNICIAN,
                            -> {
                                Button(
                                    onClick = onCreateReplacementJobCard,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.ForestGreen,
                                        contentColor = PurveyorBrandColors.SoftWhite,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Text(
                                        text = if (prompt.linkedJobCardId != null) {
                                            "Open Replacement Job Card (${prompt.linkedJobCardId})"
                                        } else {
                                            prompt.quickActionType.buttonLabel
                                        },
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }

                            AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE -> {
                                Button(
                                    onClick = onCreateReplacementJobCard,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.SoftWhite,
                                        contentColor = PurveyorBrandColors.CharcoalDeep,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Text(
                                        text = "Create Auto-Head Inspection Job Card",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }

                            AdminQuickActionType.INSPECT_METER_READING -> {
                                Button(
                                    onClick = onInspectMeter,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.SoftWhite,
                                        contentColor = PurveyorBrandColors.CharcoalDeep,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Text(
                                        text = prompt.quickActionType.buttonLabel,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (prompt.status == AdminPromptStatus.OPEN) {
                                OutlinedButton(
                                    onClick = onAcknowledge,
                                    border = BorderStroke(1.dp, Color(0xFF3E4652)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = Color(0xFF1E232B),
                                        contentColor = PurveyorBrandColors.SoftWhite,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).height(42.dp),
                                ) {
                                    Text("Acknowledge", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                }
                            }
                            OutlinedButton(
                                onClick = onResolve,
                                border = BorderStroke(1.dp, PurveyorBrandColors.Aqua.copy(alpha = 0.45f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = Color(0xFF1E232B),
                                    contentColor = PurveyorBrandColors.Aqua,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f).height(42.dp),
                            ) {
                                Text("Resolve", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertMetricItem(
    label: String,
    value: String,
    valueColor: Color,
    isHeroValue: Boolean = false,
    isEmphasis: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            color = AlertLabelMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Normal,
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = when {
                isHeroValue -> 20.sp
                isEmphasis -> 16.sp
                else -> 14.5.sp
            },
            fontWeight = if (isHeroValue || isEmphasis) FontWeight.ExtraBold else FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AlertKpiCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subValue: String? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            color = AlertLabelMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Normal,
        )
        Text(
            text = value,
            color = PurveyorBrandColors.SoftWhite,
            fontSize = 16.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subValue.isNullOrBlank()) {
            Text(
                text = subValue,
                color = PurveyorBrandColors.Aqua,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun AlertWarningTriangleIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val triPath = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.92f, h * 0.86f)
            lineTo(w * 0.08f, h * 0.86f)
            close()
        }
        drawPath(
            path = triPath,
            color = tint,
            style = Stroke(
                width = w * 0.10f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.50f, h * 0.37f),
            end = Offset(w * 0.50f, h * 0.60f),
            strokeWidth = w * 0.11f,
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = tint,
            radius = w * 0.065f,
            center = Offset(w * 0.50f, h * 0.73f),
        )
    }
}

@Composable
private fun SendPaperPlaneIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val planePath = Path().apply {
            moveTo(w * 0.92f, h * 0.08f)
            lineTo(w * 0.08f, h * 0.44f)
            lineTo(w * 0.44f, h * 0.58f)
            lineTo(w * 0.58f, h * 0.92f)
            close()
        }
        drawPath(
            path = planePath,
            color = tint,
            style = Stroke(
                width = w * 0.11f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.90f, h * 0.10f),
            end = Offset(w * 0.44f, h * 0.58f),
            strokeWidth = w * 0.10f,
            cap = StrokeCap.Round,
        )
    }
}

private data class AlertSeverityStyle(
    val pillLabel: String,
    val pillBg: Color,
    val pillText: Color,
    val cardAccentBorder: Color,
)

private fun buildEquipmentSubtitle(prompt: AdminActionPrompt): String {
    val tech = prompt.technologyType.label
    val frpMatch = Regex("FRP\\s*\\d+", RegexOption.IGNORE_CASE).find(prompt.unitName)?.value
    val detail = frpMatch?.uppercase(Locale.US) ?: prompt.headType.label
    return "$tech · $detail"
}

private fun computeDaysSinceLastCheck(
    lastCheckedIso: String?,
    referenceIso: String?,
): Double? {
    val cleanLast = lastCheckedIso?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
    return runCatching {
        val lastMs = IsoUtcTime.parseToEpochMs(cleanLast)
        val refMs = referenceIso
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { runCatching { IsoUtcTime.parseToEpochMs(it) }.getOrNull() }
            ?: System.currentTimeMillis()
        ((refMs - lastMs).coerceAtLeast(0L)).toDouble() / 86_400_000.0
    }.getOrNull()
}

private fun formatReadableIsoTimestamp(iso: String?): String? {
    val clean = iso?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
    return runCatching {
        val ms = IsoUtcTime.parseToEpochMs(clean)
        val sdf = SimpleDateFormat("dd MMM, HH:mm 'UTC'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        sdf.format(Date(ms))
    }.getOrElse { clean }
}

private fun fmt1(v: Double?): String = if (v == null) "—" else String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double?): String = if (v == null) "—" else String.format(Locale.US, "%.2f", v)

private fun fmtComma2(v: Double): String {
    val nf = NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }
    return nf.format(v)
}

private fun fmtCommaWhole(v: Double): String {
    val nf = NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = if (v < 10.0) 1 else 0
    }
    return nf.format(v)
}
