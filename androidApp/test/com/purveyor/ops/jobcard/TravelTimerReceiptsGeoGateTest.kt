package com.purveyor.ops.jobcard

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.InMemoryTravelLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.OkHttpTravelApiTransport
import com.purveyor.ops.jobcard.data.TravelExpenseRepository
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.GeoSyncStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.ReceiptCategory
import com.purveyor.ops.jobcard.domain.ReceiptUploadStatus
import com.purveyor.ops.jobcard.domain.TransportRangeStatus
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TravelTimerReceiptsGeoGateTest {

    private class FakeTimeSource(
        var wallMs: Long = 1_797_148_800_000L, // 2026-12-13T08:00:00Z
        var monoMs: Long = 100_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
        fun advanceMinutes(minutes: Long) {
            wallMs += minutes * 60_000L
            monoMs += minutes * 60_000L
        }
    }

    private fun buildGeofencedJob(
        id: String = "jc-limuru-1",
        jobCardNo: String = "JC-2026-9001",
        assetId: String = "RO-LIMURU-01",
        siteLat: Double? = -1.1060,
        siteLng: Double? = 36.6430,
        geofenceRadiusM: Double = 150.0,
        minTransport: Double? = 1500.0,
        maxTransport: Double? = 3000.0,
    ): JobCard = JobCard(
        id = id,
        jobCardNo = jobCardNo,
        assetId = assetId,
        assetName = if (assetId.isNotBlank()) "Highlands Dairy RO Plant" else "Standalone Job",
        systemType = "RO Plant",
        clientName = "Highlands Dairy Ltd",
        erpnextCustomerId = "CUST-HIGHLANDS",
        siteName = "Limuru Bottling Plant",
        siteLocation = "Limuru, Kiambu",
        scheduledTimeLabel = "09:00 EAT",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.HIGH,
        status = JobCardStatus.ACCEPTED,
        billingConfig = BillingConfig(
            currency = "KES",
            hourlyLaborRate = 3500.0,
            transportMinAmount = minTransport,
            transportMaxAmount = maxTransport,
            transportBilledAmount = 2500.0,
        ),
        idempotencyKey = "jc-seed-$id",
        siteLat = siteLat,
        siteLng = siteLng,
        geofenceRadiusM = geofenceRadiusM,
    )

    @Test
    fun startWorkGateBlocksUntilDepartedArrivedAndSiteGeofenceMatched() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(
            store = InMemoryTravelLocalStore(),
            chatRepository = chatRepo,
        )

        val job = buildGeofencedJob()
        jobRepo.saveLocal(job)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            currentTechnicianId = { "tech-k-wasonga-1176" },
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(job.id)
        assertEquals(JobCardWorkflowScreen.PRE_SITE_CHECKLIST, vm.uiState.value.currentScreen)

        // 0. Departure is blocked before Pre-Site Safety & Readiness Checklist is confirmed
        val depotFix = GeoFix(lat = -1.2864, lng = 36.8172, accuracyMeters = 12f, isFromMockProvider = false)
        assertEquals(null, vm.departForSite(note = "Premature departure", fixOverride = depotFix))
        assertNotNull(vm.uiState.value.errorMessage)

        // Complete Step 3 (Pre-Site Checklist) -> unlocks Step 4 (Departure & Arrival)
        vm.uiState.value.activeJob!!.preChecklist.forEach { item ->
            vm.togglePreChecklistItem(item.id, true)
        }
        assertTrue(vm.confirmPreSiteChecklistAndProceedToDeparture())
        assertEquals(JobCardWorkflowScreen.TRAVEL_MILESTONES, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.PRE_CHECKLIST, vm.uiState.value.activeJob?.status)

        // 1. Before departure -> gate is LOCKED, transitionToInProgress throws at domain level & returns false in VM
        assertFalse(vm.uiState.value.startWorkGate.workStartUnlocked)
        assertFalse(vm.uiState.value.startWorkGate.departed)
        assertFailsWith<IllegalStateException> {
            JobCardStateMachine.transitionToInProgress(vm.uiState.value.activeJob!!, null)
        }
        assertFalse(vm.transitionToInProgress())
        assertEquals(JobCardWorkflowScreen.TRAVEL_MILESTONES, vm.uiState.value.currentScreen)

        // 2. Depart for Site -> starts live monotonic timer & emits TRAVEL_DEPARTED card
        val depSession = vm.departForSite(note = "Via Waiyaki Way", fixOverride = depotFix)
        assertNotNull(depSession)
        assertTrue(depSession.hasDeparted)
        assertFalse(depSession.workStartUnlocked)
        assertEquals(JobCardStatus.EN_ROUTE, vm.uiState.value.activeJob?.status)

        // Advance 20 minutes en route -> live travel timer reads 00:20:00
        timeSource.advanceMinutes(20)
        vm.refreshLiveTravelTick()
        assertEquals(20L * 60_000L, vm.uiState.value.liveTravelElapsedMs)
        assertEquals("00:20:00", TravelExpenseEvaluator.formatDurationHms(vm.uiState.value.liveTravelElapsedMs))

        // Still blocked while en route
        assertFalse(vm.transitionToInProgress())
        assertFalse(vm.uiState.value.startWorkGate.workStartUnlocked)

        // 3. Attempt arrival ~890m away from site -> OUT_OF_RANGE, keeps Start Work LOCKED
        val farFix = GeoFix(lat = -1.1140, lng = 36.6430, accuracyMeters = 10f, isFromMockProvider = false)
        val farSession = vm.markArrivedAndSyncGeo(fixOverride = farFix)
        assertNotNull(farSession)
        assertEquals(GeoSyncStatus.OUT_OF_RANGE, farSession.geoSyncStatus)
        assertFalse(farSession.workStartUnlocked)
        assertTrue((farSession.distanceToSiteM ?: 0.0) > 500.0)
        assertFalse(vm.transitionToInProgress())

        // 4. Attempt arrival at site with Mock GPS enabled -> MOCK_FLAGGED, keeps Start Work LOCKED
        val spoofedFix = GeoFix(lat = -1.1060, lng = 36.6430, accuracyMeters = 8f, isFromMockProvider = true)
        val spoofSession = vm.markArrivedAndSyncGeo(fixOverride = spoofedFix)
        assertNotNull(spoofSession)
        assertEquals(GeoSyncStatus.MOCK_FLAGGED, spoofSession.geoSyncStatus)
        assertFalse(spoofSession.workStartUnlocked)
        assertFalse(vm.transitionToInProgress())

        // 5. Advance another 25 mins (total 45 mins) and arrive ~33m from site with valid GPS -> MATCHED & UNLOCKED!
        timeSource.advanceMinutes(25)
        val siteFix = GeoFix(lat = -1.1063, lng = 36.6430, accuracyMeters = 12f, isFromMockProvider = false)
        val matchedSession = vm.markArrivedAndSyncGeo(fixOverride = siteFix)
        assertNotNull(matchedSession)
        assertEquals(GeoSyncStatus.MATCHED, matchedSession.geoSyncStatus)
        assertTrue(matchedSession.workStartUnlocked)
        assertEquals(45L * 60_000L, matchedSession.travelDurationMs)
        assertTrue(vm.uiState.value.startWorkGate.workStartUnlocked)
        assertEquals(JobCardStatus.ARRIVED, vm.uiState.value.activeJob?.status)

        // 6. Start On-Site Work directly from Step 4 (Travel & Arrival) -> enters Step 5 (ACTIVE_WORK)!
        assertTrue(vm.transitionToInProgress())
        assertEquals(JobCardStatus.IN_PROGRESS, vm.uiState.value.activeJob?.status)
        assertEquals(JobCardWorkflowScreen.ACTIVE_WORK, vm.uiState.value.currentScreen)

        // Verify channel contains 1 TRAVEL_DEPARTED and 1 TRAVEL_ARRIVED card (and none for failed OUT_OF_RANGE / MOCK attempts)
        val channelMsgs = chatRepo.listMessages("asset-RO-LIMURU-01")
        assertEquals(1, channelMsgs.count { it.messageKind == ChatMessageKind.TRAVEL_DEPARTED })
        assertEquals(1, channelMsgs.count { it.messageKind == ChatMessageKind.TRAVEL_ARRIVED })
    }

    @Test
    fun supervisorGeoOverrideUnlocksGateWithDocumentedReason() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo)

        val job = buildGeofencedJob(id = "jc-ovr-1", jobCardNo = "JC-OVR-1", assetId = "RO-LIMURU-01")
        jobRepo.saveLocal(job)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            currentTechnicianId = { "tech-01" },
            currentTechnicianName = { "Daniel Mwangi" },
        )
        vm.openJob(job.id)
        vm.uiState.value.activeJob!!.preChecklist.forEach { vm.togglePreChecklistItem(it.id, true) }
        assertTrue(vm.confirmPreSiteChecklistAndProceedToDeparture())
        vm.departForSite(fixOverride = GeoFix(-1.2864, 36.8172, 12f, false))

        // Short / empty reason is rejected
        assertEquals(null, vm.requestSupervisorGeoOverride(reason = "gps"))
        assertFalse(vm.uiState.value.startWorkGate.workStartUnlocked)

        // Valid documented supervisor override unlocks gate
        timeSource.advanceMinutes(30)
        val overridden = vm.requestSupervisorGeoOverride(
            reason = "Indoor underground pump room blocking satellite fix",
            approvedBy = "Ops Supervisor Jane",
        )
        assertNotNull(overridden)
        assertEquals(GeoSyncStatus.ADMIN_OVERRIDE, overridden.geoSyncStatus)
        assertTrue(overridden.workStartUnlocked)
        assertTrue(vm.uiState.value.startWorkGate.workStartUnlocked)

        assertTrue(vm.transitionToInProgress())
        assertEquals(JobCardStatus.IN_PROGRESS, vm.uiState.value.activeJob?.status)
    }

    @Test
    fun multipleReceiptsSumAccuratelyValidateRangeAndRedactForOperators() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo)

        // Approved range: [1500, 3000] KES
        val job = buildGeofencedJob(
            id = "jc-rcpt-1",
            jobCardNo = "JC-RCPT-1",
            assetId = "RO-LIMURU-01",
            minTransport = 1500.0,
            maxTransport = 3000.0,
        )
        jobRepo.saveLocal(job)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            currentTechnicianId = { "tech-01" },
            currentTechnicianName = { "Daniel Mwangi" },
        )
        vm.openJob(job.id)

        // 1. Receipt 1: Fuel KES 1,000 -> BELOW_MIN
        val s1 = vm.addOrUpdateTransportReceipt(
            amount = 1000.0,
            category = ReceiptCategory.FUEL,
            note = "Total Energies Limuru Rd",
            localPhotoUri = "/cache/fuel_1.jpg",
        )
        assertNotNull(s1)
        assertEquals(1000.0, s1.totalReceiptsAmount, 0.01)
        assertEquals(TransportRangeStatus.BELOW_MIN, s1.transportRangeStatus)

        // 2. Receipt 2: Toll KES 800 -> Total 1,800 -> WITHIN_RANGE [1500, 3000]
        val s2 = vm.addOrUpdateTransportReceipt(
            amount = 800.0,
            category = ReceiptCategory.TOLL,
            note = "Expressway toll",
        )
        assertNotNull(s2)
        assertEquals(1800.0, s2.totalReceiptsAmount, 0.01)
        assertEquals(TransportRangeStatus.WITHIN_RANGE, s2.transportRangeStatus)
        val tollId = s2.receipts.first { it.categoryLabel == ReceiptCategory.TOLL }.receiptId

        // 3. Receipt 3: Fare KES 1,500 -> Total 3,300 -> ABOVE_MAX_FLAGGED (> 3000)
        val s3 = vm.addOrUpdateTransportReceipt(
            amount = 1500.0,
            category = ReceiptCategory.FARE,
            note = "Matatu + Boda last mile",
        )
        assertNotNull(s3)
        assertEquals(3300.0, s3.totalReceiptsAmount, 0.01)
        assertEquals(TransportRangeStatus.ABOVE_MAX_FLAGGED, s3.transportRangeStatus)
        assertEquals(3, s3.receipts.size)
        val fareId = s3.receipts.first { it.categoryLabel == ReceiptCategory.FARE }.receiptId

        // 4. Edit Receipt 3 to KES 900 -> Total 2,700 -> WITHIN_RANGE
        val s4 = vm.addOrUpdateTransportReceipt(
            amount = 900.0,
            category = ReceiptCategory.FARE,
            note = "Boda last mile (corrected)",
            receiptIdOverride = fareId,
        )
        assertNotNull(s4)
        assertEquals(2700.0, s4.totalReceiptsAmount, 0.01)
        assertEquals(TransportRangeStatus.WITHIN_RANGE, s4.transportRangeStatus)

        // 5. Remove Receipt 2 (Toll 800) -> Total 1,900 -> WITHIN_RANGE
        vm.removeTransportReceipt(tollId)
        val afterRemove = vm.uiState.value.activeTravelSession
        assertNotNull(afterRemove)
        assertEquals(1900.0, afterRemove.totalReceiptsAmount, 0.01)
        assertEquals(2, afterRemove.receipts.size)
        assertEquals(TransportRangeStatus.WITHIN_RANGE, afterRemove.transportRangeStatus)
        assertEquals(1900.0, vm.uiState.value.activeJob?.billingConfig?.actualReceiptCost ?: 0.0, 0.01)

        // 6. Verify TRANSPORT_COST_UPDATE cards were emitted and redacted for QR-scoped Operator role
        val rawMsgs = chatRepo.listMessages("asset-RO-LIMURU-01")
        val costCards = rawMsgs.filter { it.messageKind == ChatMessageKind.TRANSPORT_COST_UPDATE }
        assertTrue(costCards.size >= 4)

        val operatorView = ChatPrivacyRedactor.filterMessagesForViewer(costCards, ChatViewerRole.OPERATOR)
        assertEquals(costCards.size, operatorView.size)
        operatorView.forEach { msg ->
            val payload = msg.parsedPayload()
            assertFalse(payload.has("total_receipts_amount"))
            assertFalse(payload.has("transport_min_amount"))
            assertFalse(payload.has("transport_max_amount"))
            assertFalse(payload.has("receipts"))
            assertFalse(msg.bodyText.contains("KES"))
        }
    }

    @Test
    fun channelCardsIdempotentAndOfflineQueueReplaysToBackendWithoutDuplicates() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
            val travelStore = InMemoryTravelLocalStore()
            val travelRepo = TravelExpenseRepository(
                store = travelStore,
                transport = OkHttpTravelApiTransport(baseUrl = baseUrl),
                chatRepository = chatRepo,
                baseUrl = baseUrl,
            )

            // Standalone Job Card (no asset -> posts to #job-JC-STANDALONE-77)
            val standaloneJob = buildGeofencedJob(
                id = "jc-standalone-77",
                jobCardNo = "JC-STANDALONE-77",
                assetId = "",
                siteLat = -1.2921,
                siteLng = 36.8219,
                geofenceRadiusM = 200.0,
            )

            // 1. Offline depart + replay same idempotencyKey -> zero duplicate channel cards
            val dep1 = travelRepo.departForSite(
                jobCard = standaloneJob,
                technicianId = "tech-01",
                technicianName = "Daniel Mwangi",
                fix = GeoFix(-1.2800, 36.8100, 10f, false),
                deviceTimestampIsoUtc = "2026-12-13T08:00:00Z",
                monotonicElapsedMs = 100_000L,
                idempotencyKey = "dep-idem-77",
            )
            travelRepo.departForSite(
                jobCard = standaloneJob,
                technicianId = "tech-01",
                technicianName = "Daniel Mwangi",
                fix = GeoFix(-1.2800, 36.8100, 10f, false),
                deviceTimestampIsoUtc = "2026-12-13T08:00:00Z",
                monotonicElapsedMs = 100_000L,
                idempotencyKey = "dep-idem-77",
            )

            // 2. Offline receipt + replay same idempotencyKey -> zero duplicate receipt or channel card
            travelRepo.addOrUpdateReceipt(
                jobCard = standaloneJob,
                technicianId = "tech-01",
                technicianName = "Daniel Mwangi",
                amount = 1850.0,
                categoryLabel = ReceiptCategory.FUEL,
                note = "Shell Westlands",
                capturedAtDeviceIsoUtc = "2026-12-13T08:15:00Z",
                idempotencyKey = "rcpt-idem-77",
            )
            travelRepo.addOrUpdateReceipt(
                jobCard = standaloneJob,
                technicianId = "tech-01",
                technicianName = "Daniel Mwangi",
                amount = 1850.0,
                categoryLabel = ReceiptCategory.FUEL,
                note = "Shell Westlands",
                capturedAtDeviceIsoUtc = "2026-12-13T08:15:00Z",
                idempotencyKey = "rcpt-idem-77",
            )

            // 3. Offline arrival matching site geofence
            travelRepo.markArrivedAndSyncGeo(
                jobCard = standaloneJob,
                technicianId = "tech-01",
                technicianName = "Daniel Mwangi",
                fix = GeoFix(-1.2920, 36.8219, 10f, false),
                deviceTimestampIsoUtc = "2026-12-13T08:30:00Z",
                monotonicElapsedMs = 100_000L + 30 * 60_000L,
                idempotencyKey = "arr-idem-77",
            )

            // Verify standalone channel #job-JC-STANDALONE-77 has exactly 1 of each card
            val jobChannelMsgs = chatRepo.listMessages("job-JC-STANDALONE-77")
            assertEquals(1, jobChannelMsgs.count { it.messageKind == ChatMessageKind.TRAVEL_DEPARTED })
            assertEquals(1, jobChannelMsgs.count { it.messageKind == ChatMessageKind.TRANSPORT_COST_UPDATE })
            assertEquals(1, jobChannelMsgs.count { it.messageKind == ChatMessageKind.TRAVEL_ARRIVED })
            assertEquals(3, travelRepo.pendingActionCount())

            // Enqueue MockWebServer responses for DEPART, ADD_RECEIPT, ARRIVE
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject()
                        .put("deduplicated", false)
                        .put("server_time_utc", "2026-12-13T08:00:02Z")
                        .toString(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject()
                        .put("deduplicated", false)
                        .put(
                            "receipt",
                            JSONObject()
                                .put("receipt_id", "rcpt-srv-77")
                                .put("idempotency_key", "rcpt-idem-77")
                                .put("travel_id", dep1.travelId)
                                .put("job_card_id", standaloneJob.id)
                                .put("amount", 1850.0)
                                .put("currency", "KES")
                                .put("category_label", "Fuel")
                                .put("note", "Shell Westlands")
                                .put("captured_at_device", "2026-12-13T08:15:00Z")
                                .put("server_received_at", "2026-12-13T08:15:03Z")
                                .put("upload_status", "Synced"),
                        )
                        .toString(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject()
                        .put("deduplicated", false)
                        .put("server_time_utc", "2026-12-13T08:30:02Z")
                        .toString(),
                ),
            )

            val outcome = travelRepo.flushPendingTravelActions(
                accessToken = "tok-test",
                deviceId = "DEV-TEST-77",
            )
            assertEquals(3, outcome.syncedCount)
            assertEquals(0, outcome.failedCount)
            assertEquals(0, travelRepo.pendingActionCount())

            // Verify HTTP requests & idempotency headers
            val req1 = server.takeRequest()
            assertEquals("/api/ops/job-cards/jc-standalone-77/travel/depart", req1.path)
            assertEquals("dep-idem-77", req1.getHeader("X-Idempotency-Key"))
            assertEquals("Bearer tok-test", req1.getHeader("Authorization"))

            val req2 = server.takeRequest()
            assertEquals("/api/ops/job-cards/jc-standalone-77/travel/receipts", req2.path)
            assertEquals("rcpt-idem-77", req2.getHeader("X-Idempotency-Key"))

            val req3 = server.takeRequest()
            assertEquals("/api/ops/job-cards/jc-standalone-77/travel/arrive", req3.path)
            assertEquals("arr-idem-77", req3.getHeader("X-Idempotency-Key"))

            // Reconciled receipt is marked SYNCED with canonical server ID
            val finalSession = travelRepo.getTravelSession(standaloneJob.id)
            assertNotNull(finalSession)
            assertEquals(1, finalSession.receipts.size)
            assertEquals("rcpt-srv-77", finalSession.receipts.first().receiptId)
            assertEquals(ReceiptUploadStatus.SYNCED, finalSession.receipts.first().uploadStatus)
        } finally {
            server.shutdown()
        }
    }
}
