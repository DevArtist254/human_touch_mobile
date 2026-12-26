package com.purveyor.ops.jobcard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.planthealth.domain.ShiftReadingRecord
import com.purveyor.ops.planthealth.ui.PlantHealthViewModel
import com.purveyor.ops.planthealth.ui.PlantHealthWorkspaceScreen
import com.purveyor.ops.planthealth.ui.ShiftLogsHistoryDialog
import com.purveyor.ops.planthealth.ui.ShiftReadingsWizardDialog
import com.purveyor.ops.ui.PurveyorBrandColors
import java.util.Locale
import kotlin.math.roundToLong

private enum class ServiceReadingPhase(val label: String) {
    BEFORE("Before-Service"),
    AFTER("After-Service"),
}

/**
 * Embedded Plant Service Telemetry & Health module for Step 5/7 (`ActiveWorkScreen`).
 * Replaces the legacy 6-field telemetry box with:
 * 1) Before-Service vs. After-Service 7-step visual RO instrument capture (`ShiftReadingsWizardDialog`),
 * 2) Operator shift history viewer (`ShiftLogsHistoryDialog`), and
 * 3) A collapsible inline `PlantHealthWorkspaceScreen` (Health, Technician PM Tasks & Major Service).
 */
@Composable
fun JobCardPlantServiceSection(
    job: JobCard,
    plantHealthViewModel: PlantHealthViewModel,
    modifier: Modifier = Modifier,
    meterFilterUnits: List<FilterMediaLifecycleState> = emptyList(),
    onBeforeReadingCaptured: ((ShiftReadingRecord) -> Unit)? = null,
    onAfterReadingCaptured: ((ShiftReadingRecord) -> Unit)? = null,
    onRequestConsumableReorder: ((assetId: String, category: RoConsumableCategory) -> Unit)? = null,
    onOpenMeterCamera: (() -> Unit)? = null,
    onOpenAssetChat: ((assetId: String) -> Unit)? = null,
) {
    val plantState by plantHealthViewModel.uiState.collectAsState()
    val snapshot = plantState.snapshot

    var activeWizardPhase by remember { mutableStateOf<ServiceReadingPhase?>(null) }
    var showShiftHistory by remember { mutableStateOf(false) }
    var expandPlantWorkspace by rememberSaveable(job.id) { mutableStateOf(false) }

    var capturedBeforeRecord by remember(job.id) { mutableStateOf<ShiftReadingRecord?>(null) }
    var capturedAfterRecord by remember(job.id) { mutableStateOf<ShiftReadingRecord?>(null) }

    val urgentCount = snapshot?.urgentAttentionCount ?: 0
    val pmActionCount = (snapshot?.overduePmCount ?: 0) + (snapshot?.reviewRequiredPmCount ?: 0)
    val shiftHistoryCount = snapshot?.shiftReadings?.size ?: 0

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header row: title + asset badge + live status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Plant Service Telemetry & Health",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = snapshot?.plantSubtitle?.takeIf { it.isNotBlank() }
                            ?: "${job.assetId} · ${job.siteName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (urgentCount > 0) PurveyorBrandColors.CrimsonSoft else PurveyorBrandColors.CyanSoftContainer,
                ) {
                    Text(
                        text = if (urgentCount > 0) "$urgentCount Urgent" else job.assetId,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (urgentCount > 0) PurveyorBrandColors.Crimson else PurveyorBrandColors.CyanDark,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            // Compact live Plant KPI summary strip
            if (snapshot != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlantServiceKpiChip(
                        label = "Output",
                        value = "${snapshot.currentProductionLph.toInt()} / ${snapshot.ratedCapacityLph.toInt()} LPH",
                        accent = PurveyorBrandColors.CyanDark,
                        modifier = Modifier.weight(1.3f),
                    )
                    PlantServiceKpiChip(
                        label = "Consumables",
                        value = if (urgentCount > 0) "$urgentCount urgent" else "Healthy",
                        accent = if (urgentCount > 0) PurveyorBrandColors.Crimson else PurveyorBrandColors.EmeraldDark,
                        modifier = Modifier.weight(1f),
                    )
                    PlantServiceKpiChip(
                        label = "PM Tasks",
                        value = if (pmActionCount > 0) "$pmActionCount due" else "On track",
                        accent = if (pmActionCount > 0) PurveyorBrandColors.AmberInk else PurveyorBrandColors.EmeraldDark,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Before-Service vs. After-Service telemetry summary cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ServiceReadingSummaryTile(
                    title = "Before Service",
                    captured = capturedBeforeRecord,
                    legacyReading = job.beforeTelemetry,
                    accent = PurveyorBrandColors.CyanDark,
                    modifier = Modifier.weight(1f),
                )
                ServiceReadingSummaryTile(
                    title = "After Service",
                    captured = capturedAfterRecord,
                    legacyReading = job.afterTelemetry,
                    accent = PurveyorBrandColors.EmeraldDark,
                    modifier = Modifier.weight(1f),
                )
            }

            // Capture actions: Before Reading / After Reading via 7-step visual RO wizard
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { activeWizardPhase = ServiceReadingPhase.BEFORE },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (capturedBeforeRecord != null || job.beforeTelemetry.hasAnyReading()) {
                            "Update Before"
                        } else {
                            "Before Reading"
                        },
                        color = PurveyorBrandColors.CyanDark,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = { activeWizardPhase = ServiceReadingPhase.AFTER },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Cyan,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (capturedAfterRecord != null || job.afterTelemetry.hasAnyReading()) {
                            "Update After"
                        } else {
                            "After Reading"
                        },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Secondary row: Recent Shift Logs + Expand/Collapse full Plant Health & PM module
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showShiftHistory = true }) {
                    Text(
                        text = "Recent Shift Logs ($shiftHistoryCount)",
                        color = PurveyorBrandColors.CyanDark,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                OutlinedButton(
                    onClick = { expandPlantWorkspace = !expandPlantWorkspace },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                ) {
                    val badgeSuffix = if (urgentCount + pmActionCount > 0 && !expandPlantWorkspace) {
                        " (${urgentCount + pmActionCount})"
                    } else {
                        ""
                    }
                    Text(
                        text = if (expandPlantWorkspace) {
                            "Hide Plant Health & PM"
                        } else {
                            "Plant Health & PM$badgeSuffix"
                        },
                        color = PurveyorBrandColors.Ink,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Collapsible inline Plant Health, PM Tasks & Major Service History module
            if (expandPlantWorkspace) {
                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                PlantHealthWorkspaceScreen(
                    viewModel = plantHealthViewModel,
                    meterFilterUnits = meterFilterUnits,
                    onRequestConsumableReorder = onRequestConsumableReorder,
                    onOpenMeterCamera = onOpenMeterCamera,
                    onOpenShiftReadings = {
                        activeWizardPhase = if (capturedBeforeRecord == null && !job.beforeTelemetry.hasAnyReading()) {
                            ServiceReadingPhase.BEFORE
                        } else {
                            ServiceReadingPhase.AFTER
                        }
                    },
                    onOpenAssetChat = onOpenAssetChat,
                )
            }
        }
    }

    // 7-step visual Plant Instrument Wizard (contextualized for Before vs. After service)
    activeWizardPhase?.let { phase ->
        ShiftReadingsWizardDialog(
            form = plantState.shiftForm,
            livePreview = plantState.liveShiftPreview,
            snapshot = snapshot,
            titleOverride = "${phase.label} ·\nPlant Readings",
            subtitleOverride = "Capture ${phase.label.lowercase(Locale.US)} RO pressures, flow, conductivity, and chemical telemetry for ${job.assetId}.",
            onUpdateForm = plantHealthViewModel::updateShiftForm,
            onSave = {
                val saved = plantHealthViewModel.submitShiftReadingAndReturn()
                if (saved != null) {
                    when (phase) {
                        ServiceReadingPhase.BEFORE -> {
                            capturedBeforeRecord = saved
                            onBeforeReadingCaptured?.invoke(saved)
                        }
                        ServiceReadingPhase.AFTER -> {
                            capturedAfterRecord = saved
                            onAfterReadingCaptured?.invoke(saved)
                        }
                    }
                }
            },
            onDismiss = { activeWizardPhase = null },
        )
    }

    // Operator Shift Logs History Dialog
    if (showShiftHistory) {
        ShiftLogsHistoryDialog(
            assetId = plantState.assetId.ifBlank { job.assetId },
            history = snapshot?.shiftReadings.orEmpty(),
            onOpenUpdateWizard = {
                showShiftHistory = false
                activeWizardPhase = if (capturedBeforeRecord == null && !job.beforeTelemetry.hasAnyReading()) {
                    ServiceReadingPhase.BEFORE
                } else {
                    ServiceReadingPhase.AFTER
                }
            },
            onDismiss = { showShiftHistory = false },
        )
    }
}

@Composable
private fun PlantServiceKpiChip(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SoftCardSurface,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = PurveyorBrandColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ServiceReadingSummaryTile(
    title: String,
    captured: ShiftReadingRecord?,
    legacyReading: TelemetryReading,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SoftCardSurface,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
            when {
                captured != null -> {
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.1f bar · %.0f LPH",
                            captured.roInletBar,
                            captured.productLph,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "ΔP %.2f · Rec %.0f%% · Rej %.1f%%",
                            captured.filterDeltaPBar,
                            captured.recoveryPct,
                            captured.rejectionPct,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = PurveyorBrandColors.Muted,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Cond %.0f µS/cm · Hard %.1f mg/L",
                            captured.productConductivityUsCm,
                            captured.hardnessMgL,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
                legacyReading.hasAnyReading() -> {
                    val pressureLabel = legacyReading.pressureBar?.let {
                        String.format(Locale.US, "%.1f bar", it)
                    } ?: "—"
                    val flowLabel = legacyReading.flowLph?.let { "${it.toInt()} LPH" } ?: "—"
                    Text(
                        text = "$pressureLabel · $flowLabel",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.Ink,
                    )
                    val deltaP = legacyReading.extraParams["filter_delta_p_bar"]
                    val recPct = legacyReading.extraParams["recovery_pct"]
                    val rejPct = legacyReading.extraParams["rejection_pct"]
                    if (!deltaP.isNullOrBlank() || !recPct.isNullOrBlank() || !rejPct.isNullOrBlank()) {
                        Text(
                            text = "ΔP ${deltaP ?: "—"} · Rec ${recPct ?: "—"}% · Rej ${rejPct ?: "—"}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                    val condLabel = legacyReading.conductivityUsCm?.let {
                        String.format(Locale.US, "Cond %.0f µS/cm", it)
                    }
                    val tdsLabel = legacyReading.tdsPpm?.let {
                        String.format(Locale.US, "TDS %.1f ppm", it)
                    }
                    val detailLine = listOfNotNull(
                        condLabel,
                        tdsLabel,
                        legacyReading.extraParams["hardness_mg_l"]?.takeIf { it.isNotBlank() }?.let { "Hard $it mg/L" },
                    ).joinToString(" · ")
                    if (detailLine.isNotBlank()) {
                        Text(
                            text = detailLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                }
                else -> {
                    Text(
                        text = "Not captured yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
            }
        }
    }
}

/**
 * Maps a full RO [ShiftReadingRecord] captured via the embedded Plant module into a
 * [TelemetryReading] stored on `JobCard.beforeTelemetry` / `JobCard.afterTelemetry`,
 * preserving both core metrics (`pressureBar`, `flowLph`, `conductivityUsCm`, `tdsPpm`)
 * and full RO diagnostics in `extraParams` for offline storage, sync, and PDF reports.
 */
fun ShiftReadingRecord.toJobCardTelemetryReading(
    jobId: String,
    phaseKey: String,
    existingPhotoUri: String? = null,
): TelemetryReading {
    val estimatedTdsPpm = (productConductivityUsCm * 0.5 * 10.0).roundToLong() / 10.0
    val diagnostics = buildMap {
        put("source", "PLANT_HEALTH_WIZARD")
        put("phase", phaseKey)
        put("reading_id", readingId)
        if (recordedAtIsoUtc.isNotBlank()) put("recorded_at", recordedAtIsoUtc)
        put("filter_inlet_bar", String.format(Locale.US, "%.2f", filterInletBar))
        put("filter_outlet_bar", String.format(Locale.US, "%.2f", filterOutletBar))
        put("filter_delta_p_bar", String.format(Locale.US, "%.2f", filterDeltaPBar))
        put("ro_reject_bar", String.format(Locale.US, "%.2f", roRejectBar))
        put("ro_delta_p_bar", String.format(Locale.US, "%.2f", roDeltaPBar))
        put("reject_lph", String.format(Locale.US, "%.0f", rejectLph))
        put("feed_conductivity_us_cm", String.format(Locale.US, "%.1f", feedConductivityUsCm))
        put("recovery_pct", String.format(Locale.US, "%.1f", recoveryPct))
        put("rejection_pct", String.format(Locale.US, "%.1f", rejectionPct))
        put("normalized_flow_decline_pct", String.format(Locale.US, "%.1f", normalizedFlowDeclinePct))
        put("temp_c", String.format(Locale.US, "%.1f", tempC))
        put("chemical_pct", String.format(Locale.US, "%.0f", chemicalPct))
        put("hardness_mg_l", String.format(Locale.US, "%.1f", hardnessMgL))
        put("chlorine_mg_l", chlorineMgL?.let { String.format(Locale.US, "%.2f", it) } ?: "ND")
        put("leaks_detected", leaksDetected.toString())
    }
    return TelemetryReading(
        pressureBar = roInletBar,
        flowLph = productLph,
        conductivityUsCm = productConductivityUsCm,
        tdsPpm = estimatedTdsPpm,
        photoUri = existingPhotoUri?.takeIf { it.isNotBlank() }
            ?: "content://purveyor/work/${phaseKey}_$jobId.jpg",
        extraParams = diagnostics,
    )
}

private fun TelemetryReading.hasAnyReading(): Boolean =
    pressureBar != null || flowLph != null || conductivityUsCm != null || tdsPpm != null
