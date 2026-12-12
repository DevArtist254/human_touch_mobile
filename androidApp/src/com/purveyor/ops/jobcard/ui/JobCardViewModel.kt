package com.purveyor.ops.jobcard.ui

import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.JobCardSyncOutcome
import com.purveyor.ops.jobcard.data.LiveCommissionedAsset
import com.purveyor.ops.jobcard.data.LiveTechnicianDirectoryEntry
import com.purveyor.ops.jobcard.data.OkHttpRealtimeJobSyncClient
import com.purveyor.ops.jobcard.data.RealtimeApplyResult
import com.purveyor.ops.jobcard.data.RealtimeJobEventApplier
import com.purveyor.ops.jobcard.data.RealtimeJobEventType
import com.purveyor.ops.jobcard.data.RealtimeSyncEvent
import com.purveyor.ops.jobcard.domain.ActiveTimerController
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.ClientSignoff
import com.purveyor.ops.jobcard.domain.CostBreakdown
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.NoOpTimerNotifier
import com.purveyor.ops.jobcard.domain.OngoingTimerNotifier
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.TechnicianSignoff
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TravelMilestone
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.time.JobTimerPhase
import com.purveyor.ops.time.TimeAuthorityClock
import com.purveyor.ops.time.TimerSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class JobCardWorkflowScreen {
    JOBS_LIST,
    JOB_ACCEPTANCE,
    TRAVEL_MILESTONES,
    PRE_SITE_CHECKLIST,
    ACTIVE_WORK,
    POST_SITE_CHECKLIST,
    SIGN_OFF_AND_BILLING,
}

data class JobCardUiState(
    val allJobs: List<JobCard> = emptyList(),
    val filteredJobs: List<JobCard> = emptyList(),
    val searchQuery: String = "",
    val statusFilter: String = "ALL",
    val systemTypeFilter: String = "ALL",
    val selectedJobId: String? = null,
    val currentScreen: JobCardWorkflowScreen = JobCardWorkflowScreen.JOBS_LIST,
    val showDataSheet: Boolean = false,
    val liveTimerSnapshot: TimerSnapshot? = null,
    val liveAdjustmentReason: String? = null,
    val clientPrivacyMode: Boolean = false,
    val pendingSyncCount: Int = 0,
    val lastRealtimeSeq: Long = 0L,
    val liveTechnicians: List<LiveTechnicianDirectoryEntry> = emptyList(),
    val liveAssets: List<LiveCommissionedAsset> = emptyList(),
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
) {
    fun technicianDisplayName(id: String): String {
        val cleaned = id.trim()
        if (cleaned.isBlank()) return ""
        val match = liveTechnicians.firstOrNull {
            it.technicianId.equals(cleaned, ignoreCase = true) ||
                it.username.equals(cleaned, ignoreCase = true)
        }
        return match?.displayLabel ?: cleaned
    }

    val activeJob: JobCard?
        get() = selectedJobId?.let { id -> allJobs.firstOrNull { it.id == id } }

    val assignedCount: Int
        get() = allJobs.count { it.status == JobCardStatus.ASSIGNED }

    val inProgressCount: Int
        get() = allJobs.count {
            it.status in setOf(
                JobCardStatus.ACCEPTED,
                JobCardStatus.EN_ROUTE,
                JobCardStatus.ARRIVED,
                JobCardStatus.PRE_CHECKLIST,
                JobCardStatus.IN_PROGRESS,
                JobCardStatus.POST_CHECKLIST,
                JobCardStatus.SIGN_OFF,
            )
        }

    val pendingSignOffCount: Int
        get() = allJobs.count { it.status == JobCardStatus.PENDING_CLIENT_SIGN_OFF }

    val completedCount: Int
        get() = allJobs.count { it.status == JobCardStatus.COMPLETED }

    val upcomingJob: JobCard?
        get() = allJobs.firstOrNull { it.status != JobCardStatus.COMPLETED }

    val liveCostBreakdown: CostBreakdown
        get() {
            val job = activeJob ?: return CostBreakdown()
            val liveSnap = liveTimerSnapshot
            val extraActiveMs = if (job.status == JobCardStatus.IN_PROGRESS && liveSnap != null) {
                liveSnap.activeDurationMs
            } else {
                0L
            }
            val extraBreakMs = if (job.status == JobCardStatus.IN_PROGRESS && liveSnap != null) {
                liveSnap.breakDurationMs
            } else {
                0L
            }
            val totalActive = job.timerSessions.sumOf { it.activeMs } + extraActiveMs
            val totalBreak = job.timerSessions.sumOf { it.breakMs } + extraBreakMs
            return BillingCalculator.calculate(
                timerSessions = job.timerSessions,
                workDoneItems = job.workDoneItems,
                partsUsed = job.partsUsed,
                config = job.billingConfig,
                activeOverrideMs = totalActive,
                breakOverrideMs = totalBreak,
            )
        }
}

