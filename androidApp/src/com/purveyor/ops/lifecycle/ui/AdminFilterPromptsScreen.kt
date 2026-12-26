package com.purveyor.ops.lifecycle.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.FilterDecisionAction
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.time.IsoUtcTime
import com.purveyor.ops.ui.PurveyorBrandColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Filter-Change Decision & Action Prompts screen.
 * Displays why a filter change, auto-head verification, or meter inspection is recommended
 * (camera volume/RUL + backwash PRI recovery evidence).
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
        // Branded Teal Hero KPI Header
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Filter-Change & System Alerts",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                val headerSubtitle = when {
                    state.isUnassignedRestrictionActive ->
                        "Assigned-asset alerts only · No active asset assignment"
                    state.restrictToAssignedAssets && state.assetId.isBlank() && state.assignedAssetIds.isNotEmpty() ->
                        "Assigned Assets (${state.assignedAssetIds.size}): ${state.assignedAssetIds.joinToString(", ")}"
                    state.assetId.isNotBlank() ->
                        "Asset: ${state.assetId} · Volume RUL & Backwash PRI decision engine"
                    else ->
                        "Volume RUL & Backwash PRI decision engine"
                }
                Text(
                    text = headerSubtitle,
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )

                // Dark telemetry KPI strip matching Shift Readings card
                Surface(
                    color = Color(0xFF0E141B),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text("CRITICAL", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "${state.openCriticalCount}",
                                color = if (state.openCriticalCount > 0) Color(0xFFF87171) else Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                        Column {
                            Text("WARNING", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "${state.openWarningCount}",
                                color = if (state.openWarningCount > 0) Color(0xFFFBBF24) else Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                        Column {
                            Text("UNITS SCORED", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "${state.latestEvaluations.size}",
                                color = Color(0xFF4ADE80),
                                fontSize = 16.sp,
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
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Show Resolved",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Switch(
                                checked = state.showResolved,
                                onCheckedChange = viewModel::toggleShowResolved,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = PurveyorBrandColors.CyanDark,
                                    checkedTrackColor = Color.White,
                                ),
                            )
                        }
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { viewModel.evaluateAndRefresh(state.assetId) },
                        ) {
                            Text(
                                text = "Re-Evaluate Units",
                                color = PurveyorBrandColors.CyanDark,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }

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
                    label = { Text("All Assigned (${state.assignedAssetIds.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = PurveyorBrandColors.CyanSoftContainer,
                        selectedLabelColor = PurveyorBrandColors.CyanInk,
                    ),
                )
                state.assignedAssetIds.forEach { assignedId ->
                    FilterChip(
                        selected = state.assetId == assignedId,
                        onClick = { viewModel.selectAssignedAsset(assignedId) },
                        label = { Text(assignedId) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PurveyorBrandColors.CyanSoftContainer,
                            selectedLabelColor = PurveyorBrandColors.CyanInk,
                        ),
                    )
                }
            }
        }

        state.statusBanner?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.CyanSoftContainer,
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = PurveyorBrandColors.CyanInk,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        // Combined Evaluation Summary per Filter Unit (Severity-Coded)
        if (state.latestEvaluations.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = PurveyorBrandColors.SoftCardSurface,
                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Unit Decision Matrix (Volume + Backwash PRI)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    state.latestEvaluations.forEachIndexed { idx, eval ->
                        val topSeverity = eval.activePrompts
                            .filter { it.status != AdminPromptStatus.RESOLVED }
                            .maxByOrNull { it.severity.rank }
                            ?.severity
                        val (titleColor, pillBg, pillLabel) = when {
                            topSeverity == AdminPromptSeverity.CRITICAL ||
                                eval.decisionAction == FilterDecisionAction.REPLACE_FILTER -> Triple(
                                PurveyorBrandColors.Crimson,
                                PurveyorBrandColors.CrimsonSoft,
                                "CRITICAL",
                            )
                            topSeverity == AdminPromptSeverity.WARNING ||
                                eval.decisionAction == FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING ||
                                eval.decisionAction == FilterDecisionAction.PLAN_FILTER_REPLACEMENT ||
                                eval.decisionAction == FilterDecisionAction.INSPECT_METER_READING -> Triple(
                                PurveyorBrandColors.AmberInk,
                                PurveyorBrandColors.AmberSoft,
                                "ACTION DUE",
                            )
                            else -> Triple(
                                PurveyorBrandColors.EmeraldDark,
                                PurveyorBrandColors.MintCard,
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
                                    color = titleColor,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                Surface(color = pillBg, shape = RoundedCornerShape(6.dp)) {
                                    Text(
                                        text = pillLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = titleColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                text = "Decision: ${eval.decisionAction.label} — ${eval.rationale}",
                                style = MaterialTheme.typography.bodySmall,
                                color = PurveyorBrandColors.Charcoal,
                            )
                        }
                        if (idx < state.latestEvaluations.lastIndex) {
                            HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                        }
                    }
                }
            }
        }

        // Actionable Alert Cards
        if (state.isUnassignedRestrictionActive) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = PurveyorBrandColors.SoftCardSurface,
                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "No Assigned Asset Alerts",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "You can only view filter and system alerts for assets with an active Job Card assigned to you. Alerts will appear here automatically once Dispatch assigns you to an asset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                }
            }
        } else if (state.prompts.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = PurveyorBrandColors.MintCard,
                border = BorderStroke(1.dp, PurveyorBrandColors.Emerald.copy(alpha = 0.4f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "All Filter Units Healthy",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.EmeraldDark,
                    )
                    Text(
                        text = "No open Filter Alerts for ${state.assetId.ifBlank { "your assigned assets" }}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Ink,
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
    val (badgeBg, badgeColor, borderColor) = when (prompt.severity) {
        AdminPromptSeverity.CRITICAL -> Triple(
            PurveyorBrandColors.CrimsonSoft,
            PurveyorBrandColors.Crimson,
            PurveyorBrandColors.Crimson.copy(alpha = 0.5f),
        )
        AdminPromptSeverity.WARNING -> Triple(
            PurveyorBrandColors.AmberSoft,
            PurveyorBrandColors.AmberInk,
            PurveyorBrandColors.Amber.copy(alpha = 0.55f),
        )
        AdminPromptSeverity.INFO -> Triple(
            PurveyorBrandColors.CyanSoftContainer,
            PurveyorBrandColors.CyanDark,
            PurveyorBrandColors.NeutralBorder,
        )
    }
    val ev = prompt.evidenceSnapshot

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(color = badgeBg, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = "${prompt.severity.wireName} · ${prompt.promptReason.label}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(
                    text = "${prompt.status.label} (×${prompt.occurrenceCount})",
                    style = MaterialTheme.typography.labelSmall,
                    color = PurveyorBrandColors.Muted,
                    fontWeight = FontWeight.Medium,
                )
            }

            Text(
                text = prompt.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = PurveyorBrandColors.Ink,
            )
            Text(
                text = "${prompt.assetId} · ${prompt.filterUnitId} · ${prompt.technologyType.label} · ${prompt.headType.label}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = PurveyorBrandColors.CyanDark,
            )
            Text(
                text = prompt.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = PurveyorBrandColors.Charcoal,
            )

            // Clean Evidence Snapshot Panel (omits noisy N/A sub-fields & formats timestamps)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.SoftCardSurface,
                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Evidence Snapshot",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )

                    val volParts = buildList {
                        val deltaStr = ev.deltaVolumeM3?.let { " (ΔV: ${fmt2(it)} m³)" }.orEmpty()
                        add("Volume: ${fmt2(ev.confirmedVolumeM3)} m³$deltaStr")
                        ev.derivedFlowRateM3h?.let { q ->
                            add("Flow: ${fmt2(q)} m³/h (Loss: ${fmt1(ev.flowLossPct)}%)")
                        } ?: if (ev.flowLossPct > 0.0) {
                            add("Flow Loss: ${fmt1(ev.flowLossPct)}%")
                        } else Unit
                    }
                    if (volParts.isNotEmpty()) {
                        Text(
                            text = volParts.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }

                    val rulDaysStr = ev.estimatedRulDays?.let { " (~${fmt1(it)} days)" }.orEmpty()
                    Text(
                        text = "RUL: ${fmt1(ev.estimatedRulM3)} m³$rulDaysStr · " +
                            "Capacity Used: ${fmt1(ev.capacityUsedPct)}% · Part: ${ev.replacementPartItemCode}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )

                    val priLabel = if (ev.backwashCycleCount == 0 && ev.latestPriScore == null) {
                        "Not yet recorded"
                    } else {
                        "${fmt2(ev.latestPriScore)} (${ev.recoveryStatus.label})"
                    }
                    val healthParts = buildList {
                        add("Cycles: ${ev.backwashCycleCount}")
                        add("PRI: $priLabel")
                        ev.latestTurbidityNtu?.let { add("Turbidity: ${fmt2(it)} NTU") }
                        ev.latestDeltaPBar?.let { add("ΔP: ${fmt2(it)} bar") }
                    }
                    Text(
                        text = healthParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )

                    if (prompt.headType == FilterHeadType.AUTOMATIC) {
                        val cfg = ev.autoHeadConfiguredSchedule?.label ?: "Unset"
                        val rec = ev.autoHeadRecommendedSchedule?.label ?: "Unset"
                        val lastChecked = formatReadableIsoTimestamp(ev.autoHeadLastCheckedAtIsoUtc) ?: "Never"
                        Text(
                            text = "Auto-Head: Configured=$cfg vs Recommended=$rec · Last Check: $lastChecked",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                    formatReadableIsoTimestamp(ev.capturedAtIsoUtc)?.let { readable ->
                        Text(
                            text = "Captured: $readable",
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                }
            }

            Text(
                text = "Recommended Next Step: ${prompt.recommendedNextStep}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = PurveyorBrandColors.Ink,
            )

            // Action Controls — Technician vs Admin workflow
            if (prompt.status != AdminPromptStatus.RESOLVED) {
                if (isTechnicianMode) {
                    if (!prompt.linkedJobCardId.isNullOrBlank()) {
                        Button(
                            onClick = onOpenLinkedJobCard,
                            colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Text(
                                text = "Open Linked Job Card (${prompt.linkedJobCardId})",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = PurveyorBrandColors.CyanSoftContainer,
                        ) {
                            Text(
                                text = "Dispatched from Dashboard as a billable Work Done item — clears automatically when you complete it with after-work photo proof on Step 5/7.",
                                style = MaterialTheme.typography.labelSmall,
                                color = PurveyorBrandColors.CyanInk,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                        if (prompt.quickActionType == AdminQuickActionType.INSPECT_METER_READING) {
                            Button(
                                onClick = onInspectMeter,
                                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                            ) {
                                Text(
                                    text = prompt.quickActionType.buttonLabel,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else if (onRequestDispatchInChat != null) {
                            Button(
                                onClick = onRequestDispatchInChat,
                                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                            ) {
                                Text(
                                    text = "Notify Dispatch in Asset Chat",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }

                    if (prompt.status == AdminPromptStatus.OPEN) {
                        OutlinedButton(
                            onClick = onAcknowledge,
                            border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Acknowledge Alert", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    when (prompt.quickActionType) {
                        AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                        AdminQuickActionType.ASSIGN_TECHNICIAN,
                        -> {
                            Button(
                                onClick = onCreateReplacementJobCard,
                                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                                shape = RoundedCornerShape(8.dp),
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
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE -> {
                            Button(
                                onClick = onCreateReplacementJobCard,
                                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                Text(
                                    text = "Create Auto-Head Inspection Job Card",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        AdminQuickActionType.INSPECT_METER_READING -> {
                            Button(
                                onClick = onInspectMeter,
                                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                Text(
                                    text = prompt.quickActionType.buttonLabel,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (prompt.status == AdminPromptStatus.OPEN) {
                            OutlinedButton(
                                onClick = onAcknowledge,
                                border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Acknowledge", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        OutlinedButton(
                            onClick = onResolve,
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Resolve", color = PurveyorBrandColors.Ink, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

private fun formatReadableIsoTimestamp(iso: String?): String? {
    val clean = iso?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
    return runCatching {
        val ms = IsoUtcTime.parseToEpochMs(clean)
        val sdf = SimpleDateFormat("dd MMM yyyy, HH:mm 'UTC'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        sdf.format(Date(ms))
    }.getOrElse { clean }
}

private fun fmt1(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.2f", v)
