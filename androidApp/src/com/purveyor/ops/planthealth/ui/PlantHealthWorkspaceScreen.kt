package com.purveyor.ops.planthealth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.planthealth.data.InMemoryPlantHealthStore
import com.purveyor.ops.planthealth.data.PlantHealthRepository
import com.purveyor.ops.planthealth.data.RoPlantHealthReportExporter
import com.purveyor.ops.ui.PurveyorAnimatedCounterText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.purveyor.ops.planthealth.domain.ConsumableHealthCardState
import com.purveyor.ops.planthealth.domain.ConsumableHealthStatus
import com.purveyor.ops.planthealth.domain.MajorServiceRecord
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.MajorServiceType
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.PlantHealthFilter
import com.purveyor.ops.planthealth.domain.PlantHealthSubTab
import com.purveyor.ops.planthealth.domain.PmResponsibleRole
import com.purveyor.ops.planthealth.domain.PmRoleFilter
import com.purveyor.ops.planthealth.domain.PmTaskRecord
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.RoCalendarDate
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.time.TimeAuthorityClock
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorTheme
import java.util.Locale
import kotlin.math.roundToInt

private object PlantHealthPalette {
    val ShellBg = Color(0xFF1A1E24)
    val CardBg = Color(0xFF23272F)
    val TileBg = Color(0xFF1E2229)
    val CardBorder = Color(0xFF333A45)
    val TrackBg = Color(0xFF303742)
    val TextPrimary = PurveyorBrandColors.SoftWhite
    val TextSecondary = Color(0xFF9EA7B4)
    val HealthyGreen = PurveyorBrandColors.LimeGreen
    val HealthyGreenBg = Color(0xFF133320)
    val MonitorAmber = Color(0xFFF59E0B)
    val MonitorAmberBg = Color(0xFF33230C)
    val UrgentRed = PurveyorBrandColors.CrimsonFleet
    val UrgentRedBg = Color(0xFF3A1219)
    val InfoBlue = PurveyorBrandColors.Aqua
    val InfoBlueBg = Color(0xFF0A2E42)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlantHealthWorkspaceScreen(
    viewModel: PlantHealthViewModel,
    modifier: Modifier = Modifier,
    meterFilterUnits: List<FilterMediaLifecycleState> = emptyList(),
    onRequestConsumableReorder: ((assetId: String, category: RoConsumableCategory) -> Unit)? = null,
    onOpenMeterCamera: (() -> Unit)? = null,
    onOpenShiftReadings: (() -> Unit)? = null,
    onOpenAssetChat: ((assetId: String) -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsState()
    val snapshot = state.snapshot
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeConsumableDialog by remember { mutableStateOf<ConsumableHealthCardState?>(null) }
    var activePmDialog by remember { mutableStateOf<PmTaskRecord?>(null) }
    var activeServiceDialogRecord by remember { mutableStateOf<MajorServiceRecord?>(null) }
    var showNewServiceDialog by remember { mutableStateOf(false) }
    var showShiftWizard by remember { mutableStateOf(false) }
    var preselectedServiceType by remember { mutableStateOf(MajorServiceType.CARTRIDGE_REPLACEMENT) }
    var isExportingReport by remember { mutableStateOf(false) }
    var reportExportFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val exportReport: (Boolean) -> Unit = { isPdf ->
        val snap = snapshot
        if (snap != null && !isExportingReport) {
            isExportingReport = true
            reportExportFeedback = null
            scope.launch {
                val result = runCatching {
                    val file = withContext(Dispatchers.IO) {
                        if (isPdf) {
                            RoPlantHealthReportExporter.exportPdfFile(context, snap)
                        } else {
                            RoPlantHealthReportExporter.exportXlsxFile(context, snap)
                        }
                    }
                    RoPlantHealthReportExporter.shareReportFile(context, file, isPdf)
                    file.name
                }
                isExportingReport = false
                reportExportFeedback = result.fold(
                    onSuccess = { name -> true to "Report ready: $name" },
                    onFailure = { ex -> false to "Report export failed: ${ex.message ?: "unknown error"}" },
                )
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Sub-tab switcher: Health | PM Tasks | Service (Shift Readings & Shift Logs live in Meter tab)
        val visibleTabs = listOf(
            PlantHealthSubTab.HEALTH,
            PlantHealthSubTab.PM_TASKS,
            PlantHealthSubTab.SERVICE_HISTORY,
        )
        val effectiveSubTab = if (state.activeSubTab == PlantHealthSubTab.SHIFT_LOG) {
            PlantHealthSubTab.HEALTH
        } else {
            state.activeSubTab
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(PlantHealthPalette.CardBg)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            visibleTabs.forEach { tab ->
                val selected = effectiveSubTab == tab
                val badgeCount = when (tab) {
                    PlantHealthSubTab.HEALTH -> snapshot?.urgentAttentionCount ?: 0
                    PlantHealthSubTab.PM_TASKS -> (snapshot?.overduePmCount ?: 0) + (snapshot?.reviewRequiredPmCount ?: 0)
                    PlantHealthSubTab.SERVICE_HISTORY -> snapshot?.serviceHistory?.count {
                        it.status == MajorServiceStatus.ASSESSMENT_PENDING
                    } ?: 0
                    PlantHealthSubTab.SHIFT_LOG -> 0
                }
                val label = if (badgeCount > 0) "${tab.label} ($badgeCount)" else tab.label
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { viewModel.selectSubTab(tab) },
                    color = if (selected) PurveyorBrandColors.Cyan else Color.Transparent,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.White else PlantHealthPalette.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        state.errorBanner?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.dismissBanners() }) { Text("Dismiss") }
                }
            }
        }

        state.statusBanner?.let { msg ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.dismissBanners() }) { Text("OK") }
                }
            }
        }

        reportExportFeedback?.let { (ok, message) ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        color = if (ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { reportExportFeedback = null }) { Text("OK") }
                }
            }
        }

        if (snapshot == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Loading plant health telemetry...",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            return@Column
        }

        when (state.activeSubTab) {
            PlantHealthSubTab.HEALTH, PlantHealthSubTab.SHIFT_LOG -> PlantHealthOverviewTab(
                snapshot = snapshot,
                meterFilterUnits = meterFilterUnits,
                selectedFilter = state.selectedConsumableFilter,
                pendingSyncCount = state.pendingSyncCount,
                isSyncing = state.isSyncing,
                isExportingReport = isExportingReport,
                onSelectFilter = viewModel::selectConsumableFilter,
                onClickConsumable = { activeConsumableDialog = it },
                onQuickLogShift = {
                    if (onOpenShiftReadings != null) {
                        onOpenShiftReadings()
                    } else {
                        showShiftWizard = true
                    }
                },
                onRefreshSync = { viewModel.refreshFromServer(silent = false) },
                onOpenMeterCamera = onOpenMeterCamera,
                onOpenAssetChat = onOpenAssetChat?.let { cb -> { cb(state.assetId) } },
                onExportXlsx = { exportReport(false) },
                onExportPdf = { exportReport(true) },
            )

            PlantHealthSubTab.PM_TASKS -> PmScheduleTab(
                snapshot = snapshot,
                isTechnicianMode = state.isTechnicianMode,
                roleFilter = state.selectedPmRoleFilter,
                isExportingReport = isExportingReport,
                onSelectRoleFilter = viewModel::selectPmRoleFilter,
                onClickTask = { activePmDialog = it },
                onRequestTechForTask = { task ->
                    viewModel.requestTechnicianAssistance(
                        title = "${task.code} · ${task.activity}",
                        detail = "Operator requested Technician service. Status: ${task.status.label}. Observation: ${task.observation}",
                        urgency = if (task.status == PmTaskStatus.OVERDUE) "Critical" else "High",
                    )
                },
                onExportXlsx = { exportReport(false) },
                onExportPdf = { exportReport(true) },
            )

            PlantHealthSubTab.SERVICE_HISTORY -> MajorServiceHistoryTab(
                records = snapshot.serviceHistory,
                isTechnicianMode = state.isTechnicianMode,
                onAddService = {
                    preselectedServiceType = MajorServiceType.CARTRIDGE_REPLACEMENT
                    activeServiceDialogRecord = null
                    showNewServiceDialog = true
                },
                onVerifyRecord = { record ->
                    preselectedServiceType = record.serviceType
                    activeServiceDialogRecord = record
                    showNewServiceDialog = true
                },
                onRequestTechAssessment = { title, detail ->
                    viewModel.requestTechnicianAssistance(
                        title = title,
                        detail = detail,
                        urgency = "High",
                    )
                },
            )
        }
    }

    // Dialog 1: Update Consumable Reading / Refill / Reorder
    activeConsumableDialog?.let { card ->
        ConsumableActionDialog(
            card = card,
            isTechnicianMode = state.isTechnicianMode,
            onDismiss = { activeConsumableDialog = null },
            onSaveReading = { valueText ->
                viewModel.updateConsumableReadingOrRefill(card.category, valueText)
                activeConsumableDialog = null
            },
            onRequestReorder = if (card.category.isReorderableStock) {
                {
                    viewModel.requestConsumableReorder(card.category)
                    onRequestConsumableReorder?.invoke(state.assetId, card.category)
                    activeConsumableDialog = null
                }
            } else {
                null
            },
            onLogService = {
                if (state.isTechnicianMode) {
                    preselectedServiceType = MajorServiceType.entries.firstOrNull {
                        it.relatedCategory == card.category
                    } ?: MajorServiceType.CARTRIDGE_REPLACEMENT
                    activeServiceDialogRecord = null
                    activeConsumableDialog = null
                    showNewServiceDialog = true
                } else {
                    viewModel.requestTechnicianAssistance(
                        title = "Service Assessment: ${card.title}",
                        detail = "${card.currentReadingLabel} (${card.healthPercent}% · ${card.remainingLabel}). ${card.recommendedAction}",
                        urgency = if (card.isUrgent) "Critical" else "High",
                    )
                    activeConsumableDialog = null
                }
            },
            onDiscussInChat = onOpenAssetChat?.let { cb ->
                {
                    activeConsumableDialog = null
                    cb(state.assetId)
                }
            },
        )
    }

    // Dialog 2: Complete PM Task
    activePmDialog?.let { task ->
        CompletePmTaskDialog(
            task = task,
            onDismiss = { activePmDialog = null },
            onConfirm = { observation ->
                viewModel.completePmTask(task.code, observation)
                activePmDialog = null
            },
        )
    }

    // Dialog 3: Record or Verify Major Service (Condition-Based)
    if (showNewServiceDialog) {
        MajorServiceDialog(
            existing = activeServiceDialogRecord,
            initialType = preselectedServiceType,
            onDismiss = {
                showNewServiceDialog = false
                activeServiceDialogRecord = null
            },
            onSave = { serviceType, status, trigger, before, after, afterNum, parts, notes ->
                viewModel.saveMajorService(
                    existingRecord = activeServiceDialogRecord,
                    serviceType = serviceType,
                    status = status,
                    triggerReason = trigger,
                    beforeMetric = before,
                    afterMetric = after,
                    afterMetricNumericText = afterNum,
                    partsMaterials = parts,
                    verificationNotes = notes,
                )
                showNewServiceDialog = false
                activeServiceDialogRecord = null
            },
        )
    }

    // Dialog 4: Interactive 7-Step Visual Shift Readings Instrument Wizard
    if (showShiftWizard) {
        ShiftReadingsWizardDialog(
            form = state.shiftForm,
            livePreview = state.liveShiftPreview,
            snapshot = snapshot,
            onUpdateForm = viewModel::updateShiftForm,
            onSave = viewModel::submitShiftReading,
            onDismiss = { showShiftWizard = false },
        )
    }
}

