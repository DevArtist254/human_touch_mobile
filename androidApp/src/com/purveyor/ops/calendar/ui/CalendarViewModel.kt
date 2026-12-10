package com.purveyor.ops.calendar.ui

import com.purveyor.ops.calendar.data.CalendarApiClient
import com.purveyor.ops.calendar.data.CalendarCacheStore
import com.purveyor.ops.calendar.domain.CalendarDateUtils
import com.purveyor.ops.calendar.domain.CalendarDaySummary
import com.purveyor.ops.calendar.domain.CalendarEventCategory
import com.purveyor.ops.calendar.domain.CalendarEventItem
import com.purveyor.ops.calendar.domain.CalendarFilterCategory
import com.purveyor.ops.calendar.domain.CalendarSyncFlag
import com.purveyor.ops.calendar.domain.CalendarViewMode
import com.purveyor.ops.calendar.domain.CalendarViewerRole
import com.purveyor.ops.calendar.domain.OperationsCalendarAggregator
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OperationsCalendarUiState(
    val viewerRole: CalendarViewerRole = CalendarViewerRole.TECHNICIAN,
    val scopedAssetId: String? = null,
    val viewMode: CalendarViewMode = CalendarViewMode.MONTH,
    val todayDateIso: String = "2026-12-09",
    val anchorDateIso: String = "2026-12-09",
    val selectedDateIso: String = "2026-12-09",
    val periodTitle: String = "December 2026",
    val filterCategory: CalendarFilterCategory = CalendarFilterCategory.ALL,
    val selectedAssetFilter: String = "ALL",
    val availableAssets: List<String> = emptyList(),
    val daySummariesByDate: Map<String, CalendarDaySummary> = emptyMap(),
    val selectedDaySummary: CalendarDaySummary = CalendarDaySummary(dateIso = "2026-12-09"),
    val selectedDayEvents: List<CalendarEventItem> = emptyList(),
    val isOfflineFallback: Boolean = false,
    val statusMessage: String? = null,
)

/**
 * Unidirectional StateFlow controller for the Purveyor Operations Calendar Overview.
 * Merges Room-cached remote events with local offline Job Cards, Camera Volume Captures,
 * Backwash / Auto-Head records, and Admin Filter-Change Prompts while enforcing strict
 * single-asset scoping and billing redaction for QR-scoped Operator / Client_Signer sessions.
 */
