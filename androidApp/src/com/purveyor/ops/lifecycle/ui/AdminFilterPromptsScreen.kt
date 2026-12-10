package com.purveyor.ops.lifecycle.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.FilterHeadType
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
        // Header & Summary KPI Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "System Admin Filter-Change Prompts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Asset: ${state.assetId}  |  Critical: ${state.openCriticalCount}  |  Warning: ${state.openWarningCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                state.statusBanner?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Show Resolved", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = state.showResolved,
                            onCheckedChange = viewModel::toggleShowResolved,
                        )
                    }
                    OutlinedButton(onClick = { viewModel.evaluateAndRefresh(state.assetId) }) {
                        Text("Re-Evaluate Units")
                    }
                }
            }
        }

        // Combined Evaluation Summary per Filter Unit
        if (state.latestEvaluations.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Unit Decision Matrix (Volume + Backwash PRI)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    state.latestEvaluations.forEach { eval ->
                        Text(
                            text = "${eval.unitName} [${eval.technologyType.label} • ${eval.headType.label}]",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Decision: ${eval.decisionAction.label} — ${eval.rationale}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }

        // Actionable Admin Prompt Cards
        if (state.prompts.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "No open System Admin prompts for ${state.assetId}.",
                        style = MaterialTheme.typography.bodyMedium,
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
    val containerColor = when (prompt.severity) {
        AdminPromptSeverity.CRITICAL -> MaterialTheme.colorScheme.errorContainer
        AdminPromptSeverity.WARNING -> MaterialTheme.colorScheme.secondaryContainer
        AdminPromptSeverity.INFO -> MaterialTheme.colorScheme.surfaceVariant
    }
    val ev = prompt.evidenceSnapshot

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "[${prompt.severity.wireName}] ${prompt.promptReason.label}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${prompt.status.label} (x${prompt.occurrenceCount})",
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            Text(
                text = prompt.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "${prompt.assetId} • ${prompt.filterUnitId} • ${prompt.technologyType.label} • ${prompt.headType.label}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            Text(text = prompt.summary, style = MaterialTheme.typography.bodyMedium)

            HorizontalDivider()

            // Evidence Snapshot
            Text(
                text = "Evidence Snapshot",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Volume: ${fmt2(ev.confirmedVolumeM3)} m³ (ΔV: ${fmt2(ev.deltaVolumeM3)} m³) | " +
                    "Flow Q_avg: ${fmt2(ev.derivedFlowRateM3h)} m³/h (Loss: ${fmt1(ev.flowLossPct)}%)",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "RUL: ${fmt1(ev.estimatedRulM3)} m³ (~${fmt1(ev.estimatedRulDays)} days) | " +
                    "Capacity Used: ${fmt1(ev.capacityUsedPct)}% | ERPNext Part: ${ev.replacementPartItemCode}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Cycles: ${ev.backwashCycleCount} | PRI: ${fmt2(ev.latestPriScore)} (${ev.recoveryStatus.label}) | " +
                    "Turbidity: ${fmt2(ev.latestTurbidityNtu)} NTU | ΔP: ${fmt2(ev.latestDeltaPBar)} bar",
                style = MaterialTheme.typography.bodySmall,
            )
            if (prompt.headType == FilterHeadType.AUTOMATIC) {
                Text(
                    text = "Auto-Head Schedule: Configured=${ev.autoHeadConfiguredSchedule?.label ?: "Unset"} vs " +
                        "Recommended=${ev.autoHeadRecommendedSchedule?.label ?: "Unset"} | Last Check: ${ev.autoHeadLastCheckedAtIsoUtc ?: "Never"}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ev.capturedAtIsoUtc?.let {
                Text(text = "Captured At: $it", style = MaterialTheme.typography.labelSmall)
            }

            HorizontalDivider()

            Text(
                text = "Recommended Next Step: ${prompt.recommendedNextStep}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
            )

            // One-click Action Buttons
            if (prompt.status != AdminPromptStatus.RESOLVED) {
                when (prompt.quickActionType) {
                    AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                    AdminQuickActionType.ASSIGN_TECHNICIAN,
                    -> {
                        Button(
                            onClick = onCreateReplacementJobCard,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (prompt.linkedJobCardId != null) {
                                    "Open Replacement Job Card (${prompt.linkedJobCardId})"
                                } else {
                                    prompt.quickActionType.buttonLabel
                                },
                            )
                        }
                    }

                    AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE -> {
                        Button(
                            onClick = onCreateReplacementJobCard,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Create Auto-Head Inspection Job Card")
                        }
                    }

                    AdminQuickActionType.INSPECT_METER_READING -> {
                        Button(
                            onClick = onInspectMeter,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(prompt.quickActionType.buttonLabel)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (prompt.status == AdminPromptStatus.OPEN) {
                        OutlinedButton(onClick = onAcknowledge, modifier = Modifier.weight(1f)) {
                            Text("Acknowledge")
                        }
                    }
                    OutlinedButton(onClick = onResolve, modifier = Modifier.weight(1f)) {
                        Text("Resolve")
                    }
                }
            }
        }
    }
}

private fun fmt1(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.2f", v)