@Composable
private fun PlantHealthOverviewTab(
    snapshot: PlantHealthDashboardSnapshot,
    meterFilterUnits: List<FilterMediaLifecycleState>,
    selectedFilter: PlantHealthFilter,
    pendingSyncCount: Int,
    isSyncing: Boolean,
    isExportingReport: Boolean,
    onSelectFilter: (PlantHealthFilter) -> Unit,
    onClickConsumable: (ConsumableHealthCardState) -> Unit,
    onQuickLogShift: () -> Unit,
    onRefreshSync: () -> Unit,
    onOpenMeterCamera: (() -> Unit)?,
    onOpenAssetChat: (() -> Unit)?,
    onExportXlsx: () -> Unit,
    onExportPdf: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = PlantHealthPalette.ShellBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Plant health dashboard",
                        color = PlantHealthPalette.TextPrimary,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = snapshot.plantSubtitle,
                        color = PlantHealthPalette.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onOpenAssetChat != null) {
                        Surface(
                            color = PlantHealthPalette.InfoBlueBg,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, PlantHealthPalette.InfoBlue.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onOpenAssetChat),
                        ) {
                            Text(
                                text = "Chat",
                                color = PlantHealthPalette.InfoBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Surface(
                        color = if (pendingSyncCount > 0) PlantHealthPalette.MonitorAmberBg else PlantHealthPalette.CardBg,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isSyncing) { onRefreshSync() },
                    ) {
                        Text(
                            text = when {
                                isSyncing -> "Syncing..."
                                pendingSyncCount > 0 -> "$pendingSyncCount pending · Sync"
                                else -> "Sync"
                            },
                            color = if (pendingSyncCount > 0) PlantHealthPalette.MonitorAmber else PlantHealthPalette.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        color = if (snapshot.isOnline) PlantHealthPalette.HealthyGreenBg else PlantHealthPalette.MonitorAmberBg,
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = if (snapshot.isOnline) "Online" else "Offline",
                            color = if (snapshot.isOnline) PlantHealthPalette.HealthyGreen else PlantHealthPalette.MonitorAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // 2x2 KPI Summary Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PlantKpiTile(
                    title = "Plant production",
                    count = snapshot.currentProductionLph.roundToInt(),
                    suffix = " LPH",
                    subtitle = "${String.format(Locale.US, "%.1f", snapshot.productionPctOfRated)}% of rated capacity",
                    modifier = Modifier.weight(1f),
                )
                PlantKpiTile(
                    title = "Consumables tracked",
                    count = snapshot.consumablesTrackedCount,
                    subtitle = "All equipment categories",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PlantKpiTile(
                    title = "Urgent attention",
                    count = snapshot.urgentAttentionCount,
                    subtitle = snapshot.urgentAttentionSummary,
                    valueColor = if (snapshot.urgentAttentionCount > 0) PlantHealthPalette.UrgentRed else PlantHealthPalette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                PlantKpiTile(
                    title = "Reorder required",
                    count = snapshot.reorderRequiredCount,
                    subtitle = snapshot.reorderRequiredSummary,
                    valueColor = if (snapshot.reorderRequiredCount > 0) PlantHealthPalette.MonitorAmber else PlantHealthPalette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
            }

            // Quick Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onQuickLogShift,
                    colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Log Shift Reading", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                if (onOpenMeterCamera != null) {
                    OutlinedButton(
                        onClick = onOpenMeterCamera,
                        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Camera Meter (m³)", color = PlantHealthPalette.TextPrimary, fontSize = 12.sp)
                    }
                }
            }

            // Offline PM Report Export (3-sheet .xlsx + landscape A4 .pdf)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onExportXlsx,
                    enabled = !isExportingReport,
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (isExportingReport) "Generating..." else "Export Excel (.xlsx)",
                        color = PlantHealthPalette.InfoBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = onExportPdf,
                    enabled = !isExportingReport,
                    border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (isExportingReport) "Generating..." else "Export PDF",
                        color = PlantHealthPalette.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            // Filter chips: All assets | Attention | Healthy
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlantHealthFilter.entries.forEach { filter ->
                    val isSelected = selectedFilter == filter
                    Surface(
                        color = if (isSelected) Color(0xFF232A34) else Color.Transparent,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) Color(0xFF3E4A59) else Color.Transparent,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSelectFilter(filter) },
                    ) {
                        Text(
                            text = filter.label,
                            color = if (isSelected) PlantHealthPalette.TextPrimary else PlantHealthPalette.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Consumable Cards
            val filteredCards = snapshot.consumables.filter { card ->
                when (selectedFilter) {
                    PlantHealthFilter.ALL_ASSETS -> true
                    PlantHealthFilter.ATTENTION -> card.status.needsAttention
                    PlantHealthFilter.HEALTHY -> !card.status.needsAttention
                }
            }

            if (filteredCards.isEmpty()) {
                Text(
                    text = "No equipment categories match this filter.",
                    color = PlantHealthPalette.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                filteredCards.forEach { card ->
                    ConsumableHealthCard(
                        card = card,
                        onClick = { onClickConsumable(card) },
                    )
                }
            }

            if (meterFilterUnits.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = PlantHealthPalette.CardBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Meter Throughput (m³) Filter RUL",
                                    color = PlantHealthPalette.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                )
                                Text(
                                    text = "Live remaining media life from Camera Meter readings",
                                    color = PlantHealthPalette.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            if (onOpenMeterCamera != null) {
                                TextButton(onClick = onOpenMeterCamera) {
                                    Text("Log Meter", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        meterFilterUnits.forEach { unit ->
                            val statusColor = when (unit.lifecycleStatus) {
                                FilterLifecycleStatus.HEALTHY -> PlantHealthPalette.HealthyGreen
                                FilterLifecycleStatus.BACKWASH_DUE -> PlantHealthPalette.MonitorAmber
                                FilterLifecycleStatus.MAINTENANCE_SOON -> PlantHealthPalette.MonitorAmber
                                FilterLifecycleStatus.CRITICAL_REPLACE -> PlantHealthPalette.UrgentRed
                            }
                            val statusBg = when (unit.lifecycleStatus) {
                                FilterLifecycleStatus.HEALTHY -> PlantHealthPalette.HealthyGreenBg
                                FilterLifecycleStatus.BACKWASH_DUE -> PlantHealthPalette.MonitorAmberBg
                                FilterLifecycleStatus.MAINTENANCE_SOON -> PlantHealthPalette.MonitorAmberBg
                                FilterLifecycleStatus.CRITICAL_REPLACE -> PlantHealthPalette.UrgentRedBg
                            }
                            val pctRemaining = if (unit.ratedCapacityM3 > 0.0) {
                                ((unit.rulRemainingM3 / unit.ratedCapacityM3) * 100.0).coerceIn(0.0, 100.0).roundToInt()
                            } else {
                                100
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = unit.unitName,
                                        color = PlantHealthPalette.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val daysText = unit.rulEstimatedDays?.let {
                                        " · ~${it.roundToInt()}d left"
                                    } ?: ""
                                    Text(
                                        text = "${String.format(Locale.US, "%.1f", unit.cumulativeVolumeM3)} / ${String.format(Locale.US, "%.0f", unit.ratedCapacityM3)} m³ ($pctRemaining% RUL$daysText)",
                                        color = PlantHealthPalette.TextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                                Surface(
                                    color = statusBg,
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Text(
                                        text = unit.lifecycleStatus.label,
                                        color = statusColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (snapshot.isSimulatedBaseline) {
                Text(
                    text = "Simulated baseline readings and estimated life scores until your first live shift log is saved.",
                    color = PlantHealthPalette.TextSecondary,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun PlantKpiTile(
    title: String,
    count: Int,
    subtitle: String,
    modifier: Modifier = Modifier,
    suffix: String = "",
    valueColor: Color = PlantHealthPalette.TextPrimary,
) {
    Surface(
        modifier = modifier,
        color = PlantHealthPalette.TileBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                color = PlantHealthPalette.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PurveyorAnimatedCounterText(
                count = count,
                suffix = suffix,
                color = valueColor,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = subtitle,
                color = PlantHealthPalette.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ConsumableHealthCard(
    card: ConsumableHealthCardState,
    onClick: () -> Unit,
) {
    val accentColor = when {
        card.status == ConsumableHealthStatus.REPLACE_SOON -> PlantHealthPalette.UrgentRed
        card.status == ConsumableHealthStatus.REORDER && card.isUrgent -> PlantHealthPalette.UrgentRed
        card.status == ConsumableHealthStatus.REORDER -> PlantHealthPalette.MonitorAmber
        card.status == ConsumableHealthStatus.MONITOR -> PlantHealthPalette.MonitorAmber
        else -> PlantHealthPalette.HealthyGreen
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = PlantHealthPalette.CardBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.title,
                        color = PlantHealthPalette.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = card.metricSubtitle,
                        color = PlantHealthPalette.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                Text(
                    text = card.status.label,
                    color = accentColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "${card.healthPercent}%",
                    color = accentColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = card.remainingLabel,
                    color = PlantHealthPalette.TextSecondary,
                    fontSize = 11.sp,
                )
            }

            // Custom rounded progress bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(PlantHealthPalette.TrackBg),
            ) {
                val fraction = (card.healthPercent.coerceIn(0, 100) / 100f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = fraction)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(accentColor),
                )
            }

            Text(
                text = card.currentReadingLabel,
                color = PlantHealthPalette.TextSecondary,
                fontSize = 11.sp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PmScheduleTab(
    snapshot: PlantHealthDashboardSnapshot,
    isTechnicianMode: Boolean,
    roleFilter: PmRoleFilter,
    isExportingReport: Boolean,
    onSelectRoleFilter: (PmRoleFilter) -> Unit,
    onClickTask: (PmTaskRecord) -> Unit,
    onRequestTechForTask: (PmTaskRecord) -> Unit,
    onExportXlsx: () -> Unit,
    onExportPdf: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            color = PlantHealthPalette.CardBg,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Preventive Maintenance (PM-01 – PM-18)",
                    color = PlantHealthPalette.TextPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Review date: ${RoCalendarDate.formatDisplay(snapshot.reviewDateIso)} · Condition-based work is never overdue solely by date.",
                    color = PlantHealthPalette.TextSecondary,
                    fontSize = 11.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = PlantHealthPalette.UrgentRedBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Overdue", color = PlantHealthPalette.TextSecondary, fontSize = 11.sp)
                            Text(
                                text = snapshot.overduePmCount.toString(),
                                color = PlantHealthPalette.UrgentRed,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Surface(
                        color = PlantHealthPalette.MonitorAmberBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Review required", color = PlantHealthPalette.TextSecondary, fontSize = 11.sp)
                            Text(
                                text = snapshot.reviewRequiredPmCount.toString(),
                                color = PlantHealthPalette.MonitorAmber,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onExportXlsx,
                        enabled = !isExportingReport,
                        border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (isExportingReport) "Generating..." else "Export Excel (.xlsx)",
                            color = PlantHealthPalette.InfoBlue,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = onExportPdf,
                        enabled = !isExportingReport,
                        border = BorderStroke(1.dp, PlantHealthPalette.CardBorder),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (isExportingReport) "Generating..." else "Export PDF",
                            color = PlantHealthPalette.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PmRoleFilter.entries.forEach { filter ->
                FilterChip(
                    selected = roleFilter == filter,
                    onClick = { onSelectRoleFilter(filter) },
                    label = { Text(filter.label) },
                    colors = FilterChipDefaults.filterChipColors(),
                )
            }
        }

        val filteredTasks = snapshot.pmTasks.filter { task ->
            when (roleFilter) {
                PmRoleFilter.ALL -> true
                PmRoleFilter.OPERATOR -> task.responsible == PmResponsibleRole.OPERATOR
                PmRoleFilter.TECHNICIAN -> task.responsible == PmResponsibleRole.TECHNICIAN
            }
        }

        filteredTasks.forEach { task ->
            val badgeBg = when (task.status) {
                PmTaskStatus.OVERDUE -> PurveyorBrandColors.CrimsonSoft
                PmTaskStatus.REVIEW_REQUIRED -> PurveyorBrandColors.AmberSoft
                PmTaskStatus.SCHEDULED -> PurveyorBrandColors.MintCard
                PmTaskStatus.EACH_SHIFT -> PurveyorBrandColors.CyanSoftContainer
                PmTaskStatus.MONITOR -> PurveyorBrandColors.SoftCardSurface
            }
            val badgeFg = when (task.status) {
                PmTaskStatus.OVERDUE -> PurveyorBrandColors.Crimson
                PmTaskStatus.REVIEW_REQUIRED -> PurveyorBrandColors.AmberInk
                PmTaskStatus.SCHEDULED -> PurveyorBrandColors.EmeraldDark
                PmTaskStatus.EACH_SHIFT -> PurveyorBrandColors.CyanDark
                PmTaskStatus.MONITOR -> PurveyorBrandColors.Muted
            }

            val isLockedForOperator = !isTechnicianMode && task.responsible == PmResponsibleRole.TECHNICIAN

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        if (isLockedForOperator) onRequestTechForTask(task) else onClickTask(task)
                    },
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                border = BorderStroke(
                    1.dp,
                    if (task.status == PmTaskStatus.OVERDUE) PurveyorBrandColors.Crimson.copy(alpha = 0.45f)
                    else PurveyorBrandColors.NeutralBorder,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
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
                            modifier = Modifier.weight(1f),
                        ) {
                            Surface(
                                color = PurveyorBrandColors.CyanSoftContainer,
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    text = task.code,
                                    color = PurveyorBrandColors.CyanInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = task.activity,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                            )
                        }
                        Surface(
                            color = badgeBg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = task.status.label,
                                color = badgeFg,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Text(
                        text = "${task.frequency.label} · ${task.responsible.label}" +
                            (task.intervalDays?.let { " · Every ${it}d" } ?: "") +
                            (if (isLockedForOperator) " · Tech-only" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = PurveyorBrandColors.Muted,
                    )

                    Text(
                        text = "Observation: ${task.observation}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                    Text(
                        text = "Acceptance basis: ${task.actionBasis}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Last: ${RoCalendarDate.formatDisplay(task.lastCompletedDateIso)}" +
                                (task.nextDueDateIso?.let { " · Due: ${RoCalendarDate.formatDisplay(it)}" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Muted,
                        )
                        if (isLockedForOperator) {
                            TextButton(onClick = { onRequestTechForTask(task) }) {
                                Text("Request Tech", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            TextButton(onClick = { onClickTask(task) }) {
                                Text("Complete", color = PurveyorBrandColors.EmeraldDark, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MajorServiceHistoryTab(
    records: List<MajorServiceRecord>,
    isTechnicianMode: Boolean,
    onAddService: () -> Unit,
    onVerifyRecord: (MajorServiceRecord) -> Unit,
    onRequestTechAssessment: (title: String, detail: String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Major Service History",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                Text(
                    text = if (isTechnicianMode) {
                        "Do not replace membranes or perform CIP on a fixed calendar without condition assessment."
                    } else {
                        "Read-only audit log for Operators. Major services (CIP, cartridge or membrane replacement) must be verified by a Technician."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = PurveyorBrandColors.CyanInk,
                )
                if (isTechnicianMode) {
                    Button(
                        onClick = onAddService,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Log / Assess Major Service", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onRequestTechAssessment(
                                    "Major Service Condition Assessment",
                                    "Operator requested Technician condition assessment for cartridges, CIP, or membranes.",
                                )
                            },
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Request Technician Condition Assessment",
                                color = PurveyorBrandColors.CyanDark,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }

        records.forEach { rec ->
            val isPending = rec.status == MajorServiceStatus.ASSESSMENT_PENDING
            val statusColor = if (isPending) PurveyorBrandColors.AmberInk else PurveyorBrandColors.EmeraldDark
            val statusBg = if (isPending) PurveyorBrandColors.AmberSoft else PurveyorBrandColors.MintCard

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                border = BorderStroke(
                    1.dp,
                    if (isPending) PurveyorBrandColors.Amber.copy(alpha = 0.55f) else PurveyorBrandColors.NeutralBorder,
                ),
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rec.serviceType.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                            )
                            Text(
                                text = "${RoCalendarDate.formatDisplay(rec.dateIso)} · ${rec.technicianName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = PurveyorBrandColors.Muted,
                            )
                        }
                        Surface(
                            color = statusBg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = rec.status.label,
                                color = statusColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Text(
                        text = "Trigger: ${rec.triggerReason}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "Before: ${rec.beforeMetric.ifBlank { "—" }}   →   After: ${rec.afterMetric.ifBlank { "Pending" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                    if (rec.partsMaterials.isNotBlank()) {
                        Text(
                            text = "Parts / materials: ${rec.partsMaterials}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                    if (rec.verificationNotes.isNotBlank()) {
                        Text(
                            text = "Notes: ${rec.verificationNotes}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                    if (isPending) {
                        HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            if (isTechnicianMode) {
                                Button(
                                    onClick = { onVerifyRecord(rec) },
                                    colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("Verify & Complete Assessment", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        onRequestTechAssessment(
                                            "Pending Assessment: ${rec.serviceType.label}",
                                            "Trigger: ${rec.triggerReason}. Before: ${rec.beforeMetric}. Operator requested Technician verification.",
                                        )
                                    },
                                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("Request Technician Verification", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsumableActionDialog(
    card: ConsumableHealthCardState,
    isTechnicianMode: Boolean,
    onDismiss: () -> Unit,
    onSaveReading: (String) -> Unit,
    onRequestReorder: (() -> Unit)?,
    onLogService: () -> Unit,
    onDiscussInChat: (() -> Unit)? = null,
) {
    val inputLabel = when (card.category) {
        RoConsumableCategory.CARTRIDGE_FILTERS -> "Cartridge ΔP (bar)"
        RoConsumableCategory.RO_MEMBRANES -> "Salt rejection (%)"
        RoConsumableCategory.ACTIVATED_CARBON -> "Residual chlorine (mg/L, 0 = ND)"
        RoConsumableCategory.SOFTENER_RESIN -> "Softener outlet hardness (mg/L)"
        RoConsumableCategory.ANTISCALANT -> "Antiscalant stock remaining (litres)"
        RoConsumableCategory.REGENERATION_SALT -> "Regeneration salt stock (kg)"
        RoConsumableCategory.UV_LAMP -> "UV lamp operating hours"
        RoConsumableCategory.MULTIMEDIA_FILTER -> "Multimedia filter ΔP (bar)"
    }
    var valueText by remember(card.category) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(card.title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${card.currentReadingLabel} (${card.healthPercent}% · ${card.remainingLabel})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = card.recommendedAction,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = valueText,
                    onValueChange = { valueText = it },
                    label = { Text(inputLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onLogService, modifier = Modifier.weight(1f)) {
                        Text(if (isTechnicianMode) "Log Service" else "Request Tech", fontSize = 12.sp)
                    }
                    if (onRequestReorder != null) {
                        OutlinedButton(onClick = onRequestReorder, modifier = Modifier.weight(1f)) {
                            Text("Request Reorder", fontSize = 12.sp)
                        }
                    }
                }
                if (onDiscussInChat != null) {
                    OutlinedButton(
                        onClick = onDiscussInChat,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Discuss in Asset Chat", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveReading(valueText) },
                enabled = valueText.trim().toDoubleOrNull() != null,
            ) {
                Text("Update Reading")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun CompletePmTaskDialog(
    task: PmTaskRecord,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var observation by remember(task.taskKey) { mutableStateOf(task.observation) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${task.code} · ${task.activity}", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Acceptance basis: ${task.actionBasis}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = observation,
                    onValueChange = { observation = it },
                    label = { Text("Observed value / verification note") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(observation) }) {
                Text("Mark Complete")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MajorServiceDialog(
    existing: MajorServiceRecord?,
    initialType: MajorServiceType,
    onDismiss: () -> Unit,
    onSave: (
        serviceType: MajorServiceType,
        status: MajorServiceStatus,
        triggerReason: String,
        beforeMetric: String,
        afterMetric: String,
        afterMetricNumericText: String,
        partsMaterials: String,
        verificationNotes: String,
    ) -> Unit,
) {
    var selectedType by remember(existing, initialType) { mutableStateOf(existing?.serviceType ?: initialType) }
    var selectedStatus by remember(existing) {
        mutableStateOf(
            if (existing != null) MajorServiceStatus.COMPLETED else MajorServiceStatus.ASSESSMENT_PENDING,
        )
    }
    var triggerReason by remember(existing) { mutableStateOf(existing?.triggerReason.orEmpty()) }
    var beforeMetric by remember(existing) { mutableStateOf(existing?.beforeMetric.orEmpty()) }
    var afterMetric by remember(existing) { mutableStateOf(existing?.afterMetric.orEmpty()) }
    var afterNumeric by remember(existing) { mutableStateOf("") }
    var partsMaterials by remember(existing) { mutableStateOf(existing?.partsMaterials.orEmpty()) }
    var notes by remember(existing) { mutableStateOf(existing?.verificationNotes.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existing != null) "Verify & Complete Service" else "Log Major Service / Assessment",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        MajorServiceType.CARTRIDGE_REPLACEMENT,
                        MajorServiceType.MEMBRANE_CIP,
                        MajorServiceType.RO_MEMBRANE_REPLACEMENT,
                        MajorServiceType.MEDIA_BACKWASH,
                        MajorServiceType.UV_LAMP_REPLACEMENT,
                    ).forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(type.label, fontSize = 11.sp) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(MajorServiceStatus.ASSESSMENT_PENDING, MajorServiceStatus.COMPLETED).forEach { st ->
                        FilterChip(
                            selected = selectedStatus == st,
                            onClick = { selectedStatus = st },
                            label = { Text(st.label, fontSize = 11.sp) },
                        )
                    }
                }
                OutlinedTextField(
                    value = triggerReason,
                    onValueChange = { triggerReason = it },
                    label = { Text("Trigger / condition reason *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = beforeMetric,
                        onValueChange = { beforeMetric = it },
                        label = { Text("Before (e.g. 0.9 bar)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = afterMetric,
                        onValueChange = { afterMetric = it },
                        label = { Text("After (e.g. 0.2 bar)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (selectedStatus == MajorServiceStatus.COMPLETED) {
                    OutlinedTextField(
                        value = afterNumeric,
                        onValueChange = { afterNumeric = it },
                        label = { Text("Post-service numeric value (resets RUL)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = partsMaterials,
                    onValueChange = { partsMaterials = it },
                    label = { Text("Parts / materials used") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Verification notes") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        selectedType,
                        selectedStatus,
                        triggerReason,
                        beforeMetric,
                        afterMetric,
                        afterNumeric,
                        partsMaterials,
                        notes,
                    )
                },
                enabled = triggerReason.isNotBlank(),
            ) {
                Text("Save Service")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Preview(showBackground = true, widthDp = 412, heightDp = 920)
@Composable
private fun PlantHealthDashboardPreview() {
    val repo = PlantHealthRepository(InMemoryPlantHealthStore())
    val vm = PlantHealthViewModel(
        repository = repo,
        clock = TimeAuthorityClock(),
        initialAssetId = "RO-1000-001",
    )
    PurveyorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(12.dp)) {
                PlantHealthWorkspaceScreen(viewModel = vm)
            }
        }
    }
}