class CalendarViewModel(
    private val cacheStore: CalendarCacheStore,
    private val jobCardRepository: JobCardRepository,
    private val volumeRepository: VolumeLifecycleRepository,
    private val adminPromptRepository: AdminPromptRepository,
    private val clock: TimeAuthorityClock,
    private val apiClient: CalendarApiClient? = null,
    initialViewerRole: CalendarViewerRole = CalendarViewerRole.TECHNICIAN,
    initialScopedAssetId: String? = null,
    seedDemoEventsIfEmpty: Boolean = true,
) {
    private val initialTodayIso: String =
        CalendarDateUtils.extractDateIso(clock.estimatedServerTimestampIsoUtc()) ?: "2026-12-09"

    private val _uiState = MutableStateFlow(
        OperationsCalendarUiState(
            viewerRole = initialViewerRole,
            scopedAssetId = if (initialViewerRole.isSingleAssetScoped) initialScopedAssetId else null,
            todayDateIso = initialTodayIso,
            anchorDateIso = initialTodayIso,
            selectedDateIso = initialTodayIso,
            periodTitle = CalendarDateUtils.monthTitle(initialTodayIso),
            selectedAssetFilter = if (initialViewerRole.isSingleAssetScoped) {
                initialScopedAssetId ?: "ALL"
            } else {
                "ALL"
            },
            selectedDaySummary = CalendarDaySummary(dateIso = initialTodayIso),
        ),
    )
    val uiState: StateFlow<OperationsCalendarUiState> = _uiState.asStateFlow()

    init {
        if (seedDemoEventsIfEmpty) {
            seedInitialCalendarEventsIfEmpty(initialTodayIso)
        }
        recomputeLocalSnapshot()
    }

    fun configureScope(viewerRole: CalendarViewerRole, scopedAssetId: String?) {
        val enforcedAsset = if (viewerRole.isSingleAssetScoped) scopedAssetId else null
        _uiState.update { state ->
            state.copy(
                viewerRole = viewerRole,
                scopedAssetId = enforcedAsset,
                selectedAssetFilter = enforcedAsset ?: "ALL",
            )
        }
        recomputeLocalSnapshot()
    }

    fun setViewMode(mode: CalendarViewMode) {
        _uiState.update { state ->
            state.copy(
                viewMode = mode,
                periodTitle = buildPeriodTitle(mode, state.anchorDateIso),
            )
        }
        recomputeLocalSnapshot()
    }

    fun selectDate(dateIso: String) {
        val normalized = CalendarDateUtils.extractDateIso(dateIso) ?: return
        _uiState.update { state ->
            state.copy(
                selectedDateIso = normalized,
                anchorDateIso = normalized,
                periodTitle = buildPeriodTitle(state.viewMode, normalized),
            )
        }
        recomputeLocalSnapshot()
    }

    fun jumpToToday() {
        val today = CalendarDateUtils.extractDateIso(clock.estimatedServerTimestampIsoUtc())
            ?: _uiState.value.todayDateIso
        _uiState.update { state ->
            state.copy(
                todayDateIso = today,
                anchorDateIso = today,
                selectedDateIso = today,
                periodTitle = buildPeriodTitle(state.viewMode, today),
            )
        }
        recomputeLocalSnapshot()
    }

    fun previousPeriod() {
        val state = _uiState.value
        val nextAnchor = when (state.viewMode) {
            CalendarViewMode.MONTH -> CalendarDateUtils.shiftMonths(state.anchorDateIso, -1)
            CalendarViewMode.WEEK -> CalendarDateUtils.shiftDays(state.anchorDateIso, -7)
        }
        _uiState.update {
            it.copy(
                anchorDateIso = nextAnchor,
                selectedDateIso = nextAnchor,
                periodTitle = buildPeriodTitle(it.viewMode, nextAnchor),
            )
        }
        recomputeLocalSnapshot()
    }

    fun nextPeriod() {
        val state = _uiState.value
        val nextAnchor = when (state.viewMode) {
            CalendarViewMode.MONTH -> CalendarDateUtils.shiftMonths(state.anchorDateIso, 1)
            CalendarViewMode.WEEK -> CalendarDateUtils.shiftDays(state.anchorDateIso, 7)
        }
        _uiState.update {
            it.copy(
                anchorDateIso = nextAnchor,
                selectedDateIso = nextAnchor,
                periodTitle = buildPeriodTitle(it.viewMode, nextAnchor),
            )
        }
        recomputeLocalSnapshot()
    }

    fun setFilterCategory(category: CalendarFilterCategory) {
        _uiState.update { it.copy(filterCategory = category) }
        recomputeLocalSnapshot()
    }

    fun setAssetFilter(assetId: String) {
        val state = _uiState.value
        if (state.viewerRole.isSingleAssetScoped) {
            // Single-asset QR sessions cannot widen or switch asset scope.
            return
        }
        _uiState.update { it.copy(selectedAssetFilter = assetId) }
        recomputeLocalSnapshot()
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun close() {
        ioScope.cancel()
    }

    fun refreshAsync(accessToken: String? = null, deviceId: String? = null) {
        _uiState.update { it.copy(statusMessage = "Refreshing operations calendar…") }
        ioScope.launch {
            refresh(accessToken = accessToken, deviceId = deviceId)
        }
    }

    /**
     * Fetches the visible range from the backend `/api/ops/calendar-summary` when an
     * [apiClient] is configured, persists it to Room ([cacheStore]), and falls back cleanly
     * to cached + local offline records when connectivity is unavailable.
     */
    fun refresh(accessToken: String? = null, deviceId: String? = null) {
        val state = _uiState.value
        val (startIso, endIso) = visibleBounds(state)
        val requestedAsset = if (state.viewerRole.isSingleAssetScoped) {
            state.scopedAssetId
        } else {
            state.selectedAssetFilter.takeIf { it != "ALL" }
        }

        if (apiClient != null) {
            val remote = apiClient.fetchCalendarSummary(
                startDateIso = startIso,
                endDateIso = endIso,
                assetId = requestedAsset,
                eventCategory = state.filterCategory.wireName,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (remote.success) {
                if (remote.events.isNotEmpty()) {
                    cacheStore.saveEvents(remote.events)
                }
                if (remote.daySummaries.isNotEmpty()) {
                    cacheStore.saveDaySummaries(remote.daySummaries)
                }
                recomputeLocalSnapshot(
                    isOfflineFallback = false,
                    statusMessage = "Synced ${remote.events.size} event(s) from server ($startIso to $endIso).",
                )
                return
            } else {
                recomputeLocalSnapshot(
                    isOfflineFallback = true,
                    statusMessage = "Offline cache active (${remote.errorMessage ?: "Network unavailable"}).",
                )
                return
            }
        }
        recomputeLocalSnapshot(
            isOfflineFallback = false,
            statusMessage = "Updated local & cached operations calendar.",
        )
    }

    fun recomputeLocalSnapshot(
        isOfflineFallback: Boolean = _uiState.value.isOfflineFallback,
        statusMessage: String? = _uiState.value.statusMessage,
    ) {
        val state = _uiState.value
        val (startIso, endIso) = visibleBounds(state)

        val localJobCards = jobCardRepository.listJobCards()
        val localPrompts = adminPromptRepository.listPrompts(assetId = null, includeResolved = true)
        val cachedEvents = cacheStore.listEvents(startIso, endIso)

        val knownAssetIds = linkedSetOf<String>()
        state.scopedAssetId?.let { knownAssetIds.add(it) }
        knownAssetIds.add("RO-PLANT-01")
        localJobCards.forEach { knownAssetIds.add(it.assetId) }
        localPrompts.forEach { knownAssetIds.add(it.assetId) }
        cachedEvents.forEach { knownAssetIds.add(it.assetId) }

        val localVolumeReadings = knownAssetIds.flatMap { asset ->
            volumeRepository.listReadings(assetId = asset, filterUnitId = null)
        }.distinctBy { it.readingId }

        val snapshot = OperationsCalendarAggregator.aggregate(
            startDateIso = startIso,
            endDateIso = endIso,
            viewerRole = state.viewerRole,
            scopedAssetId = state.scopedAssetId,
            filterCategory = state.filterCategory,
            assetFilter = state.selectedAssetFilter,
            jobCards = localJobCards,
            volumeReadings = localVolumeReadings,
            adminPrompts = localPrompts,
            extraCachedEvents = cachedEvents,
            defaultDateIso = state.todayDateIso,
        )

        val summaryMap = snapshot.daySummaries.associateBy { it.dateIso }
        val selectedSummary = summaryMap[state.selectedDateIso]
            ?: CalendarDaySummary(dateIso = state.selectedDateIso)
        val selectedEvents = snapshot.eventsByDate[state.selectedDateIso].orEmpty()

        val availableAssets = if (state.viewerRole.isSingleAssetScoped) {
            listOfNotNull(state.scopedAssetId)
        } else {
            listOf("ALL") + knownAssetIds.sorted()
        }

        // Persist aggregated rollups into Room cache for instant cold-start offline browsing.
        if (snapshot.daySummaries.isNotEmpty() && state.filterCategory == CalendarFilterCategory.ALL &&
            state.selectedAssetFilter == "ALL" && !state.viewerRole.isSingleAssetScoped
        ) {
            cacheStore.saveDaySummaries(snapshot.daySummaries)
        }

        _uiState.update {
            it.copy(
                periodTitle = buildPeriodTitle(it.viewMode, it.anchorDateIso),
                availableAssets = availableAssets,
                daySummariesByDate = summaryMap,
                selectedDaySummary = selectedSummary,
                selectedDayEvents = selectedEvents,
                isOfflineFallback = isOfflineFallback,
                statusMessage = statusMessage,
            )
        }
    }

    private fun visibleBounds(state: OperationsCalendarUiState): Pair<String, String> =
        when (state.viewMode) {
            CalendarViewMode.MONTH -> CalendarDateUtils.monthBounds(state.anchorDateIso)
            CalendarViewMode.WEEK -> {
                val week = CalendarDateUtils.weekDatesContaining(state.anchorDateIso)
                week.first() to week.last()
            }
        }

    private fun buildPeriodTitle(mode: CalendarViewMode, anchorDateIso: String): String =
        when (mode) {
            CalendarViewMode.MONTH -> CalendarDateUtils.monthTitle(anchorDateIso)
            CalendarViewMode.WEEK -> {
                val week = CalendarDateUtils.weekDatesContaining(anchorDateIso)
                "Week: ${week.first()} – ${week.last()}"
            }
        }

    private fun seedInitialCalendarEventsIfEmpty(todayIso: String) {
        val (monthStart, monthEnd) = CalendarDateUtils.monthBounds(todayIso)
        if (cacheStore.listEvents(monthStart, monthEnd).isNotEmpty()) return

        val twoDaysAgo = CalendarDateUtils.shiftDays(todayIso, -2)
        val seedEvents = listOf(
            CalendarEventItem(
                eventId = "seed-bw-ro1",
                dateIso = todayIso,
                eventCategory = CalendarEventCategory.BACKWASH_RECORD,
                assetId = "RO-PLANT-01",
                assetName = "Nairobi West RO-1000",
                siteName = "Nairobi West Plant",
                systemType = "Sand_Multimedia",
                actorName = "Site Operator (Amina)",
                actorRole = "Operator",
                occurredAtIsoUtc = "${todayIso}T07:30:00.000Z",
                serverReceivedAtIsoUtc = "${todayIso}T07:30:12.000Z",
                syncFlag = CalendarSyncFlag.VERIFIED,
                title = "Automatic Head Backwash Completed",
                summaryMetrics = "Sand Vessel 1 • PRI: 0.91 (HEALTHY) • ΔP 1.4 → 0.5 bar",
                thumbnailUrl = null,
                linkedRecordId = "FMU-RO1-SAND-01",
                billableTotal = null,
            ),
            CalendarEventItem(
                eventId = "seed-headcheck-ro1",
                dateIso = twoDaysAgo,
                eventCategory = CalendarEventCategory.AUTO_HEAD_CHECK,
                assetId = "RO-PLANT-01",
                assetName = "Nairobi West RO-1000",
                siteName = "Nairobi West Plant",
                systemType = "Automatic_Head",
                actorName = "Site Operator (Amina)",
                actorRole = "Operator",
                occurredAtIsoUtc = "${twoDaysAgo}T08:15:00.000Z",
                serverReceivedAtIsoUtc = "${twoDaysAgo}T08:15:18.000Z",
                syncFlag = CalendarSyncFlag.VERIFIED,
                title = "Auto-Head Timer Inspection (Verified)",
                summaryMetrics = "Schedule: EVERY_3_DAYS • Head clock & brine draw verified",
                thumbnailUrl = null,
                linkedRecordId = "FMU-RO1-SAND-01",
                billableTotal = null,
            ),
        )
        cacheStore.saveEvents(seedEvents)
    }
}
