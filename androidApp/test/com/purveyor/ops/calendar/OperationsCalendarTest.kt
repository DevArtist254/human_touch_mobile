package com.purveyor.ops.calendar

import com.purveyor.ops.calendar.data.InMemoryCalendarCacheStore
import com.purveyor.ops.calendar.data.OkHttpCalendarApiClient
import com.purveyor.ops.calendar.domain.CalendarEventCategory
import com.purveyor.ops.calendar.domain.CalendarEventItem
import com.purveyor.ops.calendar.domain.CalendarFilterCategory
import com.purveyor.ops.calendar.domain.CalendarSyncFlag
import com.purveyor.ops.calendar.domain.CalendarViewMode
import com.purveyor.ops.calendar.domain.CalendarViewerRole
import com.purveyor.ops.calendar.domain.OperationsCalendarAggregator
import com.purveyor.ops.calendar.ui.CalendarViewModel
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.domain.CostBreakdown
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.TechnicianSignoff
import com.purveyor.ops.jobcard.domain.TimerSessionRecord
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryAdminPromptStore
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminEvidenceSnapshot
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.FilterDecisionAction
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationsCalendarTest {

    private class FixedClock(
        var wallMs: Long = 1_796_803_200_000L, // 2026-12-09T08:00:00.000Z
        var monoMs: Long = 100_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
    }

    private fun sampleJobCard(
        id: String,
        assetId: String,
        status: JobCardStatus,
        workDateIso: String,
        activeHours: Double,
        grandTotal: Double,
        isSynced: Boolean = true,
    ): JobCard = JobCard(
        id = id,
        jobCardNo = "JC-$id",
        assetId = assetId,
        assetName = "Asset $assetId",
        systemType = "RO Plant",
        clientName = "Client $assetId",
        erpnextCustomerId = "CUST-$assetId",
        siteName = "Site $assetId",
        siteLocation = "Nairobi",
        scheduledTimeLabel = "09:00",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.NORMAL,
        status = status,
        timerSessions = listOf(
            TimerSessionRecord(
                startedAtIsoUtc = "${workDateIso}T09:00:00.000Z",
                activeMs = (activeHours * 3_600_000.0).toLong(),
            ),
        ),
        costBreakdown = CostBreakdown(activeHours = activeHours, grandTotal = grandTotal),
        technicianSignoff = TechnicianSignoff(
            technicianName = "Tech Kamau",
            signedAtIsoUtc = "${workDateIso}T11:30:00.000Z",
            signatureHash = "sig-$id",
        ),
        idempotencyKey = "idem-$id",
        deviceTimestampIsoUtc = "${workDateIso}T09:00:00.000Z",
        isSynced = isSynced,
    )

    @Test
    fun dailyAggregationRollsUpTechHoursJobsOperatorVolumesBackwashHeadChecksAndAlerts() {
        val completedJob = sampleJobCard(
            id = "jc-done",
            assetId = "RO-PLANT-01",
            status = JobCardStatus.COMPLETED,
            workDateIso = "2026-12-09",
            activeHours = 2.5,
            grandTotal = 450.0,
        )
        val scheduledJob = sampleJobCard(
            id = "jc-sched",
            assetId = "RO-PLANT-01",
            status = JobCardStatus.ASSIGNED,
            workDateIso = "2026-12-09",
            activeHours = 0.0,
            grandTotal = 0.0,
        )
        val volReading = VolumeCaptureReading(
            readingId = "vol-1",
            idempotencyKey = "idem-vol-1",
            assetId = "RO-PLANT-01",
            filterUnitId = "FU-SAND-01",
            meterType = MeterType.MECHANICAL_REGISTER_M3,
            meterSerialOrLabel = "MTR-RO1",
            photoUri = "content://purveyor/meter-ro1.jpg",
            confirmedVolumeM3 = 142.5,
            deltaVolumeM3 = 18.5,
            derivedFlowRateM3h = 1.9,
            capturedAtDeviceIsoUtc = "2026-12-09T07:45:00.000Z",
            monotonicElapsedMs = 55_000L,
            serverReceivedAtIsoUtc = "2026-12-09T07:45:10.000Z",
            verificationFlag = VolumeVerificationFlag.VERIFIED,
            isSynced = true,
        )
        val adminPrompt = AdminActionPrompt(
            promptId = "prm-1",
            dedupKey = "dedup-1",
            assetId = "RO-PLANT-01",
            filterUnitId = "FU-SAND-01",
            unitName = "Sand Vessel 1",
            technologyType = FilterTechnologyType.SAND_MULTIMEDIA,
            headType = FilterHeadType.AUTOMATIC,
            promptReason = AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE,
            decisionAction = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING,
            severity = AdminPromptSeverity.WARNING,
            title = "Auto-Head Schedule Overdue",
            summary = "Inspection overdue by 5 days",
            recommendedNextStep = "Verify automatic valve clock",
            quickActionType = AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE,
            evidenceSnapshot = AdminEvidenceSnapshot(
                confirmedVolumeM3 = 142.5,
                cumulativeVolumeM3 = 142.5,
                estimatedRulM3 = 500.0,
            ),
            createdAtIsoUtc = "2026-12-09T12:00:00.000Z",
            updatedAtIsoUtc = "2026-12-09T12:00:00.000Z",
        )
        val cachedOpsEvents = listOf(
            CalendarEventItem(
                eventId = "bw-1",
                dateIso = "2026-12-09",
                eventCategory = CalendarEventCategory.BACKWASH_RECORD,
                assetId = "RO-PLANT-01",
                assetName = "Asset RO-PLANT-01",
                siteName = "Nairobi West",
                systemType = "Sand_Multimedia",
                actorName = "Operator Amina",
                actorRole = "Operator",
                occurredAtIsoUtc = "2026-12-09T08:00:00.000Z",
                title = "Backwash Completed",
                summaryMetrics = "PRI 0.92",
                linkedRecordId = "FU-SAND-01",
            ),
            CalendarEventItem(
                eventId = "hc-1",
                dateIso = "2026-12-09",
                eventCategory = CalendarEventCategory.AUTO_HEAD_CHECK,
                assetId = "RO-PLANT-01",
                assetName = "Asset RO-PLANT-01",
                siteName = "Nairobi West",
                systemType = "Automatic_Head",
                actorName = "Operator Amina",
                actorRole = "Operator",
                occurredAtIsoUtc = "2026-12-09T08:15:00.000Z",
                title = "Auto-Head Timer Checked",
                summaryMetrics = "Matches EVERY_3_DAYS",
                linkedRecordId = "FU-SAND-01",
            ),
        )

        val snapshot = OperationsCalendarAggregator.aggregate(
            startDateIso = "2026-12-08",
            endDateIso = "2026-12-10",
            viewerRole = CalendarViewerRole.ADMIN,
            scopedAssetId = null,
            jobCards = listOf(completedJob, scheduledJob),
            volumeReadings = listOf(volReading),
            adminPrompts = listOf(adminPrompt),
            extraCachedEvents = cachedOpsEvents,
        )

        val day9 = snapshot.daySummaries.first { it.dateIso == "2026-12-09" }
        assertEquals(1, day9.techJobsCompletedCount)
        assertEquals(1, day9.techJobsScheduledCount)
        assertEquals(2.5, day9.totalTechActiveHours)
        assertEquals(1, day9.operatorVolumeLogsCount)
        assertEquals(18.5, day9.totalDeltaVolumeM3)
        assertEquals(1, day9.backwashEventsCount)
        assertEquals(1, day9.autoHeadChecksCompleted)
        assertEquals(1, day9.alertsAndCallsDueCount)
        assertTrue(day9.complianceGapFlag)
        assertTrue(day9.hasTechActivity)
        assertTrue(day9.hasOperatorActivity)
        assertTrue(day9.hasAlertsOrComplianceGap)

        val day9Events = snapshot.eventsByDate["2026-12-09"].orEmpty()
        assertEquals(6, day9Events.size)
        val completedEv = day9Events.first { it.linkedRecordId == "jc-done" }
        assertEquals(450.0, completedEv.billableTotal)
    }

    @Test
    fun offlineEventsPlotOnCaptureAndWorkDateEvenWhenSyncedDaysLater() {
        val offlineJob = sampleJobCard(
            id = "jc-offline-day2",
            assetId = "RO-PLANT-01",
            status = JobCardStatus.COMPLETED,
            workDateIso = "2026-12-02",
            activeHours = 1.75,
            grandTotal = 260.0,
            isSynced = false,
        )
        val offlineVolume = VolumeCaptureReading(
            readingId = "vol-offline-day2",
            idempotencyKey = "idem-vol-day2",
            assetId = "RO-PLANT-01",
            filterUnitId = "FU-SAND-01",
            meterType = MeterType.DIGITAL_TOTALIZER_M3,
            photoUri = "content://purveyor/offline-day2.jpg",
            confirmedVolumeM3 = 205.0,
            deltaVolumeM3 = 22.0,
            derivedFlowRateM3h = 2.1,
            capturedAtDeviceIsoUtc = "2026-12-02T14:20:00.000Z",
            monotonicElapsedMs = 99_000L,
            // Synced 3 days later on 2026-12-05!
            serverReceivedAtIsoUtc = "2026-12-05T10:00:00.000Z",
            verificationFlag = VolumeVerificationFlag.VERIFIED,
            isSynced = true,
        )

        val snapshot = OperationsCalendarAggregator.aggregate(
            startDateIso = "2026-12-01",
            endDateIso = "2026-12-06",
            viewerRole = CalendarViewerRole.TECHNICIAN,
            scopedAssetId = null,
            jobCards = listOf(offlineJob),
            volumeReadings = listOf(offlineVolume),
        )

        val day2Summary = snapshot.daySummaries.first { it.dateIso == "2026-12-02" }
        val day5Summary = snapshot.daySummaries.first { it.dateIso == "2026-12-05" }

        assertEquals(1, day2Summary.techJobsCompletedCount)
        assertEquals(1.75, day2Summary.totalTechActiveHours)
        assertEquals(1, day2Summary.operatorVolumeLogsCount)
        assertEquals(22.0, day2Summary.totalDeltaVolumeM3)

        // Nothing plotted on the late server sync day (Dec 5)
        assertEquals(0, day5Summary.techJobsCompletedCount)
        assertEquals(0, day5Summary.operatorVolumeLogsCount)

        val day2Events = snapshot.eventsByDate["2026-12-02"].orEmpty()
        assertEquals(2, day2Events.size)
        assertTrue(day2Events.all { it.syncFlag == CalendarSyncFlag.OFFLINE_SYNCED })
    }

    @Test
    fun qrScopedOperatorAndClientCannotCrossAssetScopeOrViewInternalRates() {
        val jobStore = InMemoryJobCardLocalStore()
        val jobRepo = JobCardRepository(localStore = jobStore)
        jobStore.saveJobCard(
            sampleJobCard(
                id = "jc-ro1",
                assetId = "RO-PLANT-01",
                status = JobCardStatus.COMPLETED,
                workDateIso = "2026-12-09",
                activeHours = 2.0,
                grandTotal = 599.99,
            ),
        )
        jobStore.saveJobCard(
            sampleJobCard(
                id = "jc-ro2-secret",
                assetId = "RO-PLANT-02",
                status = JobCardStatus.COMPLETED,
                workDateIso = "2026-12-09",
                activeHours = 3.0,
                grandTotal = 880.0,
            ),
        )

        val volStore = InMemoryVolumeLifecycleStore()
        val volRepo = VolumeLifecycleRepository(store = volStore)
        volStore.saveReading(
            VolumeCaptureReading(
                readingId = "vol-ro2-secret",
                idempotencyKey = "idem-ro2",
                assetId = "RO-PLANT-02",
                meterType = MeterType.MECHANICAL_REGISTER_M3,
                photoUri = "content://purveyor/ro2.jpg",
                confirmedVolumeM3 = 88.0,
                deltaVolumeM3 = 12.0,
                capturedAtDeviceIsoUtc = "2026-12-09T09:15:00.000Z",
                monotonicElapsedMs = 12_000L,
                verificationFlag = VolumeVerificationFlag.VERIFIED,
                isSynced = true,
            ),
        )

        val adminRepo = AdminPromptRepository(volumeRepository = volRepo, promptStore = InMemoryAdminPromptStore())
        val cacheStore = InMemoryCalendarCacheStore()
        val clock = FixedClock().buildClock()

        val operatorVm = CalendarViewModel(
            cacheStore = cacheStore,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = adminRepo,
            clock = clock,
            initialViewerRole = CalendarViewerRole.OPERATOR,
            initialScopedAssetId = "RO-PLANT-01",
            seedDemoEventsIfEmpty = false,
        )

        // Attempt to widen scope or switch to RO-PLANT-02 must be strictly ignored
        operatorVm.setAssetFilter("RO-PLANT-02")
        val opState = operatorVm.uiState.value
        assertEquals("RO-PLANT-01", opState.selectedAssetFilter)
        assertEquals(listOf("RO-PLANT-01"), opState.availableAssets)
        assertTrue(opState.selectedDayEvents.isNotEmpty())
        assertTrue(opState.selectedDayEvents.all { it.assetId == "RO-PLANT-01" })
        assertTrue(opState.selectedDayEvents.none { it.assetId == "RO-PLANT-02" })
        assertTrue(opState.selectedDayEvents.all { it.billableTotal == null })

        // Verify Client_Signer also has billing strictly redacted
        operatorVm.configureScope(CalendarViewerRole.CLIENT_SIGNER, "RO-PLANT-01")
        val clientEvents = operatorVm.uiState.value.selectedDayEvents
        assertTrue(clientEvents.isNotEmpty())
        assertTrue(clientEvents.all { it.assetId == "RO-PLANT-01" && it.billableTotal == null })

        // Switching to Technician reveals multi-asset view, but internal billing total stays redacted per company policy
        operatorVm.configureScope(CalendarViewerRole.TECHNICIAN, null)
        val techEvents = operatorVm.uiState.value.selectedDayEvents
        assertTrue(techEvents.any { it.assetId == "RO-PLANT-02" })
        val ro1JobEvTech = techEvents.firstOrNull { it.linkedRecordId == "jc-ro1" }
        assertNotNull(ro1JobEvTech)
        assertNull(ro1JobEvTech.billableTotal)

        // Switching to Admin reveals multi-asset view AND full billing total
        operatorVm.configureScope(CalendarViewerRole.ADMIN, null)
        val adminEvents = operatorVm.uiState.value.selectedDayEvents
        assertTrue(adminEvents.any { it.assetId == "RO-PLANT-02" })
        val ro1JobEvAdmin = adminEvents.firstOrNull { it.linkedRecordId == "jc-ro1" }
        assertNotNull(ro1JobEvAdmin)
        assertEquals(599.99, ro1JobEvAdmin.billableTotal)
    }

    @Test
    fun remoteCalendarFetchCachesEventsAndFallsBackGracefullyWhenOffline() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "start_date": "2026-12-01",
                      "end_date": "2026-12-31",
                      "viewer_role": "Technician",
                      "scoped_asset_id": null,
                      "day_summaries": [
                        {
                          "date": "2026-12-09",
                          "tech_jobs_completed_count": 0,
                          "tech_jobs_scheduled_count": 0,
                          "total_tech_active_hours": 0.0,
                          "operator_volume_logs_count": 0,
                          "total_delta_volume_m3": 0.0,
                          "backwash_events_count": 1,
                          "auto_head_checks_completed": 0,
                          "alerts_and_calls_due_count": 0,
                          "compliance_gap_flag": false
                        }
                      ],
                      "events": [
                        {
                          "event_id": "srv-bw-901",
                          "event_category": "BACKWASH_RECORD",
                          "asset_id": "RO-PLANT-01",
                          "asset_name": "Nairobi West RO-1000",
                          "site_name": "Nairobi West",
                          "system_type": "Sand_Multimedia",
                          "actor_name": "Server Synced Operator",
                          "actor_role": "Operator",
                          "occurred_at": "2026-12-09T06:30:00.000Z",
                          "server_received_at": "2026-12-09T06:30:10.000Z",
                          "sync_flag": "Verified",
                          "title": "Remote Backwash Record",
                          "summary_metrics": "PRI 0.94 (HEALTHY)",
                          "thumbnail_url": null,
                          "linked_record_id": "FU-SAND-01",
                          "billable_total": null
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        // Second call simulates offline / 503 outage
        server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
        server.start()

        try {
            val cacheStore = InMemoryCalendarCacheStore()
            val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
            val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
            val adminRepo = AdminPromptRepository(volumeRepository = volRepo, promptStore = InMemoryAdminPromptStore())
            val apiClient = OkHttpCalendarApiClient(baseUrl = server.url("/").toString())

            val vm = CalendarViewModel(
                cacheStore = cacheStore,
                jobCardRepository = jobRepo,
                volumeRepository = volRepo,
                adminPromptRepository = adminRepo,
                clock = FixedClock().buildClock(),
                apiClient = apiClient,
                seedDemoEventsIfEmpty = false,
            )

            // 1. Online refresh caches server event
            vm.refresh(accessToken = "tok-tech", deviceId = "DEV-01")
            val onlineState = vm.uiState.value
            assertFalse(onlineState.isOfflineFallback)
            assertTrue(onlineState.selectedDayEvents.any { it.eventId == "srv-bw-901" })

            // 2. Subsequent offline refresh falls back to cached event cleanly
            vm.setViewMode(CalendarViewMode.WEEK)
            vm.setFilterCategory(CalendarFilterCategory.OPERATOR_LOGS)
            vm.refresh(accessToken = "tok-tech", deviceId = "DEV-01")
            val offlineState = vm.uiState.value
            assertTrue(offlineState.isOfflineFallback)
            assertTrue(offlineState.selectedDayEvents.any { it.eventId == "srv-bw-901" })
            assertEquals(1, offlineState.selectedDaySummary.backwashEventsCount)
            assertNull(offlineState.selectedDayEvents.first { it.eventId == "srv-bw-901" }.billableTotal)
        } finally {
            server.shutdown()
        }
    }
}