/**
 * Unidirectional StateFlow controller for the entire 7-step Purveyor Job Card workflow.
 * Decoupled from Android ViewModel lifecycle so it works both in Compose UI and JVM unit tests.
 */
class JobCardViewModel(
    private val repository: JobCardRepository,
    private val clock: TimeAuthorityClock,
    private val timerNotifier: OngoingTimerNotifier = NoOpTimerNotifier,
    private val locationProvider: () -> GeoFix = {
        GeoFix(lat = -1.286389, lng = 36.817223, accuracyMeters = 8.5f, isFromMockProvider = false)
    },
) {
    private val _uiState = MutableStateFlow(JobCardUiState())
    val uiState: StateFlow<JobCardUiState> = _uiState.asStateFlow()

    private var activeTimerController: ActiveTimerController? = null
    private val realtimeEventApplier = RealtimeJobEventApplier(repository)
    private var realtimeClient: OkHttpRealtimeJobSyncClient? = null

    init {
        reloadFromStore()
    }

    fun reloadFromStore() {
        val jobs = repository.listJobCards()
        _uiState.update { state ->
            state.copy(
                allJobs = jobs,
                filteredJobs = applyFilters(jobs, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                pendingSyncCount = repository.pendingMutationCount(),
            )
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredJobs = applyFilters(state.allJobs, query, state.statusFilter, state.systemTypeFilter),
            )
        }
    }

    fun updateStatusFilter(filter: String) {
        _uiState.update { state ->
            state.copy(
                statusFilter = filter,
                filteredJobs = applyFilters(state.allJobs, state.searchQuery, filter, state.systemTypeFilter),
            )
        }
    }

    fun updateSystemTypeFilter(filter: String) {
        _uiState.update { state ->
            state.copy(
                systemTypeFilter = filter,
                filteredJobs = applyFilters(state.allJobs, state.searchQuery, state.statusFilter, filter),
            )
        }
    }

    fun openJob(jobId: String) {
        val job = repository.getJobCard(jobId) ?: return
        val targetScreen = screenForStatus(job.status)
        if (job.status == JobCardStatus.IN_PROGRESS) {
            ensureTimerController(job)
        }
        _uiState.update {
            it.copy(
                selectedJobId = job.id,
                currentScreen = targetScreen,
                showDataSheet = false,
                liveTimerSnapshot = activeTimerController?.currentSnapshot(),
                liveAdjustmentReason = activeTimerController?.currentAdjustmentReason(),
                clientPrivacyMode = false,
                errorMessage = null,
                bannerMessage = null,
            )
        }
    }

    fun navigateToQueue() {
        _uiState.update {
            it.copy(
                currentScreen = JobCardWorkflowScreen.JOBS_LIST,
                showDataSheet = false,
                clientPrivacyMode = false,
                errorMessage = null,
            )
        }
    }

    fun navigateToStep(screen: JobCardWorkflowScreen) {
        _uiState.update { it.copy(currentScreen = screen, errorMessage = null) }
    }

    fun toggleDataSheet(show: Boolean) {
        _uiState.update { it.copy(showDataSheet = show) }
    }

    // ---- Step 2: Job Acceptance ----
    fun acceptJob(technicianId: String, deviceId: String) {
        val job = _uiState.value.activeJob ?: return
        if (job.status != JobCardStatus.ASSIGNED) {
            _uiState.update { it.copy(currentScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES) }
            return
        }
        val fix = locationProvider()
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val accepted = JobCardStateMachine.transition(job, JobCardStatus.ACCEPTED).copy(
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            travelMilestones = job.travelMilestones + TravelMilestone(
                id = "ms-accept-${UUID.randomUUID().toString().take(6)}",
                type = TravelMilestoneType.WAYPOINT,
                label = "Accepted by $technicianId ($deviceId)",
                lat = fix.lat,
                lng = fix.lng,
                accuracyMeters = fix.accuracyMeters,
                isMockLocation = fix.isFromMockProvider,
                recordedAtIsoUtc = nowIso,
                monotonicElapsedMs = monoMs,
            ),
        )
        persistAndRefresh(
            updated = accepted,
            nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES,
            banner = "Job ${accepted.jobCardNo} accepted with server-calibrated timestamp & GPS.",
        )
    }

    // ---- Step 3: Travel Milestones ----
    fun logTravelMilestone(
        type: TravelMilestoneType,
        label: String,
        transportCost: Double = 0.0,
        receiptNote: String = "",
        receiptPhotoUri: String? = null,
    ) {
        val job = _uiState.value.activeJob ?: return
        val fix = locationProvider()
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val milestone = TravelMilestone(
            id = "ms-${UUID.randomUUID().toString().take(8)}",
            type = type,
            label = label.ifBlank { type.label },
            lat = fix.lat,
            lng = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            isMockLocation = fix.isFromMockProvider,
            recordedAtIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            transportCost = transportCost.coerceAtLeast(0.0),
            receiptNote = receiptNote.trim(),
            receiptPhotoUri = receiptPhotoUri,
        )

        var updated = job.copy(
            travelMilestones = job.travelMilestones + milestone,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
        )
        if (transportCost > 0.0 && updated.billingConfig.transportMode == com.purveyor.ops.jobcard.domain.TransportBillingMode.ACTUAL_RECEIPT) {
            val totalReceipts = updated.travelMilestones.sumOf { it.transportCost }
            updated = updated.copy(
                billingConfig = updated.billingConfig.copy(actualReceiptCost = totalReceipts),
            )
        }

        val nextScreen = when (type) {
            TravelMilestoneType.DEPARTED -> {
                if (updated.status == JobCardStatus.ACCEPTED) {
                    updated = JobCardStateMachine.transition(updated, JobCardStatus.EN_ROUTE)
                }
                JobCardWorkflowScreen.TRAVEL_MILESTONES
            }
            TravelMilestoneType.SITE_ARRIVAL -> {
                if (updated.status == JobCardStatus.ACCEPTED || updated.status == JobCardStatus.EN_ROUTE) {
                    updated = JobCardStateMachine.transition(updated, JobCardStatus.ARRIVED)
                }
                if (updated.status == JobCardStatus.ARRIVED) {
                    updated = JobCardStateMachine.transition(updated, JobCardStatus.PRE_CHECKLIST)
                }
                JobCardWorkflowScreen.PRE_SITE_CHECKLIST
            }
            else -> JobCardWorkflowScreen.TRAVEL_MILESTONES
        }
        persistAndRefresh(updated, nextScreen = nextScreen, banner = "Logged ${type.label} milestone.")
    }

    fun proceedToPreChecklist() {
        val job = _uiState.value.activeJob ?: return
        var updated = job
        if (updated.status == JobCardStatus.ACCEPTED || updated.status == JobCardStatus.EN_ROUTE) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.ARRIVED)
        }
        if (updated.status == JobCardStatus.ARRIVED) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.PRE_CHECKLIST)
        }
        persistAndRefresh(updated, nextScreen = JobCardWorkflowScreen.PRE_SITE_CHECKLIST)
    }

    // ---- Step 4: Pre-Site Checklist ----
    fun togglePreChecklistItem(itemId: String, checked: Boolean, note: String? = null) {
        val job = _uiState.value.activeJob ?: return
        val updatedItems = job.preChecklist.map { item ->
            if (item.id == itemId) {
                item.copy(checked = checked, note = note ?: item.note)
            } else {
                item
            }
        }
        persistAndRefresh(job.copy(preChecklist = updatedItems))
    }

    fun approvePreChecklist() {
        val job = _uiState.value.activeJob ?: return
        if (!JobCardStateMachine.canApprovePreChecklist(job.preChecklist)) {
            _uiState.update {
                it.copy(errorMessage = "Complete all required Pre-Site Checklist items before approving.")
            }
            return
        }
        val transitioned = if (job.status == JobCardStatus.PRE_CHECKLIST) {
            JobCardStateMachine.transition(job, JobCardStatus.IN_PROGRESS)
        } else {
            job
        }.copy(preChecklistApproved = true)
        ensureTimerController(transitioned)
        persistAndRefresh(
            updated = transitioned,
            nextScreen = JobCardWorkflowScreen.ACTIVE_WORK,
            banner = "Pre-Site Checklist approved. Active work timer ready.",
        )
    }

    // ---- Step 5: Active/Break Live Timer, Telemetry, Work Done & Parts ----
    fun startOrResumeTimer() {
        val job = _uiState.value.activeJob ?: return
        val ctrl = ensureTimerController(job)
        val snap = ctrl.startOrResume()
        _uiState.update {
            it.copy(
                liveTimerSnapshot = snap,
                liveAdjustmentReason = ctrl.currentAdjustmentReason(),
                errorMessage = null,
            )
        }
    }

    fun pauseTimerForBreak() {
        val job = _uiState.value.activeJob ?: return
        val ctrl = ensureTimerController(job)
        val snap = ctrl.pauseForBreak()
        _uiState.update {
            it.copy(
                liveTimerSnapshot = snap,
                liveAdjustmentReason = ctrl.currentAdjustmentReason(),
                errorMessage = null,
            )
        }
    }

    fun refreshLiveTimerTick() {
        val ctrl = activeTimerController ?: return
        _uiState.update {
            it.copy(
                liveTimerSnapshot = ctrl.currentSnapshot(),
                liveAdjustmentReason = ctrl.currentAdjustmentReason(),
            )
        }
    }

    fun adjustTimerWithReason(deltaMinutes: Int, reason: String) {
        val job = _uiState.value.activeJob ?: return
        if (reason.isBlank()) {
            _uiState.update { it.copy(errorMessage = "A reason note is required for audited time adjustments.") }
            return
        }
        val ctrl = ensureTimerController(job)
        val snap = ctrl.adjustTimeWithReason(deltaMinutes * 60_000L, reason)
        _uiState.update {
            it.copy(
                liveTimerSnapshot = snap,
                liveAdjustmentReason = ctrl.currentAdjustmentReason(),
                bannerMessage = "Time adjusted by ${if (deltaMinutes >= 0) "+$deltaMinutes" else "$deltaMinutes"} min (audited).",
                errorMessage = null,
            )
        }
    }

    fun updateBeforeTelemetry(reading: TelemetryReading) {
        val job = _uiState.value.activeJob ?: return
        persistAndRefresh(job.copy(beforeTelemetry = reading))
    }

    fun updateAfterTelemetry(reading: TelemetryReading) {
        val job = _uiState.value.activeJob ?: return
        persistAndRefresh(job.copy(afterTelemetry = reading))
    }

    fun addWorkDoneItem(
        description: String,
        category: String,
        serviceItemCode: String,
        qty: Double,
        unitRate: Double,
        coverageReason: CoverageReason,
        linkedFilterUnitId: String? = null,
    ) {
        val job = _uiState.value.activeJob ?: return
        if (description.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter a description for the work done.") }
            return
        }
        val isBillable = coverageReason == CoverageReason.BILLABLE
        val draft = WorkDoneItem(
            id = "wd-${UUID.randomUUID().toString().take(8)}",
            description = description.trim(),
            category = category.ifBlank { "Service" },
            serviceItemCode = serviceItemCode.ifBlank { "SVC-FIELD" },
            qty = qty.coerceAtLeast(0.1),
            unitRate = unitRate.coerceAtLeast(0.0),
            isBillable = isBillable,
            coverageReason = coverageReason,
            linkedFilterUnitId = linkedFilterUnitId?.takeIf { it.isNotBlank() },
        )
        val priced = draft.copy(lineTotal = BillingCalculator.computeWorkItemLineTotal(draft))
        persistAndRefresh(job.copy(workDoneItems = job.workDoneItems + priced))
    }

    fun removeWorkDoneItem(itemId: String) {
        val job = _uiState.value.activeJob ?: return
        persistAndRefresh(job.copy(workDoneItems = job.workDoneItems.filterNot { it.id == itemId }))
    }

    fun addPartUsed(
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String,
        unitRate: Double,
        coverageReason: CoverageReason,
        resetsFilterUnitId: String? = null,
        erpUnitPrice: Double? = null,
    ) {
        val job = _uiState.value.activeJob ?: return
        if (erpnextItemCode.isBlank() || itemName.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Item code and part name are required.") }
            return
        }
        val effectiveErpPrice = (erpUnitPrice ?: unitRate).coerceAtLeast(0.0)
        val priceCheck = BillingCalculator.validateConsumablePrice(
            erpUnitPrice = effectiveErpPrice,
            dashboardUnitPrice = unitRate,
            itemCode = erpnextItemCode.trim(),
        )
        if (!priceCheck.isValid) {
            _uiState.update { it.copy(errorMessage = priceCheck.errorMessage) }
            return
        }
        val isBillable = coverageReason == CoverageReason.BILLABLE
        val draft = PartUsedItem(
            erpnextItemCode = erpnextItemCode.trim(),
            itemName = itemName.trim(),
            qty = qty.coerceAtLeast(0.1),
            uom = uom.ifBlank { "Nos" },
            unitRate = priceCheck.dashboardUnitPrice,
            isBillable = isBillable,
            coverageReason = coverageReason,
            resetsFilterUnitId = resetsFilterUnitId?.takeIf { it.isNotBlank() },
            erpUnitPrice = priceCheck.erpUnitPrice,
            dashboardUnitPrice = priceCheck.dashboardUnitPrice,
            upwardAdjustmentAmount = priceCheck.upwardAdjustmentAmount,
        )
        val priced = draft.copy(lineTotal = BillingCalculator.computePartLineTotal(draft))
        persistAndRefresh(job.copy(partsUsed = job.partsUsed + priced))
    }

    fun removePartUsed(itemCode: String) {
        val job = _uiState.value.activeJob ?: return
        persistAndRefresh(job.copy(partsUsed = job.partsUsed.filterNot { it.erpnextItemCode == itemCode }))
    }

    /**
     * One-tap carry-over from Inventory Manager approved/dispatched requests into the active
     * Job Card's `partsUsed` list without duplicating already-imported item codes, recalculating
     * the live itemized `costBreakdown`.
     */
    fun importApprovedInventoryParts(
        approvedParts: List<PartUsedItem>,
        sourceLabel: String = "Inventory Manager",
    ): Int {
        val job = _uiState.value.activeJob ?: return 0
        if (approvedParts.isEmpty()) return 0
        val existingByCode = job.partsUsed.associateBy { it.erpnextItemCode }
        val merged = job.partsUsed.toMutableList()
        var importedCount = 0
        for (candidate in approvedParts) {
            val priced = candidate.copy(
                lineTotal = BillingCalculator.computePartLineTotal(candidate),
            )
            if (!existingByCode.containsKey(priced.erpnextItemCode)) {
                merged += priced
                importedCount++
            }
        }
        if (importedCount > 0) {
            persistAndRefresh(
                updated = job.copy(partsUsed = merged),
                banner = "Imported $importedCount approved part(s) from $sourceLabel into Parts Used.",
            )
        } else {
            _uiState.update {
                it.copy(bannerMessage = "Approved inventory parts are already in Parts Used.")
            }
        }
        return importedCount
    }

    fun submitActiveWorkAndProceed() {
        val job = _uiState.value.activeJob ?: return
        val ctrl = activeTimerController
        val sessions = if (ctrl != null) {
            val snap = ctrl.currentSnapshot()
            if (snap.phase != JobTimerPhase.IDLE || snap.activeDurationMs > 0L || snap.breakDurationMs > 0L) {
                val record = ctrl.submit()
                activeTimerController = null
                job.timerSessions + record
            } else {
                job.timerSessions
            }
        } else {
            job.timerSessions
        }
        val nextJob = if (job.status == JobCardStatus.IN_PROGRESS) {
            JobCardStateMachine.transition(job.copy(timerSessions = sessions), JobCardStatus.POST_CHECKLIST)
        } else {
            job.copy(timerSessions = sessions)
        }
        _uiState.update { it.copy(liveTimerSnapshot = null, liveAdjustmentReason = null) }
        persistAndRefresh(
            updated = nextJob,
            nextScreen = JobCardWorkflowScreen.POST_SITE_CHECKLIST,
            banner = "Work timer submitted. Complete Post-Site Checklist.",
        )
    }

    // ---- Step 6: Post-Site Checklist ----
    fun togglePostChecklistItem(itemId: String, checked: Boolean, note: String? = null) {
        val job = _uiState.value.activeJob ?: return
        val updatedItems = job.postChecklist.map { item ->
            if (item.id == itemId) {
                item.copy(checked = checked, note = note ?: item.note)
            } else {
                item
            }
        }
        persistAndRefresh(job.copy(postChecklist = updatedItems))
    }

    fun sendPostChecklistForApproval() {
        val job = _uiState.value.activeJob ?: return
        if (!JobCardStateMachine.canApprovePostChecklist(job.postChecklist)) {
            _uiState.update {
                it.copy(errorMessage = "All required Post-Site verification checks must be completed.")
            }
            return
        }
        val nextJob = if (job.status == JobCardStatus.POST_CHECKLIST) {
            JobCardStateMachine.transition(job, JobCardStatus.SIGN_OFF)
        } else {
            job
        }.copy(postChecklistApproved = true)
        persistAndRefresh(
            updated = nextJob,
            nextScreen = JobCardWorkflowScreen.SIGN_OFF_AND_BILLING,
            banner = "Post-Site Checklist sent for approval. Review billing & capture dual sign-off.",
        )
    }

    // ---- Step 7: Billing, Privacy Toggle, Dual Signatures & Completion ----
    fun updateBillingConfig(config: BillingConfig) {
        val job = _uiState.value.activeJob ?: return
        val transportAmount = config.transportBilledAmount
        if (transportAmount != null) {
            val check = BillingCalculator.validateTransportAmount(
                billedAmount = transportAmount,
                minAmount = config.transportMinAmount,
                maxAmount = config.transportMaxAmount,
                adminOverride = config.transportAdminOverride,
            )
            if (!check.isValid) {
                _uiState.update { it.copy(errorMessage = check.errorMessage) }
                return
            }
        }
        persistAndRefresh(job.copy(billingConfig = config))
    }

    fun setClientPrivacyMode(enabled: Boolean) {
        _uiState.update { it.copy(clientPrivacyMode = enabled) }
    }

    fun recordTechnicianSignature(technicianName: String, signatureHash: String) {
        val job = _uiState.value.activeJob ?: return
        if (technicianName.isBlank() || signatureHash.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Technician name and signature stroke are required.") }
            return
        }
        val signoff = TechnicianSignoff(
            technicianName = technicianName.trim(),
            signedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            signatureHash = signatureHash,
        )
        persistAndRefresh(job.copy(technicianSignoff = signoff), banner = "Technician signature captured.")
    }

    fun recordClientSignature(
        clientName: String,
        company: String,
        positionTitle: String,
        signatureHash: String,
    ) {
        val job = _uiState.value.activeJob ?: return
        if (clientName.isBlank() || signatureHash.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Client name and signature stroke are required.") }
            return
        }
        val signoff = ClientSignoff(
            clientName = clientName.trim(),
            company = company.trim().ifBlank { job.clientName },
            positionTitle = positionTitle.trim().ifBlank { "Site Representative" },
            signedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            signatureHash = signatureHash,
        )
        persistAndRefresh(job.copy(clientSignoff = signoff), banner = "Client signature captured.")
    }

    fun completeJobCard(
        accessToken: String? = null,
        deviceId: String? = null,
        autoSync: Boolean = false,
    ) {
        val job = _uiState.value.activeJob ?: return
        if (job.technicianSignoff == null || job.clientSignoff == null) {
            _uiState.update {
                it.copy(
                    errorMessage = "Both Technician and Client signatures are required to complete. " +
                        "Use 'Submit Pending Client Sign-Off' if the client signer is unavailable.",
                )
            }
            return
        }
        val completed = JobCardStateMachine.transition(job, JobCardStatus.COMPLETED).copy(
            deviceTimestampIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            monotonicElapsedMs = clock.monotonicElapsedMs(),
            idempotencyKey = "${job.id}-completed-${UUID.randomUUID().toString().take(8)}",
        )
        val saved = repository.saveAndQueueForSync(
            jobCard = completed,
            accessToken = accessToken,
            deviceId = deviceId,
            isOfflineQueued = accessToken.isNullOrBlank(),
        )
        syncStateWithSaved(
            saved = saved,
            nextScreen = JobCardWorkflowScreen.JOBS_LIST,
            banner = if (autoSync && !accessToken.isNullOrBlank()) {
                "Job ${saved.jobCardNo} completed — syncing to backend & ERPNext…"
            } else {
                "Job ${saved.jobCardNo} completed — saved locally, pending sync."
            },
        )
        if (autoSync && !accessToken.isNullOrBlank()) {
            flushOfflineQueueAsync(accessToken = accessToken, deviceId = deviceId)
        }
    }

    fun submitPendingClientSignOff(
        accessToken: String? = null,
        deviceId: String? = null,
        autoSync: Boolean = false,
    ) {
        val job = _uiState.value.activeJob ?: return
        if (job.technicianSignoff == null) {
            _uiState.update {
                it.copy(errorMessage = "Technician signature is required before marking Pending Client Sign-Off.")
            }
            return
        }
        val pending = JobCardStateMachine.transition(job, JobCardStatus.PENDING_CLIENT_SIGN_OFF).copy(
            deviceTimestampIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            monotonicElapsedMs = clock.monotonicElapsedMs(),
            idempotencyKey = "${job.id}-pending-signoff-${UUID.randomUUID().toString().take(8)}",
        )
        val saved = repository.saveAndQueueForSync(
            jobCard = pending,
            accessToken = accessToken,
            deviceId = deviceId,
            isOfflineQueued = accessToken.isNullOrBlank(),
        )
        syncStateWithSaved(
            saved = saved,
            nextScreen = JobCardWorkflowScreen.JOBS_LIST,
            banner = if (autoSync && !accessToken.isNullOrBlank()) {
                "Job ${saved.jobCardNo} marked Pending Client Sign-Off — syncing to backend…"
            } else {
                "Job ${saved.jobCardNo} saved as Pending Client Sign-Off — pending sync."
            },
        )
        if (autoSync && !accessToken.isNullOrBlank()) {
            flushOfflineQueueAsync(accessToken = accessToken, deviceId = deviceId)
        }
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun close() {
        stopRealtimeSync()
        ioScope.cancel()
    }

    /**
     * Connects a live WebSocket stream to `/ws/realtime` so dashboard dispatches,
     * checklist updates, and billing rules apply immediately to Room and UI state.
     */
    fun startRealtimeSync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
    ) {
        stopRealtimeSync()
        val client = OkHttpRealtimeJobSyncClient(baseUrl = baseUrl)
        realtimeClient = client
        client.connectWebSocket(
            sinceSeq = _uiState.value.lastRealtimeSeq,
            accessToken = accessToken,
            deviceId = deviceId,
            onEvent = { event -> applyRealtimeEvent(event) },
        )
    }

    fun stopRealtimeSync() {
        realtimeClient?.disconnect()
        realtimeClient = null
    }

    fun pullRealtimeEventsAsync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
    ) {
        ioScope.launch {
            val client = OkHttpRealtimeJobSyncClient(baseUrl = baseUrl)
            val events = client.pullMissedEvents(
                sinceSeq = _uiState.value.lastRealtimeSeq,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            events.forEach { applyRealtimeEvent(it) }
        }
    }

    fun clearSessionCache() {
        stopRealtimeSync()
        repository.clearSyncedJobs()
        val remaining = repository.listJobCards()
        _uiState.update { state ->
            state.copy(
                allJobs = remaining,
                filteredJobs = applyFilters(remaining, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                selectedJobId = null,
                currentScreen = JobCardWorkflowScreen.JOBS_LIST,
                liveTechnicians = emptyList(),
                liveAssets = emptyList(),
                lastRealtimeSeq = 0L,
                bannerMessage = null,
                errorMessage = null,
            )
        }
    }

    /**
     * Pulls all assigned live Job Cards from `GET /job-cards`, live technicians from
     * `GET /api/ops/technicians`, live assets from `GET /api/ops/assets`, and replays
     * any missed realtime events from `GET /api/realtime/events`.
     */
    fun syncFromBackendAsync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
    ) {
        ioScope.launch {
            val client = OkHttpRealtimeJobSyncClient(baseUrl = baseUrl)
            val jobsResult = client.fetchAssignedJobCards(accessToken = accessToken, deviceId = deviceId)
            val techsResult = client.fetchTechnicians(accessToken = accessToken, deviceId = deviceId)
            val assetsResult = client.fetchCommissionedAssets(accessToken = accessToken, deviceId = deviceId)
            val events = client.pullMissedEvents(
                sinceSeq = _uiState.value.lastRealtimeSeq,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            var syncedRemoteCount = 0
            var fetchError: String? = null
            jobsResult.onSuccess { remoteJobs ->
                syncedRemoteCount = repository.replaceSyncedJobsFromBackend(remoteJobs)
            }.onFailure { err ->
                fetchError = err.message
            }
            val liveTechs = techsResult.getOrNull()
            val liveAssets = assetsResult.getOrNull()
            events.forEach { applyRealtimeEvent(it) }

            val all = repository.listJobCards()
            _uiState.update { state ->
                state.copy(
                    allJobs = all,
                    filteredJobs = applyFilters(all, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                    selectedJobId = state.selectedJobId?.takeIf { sel -> all.any { it.id == sel } },
                    pendingSyncCount = repository.pendingMutationCount(),
                    liveTechnicians = liveTechs ?: state.liveTechnicians,
                    liveAssets = liveAssets ?: state.liveAssets,
                    bannerMessage = when {
                        fetchError != null -> state.bannerMessage
                        syncedRemoteCount > 0 -> "Synced $syncedRemoteCount live Job Card(s) from $baseUrl."
                        else -> "Synced with $baseUrl (0 live Job Cards assigned yet)."
                    },
                    errorMessage = fetchError?.let { "Job sync warning: $it" } ?: state.errorMessage,
                )
            }
        }
    }

    /**
     * Applies a realtime event pushed by the backend (or replayed on reconnect) directly
     * into Room via [RealtimeJobEventApplier] and updates the active Compose state.
     */
    fun applyRealtimeEvent(event: RealtimeSyncEvent): RealtimeApplyResult {
        val result = realtimeEventApplier.apply(event)
        val jobs = repository.listJobCards()
        val banner = when (event.eventType) {
            RealtimeJobEventType.JOB_CARD_CREATED -> result.updatedJobCard?.let {
                "Dispatched ${it.jobCardNo} (${it.channelHandle}) live from Dashboard."
            }
            RealtimeJobEventType.JOB_CARD_ASSIGNED -> result.updatedJobCard?.let {
                "Updated assignment for ${it.jobCardNo} (${it.assignedTechnicians.joinToString()})."
            }
            RealtimeJobEventType.CHECKLIST_UPDATED -> result.updatedJobCard?.let {
                "Dashboard updated checklists for ${it.jobCardNo}."
            }
            RealtimeJobEventType.BILLING_RULES_UPDATED -> result.updatedJobCard?.let {
                "Dashboard updated KES billing rules for ${it.jobCardNo}."
            }
            RealtimeJobEventType.CHANNEL_MESSAGE_CREATED -> null
        }
        _uiState.update { state ->
            state.copy(
                allJobs = jobs,
                filteredJobs = applyFilters(jobs, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                pendingSyncCount = repository.pendingMutationCount(),
                lastRealtimeSeq = maxOf(state.lastRealtimeSeq, event.eventSeq),
                bannerMessage = banner ?: state.bannerMessage,
            )
        }
        return result
    }

    fun flushOfflineQueueAsync(accessToken: String? = null, deviceId: String? = null) {
        _uiState.update { it.copy(bannerMessage = "Syncing Job Cards with server…") }
        ioScope.launch {
            flushOfflineQueueNow(accessToken = accessToken, deviceId = deviceId)
        }
    }

    fun flushOfflineQueueNow(accessToken: String? = null, deviceId: String? = null): JobCardSyncOutcome {
        val outcome = repository.flushPendingMutations(accessToken = accessToken, deviceId = deviceId)
        reloadFromStore()
        _uiState.update {
            it.copy(
                bannerMessage = if (outcome.failedCount == 0 && outcome.syncedCount > 0) {
                    "Synced ${outcome.syncedCount} Job Card(s) with Purveyor backend."
                } else if (outcome.syncedCount == 0 && outcome.failedCount == 0) {
                    "All Job Cards are up to date."
                } else {
                    "Offline fallback: ${outcome.failedCount} Job Card(s) saved locally and will retry (${outcome.lastError.orEmpty()})"
                },
            )
        }
        return outcome
    }

    /**
     * Saves a replacement [JobCard] prepared from an Admin Filter-Change Prompt and opens it immediately.
     */
    fun openPreparedReplacementJobCard(jobCard: JobCard) {
        persistAndRefresh(
            updated = jobCard,
            nextScreen = JobCardWorkflowScreen.JOB_ACCEPTANCE,
            banner = "Replacement Job Card ${jobCard.jobCardNo} prepared for ${jobCard.assetName}.",
        )
    }

    fun clearMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    private fun ensureTimerController(job: JobCard): ActiveTimerController {
        val existing = activeTimerController
        if (existing != null) return existing
        val created = ActiveTimerController(
            jobCardId = job.id,
            jobCardNo = job.jobCardNo,
            clock = clock,
            persistence = repository.localStore,
            notifier = timerNotifier,
        )
        activeTimerController = created
        return created
    }

    private fun persistAndRefresh(
        updated: JobCard,
        nextScreen: JobCardWorkflowScreen? = null,
        banner: String? = null,
    ) {
        val saved = repository.saveLocal(updated)
        syncStateWithSaved(saved, nextScreen, banner)
    }

    private fun syncStateWithSaved(
        saved: JobCard,
        nextScreen: JobCardWorkflowScreen? = null,
        banner: String? = null,
    ) {
        val all = repository.listJobCards()
        _uiState.update { state ->
            state.copy(
                allJobs = all,
                filteredJobs = applyFilters(all, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                selectedJobId = if (nextScreen == JobCardWorkflowScreen.JOBS_LIST) null else saved.id,
                currentScreen = nextScreen ?: state.currentScreen,
                pendingSyncCount = repository.pendingMutationCount(),
                bannerMessage = banner ?: state.bannerMessage,
                errorMessage = null,
            )
        }
    }

    private fun screenForStatus(status: JobCardStatus): JobCardWorkflowScreen = when (status) {
        JobCardStatus.ASSIGNED -> JobCardWorkflowScreen.JOB_ACCEPTANCE
        JobCardStatus.ACCEPTED, JobCardStatus.EN_ROUTE, JobCardStatus.ARRIVED -> JobCardWorkflowScreen.TRAVEL_MILESTONES
        JobCardStatus.PRE_CHECKLIST -> JobCardWorkflowScreen.PRE_SITE_CHECKLIST
        JobCardStatus.IN_PROGRESS -> JobCardWorkflowScreen.ACTIVE_WORK
        JobCardStatus.POST_CHECKLIST -> JobCardWorkflowScreen.POST_SITE_CHECKLIST
        JobCardStatus.SIGN_OFF, JobCardStatus.PENDING_CLIENT_SIGN_OFF, JobCardStatus.COMPLETED ->
            JobCardWorkflowScreen.SIGN_OFF_AND_BILLING
    }

    private fun applyFilters(
        jobs: List<JobCard>,
        query: String,
        statusFilter: String,
        systemTypeFilter: String,
    ): List<JobCard> {
        val q = query.trim().lowercase()
        return jobs.filter { job ->
            val matchesQuery = q.isEmpty() ||
                job.jobCardNo.lowercase().contains(q) ||
                job.clientName.lowercase().contains(q) ||
                job.siteName.lowercase().contains(q) ||
                job.assetName.lowercase().contains(q) ||
                job.assetId.lowercase().contains(q) ||
                job.systemType.lowercase().contains(q)

            val matchesStatus = when (statusFilter) {
                "ALL" -> true
                "ASSIGNED" -> job.status == JobCardStatus.ASSIGNED
                "ACTIVE" -> job.status in setOf(
                    JobCardStatus.ACCEPTED,
                    JobCardStatus.EN_ROUTE,
                    JobCardStatus.ARRIVED,
                    JobCardStatus.PRE_CHECKLIST,
                    JobCardStatus.IN_PROGRESS,
                    JobCardStatus.POST_CHECKLIST,
                    JobCardStatus.SIGN_OFF,
                )
                "PENDING_SIGN_OFF" -> job.status == JobCardStatus.PENDING_CLIENT_SIGN_OFF
                "COMPLETED" -> job.status == JobCardStatus.COMPLETED
                else -> true
            }

            val matchesSystem = systemTypeFilter == "ALL" ||
                job.systemType.equals(systemTypeFilter, ignoreCase = true)

            matchesQuery && matchesStatus && matchesSystem
        }
    }
}
