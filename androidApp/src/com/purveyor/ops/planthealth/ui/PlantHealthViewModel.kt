package com.purveyor.ops.planthealth.ui

import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.operator.OperatorChecklistEntry
import com.purveyor.ops.operator.OperatorChecklistType
import com.purveyor.ops.operator.SyncedOperatorChecklistItem
import com.purveyor.ops.planthealth.data.PlantHealthRepository
import com.purveyor.ops.planthealth.data.RoActiveAlert
import com.purveyor.ops.planthealth.data.RoPlantAlertEvaluator
import com.purveyor.ops.planthealth.domain.MajorServiceRecord
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.MajorServiceType
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.PlantHealthFilter
import com.purveyor.ops.planthealth.domain.PlantHealthSubTab
import com.purveyor.ops.planthealth.domain.PmResponsibleRole
import com.purveyor.ops.planthealth.domain.PmRoleFilter
import com.purveyor.ops.planthealth.domain.RoCalendarDate
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.planthealth.domain.RoPlantHealthEngine
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.domain.ShiftReadingInput
import com.purveyor.ops.planthealth.domain.ShiftReadingRecord
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class DosingPumpState(val label: String) {
    RUNNING("Running"),
    STOPPED("Stopped"),
    FAULT("Fault"),
}

data class ShiftEntryFormState(
    val shift: ShiftCode = ShiftCode.AM,
    val filterInletBar: String = "2.5",
    val filterOutletBar: String = "2.2",
    val roInletBar: String = "10.2",
    val roRejectBar: String = "9.7",
    val productLph: String = "985",
    val rejectLph: String = "750",
    val feedConductivityUsCm: String = "655",
    val productConductivityUsCm: String = "13.5",
    val tempC: String = "25",
    val chemicalPct: String = "60",
    val chemicalType: String = "Antiscalant",
    val availableSolutionLiters: String = "30",
    val dosingPumpState: DosingPumpState = DosingPumpState.RUNNING,
    val hardnessMgL: String = "2",
    val chlorineMgL: String = "", // blank = ND
    val cartridgeDeltaPBar: String = "", // optional explicit cartridge ΔP
    val saltAvailableKg: String = "",
    val leaksDetected: Boolean = false,
)

data class PlantHealthUiState(
    val assetId: String = "RO-1000-001",
    val siteName: String = "Demo plant",
    val activeSubTab: PlantHealthSubTab = PlantHealthSubTab.HEALTH,
    val selectedConsumableFilter: PlantHealthFilter = PlantHealthFilter.ALL_ASSETS,
    val selectedPmRoleFilter: PmRoleFilter = PmRoleFilter.ALL,
    val isTechnicianMode: Boolean = false,
    val actorName: String = "Operator",
    val snapshot: PlantHealthDashboardSnapshot? = null,
    val activeAlerts: List<RoActiveAlert> = emptyList(),
    val shiftForm: ShiftEntryFormState = ShiftEntryFormState(),
    val liveShiftPreview: ShiftReadingRecord? = null,
    val checklistDraftEntries: Map<String, OperatorChecklistEntry> = emptyMap(),
    val checklistLeakFlagged: Boolean = false,
    val checklistNotes: String = "",
    val lastMeterCaptureSummary: String? = null,
    val pendingSyncCount: Int = 0,
    val isSyncing: Boolean = false,
    val lastSyncedAtIsoUtc: String? = null,
    val statusBanner: String? = null,
    val errorBanner: String? = null,
)

/**
 * Unidirectional StateFlow controller for the 1000 LPH RO Plant Health Dashboard,
 * AM/PM Shift Readings, Preventive Maintenance Schedule (`PM-01`..`PM-18`),
 * and Major Service History.
 */
