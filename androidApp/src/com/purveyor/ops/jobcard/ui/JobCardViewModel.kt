package com.purveyor.ops.jobcard.ui

import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.JobCardSyncOutcome
import com.purveyor.ops.jobcard.data.LiveCommissionedAsset
import com.purveyor.ops.jobcard.data.LiveTechnicianDirectoryEntry
import com.purveyor.ops.jobcard.data.OkHttpRealtimeJobSyncClient
import com.purveyor.ops.jobcard.data.PartOrderActionResult
import com.purveyor.ops.jobcard.data.PartOrderRepository
import com.purveyor.ops.jobcard.data.RealtimeApplyResult
import com.purveyor.ops.jobcard.data.RealtimeJobEventApplier
import com.purveyor.ops.jobcard.data.RealtimeJobEventType
import com.purveyor.ops.jobcard.data.RealtimeSyncEvent
import com.purveyor.ops.jobcard.data.TravelExpenseRepository
import com.purveyor.ops.jobcard.data.WorkDoneActionOutcome
import com.purveyor.ops.jobcard.data.WorkDoneRepository
import com.purveyor.ops.jobcard.domain.ActiveTimerController
import com.purveyor.ops.jobcard.domain.AdditionalPartDeliveryTimer
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.ClientSignoff
import com.purveyor.ops.jobcard.domain.CostBreakdown
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.DeliveryPricingMode
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.JobWorkDoneItem
import com.purveyor.ops.jobcard.domain.NoOpTimerNotifier
import com.purveyor.ops.jobcard.domain.OngoingTimerNotifier
import com.purveyor.ops.jobcard.domain.PartOrderEvaluator
import com.purveyor.ops.jobcard.domain.PartOrderSummarySnapshot
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.ReceiptCategory
import com.purveyor.ops.jobcard.domain.StartWorkGateStatus
import com.purveyor.ops.jobcard.domain.TechnicianSignoff
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TransportRangeStatus
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import com.purveyor.ops.jobcard.domain.TravelMilestone
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.TravelSession
import com.purveyor.ops.jobcard.domain.WorkDoneEvaluator
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.jobcard.domain.WorkDoneJsonMapper
import com.purveyor.ops.jobcard.domain.WorkDoneSummarySnapshot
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
    val screenBackStack: List<JobCardWorkflowScreen> = emptyList(),
    val showDataSheet: Boolean = false,
    val liveTimerSnapshot: TimerSnapshot? = null,
    val liveAdjustmentReason: String? = null,
    val clientPrivacyMode: Boolean = false,
    val pendingSyncCount: Int = 0,
    val pendingTravelSyncCount: Int = 0,
    val pendingPartOrderSyncCount: Int = 0,
    val pendingWorkDoneSyncCount: Int = 0,
    val activeTravelSession: TravelSession? = null,
    val liveTravelElapsedMs: Long = 0L,
    val preDeparturePartsLocked: Boolean = false,
    val partOrderItems: List<JobPartOrderItem> = emptyList(),
    val deliveryTimers: List<AdditionalPartDeliveryTimer> = emptyList(),
    val liveDeliveryElapsedByTimerId: Map<String, Long> = emptyMap(),
    val preDepartureWorkDoneLocked: Boolean = false,
    val workDoneOrders: List<JobWorkDoneItem> = emptyList(),
    val lastRealtimeSeq: Long = 0L,
    val liveTechnicians: List<LiveTechnicianDirectoryEntry> = emptyList(),
    val liveAssets: List<LiveCommissionedAsset> = emptyList(),
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
) {
    val startWorkGate: StartWorkGateStatus
        get() = TravelExpenseEvaluator.evaluateStartWorkGate(
            session = activeTravelSession ?: activeJob?.travelSession,
            siteGeofenceRadiusM = activeJob?.geofenceRadiusM ?: 200.0,
        )

    val totalPendingSyncCount: Int
        get() = pendingSyncCount + pendingTravelSyncCount + pendingPartOrderSyncCount + pendingWorkDoneSyncCount

    val canNavigateBack: Boolean
        get() = showDataSheet || clientPrivacyMode || currentScreen != JobCardWorkflowScreen.JOBS_LIST

    val hasRunningDeliveryTimer: Boolean
        get() = deliveryTimers.any { it.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE }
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
                partOrderItems = partOrderItems,
                deliveryTimers = deliveryTimers,
                workDoneOrders = workDoneOrders,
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
    private val travelRepository: TravelExpenseRepository = TravelExpenseRepository(),
    private val partOrderRepository: PartOrderRepository = PartOrderRepository(
        clock = object : com.purveyor.ops.time.ClockSource {
            override fun wallClockEpochMs(): Long = clock.estimatedServerEpochMs()
            override fun elapsedRealtimeMs(): Long = clock.monotonicElapsedMs()
        },
    ),
    private val workDoneRepository: WorkDoneRepository = WorkDoneRepository(
        clock = object : com.purveyor.ops.time.ClockSource {
            override fun wallClockEpochMs(): Long = clock.estimatedServerEpochMs()
            override fun elapsedRealtimeMs(): Long = clock.monotonicElapsedMs()
        },
    ),
    private val currentTechnicianId: () -> String = { "tech-01" },
    private val currentTechnicianName: () -> String = { "Field Technician" },
    private val onChatFeedMutated: () -> Unit = {},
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
            val selJob = state.selectedJobId?.let { id -> jobs.firstOrNull { it.id == id } }
            val session = selJob?.let { resolveTravelSession(it) }
            val partSummary = selJob?.let { resolvePartOrderSummary(it) } ?: PartOrderSummarySnapshot()
            val workDoneSummary = selJob?.let { resolveWorkDoneSummary(it) }
            state.copy(
                allJobs = jobs,
                filteredJobs = applyFilters(jobs, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                pendingSyncCount = repository.pendingMutationCount(),
                pendingTravelSyncCount = travelRepository.pendingActionCount(),
                pendingPartOrderSyncCount = partOrderRepository.pendingSyncCount(),
                pendingWorkDoneSyncCount = workDoneRepository.pendingSyncCount(),
                activeTravelSession = session,
                liveTravelElapsedMs = TravelExpenseEvaluator.computeLiveTravelDurationMs(
                    session = session,
                    currentMonotonicMs = clock.monotonicElapsedMs(),
                ),
                preDeparturePartsLocked = partSummary.preDepartureLocked,
                partOrderItems = partSummary.items,
                deliveryTimers = partSummary.deliveryTimers,
                liveDeliveryElapsedByTimerId = computeLiveDeliveryMap(partSummary.deliveryTimers),
                preDepartureWorkDoneLocked = workDoneSummary?.preDepartureWorkDoneLocked ?: false,
                workDoneOrders = workDoneSummary?.items.orEmpty(),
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
        val session = resolveTravelSession(job)
        val partSummary = resolvePartOrderSummary(job)
        val workDoneSummary = resolveWorkDoneSummary(job)
        _uiState.update {
            it.copy(
                selectedJobId = job.id,
                currentScreen = targetScreen,
                screenBackStack = if (targetScreen == JobCardWorkflowScreen.JOBS_LIST) {
                    emptyList()
                } else {
                    listOf(JobCardWorkflowScreen.JOBS_LIST)
                },
                showDataSheet = false,
                liveTimerSnapshot = activeTimerController?.currentSnapshot(),
                liveAdjustmentReason = activeTimerController?.currentAdjustmentReason(),
                activeTravelSession = session,
                liveTravelElapsedMs = TravelExpenseEvaluator.computeLiveTravelDurationMs(
                    session = session,
                    currentMonotonicMs = clock.monotonicElapsedMs(),
                ),
                preDeparturePartsLocked = partSummary.preDepartureLocked,
                partOrderItems = partSummary.items,
                deliveryTimers = partSummary.deliveryTimers,
                liveDeliveryElapsedByTimerId = computeLiveDeliveryMap(partSummary.deliveryTimers),
                preDepartureWorkDoneLocked = workDoneSummary.preDepartureWorkDoneLocked,
                workDoneOrders = workDoneSummary.items,
                pendingTravelSyncCount = travelRepository.pendingActionCount(),
                pendingPartOrderSyncCount = partOrderRepository.pendingSyncCount(),
                pendingWorkDoneSyncCount = workDoneRepository.pendingSyncCount(),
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
                screenBackStack = emptyList(),
                showDataSheet = false,
                clientPrivacyMode = false,
                errorMessage = null,
            )
        }
    }

    fun navigateToStep(screen: JobCardWorkflowScreen) {
        _uiState.update { state ->
            state.copy(
                currentScreen = screen,
                screenBackStack = pushScreen(state.currentScreen, state.screenBackStack, screen),
                errorMessage = null,
            )
        }
    }

    /**
     * Handles native Android Back navigation inside the Job Card workflow.
     * Closes open data sheets or client privacy mode first, then pops the
     * previous workflow screen, returning `false` only when already at [JobCardWorkflowScreen.JOBS_LIST].
     */
    fun navigateBack(): Boolean {
        val state = _uiState.value
        if (state.showDataSheet) {
            _uiState.update { it.copy(showDataSheet = false) }
            return true
        }
        if (state.clientPrivacyMode) {
            _uiState.update { it.copy(clientPrivacyMode = false) }
            return true
        }
        if (state.currentScreen == JobCardWorkflowScreen.JOBS_LIST) {
            return false
        }
        val previous = state.screenBackStack.lastOrNull() ?: JobCardWorkflowScreen.JOBS_LIST
        val nextStack = if (previous == JobCardWorkflowScreen.JOBS_LIST) {
            emptyList()
        } else {
            state.screenBackStack.dropLast(1)
        }
        _uiState.update {
            it.copy(
                currentScreen = previous,
                screenBackStack = nextStack,
                showDataSheet = false,
                clientPrivacyMode = false,
                errorMessage = null,
            )
        }
        return true
    }

    fun toggleDataSheet(show: Boolean) {
        _uiState.update { it.copy(showDataSheet = show) }
    }

    // ---- Step 2: Job Acceptance ----
    fun acceptJob(technicianId: String, deviceId: String) {
        val job = _uiState.value.activeJob ?: return
        if (job.status != JobCardStatus.ASSIGNED) {
            _uiState.update { state ->
                state.copy(
                    currentScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES,
                    screenBackStack = pushScreen(
                        state.currentScreen,
                        state.screenBackStack,
                        JobCardWorkflowScreen.TRAVEL_MILESTONES,
                    ),
                )
            }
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

    // ---- Step 3: Departure/Arrival Timer, Receipts List & Site Geolocation Gate ----
    fun departForSite(
        note: String = "",
        fixOverride: GeoFix? = null,
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession? {
        val job = _uiState.value.activeJob ?: return null
        val fix = fixOverride ?: locationProvider()
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val session = travelRepository.departForSite(
            jobCard = job,
            technicianId = currentTechnicianId(),
            technicianName = currentTechnicianName(),
            fix = fix,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            note = note,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        val milestone = TravelMilestone(
            id = "ms-dep-${UUID.randomUUID().toString().take(8)}",
            type = TravelMilestoneType.DEPARTED,
            label = note.ifBlank { "Departed for Site" },
            lat = fix.lat,
            lng = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            isMockLocation = fix.isFromMockProvider,
            recordedAtIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
        )
        var updated = job.copy(
            travelMilestones = job.travelMilestones + milestone,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            travelSession = session,
        )
        if (updated.status == JobCardStatus.ACCEPTED) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.EN_ROUTE)
        }
        persistAndRefresh(
            updated = updated,
            nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES,
            banner = "Departure timer started & posted TRAVEL_DEPARTED card to ${updated.channelHandle}.",
        )
        onChatFeedMutated()
        return session
    }

    fun markArrivedAndSyncGeo(
        fixOverride: GeoFix? = null,
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession? {
        val job = _uiState.value.activeJob ?: return null
        val fix = fixOverride ?: locationProvider()
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val session = travelRepository.markArrivedAndSyncGeo(
            jobCard = job,
            technicianId = currentTechnicianId(),
            technicianName = currentTechnicianName(),
            fix = fix,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        val milestone = TravelMilestone(
            id = "ms-arr-${UUID.randomUUID().toString().take(8)}",
            type = TravelMilestoneType.SITE_ARRIVAL,
            label = if (session.workStartUnlocked) "Arrived at Site (Geo Matched)" else "Arrival Sync Attempt (${session.geoSyncStatus.displayLabel})",
            lat = fix.lat,
            lng = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            isMockLocation = fix.isFromMockProvider,
            recordedAtIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
        )
        var updated = job.copy(
            travelMilestones = job.travelMilestones + milestone,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            travelSession = session,
        )
        if (session.workStartUnlocked) {
            if (updated.status == JobCardStatus.ACCEPTED || updated.status == JobCardStatus.EN_ROUTE) {
                updated = JobCardStateMachine.transition(updated, JobCardStatus.ARRIVED)
            }
            val dur = TravelExpenseEvaluator.formatDurationHms(session.travelDurationMs)
            persistAndRefresh(
                updated = updated,
                nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES,
                banner = "Site Geo Sync: Matched ✓ (Travel $dur). Start Work unlocked & posted to ${updated.channelHandle}.",
            )
            onChatFeedMutated()
        } else {
            val gate = TravelExpenseEvaluator.evaluateStartWorkGate(session, updated.geofenceRadiusM)
            persistAndRefresh(updated = updated, nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES)
            _uiState.update {
                it.copy(
                    errorMessage = gate.blockingReason ?: "Geolocation did not match target site geofence.",
                )
            }
        }
        return session
    }

    fun requestSupervisorGeoOverride(
        reason: String,
        approvedBy: String = "Supervisor / Admin",
        fixOverride: GeoFix? = null,
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession? {
        val job = _uiState.value.activeJob ?: return null
        if (reason.trim().length < 5) {
            _uiState.update {
                it.copy(errorMessage = "Provide a documented reason (at least 5 characters) for supervisor geo-override.")
            }
            return null
        }
        val fix = fixOverride ?: locationProvider()
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val session = travelRepository.applySupervisorGeoOverride(
            jobCard = job,
            technicianId = currentTechnicianId(),
            technicianName = currentTechnicianName(),
            reason = reason,
            approvedBy = approvedBy,
            fix = fix,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        var updated = job.copy(
            travelSession = session,
            deviceTimestampIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
        )
        if (updated.status == JobCardStatus.ACCEPTED || updated.status == JobCardStatus.EN_ROUTE) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.ARRIVED)
        }
        persistAndRefresh(
            updated = updated,
            nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES,
            banner = "Supervisor geo-override logged (${session.geoOverrideBy}). Start Work unlocked.",
        )
        onChatFeedMutated()
        return session
    }

    fun addOrUpdateTransportReceipt(
        amount: Double,
        category: ReceiptCategory,
        note: String = "",
        localPhotoUri: String? = null,
        compressedPhotoUri: String? = null,
        receiptIdOverride: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession? {
        val job = _uiState.value.activeJob ?: return null
        if (amount <= 0.0 || amount.isNaN()) {
            _uiState.update { it.copy(errorMessage = "Receipt amount must be greater than 0 KES.") }
            return null
        }
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val session = travelRepository.addOrUpdateReceipt(
            jobCard = job,
            technicianId = currentTechnicianId(),
            technicianName = currentTechnicianName(),
            amount = amount,
            categoryLabel = category,
            note = note,
            localPhotoUri = localPhotoUri,
            compressedPhotoUri = compressedPhotoUri,
            capturedAtDeviceIsoUtc = nowIso,
            receiptIdOverride = receiptIdOverride,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        val updated = job.copy(
            travelSession = session,
            billingConfig = job.billingConfig.copy(actualReceiptCost = session.totalReceiptsAmount),
        )
        val rangeHint = when (session.transportRangeStatus) {
            TransportRangeStatus.ABOVE_MAX_FLAGGED -> "⚠ Above approved max (flagged)"
            TransportRangeStatus.BELOW_MIN -> "Below approved min"
            TransportRangeStatus.WITHIN_RANGE -> "Within approved range ✓"
        }
        persistAndRefresh(
            updated = updated,
            banner = "Saved receipt (${category.label} KES ${"%.2f".format(amount)}). Total: KES ${"%.2f".format(session.totalReceiptsAmount)} • $rangeHint",
        )
        onChatFeedMutated()
        return session
    }

    fun removeTransportReceipt(
        receiptId: String,
        accessToken: String? = null,
        deviceId: String? = null,
    ) {
        val job = _uiState.value.activeJob ?: return
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val session = travelRepository.removeReceipt(
            jobCard = job,
            receiptId = receiptId,
            occurredAtIsoUtc = nowIso,
            accessToken = accessToken,
            deviceId = deviceId,
        ) ?: return
        val updated = job.copy(
            travelSession = session,
            billingConfig = job.billingConfig.copy(actualReceiptCost = session.totalReceiptsAmount),
        )
        persistAndRefresh(
            updated = updated,
            banner = "Removed receipt. Total receipts: KES ${"%.2f".format(session.totalReceiptsAmount)}.",
        )
        onChatFeedMutated()
    }

    fun refreshLiveTravelTick() {
        val session = _uiState.value.activeTravelSession ?: return
        _uiState.update {
            it.copy(
                liveTravelElapsedMs = TravelExpenseEvaluator.computeLiveTravelDurationMs(
                    session = session,
                    currentMonotonicMs = clock.monotonicElapsedMs(),
                ),
            )
        }
    }

    fun logTravelMilestone(
        type: TravelMilestoneType,
        label: String,
        transportCost: Double = 0.0,
        receiptNote: String = "",
        receiptPhotoUri: String? = null,
    ) {
        val job = _uiState.value.activeJob ?: return
        when (type) {
            TravelMilestoneType.DEPARTED -> {
                departForSite(note = label)
                if (transportCost > 0.0) {
                    addOrUpdateTransportReceipt(
                        amount = transportCost,
                        category = ReceiptCategory.OTHER,
                        note = receiptNote.ifBlank { label },
                        localPhotoUri = receiptPhotoUri,
                    )
                }
                return
            }
            TravelMilestoneType.SITE_ARRIVAL -> {
                if (transportCost > 0.0) {
                    addOrUpdateTransportReceipt(
                        amount = transportCost,
                        category = ReceiptCategory.OTHER,
                        note = receiptNote.ifBlank { label },
                        localPhotoUri = receiptPhotoUri,
                    )
                }
                val session = markArrivedAndSyncGeo()
                if (session?.workStartUnlocked == true) {
                    proceedToPreChecklist()
                }
                return
            }
            else -> {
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
                val updated = job.copy(
                    travelMilestones = job.travelMilestones + milestone,
                    deviceTimestampIsoUtc = nowIso,
                    monotonicElapsedMs = monoMs,
                )
                persistAndRefresh(updated, nextScreen = JobCardWorkflowScreen.TRAVEL_MILESTONES, banner = "Logged ${type.label} milestone.")
                if (transportCost > 0.0) {
                    addOrUpdateTransportReceipt(
                        amount = transportCost,
                        category = ReceiptCategory.OTHER,
                        note = receiptNote.ifBlank { label },
                        localPhotoUri = receiptPhotoUri,
                    )
                }
            }
        }
    }

    fun proceedToPreChecklist() {
        val job = _uiState.value.activeJob ?: return
        val session = resolveTravelSession(job)
        val gate = TravelExpenseEvaluator.evaluateStartWorkGate(session, job.geofenceRadiusM)
        if (!gate.workStartUnlocked) {
            _uiState.update {
                it.copy(
                    errorMessage = gate.blockingReason
                        ?: "Complete departure & site geolocation sync before starting on-site work.",
                )
            }
            return
        }
        var updated = job.copy(travelSession = session)
        if (updated.status == JobCardStatus.ACCEPTED || updated.status == JobCardStatus.EN_ROUTE) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.ARRIVED)
        }
        if (updated.status == JobCardStatus.ARRIVED) {
            updated = JobCardStateMachine.transition(updated, JobCardStatus.PRE_CHECKLIST)
        }
        persistAndRefresh(updated, nextScreen = JobCardWorkflowScreen.PRE_SITE_CHECKLIST)
    }

    // ---- Step 4: Pre-Site Checklist & Start-Work Gate ----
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

    fun transitionToInProgress(
        accessToken: String? = null,
        deviceId: String? = null,
    ): Boolean {
        val job = _uiState.value.activeJob ?: return false
        val session = resolveTravelSession(job)
        val gate = TravelExpenseEvaluator.evaluateStartWorkGate(session, job.geofenceRadiusM)
        if (!gate.workStartUnlocked) {
            _uiState.update {
                it.copy(
                    errorMessage = gate.blockingReason
                        ?: "Start-Work Gate blocked: confirm arrival and site geolocation match first.",
                )
            }
            return false
        }
        if (!JobCardStateMachine.canApprovePreChecklist(job.preChecklist)) {
            _uiState.update {
                it.copy(errorMessage = "Complete all required Pre-Site Checklist items before starting work.")
            }
            return false
        }
        val lockResult = partOrderRepository.confirmPreSiteChecklistAndLock(
            jobCard = job,
            confirmedByName = currentTechnicianName(),
        )
        val workDoneLockResult = workDoneRepository.confirmPreSiteChecklistAndLock(
            jobCard = job,
            confirmedByName = currentTechnicianName(),
        )
        val transitioned = JobCardStateMachine.transitionToInProgress(job, session).copy(
            preDeparturePartsLocked = lockResult.summary.preDepartureLocked,
            partOrderItems = lockResult.summary.items,
            deliveryTimers = lockResult.summary.deliveryTimers,
            preDepartureWorkDoneLocked = workDoneLockResult.summary?.preDepartureWorkDoneLocked ?: true,
            workDoneOrders = workDoneLockResult.summary?.items.orEmpty(),
        )
        travelRepository.queueStartWorkTransition(
            jobCard = transitioned,
            deviceTimestampIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            monotonicElapsedMs = clock.monotonicElapsedMs(),
            accessToken = accessToken,
            deviceId = deviceId,
        )
        ensureTimerController(transitioned)
        persistAndRefresh(
            updated = transitioned,
            nextScreen = JobCardWorkflowScreen.ACTIVE_WORK,
            banner = "Start-Work Gate passed (${gate.geoBadge}). Baseline parts & Work Done LOCKED_READ_ONLY; active timer ready.",
        )
        onChatFeedMutated()
        return true
    }

    fun approvePreChecklist() {
        transitionToInProgress()
    }

    // ---- Locked Pre-Departure Part Order & Site-Gated Delivery Timer ----
    fun stageBaselinePart(
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String = "Nos",
        erpUnitPrice: Double,
        dashboardUnitPrice: Double = erpUnitPrice,
        isBillable: Boolean = true,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.stageBaselinePart(
            jobCard = job,
            erpnextItemCode = erpnextItemCode,
            itemName = itemName,
            qty = qty,
            uom = uom,
            erpUnitPrice = erpUnitPrice,
            dashboardUnitPrice = dashboardUnitPrice,
            isBillable = isBillable,
            coverageType = coverageType,
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Staged pre-departure part '${itemName.trim()}' (editable until Pre-Site Checklist lock).",
        )
        return res
    }

    fun updatePartOrderItem(
        partOrderLineId: String,
        newQty: Double? = null,
        newDashboardUnitPrice: Double? = null,
        newCoverageType: CoverageReason? = null,
        newIsBillable: Boolean? = null,
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.updatePartOrderItem(
            jobCard = job,
            partOrderLineId = partOrderLineId,
            newQty = newQty,
            newDashboardUnitPrice = newDashboardUnitPrice,
            newCoverageType = newCoverageType,
            newIsBillable = newIsBillable,
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Updated draft part line.",
        )
        return res
    }

    fun deletePartOrderItem(partOrderLineId: String): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.deletePartOrderItem(jobCard = job, partOrderLineId = partOrderLineId)
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Removed draft part line.",
        )
        return res
    }

    fun confirmPreSiteChecklistAndLockParts(): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.confirmPreSiteChecklistAndLock(
            jobCard = job,
            confirmedByName = currentTechnicianName(),
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Pre-departure part order LOCKED_READ_ONLY & posted PART_ORDER_LOCKED to ${job.channelHandle}.",
        )
        if (res.success) onChatFeedMutated()
        return res
    }

    fun requestAdditionalPart(
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String = "Nos",
        erpUnitPrice: Double,
        dashboardUnitPrice: Double = erpUnitPrice,
        isBillable: Boolean = true,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        photoAttachmentId: String? = null,
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.requestAdditionalPart(
            jobCard = job,
            erpnextItemCode = erpnextItemCode,
            itemName = itemName,
            qty = qty,
            uom = uom,
            erpUnitPrice = erpUnitPrice,
            dashboardUnitPrice = dashboardUnitPrice,
            isBillable = isBillable,
            coverageType = coverageType,
            photoAttachmentId = photoAttachmentId,
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Submitted Additional Part Order '${itemName.trim()}' (PENDING_APPROVAL).",
        )
        return res
    }

    fun approveAdditionalPart(
        partOrderLineId: String,
        approvedById: String = "inventory-manager",
        approvedByName: String = "Inventory Manager",
        deliveryPricingMode: DeliveryPricingMode = DeliveryPricingMode.PER_HOUR,
        deliveryRate: Double = 1500.0,
        deliveryBaseFee: Double = 0.0,
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.approveAdditionalPart(
            jobCard = job,
            partOrderLineId = partOrderLineId,
            approvedById = approvedById,
            approvedByName = approvedByName,
            deliveryPricingMode = deliveryPricingMode,
            deliveryRate = deliveryRate,
            deliveryBaseFee = deliveryBaseFee,
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Approved additional part & started site-gated Delivery Timer (RUNNING_TO_SITE).",
        )
        if (res.success) onChatFeedMutated()
        return res
    }

    fun rejectAdditionalPart(
        partOrderLineId: String,
        rejectionReason: String,
        rejectedById: String = "inventory-manager",
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val res = partOrderRepository.rejectAdditionalPart(
            jobCard = job,
            partOrderLineId = partOrderLineId,
            rejectionReason = rejectionReason,
            rejectedById = rejectedById,
        )
        applyPartOrderActionResult(
            job = job,
            result = res,
            successBanner = "Rejected additional part request.",
        )
        return res
    }

    fun stopDeliveryTimerOnSiteArrival(
        deliveryTimerId: String,
        receivedByName: String,
        receivedByRoleOrId: String = currentTechnicianId(),
        fixOverride: GeoFix? = null,
        adminGeoOverride: Boolean = false,
        geoOverrideReason: String? = null,
        geoOverrideBy: String? = null,
    ): PartOrderActionResult? {
        val job = _uiState.value.activeJob ?: return null
        val fix = fixOverride ?: locationProvider()
        val res = partOrderRepository.stopDeliveryTimerOnSiteArrival(
            jobCard = job,
            deliveryTimerId = deliveryTimerId,
            fix = fix,
            receivedByName = receivedByName,
            receivedByRoleOrId = receivedByRoleOrId,
            adminGeoOverride = adminGeoOverride,
            geoOverrideReason = geoOverrideReason,
            geoOverrideBy = geoOverrideBy,
        )
        val stopped = res.deliveryTimer
        val banner = if (res.success && stopped != null) {
            val dur = TravelExpenseEvaluator.formatDurationHms(stopped.elapsedDeliveryMs)
            "Part arrived at site ($dur) • Delivery verified and synced to Dashboard."
        } else {
            null
        }
        applyPartOrderActionResult(job = job, result = res, successBanner = banner)
        if (res.success) onChatFeedMutated()
        return res
    }

    fun refreshLiveDeliveryTimerTicks() {
        val timers = _uiState.value.deliveryTimers
        if (timers.none { it.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE }) return
        _uiState.update {
            it.copy(liveDeliveryElapsedByTimerId = computeLiveDeliveryMap(timers))
        }
    }

    private fun applyPartOrderActionResult(
        job: JobCard,
        result: PartOrderActionResult,
        successBanner: String?,
    ) {
        val updatedJob = job.copy(
            preDeparturePartsLocked = result.summary.preDepartureLocked,
            partOrderItems = result.summary.items,
            deliveryTimers = result.summary.deliveryTimers,
        )
        if (result.success) {
            persistAndRefresh(updated = updatedJob, banner = successBanner)
        } else {
            persistAndRefresh(updated = updatedJob)
            _uiState.update {
                it.copy(errorMessage = result.errorMessage ?: "Part order action blocked.")
            }
        }
    }

    // ---- Step 4c: Locked Pre-Departure Work Done, Dashboard-Priced Additional Orders & Photo Completion ----

    fun stageBaselineWorkItem(
        title: String,
        description: String = "",
        category: String = "Preventive",
        serviceItemCode: String = "SVC-GEN",
        qty: Double = 1.0,
        unitRate: Double = 0.0,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.stageBaselineWorkItem(
            jobCard = job,
            title = title,
            description = description,
            category = category,
            serviceItemCode = serviceItemCode,
            qty = qty,
            unitRate = unitRate,
            coverageType = coverageType,
        )
        applyWorkDoneActionOutcome(job, res)
        return res
    }

    fun editWorkItemGuarded(
        workItemId: String,
        newTitle: String? = null,
        newQty: Double? = null,
        newUnitRate: Double? = null,
        isTechnicianActor: Boolean = true,
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.editWorkItemGuarded(
            jobCard = job,
            workItemId = workItemId,
            newTitle = newTitle,
            newQty = newQty,
            newUnitRate = newUnitRate,
            isTechnicianActor = isTechnicianActor,
        )
        applyWorkDoneActionOutcome(job, res)
        return res
    }

    fun deleteWorkItemGuarded(workItemId: String): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.deleteWorkItemGuarded(jobCard = job, workItemId = workItemId)
        applyWorkDoneActionOutcome(job, res)
        return res
    }

    /**
     * Technician submits an Additional Work Done Order discovered on site.
     * STRICTLY has NO price/unit_rate field — Dashboard Admin approves & sets KES pricing.
     */
    fun requestAdditionalWorkOrder(
        title: String,
        description: String = "",
        category: String = "Corrective",
        qty: Double = 1.0,
        requestEvidencePhotoId: String? = null,
        requestEvidencePhotoUri: String? = null,
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.requestAdditionalWorkOrder(
            jobCard = job,
            title = title,
            description = description,
            category = category,
            qty = qty,
            requestedByTechId = currentTechnicianId(),
            requestedByName = currentTechnicianName(),
            requestEvidencePhotoId = requestEvidencePhotoId,
            requestEvidencePhotoUri = requestEvidencePhotoUri,
        )
        applyWorkDoneActionOutcome(job, res)
        if (res.success) onChatFeedMutated()
        return res
    }

    fun applyDashboardWorkDoneApproval(
        workItemId: String,
        approvedUnitRate: Double,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        approvedById: String = "admin-dashboard",
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.applyDashboardApprovalAndPrice(
            jobCard = job,
            workItemId = workItemId,
            approvedUnitRate = approvedUnitRate,
            coverageType = coverageType,
            approvedById = approvedById,
        )
        applyWorkDoneActionOutcome(job, res)
        if (res.success) onChatFeedMutated()
        return res
    }

    fun rejectAdditionalWorkDoneOrder(
        workItemId: String,
        rejectionReason: String = "Declined on Dashboard review",
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.rejectAdditionalWorkOrder(
            jobCard = job,
            workItemId = workItemId,
            rejectionReason = rejectionReason,
        )
        applyWorkDoneActionOutcome(job, res)
        return res
    }

    /**
     * Photo-gated work completion: the ONLY way a technician can mark a baseline or approved
     * additional Work Done item as Completed.
     */
    fun completeWorkDoneWithPhoto(
        workItemId: String,
        completionPhotoId: String?,
        completionPhotoLocalUri: String? = null,
        completionPhotoRemoteUrl: String? = null,
    ): WorkDoneActionOutcome? {
        val job = _uiState.value.activeJob ?: return null
        val res = workDoneRepository.completeWorkDoneWithPhoto(
            jobCard = job,
            workItemId = workItemId,
            completionPhotoId = completionPhotoId,
            completionPhotoLocalUri = completionPhotoLocalUri,
            completionPhotoRemoteUrl = completionPhotoRemoteUrl,
            completedByTechId = currentTechnicianId(),
            completedByName = currentTechnicianName(),
        )
        applyWorkDoneActionOutcome(job, res)
        if (res.success) onChatFeedMutated()
        return res
    }

    private fun applyWorkDoneActionOutcome(
        job: JobCard,
        result: WorkDoneActionOutcome,
    ) {
        val summary = result.summary ?: workDoneRepository.getSummary(job.id)
        val updatedJob = job.copy(
            preDepartureWorkDoneLocked = summary.preDepartureWorkDoneLocked,
            workDoneOrders = summary.items,
        )
        if (result.success) {
            persistAndRefresh(updated = updatedJob, banner = result.message)
        } else {
            persistAndRefresh(updated = updatedJob)
            _uiState.update {
                it.copy(errorMessage = result.message)
            }
        }
    }

    // ---- Step 5: Active/Break Live Timer, Telemetry, Work Done & Parts ----
    fun startOrResumeTimer() {
        val job = _uiState.value.activeJob ?: return
        val session = resolveTravelSession(job)
        val gate = TravelExpenseEvaluator.evaluateStartWorkGate(session, job.geofenceRadiusM)
        if (!gate.workStartUnlocked && job.status != JobCardStatus.IN_PROGRESS) {
            _uiState.update {
                it.copy(
                    errorMessage = gate.blockingReason
                        ?: "Cannot start on-site timer until arrival & site geolocation sync match.",
                )
            }
            return
        }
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
            banner = "Post-Site Checklist sent for approval. Review handover summary & capture dual sign-off.",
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
                screenBackStack = emptyList(),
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
                remoteJobs.forEach { remote ->
                    remote.travelSession?.let { travelRepository.cacheServerTravelSession(it) }
                    if (remote.preDeparturePartsLocked || remote.partOrderItems.isNotEmpty() || remote.deliveryTimers.isNotEmpty()) {
                        partOrderRepository.mergeServerSummary(
                            jobCardId = remote.id,
                            summary = PartOrderSummarySnapshot(
                                preDepartureLocked = remote.preDeparturePartsLocked,
                                items = remote.partOrderItems,
                                deliveryTimers = remote.deliveryTimers,
                            ),
                        )
                    }
                    if (remote.preDepartureWorkDoneLocked || remote.workDoneOrders.isNotEmpty()) {
                        workDoneRepository.mergeServerSummary(
                            WorkDoneSummarySnapshot(
                                jobCardId = remote.id,
                                preDepartureWorkDoneLocked = remote.preDepartureWorkDoneLocked,
                                items = remote.workDoneOrders,
                                totals = WorkDoneEvaluator.computeAuthoritativeTotals(remote.workDoneOrders),
                            ),
                        )
                    }
                }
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
        // Merge live Dashboard Work Done pricing/approval updates delivered in realtime payloads
        event.payload.optJSONObject("work_done_summary")?.let { wdJson ->
            workDoneRepository.mergeServerSummary(WorkDoneJsonMapper.summaryFromJson(wdJson))
        }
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
                "Dashboard updated job scope & rules for ${it.jobCardNo}."
            }
            RealtimeJobEventType.CHANNEL_MESSAGE_CREATED -> null
        }
        _uiState.update { state ->
            val selJob = state.selectedJobId?.let { id -> jobs.firstOrNull { it.id == id } }
            val wdSummary = selJob?.let { resolveWorkDoneSummary(it) }
            state.copy(
                allJobs = jobs,
                filteredJobs = applyFilters(jobs, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                pendingSyncCount = repository.pendingMutationCount(),
                pendingWorkDoneSyncCount = workDoneRepository.pendingSyncCount(),
                preDepartureWorkDoneLocked = wdSummary?.preDepartureWorkDoneLocked ?: state.preDepartureWorkDoneLocked,
                workDoneOrders = wdSummary?.items ?: state.workDoneOrders,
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
        val travelOutcome = travelRepository.flushPendingTravelActions(accessToken = accessToken, deviceId = deviceId)
        val partOrderOutcome = partOrderRepository.flushPendingPartOrderActions(accessToken = accessToken, deviceId = deviceId)
        val workDoneOutcome = workDoneRepository.flushPendingWorkDoneActions(authToken = accessToken, deviceId = deviceId)
        reloadFromStore()
        val totalSynced = outcome.syncedCount + travelOutcome.syncedCount + partOrderOutcome.syncedCount + workDoneOutcome.syncedCount
        val totalFailed = outcome.failedCount + travelOutcome.failedCount + partOrderOutcome.failedCount + workDoneOutcome.failedCount
        val errDetail = outcome.lastError ?: travelOutcome.lastError ?: partOrderOutcome.lastError ?: workDoneOutcome.lastError
        _uiState.update {
            it.copy(
                bannerMessage = if (totalFailed == 0 && totalSynced > 0) {
                    "Synced $totalSynced Job Card / Travel / Parts / Work Done item(s) with Purveyor backend."
                } else if (totalSynced == 0 && totalFailed == 0) {
                    "All Job Cards, travel, part order & work done records are up to date."
                } else {
                    "Offline fallback: $totalFailed item(s) saved locally and will retry (${errDetail.orEmpty()})"
                },
            )
        }
        return JobCardSyncOutcome(
            syncedCount = totalSynced,
            failedCount = totalFailed,
            lastError = errDetail,
        )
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

    private fun resolveTravelSession(job: JobCard): TravelSession? {
        return travelRepository.getTravelSession(job.id) ?: job.travelSession
    }

    private fun resolvePartOrderSummary(job: JobCard): PartOrderSummarySnapshot {
        val current = partOrderRepository.getSummary(job.id)
        if (!current.preDepartureLocked && current.items.isEmpty() && current.deliveryTimers.isEmpty() &&
            (job.preDeparturePartsLocked || job.partOrderItems.isNotEmpty() || job.deliveryTimers.isNotEmpty())
        ) {
            partOrderRepository.mergeServerSummary(
                jobCardId = job.id,
                summary = PartOrderSummarySnapshot(
                    preDepartureLocked = job.preDeparturePartsLocked,
                    items = job.partOrderItems,
                    deliveryTimers = job.deliveryTimers,
                ),
            )
            return partOrderRepository.getSummary(job.id)
        }
        return current
    }

    private fun resolveWorkDoneSummary(job: JobCard): WorkDoneSummarySnapshot {
        val current = workDoneRepository.getSummary(job.id)
        if (!current.preDepartureWorkDoneLocked && current.items.isEmpty() &&
            (job.preDepartureWorkDoneLocked || job.workDoneOrders.isNotEmpty())
        ) {
            workDoneRepository.mergeServerSummary(
                WorkDoneSummarySnapshot(
                    jobCardId = job.id,
                    preDepartureWorkDoneLocked = job.preDepartureWorkDoneLocked,
                    items = job.workDoneOrders,
                    totals = WorkDoneEvaluator.computeAuthoritativeTotals(job.workDoneOrders),
                ),
            )
            return workDoneRepository.getSummary(job.id)
        }
        return current
    }

    private fun computeLiveDeliveryMap(timers: List<AdditionalPartDeliveryTimer>): Map<String, Long> {
        if (timers.isEmpty()) return emptyMap()
        val nowMono = partOrderRepository.currentMonotonicMs()
        return timers.associate { it.deliveryTimerId to PartOrderEvaluator.computeLiveDeliveryElapsedMs(it, nowMono) }
    }

    private fun pushScreen(
        current: JobCardWorkflowScreen,
        stack: List<JobCardWorkflowScreen>,
        target: JobCardWorkflowScreen,
    ): List<JobCardWorkflowScreen> {
        if (target == JobCardWorkflowScreen.JOBS_LIST) return emptyList()
        if (target == current) return stack
        val deduplicated = stack.filterNot { it == target } + current
        return deduplicated.takeLast(8)
    }

    private fun syncStateWithSaved(
        saved: JobCard,
        nextScreen: JobCardWorkflowScreen? = null,
        banner: String? = null,
    ) {
        val all = repository.listJobCards()
        val session = if (nextScreen == JobCardWorkflowScreen.JOBS_LIST) null else resolveTravelSession(saved)
        val partSummary = if (nextScreen == JobCardWorkflowScreen.JOBS_LIST) PartOrderSummarySnapshot() else resolvePartOrderSummary(saved)
        val workDoneSummary = if (nextScreen == JobCardWorkflowScreen.JOBS_LIST) null else resolveWorkDoneSummary(saved)
        _uiState.update { state ->
            val resolvedScreen = nextScreen ?: state.currentScreen
            val updatedBackStack = if (nextScreen != null) {
                pushScreen(state.currentScreen, state.screenBackStack, nextScreen)
            } else {
                state.screenBackStack
            }
            state.copy(
                allJobs = all,
                filteredJobs = applyFilters(all, state.searchQuery, state.statusFilter, state.systemTypeFilter),
                selectedJobId = if (nextScreen == JobCardWorkflowScreen.JOBS_LIST) null else saved.id,
                currentScreen = resolvedScreen,
                screenBackStack = updatedBackStack,
                pendingSyncCount = repository.pendingMutationCount(),
                pendingTravelSyncCount = travelRepository.pendingActionCount(),
                pendingPartOrderSyncCount = partOrderRepository.pendingSyncCount(),
                pendingWorkDoneSyncCount = workDoneRepository.pendingSyncCount(),
                activeTravelSession = session,
                liveTravelElapsedMs = TravelExpenseEvaluator.computeLiveTravelDurationMs(
                    session = session,
                    currentMonotonicMs = clock.monotonicElapsedMs(),
                ),
                preDeparturePartsLocked = partSummary.preDepartureLocked,
                partOrderItems = partSummary.items,
                deliveryTimers = partSummary.deliveryTimers,
                liveDeliveryElapsedByTimerId = computeLiveDeliveryMap(partSummary.deliveryTimers),
                preDepartureWorkDoneLocked = workDoneSummary?.preDepartureWorkDoneLocked ?: false,
                workDoneOrders = workDoneSummary?.items.orEmpty(),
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
