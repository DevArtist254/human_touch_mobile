package com.purveyor.ops.lifecycle.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.ui.PurveyorBrandColors
import java.util.Locale

/**
 * System Admin Filter-Change Decision & Action Prompts screen.
 * Displays why a filter change, auto-head verification, or meter inspection is recommended
 * (camera volume/RUL + backwash PRI recovery evidence) with one-click Replacement Job Card creation.
 */
@Composable
fun AdminFilterPromptsScreen(
    viewModel: AdminFilterPromptsViewModel,
    onOpenReplacementJobCard: (JobCard) -> Unit,
    onInspectMeterReading: (assetId: String) -> Unit,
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
                Text(
                    text = "Asset: ${state.assetId} · Volume RUL & Backwash PRI decision engine",
                    color = PurveyorBrandColors.CyanInk,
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

        // Combined Evaluation Summary per Filter Unit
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
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${eval.unitName} [${eval.technologyType.label} · ${eval.headType.label}]",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.EmeraldDark,
                            )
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

        // Actionable Admin Prompt Cards
        if (state.prompts.isEmpty()) {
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
                        text = "No open System Admin prompts for ${state.assetId}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Ink,
                    )
                }
            }
        } else {
            state.prompts.forEach { prompt ->
                AdminPromptCard(
                    prompt = prompt,
                    onCreateReplacementJobCard = {
                        val draft = viewModel.createReplacementJobCard(prompt.promptId)
                        if (draft != null) {
                            onOpenReplacementJobCard(draft)
                        }
                    },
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
    onCreateReplacementJobCard: () -> Unit,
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

            // Evidence Snapshot Panel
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
                    Text(
                        text = "Volume: ${fmt2(ev.confirmedVolumeM3)} m³ (ΔV: ${fmt2(ev.deltaVolumeM3)} m³) · " +
                            "Flow Q_avg: ${fmt2(ev.derivedFlowRateM3h)} m³/h (Loss: ${fmt1(ev.flowLossPct)}%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                    Text(
                        text = "RUL: ${fmt1(ev.estimatedRulM3)} m³ (~${fmt1(ev.estimatedRulDays)} days) · " +
                            "Capacity Used: ${fmt1(ev.capacityUsedPct)}% · ERPNext Part: ${ev.replacementPartItemCode}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                    Text(
                        text = "Cycles: ${ev.backwashCycleCount} · PRI: ${fmt2(ev.latestPriScore)} (${ev.recoveryStatus.label}) · " +
                            "Turbidity: ${fmt2(ev.latestTurbidityNtu)} NTU · ΔP: ${fmt2(ev.latestDeltaPBar)} bar",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                    if (prompt.headType == FilterHeadType.AUTOMATIC) {
                        Text(
                            text = "Auto-Head Schedule: Configured=${ev.autoHeadConfiguredSchedule?.label ?: "Unset"} vs " +
                                "Recommended=${ev.autoHeadRecommendedSchedule?.label ?: "Unset"} · Last Check: ${ev.autoHeadLastCheckedAtIsoUtc ?: "Never"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                    ev.capturedAtIsoUtc?.let {
                        Text(
                            text = "Captured At: $it",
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

            // One-click Action Buttons
            if (prompt.status != AdminPromptStatus.RESOLVED) {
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

private fun fmt1(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.2f", v)