class PlantHealthViewModel(
    private val repository: PlantHealthRepository,
    private val clock: TimeAuthorityClock,
    initialAssetId: String = "RO-1000-001",
    private val accessTokenProvider: () -> String? = { null },
    private val onCriticalSnapshot: ((PlantHealthDashboardSnapshot) -> Unit)? = null,
    private var onServerSynced: ((assetId: String) -> Unit)? = null,
) {
    fun setOnServerSyncedListener(listener: ((assetId: String) -> Unit)?) {
        onServerSynced = listener
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _uiState = MutableStateFlow(PlantHealthUiState(assetId = initialAssetId))
    val uiState: StateFlow<PlantHealthUiState> = _uiState.asStateFlow()

    init {
        loadAsset(initialAssetId)
    }

    fun loadAsset(
        assetId: String,
        siteName: String? = null,
        isTechnicianMode: Boolean = _uiState.value.isTechnicianMode,
        actorName: String? = null,
    ) {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        val todayIso = currentReviewDateIso()
        val snapshot = repository.getDashboardSnapshot(
            assetId = cleanId,
            reviewDateIso = todayIso,
            siteName = siteName,
        )
        val latest = snapshot.shiftReadings.firstOrNull()
        val prefilledForm = if (latest != null) {
            ShiftEntryFormState(
                shift = if (latest.shift == ShiftCode.AM) ShiftCode.PM else ShiftCode.AM,
                filterInletBar = latest.filterInletBar.toString(),
                filterOutletBar = latest.filterOutletBar.toString(),
                roInletBar = latest.roInletBar.toString(),
                roRejectBar = latest.roRejectBar.toString(),
                productLph = latest.productLph.toString(),
                rejectLph = latest.rejectLph.toString(),
                feedConductivityUsCm = latest.feedConductivityUsCm.toString(),
                productConductivityUsCm = latest.productConductivityUsCm.toString(),
                tempC = latest.tempC.toString(),
                chemicalPct = latest.chemicalPct.toString(),
                hardnessMgL = latest.hardnessMgL.toString(),
                chlorineMgL = latest.chlorineMgL?.toString().orEmpty(),
                leaksDetected = latest.leaksDetected,
            )
        } else {
            _uiState.value.shiftForm
        }
        val resolvedActor = actorName?.takeIf { it.isNotBlank() }
            ?: if (isTechnicianMode) "Technician" else "Operator"
        val defaultPmFilter = if (isTechnicianMode) PmRoleFilter.ALL else PmRoleFilter.OPERATOR

        _uiState.update { state ->
            val assetChanged = !state.assetId.equals(cleanId, ignoreCase = true)
            state.copy(
                assetId = cleanId,
                siteName = siteName?.takeIf { it.isNotBlank() } ?: state.siteName,
                isTechnicianMode = isTechnicianMode,
                actorName = resolvedActor,
                selectedPmRoleFilter = defaultPmFilter,
                snapshot = snapshot,
                activeAlerts = RoPlantAlertEvaluator.evaluate(snapshot),
                shiftForm = prefilledForm,
                liveShiftPreview = computeShiftPreview(cleanId, prefilledForm, resolvedActor),
                checklistDraftEntries = if (assetChanged) emptyMap() else state.checklistDraftEntries,
                checklistLeakFlagged = if (assetChanged) false else state.checklistLeakFlagged,
                checklistNotes = if (assetChanged) "" else state.checklistNotes,
                lastMeterCaptureSummary = if (assetChanged) null else state.lastMeterCaptureSummary,
                pendingSyncCount = repository.pendingSyncCount(cleanId),
                errorBanner = null,
            )
        }
        // Best-effort live pull when authenticated
        if (!accessTokenProvider().isNullOrBlank()) {
            refreshFromServer(silent = true)
        }
    }

    fun refreshFromServer(silent: Boolean = false) {
        val state = _uiState.value
        val token = accessTokenProvider()
        if (token.isNullOrBlank()) {
            if (!silent) {
                repository.triggerBackgroundSync()
                _uiState.update {
                    it.copy(
                        pendingSyncCount = repository.pendingSyncCount(it.assetId),
                        statusBanner = "Queued offline changes for background sync when signed in.",
                    )
                }
            }
            return
        }
        _uiState.update { it.copy(isSyncing = true) }
        scope.launch {
            val (synced, refreshed) = repository.refreshFromServer(
                assetId = state.assetId,
                accessToken = token,
                reviewDateIso = currentReviewDateIso(),
            )
            val remaining = repository.pendingSyncCount(state.assetId)
            val nowIso = clock.estimatedServerTimestampIsoUtc()
            val alerts = RoPlantAlertEvaluator.evaluate(refreshed)
            _uiState.update { curr ->
                curr.copy(
                    snapshot = refreshed,
                    activeAlerts = alerts,
                    pendingSyncCount = remaining,
                    isSyncing = false,
                    lastSyncedAtIsoUtc = if (synced) nowIso else curr.lastSyncedAtIsoUtc,
                    statusBanner = when {
                        silent -> curr.statusBanner
                        synced -> "Synced live plant health from server."
                        remaining > 0 -> "Offline — $remaining change(s) queued for automatic retry."
                        else -> "Using cached local plant health (server unreachable)."
                    },
                )
            }
            if (synced) {
                onCriticalSnapshot?.invoke(refreshed)
                onServerSynced?.invoke(state.assetId)
            }
        }
    }

    fun onBackgroundSyncCompleted() {
        val assetId = _uiState.value.assetId
        scope.launch {
            repository.reloadPendingSyncStateOnIo()
            val remaining = repository.pendingSyncCount(assetId)
            val refreshed = repository.getDashboardSnapshot(assetId, reviewDateIso = currentReviewDateIso())
            _uiState.update {
                it.copy(
                    snapshot = refreshed,
                    activeAlerts = RoPlantAlertEvaluator.evaluate(refreshed),
                    pendingSyncCount = remaining,
                    lastSyncedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
                )
            }
            onServerSynced?.invoke(assetId)
        }
    }

    fun selectSubTab(tab: PlantHealthSubTab) {
        _uiState.update { it.copy(activeSubTab = tab, errorBanner = null) }
    }

    fun selectConsumableFilter(filter: PlantHealthFilter) {
        _uiState.update { it.copy(selectedConsumableFilter = filter) }
    }

    fun selectPmRoleFilter(filter: PmRoleFilter) {
        _uiState.update { it.copy(selectedPmRoleFilter = filter) }
    }

    fun updateShiftForm(transform: (ShiftEntryFormState) -> ShiftEntryFormState) {
        _uiState.update { state ->
            val nextForm = transform(state.shiftForm)
            state.copy(
                shiftForm = nextForm,
                liveShiftPreview = computeShiftPreview(state.assetId, nextForm, state.actorName),
                errorBanner = null,
            )
        }
    }

    fun submitShiftReading() {
        submitShiftReadingAndReturn()
    }

    fun submitShiftReadingAndReturn(): ShiftReadingRecord? {
        val state = _uiState.value
        val parsed = parseShiftForm(state.shiftForm, state.actorName)
        if (parsed == null) {
            _uiState.update {
                it.copy(
                    errorBanner = "Enter valid numeric values for pressures, flows, conductivity, temperature, chemical %, and hardness.",
                    statusBanner = null,
                )
            }
            return null
        }
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val (saved, updatedSnapshot) = repository.recordShiftReading(
            assetId = state.assetId,
            input = parsed,
            recordedAtIsoUtc = nowIso,
            reviewDateIso = currentReviewDateIso(),
        )
        val pumpFaulted = state.shiftForm.dosingPumpState == DosingPumpState.FAULT
        if (pumpFaulted) {
            repository.enqueueServiceRequest(
                assetId = state.assetId,
                categoryWire = "BREAKDOWN",
                urgency = "High",
                description = "Chemical dosing pump FAULT flagged on ${state.shiftForm.shift.label} shift " +
                    "(${state.shiftForm.chemicalType}, tank ${state.shiftForm.chemicalPct}%). " +
                    "Check PM-11 dosing pump priming, power, and injection line.",
            )
        }
        val warnCount = saved.validationWarnings.size + if (pumpFaulted) 1 else 0
        val warnSuffix = if (warnCount > 0) {
            " · $warnCount alert(s) flagged"
        } else {
            ""
        }
        _uiState.update {
            it.copy(
                snapshot = updatedSnapshot,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updatedSnapshot),
                liveShiftPreview = saved,
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "Saved ${saved.shift.label} shift log: ΔP ${saved.filterDeltaPBar} bar · Recovery ${saved.recoveryPct}% · Rejection ${saved.rejectionPct}%$warnSuffix",
                errorBanner = null,
            )
        }
        onCriticalSnapshot?.invoke(updatedSnapshot)
        return saved
    }

    fun updateChecklistDraftEntry(itemId: String, entry: OperatorChecklistEntry) {
        _uiState.update { state ->
            state.copy(
                checklistDraftEntries = state.checklistDraftEntries + (itemId to entry),
            )
        }
    }

    fun updateChecklistLeakFlag(flagged: Boolean) {
        _uiState.update { it.copy(checklistLeakFlagged = flagged) }
    }

    fun updateChecklistNotes(notes: String) {
        _uiState.update { it.copy(checklistNotes = notes) }
    }

    /**
     * Bridges a verified Camera Volume Meter (m³) capture into Plant Health & Checks:
     * stamps PM-02, pre-fills Shift Log product flow (L/h) from implied flow rate,
     * and keeps checklist state in sync.
     */
    fun onMeterReadingCaptured(reading: VolumeCaptureReading) {
        val state = _uiState.value
        val targetAsset = reading.assetId.ifBlank { state.assetId }
        val todayIso = currentReviewDateIso()
        val updatedSnapshot = repository.recordMeterCaptureFlow(
            assetId = targetAsset,
            confirmedVolumeM3 = reading.confirmedVolumeM3,
            deltaVolumeM3 = reading.deltaVolumeM3,
            derivedFlowRateM3h = reading.derivedFlowRateM3h,
            completedDateIso = todayIso,
            updatedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            reviewDateIso = todayIso,
        )
        val impliedLph = reading.derivedFlowRateM3h?.takeIf { it > 0.0 }?.let { (it * 1000.0).roundToInt() }
        val nextForm = if (impliedLph != null) {
            state.shiftForm.copy(productLph = impliedLph.toString())
        } else {
            state.shiftForm
        }
        val summary = buildString {
            append("Captured ${String.format(java.util.Locale.US, "%.2f", reading.confirmedVolumeM3)} m³")
            if (impliedLph != null) append(" (~$impliedLph L/h)")
        }
        val updatedDrafts = state.checklistDraftEntries.mapValues { (id, entry) ->
            if (id.contains("meter", ignoreCase = true)) {
                entry.copy(checked = true, numericValue = reading.confirmedVolumeM3)
            } else {
                entry
            }
        }
        _uiState.update { curr ->
            curr.copy(
                snapshot = updatedSnapshot,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updatedSnapshot),
                shiftForm = nextForm,
                liveShiftPreview = computeShiftPreview(targetAsset, nextForm, curr.actorName),
                checklistDraftEntries = updatedDrafts,
                lastMeterCaptureSummary = summary,
                pendingSyncCount = repository.pendingSyncCount(targetAsset),
                statusBanner = "$summary · Stamped PM-02 & synced flow to Shift Log.",
                errorBanner = null,
            )
        }
    }

    fun applyOperatorChecklistSubmission(
        items: List<SyncedOperatorChecklistItem>,
        entries: List<OperatorChecklistEntry>,
    ): List<String> {
        val state = _uiState.value
        val todayIso = currentReviewDateIso()
        val leakFlagged = state.checklistLeakFlagged
        val generalNotes = state.checklistNotes.trim()

        val enrichedEntries = entries.map { entry ->
            val def = items.firstOrNull { it.itemId == entry.itemId }
            val titleLc = def?.title.orEmpty().lowercase()
            val mergedNote = when {
                ("leak" in titleLc || def?.checkType == OperatorChecklistType.VISUAL_PRESSURE) && leakFlagged ->
                    listOf("Water leak flagged on check", entry.notes, generalNotes)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                entry.notes.isBlank() && generalNotes.isNotBlank() &&
                    (def?.checkType == OperatorChecklistType.AUTO_HEAD_VERIFICATION || "leak" in titleLc) ->
                    generalNotes
                else -> entry.notes
            }
            if (mergedNote != entry.notes) {
                entry.copy(checked = true, notes = mergedNote)
            } else {
                entry
            }
        }

        val (pmCodesUpdated, updatedSnapshot) = repository.applyOperatorChecklistSubmission(
            assetId = state.assetId,
            items = items,
            entries = enrichedEntries,
            updatedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            reviewDateIso = todayIso,
        )
        if (leakFlagged) {
            repository.enqueueServiceRequest(
                assetId = state.assetId,
                categoryWire = "BREAKDOWN",
                urgency = "Critical",
                description = "Water leak flagged during operator check (${state.actorName}): ${generalNotes.ifBlank { "Inspect housings and joints (PM-04)" }}",
            )
        }
        val pmSummary = if (pmCodesUpdated.isNotEmpty()) {
            " · Updated ${pmCodesUpdated.joinToString(", ")}"
        } else {
            ""
        }
        _uiState.update {
            it.copy(
                snapshot = updatedSnapshot,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updatedSnapshot),
                checklistLeakFlagged = false,
                checklistNotes = "",
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "Operator checklist synced with RO Plant Health$pmSummary.",
                errorBanner = null,
            )
        }
        onCriticalSnapshot?.invoke(updatedSnapshot)
        return pmCodesUpdated
    }

    fun requestConsumableReorder(category: RoConsumableCategory) {
        val state = _uiState.value
        val card = state.snapshot?.consumables?.firstOrNull { it.category == category }
        val detail = buildString {
            append("Reorder requested for ${category.displayTitle} (${category.defaultPartCode})")
            if (card != null) {
                append(" · ${card.currentReadingLabel} (${card.remainingLabel})")
            }
            append(" by ${state.actorName}.")
        }
        repository.enqueueServiceRequest(
            assetId = state.assetId,
            categoryWire = "CONSUMABLE_REFILL",
            urgency = if (card?.isUrgent == true) "High" else "Normal",
            description = detail,
        )
        _uiState.update {
            it.copy(
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "Reorder request sent for ${category.displayTitle} (${category.defaultPartCode}) — posted to #asset-${state.assetId}.",
                errorBanner = null,
            )
        }
    }

    fun requestTechnicianAssistance(title: String, detail: String, urgency: String = "High") {
        val state = _uiState.value
        repository.enqueueServiceRequest(
            assetId = state.assetId,
            categoryWire = "TECHNICAL_ASSISTANCE",
            urgency = urgency,
            description = "$title — $detail (Requested by ${state.actorName})",
        )
        _uiState.update {
            it.copy(
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "Technician assessment requested ($title) — posted to #asset-${state.assetId}.",
                errorBanner = null,
            )
        }
    }

    fun completePmTask(taskCode: String, observation: String) {
        val state = _uiState.value
        val targetTask = state.snapshot?.pmTasks?.firstOrNull { it.code.equals(taskCode, ignoreCase = true) }
        if (!state.isTechnicianMode && targetTask?.responsible == PmResponsibleRole.TECHNICIAN) {
            _uiState.update {
                it.copy(
                    errorBanner = "$taskCode (${targetTask.activity}) is a Technician-only task. Use 'Request Technician Visit' instead.",
                )
            }
            return
        }
        val todayIso = currentReviewDateIso()
        val updated = repository.completePmTask(
            assetId = state.assetId,
            taskCode = taskCode,
            completedDateIso = todayIso,
            observation = observation,
            reviewDateIso = todayIso,
        )
        _uiState.update {
            it.copy(
                snapshot = updated,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updated),
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "$taskCode marked complete for ${RoCalendarDate.formatDisplay(todayIso)}.",
                errorBanner = null,
            )
        }
    }

    fun updateConsumableReadingOrRefill(
        category: RoConsumableCategory,
        numericValueText: String,
    ) {
        val parsed = numericValueText.trim().toDoubleOrNull()
        if (parsed == null || parsed < 0.0) {
            _uiState.update { it.copy(errorBanner = "Enter a valid non-negative number for ${category.displayTitle}.") }
            return
        }
        val state = _uiState.value
        val updated = repository.updateConsumableReadingOrRefill(
            assetId = state.assetId,
            category = category,
            numericValue = parsed,
            updatedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            reviewDateIso = currentReviewDateIso(),
        )
        _uiState.update {
            it.copy(
                snapshot = updated,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updated),
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "Updated ${category.displayTitle} reading & recalculated plant RUL.",
                errorBanner = null,
            )
        }
        onCriticalSnapshot?.invoke(updated)
    }

    fun saveMajorService(
        existingRecord: MajorServiceRecord?,
        serviceType: MajorServiceType,
        status: MajorServiceStatus,
        triggerReason: String,
        beforeMetric: String,
        afterMetric: String,
        afterMetricNumericText: String,
        partsMaterials: String,
        verificationNotes: String,
    ) {
        val state = _uiState.value
        if (!state.isTechnicianMode) {
            _uiState.update {
                it.copy(
                    errorBanner = "Only a Technician can log or verify Major Service (CIP, cartridge, or membrane replacement).",
                )
            }
            return
        }
        if (triggerReason.isBlank()) {
            _uiState.update {
                it.copy(errorBanner = "Condition trigger / reason is required before logging CIP, cartridge, or membrane service.")
            }
            return
        }
        val todayIso = currentReviewDateIso()
        val updated = repository.recordOrVerifyMajorService(
            assetId = state.assetId,
            existingServiceId = existingRecord?.serviceId,
            dateIso = todayIso,
            serviceType = serviceType,
            status = status,
            triggerReason = triggerReason,
            beforeMetric = beforeMetric,
            afterMetric = afterMetric,
            afterMetricNumeric = afterMetricNumericText.trim().toDoubleOrNull(),
            partsMaterials = partsMaterials,
            technicianName = state.actorName,
            verificationNotes = verificationNotes,
            updatedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            reviewDateIso = todayIso,
        )
        _uiState.update {
            it.copy(
                snapshot = updated,
                activeAlerts = RoPlantAlertEvaluator.evaluate(updated),
                pendingSyncCount = repository.pendingSyncCount(state.assetId),
                statusBanner = "${serviceType.label} saved (${status.label}).",
                errorBanner = null,
            )
        }
    }

    fun dismissBanners() {
        _uiState.update { it.copy(statusBanner = null, errorBanner = null) }
    }

    private fun currentReviewDateIso(): String =
        RoCalendarDate.todayUtcIso(clock.estimatedServerEpochMs())

    private fun parseShiftForm(form: ShiftEntryFormState, operatorName: String): ShiftReadingInput? {
        val fIn = form.filterInletBar.trim().toDoubleOrNull() ?: return null
        val fOut = form.filterOutletBar.trim().toDoubleOrNull() ?: return null
        val roIn = form.roInletBar.trim().toDoubleOrNull() ?: return null
        val roRej = form.roRejectBar.trim().toDoubleOrNull() ?: return null
        val prod = form.productLph.trim().toDoubleOrNull() ?: return null
        val rej = form.rejectLph.trim().toDoubleOrNull() ?: return null
        val feedCond = form.feedConductivityUsCm.trim().toDoubleOrNull() ?: return null
        val prodCond = form.productConductivityUsCm.trim().toDoubleOrNull() ?: return null
        val temp = form.tempC.trim().toDoubleOrNull() ?: return null
        val chem = form.chemicalPct.trim().toDoubleOrNull() ?: return null
        val hard = form.hardnessMgL.trim().toDoubleOrNull() ?: return null
        val chlorineRaw = form.chlorineMgL.trim()
        val chlorine = if (chlorineRaw.isEmpty() || chlorineRaw.equals("ND", ignoreCase = true)) {
            null
        } else {
            chlorineRaw.toDoubleOrNull() ?: return null
        }
        return ShiftReadingInput(
            dateIso = currentReviewDateIso(),
            shift = form.shift,
            filterInletBar = fIn,
            filterOutletBar = fOut,
            roInletBar = roIn,
            roRejectBar = roRej,
            productLph = prod,
            rejectLph = rej,
            feedConductivityUsCm = feedCond,
            productConductivityUsCm = prodCond,
            tempC = temp,
            chemicalPct = chem,
            hardnessMgL = hard,
            chlorineMgL = chlorine,
            leaksDetected = form.leaksDetected,
            operatorName = operatorName,
            cartridgeDeltaPBar = form.cartridgeDeltaPBar.trim().toDoubleOrNull(),
            saltAvailableKg = form.saltAvailableKg.trim().toDoubleOrNull(),
        )
    }

    private fun computeShiftPreview(
        assetId: String,
        form: ShiftEntryFormState,
        operatorName: String,
    ): ShiftReadingRecord? {
        val input = parseShiftForm(form, operatorName) ?: return null
        return RoPlantHealthEngine.evaluateShiftReading(
            assetId = assetId,
            input = input,
        )
    }
}
