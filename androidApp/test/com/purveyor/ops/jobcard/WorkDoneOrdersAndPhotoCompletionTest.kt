package com.purveyor.ops.jobcard

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.InMemoryTravelLocalStore
import com.purveyor.ops.jobcard.data.InMemoryWorkDoneLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.OkHttpWorkDoneApiTransport
import com.purveyor.ops.jobcard.data.TravelExpenseRepository
import com.purveyor.ops.jobcard.data.WorkDoneRepository
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.WorkDoneApprovalStatus
import com.purveyor.ops.jobcard.domain.WorkDoneCompletionStatus
import com.purveyor.ops.jobcard.domain.WorkDoneLockState
import com.purveyor.ops.jobcard.domain.WorkDoneOriginType
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkDoneOrdersAndPhotoCompletionTest {

    private class FakeTimeSource(
        var wallMs: Long = 1_797_148_800_000L, // 2026-12-13T08:00:00Z
        var monoMs: Long = 500_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
        fun advanceMinutes(minutes: Long) {
            wallMs += minutes * 60_000L
            monoMs += minutes * 60_000L
        }
    }

    private fun buildJob(
        id: String = "jc-work-done-1",
        jobCardNo: String = "JC-2026-9200",
        assetId: String = "RO-WORK-01",
    ): JobCard = JobCard(
        id = id,
        jobCardNo = jobCardNo,
        assetId = assetId,
        assetName = "Highlands Dairy RO Plant",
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
            transportBilledAmount = 2000.0,
        ),
        idempotencyKey = "jc-seed-$id",
        siteLat = -1.1060,
        siteLng = 36.6430,
        geofenceRadiusM = 150.0,
    )

    private fun unlockSiteArrivalAndConfirmPreChecklist(
        vm: JobCardViewModel,
        timeSource: FakeTimeSource,
    ) {
        // Step 3: Complete & confirm Pre-Site Checklist BEFORE departure (locks baseline Work Done READ-ONLY)
        val job = vm.uiState.value.activeJob!!
        job.preChecklist.filter { it.required && !it.checked }.forEach { item ->
            vm.togglePreChecklistItem(item.id, true)
        }
        assertTrue(
            vm.confirmPreSiteChecklistAndProceedToDeparture(),
            "Confirming Pre-Site Checklist should lock baseline Work Done and proceed to Departure",
        )
        // Step 4: Depart for site & verify geolocation on site arrival -> Start Work
        vm.departForSite(
            note = "Departed depot",
            fixOverride = GeoFix(lat = -1.2864, lng = 36.8172, accuracyMeters = 10.0f, isFromMockProvider = false),
        )
        timeSource.advanceMinutes(25)
        val arrived = vm.markArrivedAndSyncGeo(
            fixOverride = GeoFix(lat = -1.10605, lng = 36.64305, accuracyMeters = 8.0f, isFromMockProvider = false),
        )
        assertTrue(arrived?.workStartUnlocked == true, "Arrival should unlock Start-Work Gate")
        val started = vm.transitionToInProgress()
        assertTrue(started, "transitionToInProgress should succeed after Pre-Site Checklist and geo-verified arrival")
    }

    @Test
    fun baselineWorkDoneLocksReadOnlyOnPreSiteChecklistAndBlocksEditsAndDeletes() {
        val timeSource = FakeTimeSource()
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val workDoneRepo = WorkDoneRepository(
            store = InMemoryWorkDoneLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )
        val jobStore = InMemoryJobCardLocalStore()
        val jobRepo = JobCardRepository(localStore = jobStore)
        val seed = buildJob()
        jobRepo.saveLocal(seed)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = timeSource.buildClock(),
            travelRepository = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo),
            workDoneRepository = workDoneRepo,
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(seed.id)

        // Stage Dashboard baseline item before departure
        val staged = vm.stageBaselineWorkItem(
            title = "RO Membrane CIP Chemical Flush",
            description = "Acid & alkaline flush + differential pressure check",
            qty = 1.0,
            unitRate = 8500.0,
            coverageType = CoverageReason.BILLABLE,
        )
        assertNotNull(staged)
        assertTrue(staged.success)
        val baselineId = staged.item!!.workItemId

        // Confirm Pre-Site Checklist -> locks baseline Work Done read-only & posts WORK_DONE_LOCKED
        unlockSiteArrivalAndConfirmPreChecklist(vm, timeSource)

        val state = vm.uiState.value
        assertTrue(state.preDepartureWorkDoneLocked)
        val lockedLine = state.workDoneOrders.first { it.workItemId == baselineId }
        assertEquals(WorkDoneLockState.LOCKED_READ_ONLY, lockedLine.lockState)
        assertEquals(WorkDoneOriginType.PRE_DEPARTURE_BASELINE, lockedLine.originType)

        // Attempt to edit description, qty, or price after lock -> strictly rejected
        val editRes = vm.editWorkItemGuarded(workItemId = baselineId, newTitle = "Tampered Scope", newQty = 3.0)
        assertNotNull(editRes)
        assertFalse(editRes.success, "Locked baseline item must reject edits")

        val priceEditRes = vm.editWorkItemGuarded(workItemId = baselineId, newUnitRate = 100.0, isTechnicianActor = true)
        assertNotNull(priceEditRes)
        assertFalse(priceEditRes.success, "Technicians must never edit prices on mobile")

        val deleteRes = vm.deleteWorkItemGuarded(workItemId = baselineId)
        assertNotNull(deleteRes)
        assertFalse(deleteRes.success, "Locked baseline item must reject deletion")

        // Verify WORK_DONE_LOCKED card posted to channel
        val msgs = chatRepo.listMessages(seed.channelId)
        assertTrue(msgs.any { it.messageKind == ChatMessageKind.WORK_DONE_LOCKED })
    }

    @Test
    fun additionalWorkOrderHasNoMobilePriceAndBlocksCompletionUntilDashboardApproves() {
        val timeSource = FakeTimeSource()
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val workDoneRepo = WorkDoneRepository(
            store = InMemoryWorkDoneLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
        val seed = buildJob(id = "jc-work-done-2")
        jobRepo.saveLocal(seed)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = timeSource.buildClock(),
            travelRepository = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo),
            workDoneRepository = workDoneRepo,
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(seed.id)
        unlockSiteArrivalAndConfirmPreChecklist(vm, timeSource)

        // Technician requests additional work order WITHOUT any price
        val reqRes = vm.requestAdditionalWorkOrder(
            title = "Replace Corroded Pressure Switch",
            description = "Detected corroded switch housing during CIP",
            category = "Corrective",
            qty = 1.0,
            requestEvidencePhotoId = "ev-fault-01",
            requestEvidencePhotoUri = "content://purveyor/fault/switch.jpg",
        )
        assertNotNull(reqRes)
        assertTrue(reqRes.success)
        val addItem = reqRes.item!!
        assertEquals(WorkDoneOriginType.ADDITIONAL_WORK_ORDER, addItem.originType)
        assertEquals(WorkDoneApprovalStatus.PENDING_APPROVAL, addItem.approvalStatus)
        assertNull(addItem.unitRate, "Mobile request must have null unitRate until Dashboard prices it")
        assertEquals(0.0, addItem.lineTotal, 0.001)

        // Attempting to complete while PENDING_APPROVAL (even WITH a photo) MUST fail
        val blockedComp = vm.completeWorkDoneWithPhoto(
            workItemId = addItem.workItemId,
            completionPhotoId = "photo-premature-01",
            completionPhotoLocalUri = "content://purveyor/after/switch.jpg",
        )
        assertNotNull(blockedComp)
        assertFalse(blockedComp.success, "Unapproved additional work order cannot be completed")

        // Unapproved item contributes 0 KES to billing
        assertEquals(0.0, vm.uiState.value.liveCostBreakdown.workDoneBillableTotal, 0.01)

        // Rejected order also blocks completion
        val rejReq = vm.requestAdditionalWorkOrder(title = "Optional Paint Touch-Up", qty = 1.0)!!
        val rejId = rejReq.item!!.workItemId
        vm.rejectAdditionalWorkDoneOrder(workItemId = rejId, rejectionReason = "Out of scope")
        val blockedRej = vm.completeWorkDoneWithPhoto(
            workItemId = rejId,
            completionPhotoId = "photo-rejected-01",
            completionPhotoLocalUri = "content://purveyor/after/paint.jpg",
        )
        assertNotNull(blockedRej)
        assertFalse(blockedRej.success, "Rejected work order cannot be completed")

        // Verify WORK_DONE_ORDER_REQUESTED card emitted
        val msgs = chatRepo.listMessages(seed.channelId)
        assertTrue(msgs.any { it.messageKind == ChatMessageKind.WORK_DONE_ORDER_REQUESTED })
    }

    @Test
    fun photoGatedCompletionUpdatesBillingRedactsChatForOperatorAndExcludesWarranty() {
        val timeSource = FakeTimeSource()
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val workDoneRepo = WorkDoneRepository(
            store = InMemoryWorkDoneLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
        val seed = buildJob(id = "jc-work-done-3")
        jobRepo.saveLocal(seed)

        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = timeSource.buildClock(),
            travelRepository = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo),
            workDoneRepository = workDoneRepo,
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(seed.id)

        val base = vm.stageBaselineWorkItem(
            title = "RO Membrane CIP Flush",
            qty = 1.0,
            unitRate = 9000.0,
            coverageType = CoverageReason.BILLABLE,
        )!!.item!!
        unlockSiteArrivalAndConfirmPreChecklist(vm, timeSource)

        // Request 2 additional orders: one Billable (6,500 KES), one Warranty (4,000 KES)
        val addBill = vm.requestAdditionalWorkOrder(title = "Replace Pressure Switch", qty = 1.0)!!.item!!
        val addWarr = vm.requestAdditionalWorkOrder(title = "Reseat Warranty Pump Seal", qty = 1.0)!!.item!!

        // Dashboard Admin approves & sets KES prices
        val appBill = vm.applyDashboardWorkDoneApproval(
            workItemId = addBill.workItemId,
            approvedUnitRate = 6500.0,
            coverageType = CoverageReason.BILLABLE,
        )!!
        assertTrue(appBill.success)
        assertEquals(6500.0, appBill.item!!.unitRate)

        val appWarr = vm.applyDashboardWorkDoneApproval(
            workItemId = addWarr.workItemId,
            approvedUnitRate = 4000.0,
            coverageType = CoverageReason.WARRANTY,
        )!!
        assertTrue(appWarr.success)

        // Before photo completion, billable work done MUST remain 0.0 KES
        assertEquals(0.0, vm.uiState.value.liveCostBreakdown.workDoneBillableTotal, 0.01)

        // Completing WITHOUT a photo MUST fail
        val noPhoto = vm.completeWorkDoneWithPhoto(
            workItemId = base.workItemId,
            completionPhotoId = "",
            completionPhotoLocalUri = null,
        )!!
        assertFalse(noPhoto.success, "Completion without photo must be blocked")

        // Complete all 3 WITH photos
        val c1 = vm.completeWorkDoneWithPhoto(
            workItemId = base.workItemId,
            completionPhotoId = "att-after-cip",
            completionPhotoLocalUri = "content://purveyor/after/cip.jpg",
            completionPhotoRemoteUrl = "https://backend.devartist.art/media/cip.jpg",
        )!!
        assertTrue(c1.success)
        assertEquals(WorkDoneCompletionStatus.COMPLETED, c1.item!!.completionStatus)

        val c2 = vm.completeWorkDoneWithPhoto(
            workItemId = addBill.workItemId,
            completionPhotoId = "att-after-switch",
            completionPhotoLocalUri = "content://purveyor/after/switch.jpg",
            completionPhotoRemoteUrl = "https://backend.devartist.art/media/switch.jpg",
        )!!
        assertTrue(c2.success)

        val c3 = vm.completeWorkDoneWithPhoto(
            workItemId = addWarr.workItemId,
            completionPhotoId = "att-after-warr",
            completionPhotoLocalUri = "content://purveyor/after/warr.jpg",
            completionPhotoRemoteUrl = "https://backend.devartist.art/media/warr.jpg",
        )!!
        assertTrue(c3.success)

        // Billing totals: 9,000 + 6,500 = 15,500 billable; 4,000 Warranty covered; + 2,000 transport = 17,500 grand total
        val breakdown = vm.uiState.value.liveCostBreakdown
        assertEquals(15_500.0, breakdown.workDoneBillableTotal, 0.01)
        assertEquals(4_000.0, breakdown.workDoneCoveredTotal, 0.01)
        assertEquals(17_500.0, breakdown.grandTotal, 0.01)

        // Verify WORK_DONE_PHOTO_COMPLETED cards emitted & properly redacted for OPERATOR
        val rawCompletedCards = chatRepo.listMessages(seed.channelId)
            .filter { it.messageKind == ChatMessageKind.WORK_DONE_PHOTO_COMPLETED }
        assertEquals(3, rawCompletedCards.size)

        val operatorCards = ChatPrivacyRedactor.filterMessagesForViewer(rawCompletedCards, ChatViewerRole.OPERATOR)
        assertEquals(3, operatorCards.size)
        for (card in operatorCards) {
            assertFalse(card.bodyText.contains("KES"), "Operator view must not leak KES pricing: ${card.bodyText}")
            val payload = card.parsedPayload()
            assertFalse(payload.has("unit_rate"), "Operator payload must strip unit_rate")
            assertFalse(payload.has("line_total"), "Operator payload must strip line_total")
            assertEquals("COMPLETED", payload.optString("completion_status"))
            assertTrue(card.attachmentUrl != null || card.attachmentLocalUri != null, "Thumbnail photo must remain visible")
        }
    }

    @Test
    fun offlineWorkDoneQueueReplaysIdempotentlyViaMockWebServer() {
        val server = MockWebServer()
        server.start()
        try {
            val timeSource = FakeTimeSource()
            val seed = buildJob(id = "jc-work-sync-1")

            fun okSummaryJson(): String = JSONObject()
                .put("summary", JSONObject().put("job_card_id", seed.id).put("pre_departure_work_done_locked", true).put("work_done_items", org.json.JSONArray()))
                .toString()

            // Expect 3 POST calls: lock-pre-departure, additional request, complete-with-photo
            repeat(3) {
                server.enqueue(MockResponse().setResponseCode(200).setBody(okSummaryJson()))
            }

            val transport = OkHttpWorkDoneApiTransport(baseUrl = server.url("/").toString().trimEnd('/'))
            val workDoneRepo = WorkDoneRepository(
                store = InMemoryWorkDoneLocalStore(),
                transport = transport,
                clock = timeSource,
            )

            // Queue 3 offline actions
            val base = workDoneRepo.stageBaselineWorkItem(
                jobCard = seed,
                title = "Sanitize RO Vessels",
                qty = 1.0,
                unitRate = 5500.0,
            ).item!!
            workDoneRepo.confirmPreSiteChecklistAndLock(seed, confirmedByName = "Kevin Wasonga")
            workDoneRepo.requestAdditionalWorkOrder(seed, title = "Flush Dosing Line", qty = 1.0)
            workDoneRepo.completeWorkDoneWithPhoto(
                jobCard = seed,
                workItemId = base.workItemId,
                completionPhotoId = "att-sync-photo-01",
                completionPhotoLocalUri = "content://purveyor/after/vessels.jpg",
            )
            assertEquals(3, workDoneRepo.pendingSyncCount())

            // Flush offline queue against MockWebServer
            val report = workDoneRepo.flushPendingWorkDoneActions(
                authToken = "tok-tech-123",
                deviceId = "dev-android-01",
            )
            assertEquals(3, report.syncedCount)
            assertEquals(0, report.failedCount)
            assertEquals(0, report.remainingCount)

            val r1 = server.takeRequest()
            val r2 = server.takeRequest()
            val r3 = server.takeRequest()
            assertTrue(r1.path!!.endsWith("/work-done/lock-pre-departure"))
            assertTrue(r2.path!!.endsWith("/work-done/additional"))
            assertTrue(r3.path!!.endsWith("/work-done/${base.workItemId}/complete"))
            assertNotNull(r1.getHeader("X-Idempotency-Key"))
            assertNotNull(r2.getHeader("X-Idempotency-Key"))
            assertNotNull(r3.getHeader("X-Idempotency-Key"))
            assertEquals("Bearer tok-tech-123", r3.getHeader("Authorization"))
            assertEquals("dev-android-01", r3.getHeader("X-Device-Id"))

            // Verify additional work request JSON sent to server NEVER includes unit_rate or price
            val addReqBody = JSONObject(r2.body.readUtf8())
            assertFalse(addReqBody.has("unit_rate"), "Mobile additional work request payload must never include unit_rate")
            assertFalse(addReqBody.has("line_total"), "Mobile additional work request payload must never include line_total")
        } finally {
            server.shutdown()
        }
    }
}
