package com.purveyor.ops.jobcard

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.InMemoryPartOrderLocalStore
import com.purveyor.ops.jobcard.data.InMemoryTravelLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.OkHttpPartOrderApiTransport
import com.purveyor.ops.jobcard.data.PartOrderRepository
import com.purveyor.ops.jobcard.data.TravelExpenseRepository
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.DeliveryPricingMode
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.PartApprovalStatus
import com.purveyor.ops.jobcard.domain.PartOrderEvaluator
import com.purveyor.ops.jobcard.domain.PartOrderLockState
import com.purveyor.ops.jobcard.domain.PartOrderOriginType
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PartOrderAndDeliveryTimerTest {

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
        id: String = "jc-part-order-1",
        jobCardNo: String = "JC-2026-9100",
        assetId: String = "RO-LIMURU-01",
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

    private fun unlockSiteArrivalAndPreChecklist(
        vm: JobCardViewModel,
        timeSource: FakeTimeSource,
        siteFix: GeoFix = GeoFix(lat = -1.10605, lng = 36.64305, accuracyMeters = 8.0f, isFromMockProvider = false),
    ) {
        // Step 3: Complete & confirm Pre-Site Checklist BEFORE departure (locks baseline parts READ-ONLY)
        val job = vm.uiState.value.activeJob!!
        job.preChecklist.forEach { item ->
            vm.togglePreChecklistItem(item.id, true)
        }
        assertTrue(vm.confirmPreSiteChecklistAndProceedToDeparture())
        // Step 4: Depart for site & verify geolocation on site arrival
        vm.departForSite(
            note = "Departed depot",
            fixOverride = GeoFix(lat = -1.2864, lng = 36.8172, accuracyMeters = 10.0f, isFromMockProvider = false),
        )
        timeSource.advanceMinutes(30)
        val arrived = vm.markArrivedAndSyncGeo(fixOverride = siteFix)
        assertNotNull(arrived)
        assertTrue(arrived.workStartUnlocked)
    }

    @Test
    fun baselinePartLockEnforcesReadOnlyAndEmitsChannelCard() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo)
        val partOrderRepo = PartOrderRepository(
            store = InMemoryPartOrderLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )

        val job = buildJob()
        jobRepo.saveLocal(job)
        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            partOrderRepository = partOrderRepo,
            currentTechnicianId = { "tech-k-wasonga-1176" },
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(job.id)

        // 1. Rejects dashboard price below ERP floor
        val invalidFloor = vm.stageBaselinePart(
            erpnextItemCode = "PART-MEM-4040",
            itemName = "4040 RO Membrane",
            qty = 1.0,
            erpUnitPrice = 14500.0,
            dashboardUnitPrice = 12000.0,
        )
        assertNotNull(invalidFloor)
        assertFalse(invalidFloor.success)
        assertNotNull(vm.uiState.value.errorMessage)

        // 2. Stages two baseline parts and allows draft edit & delete before lock
        val first = vm.stageBaselinePart(
            erpnextItemCode = "PART-MEM-4040",
            itemName = "4040 RO Membrane",
            qty = 1.0,
            erpUnitPrice = 14500.0,
            dashboardUnitPrice = 15500.0,
        )!!
        assertTrue(first.success)
        val second = vm.stageBaselinePart(
            erpnextItemCode = "PART-SED-5M",
            itemName = "5-Micron Sediment Filter",
            qty = 2.0,
            erpUnitPrice = 1200.0,
            dashboardUnitPrice = 1500.0,
        )!!
        assertTrue(second.success)

        val edited = vm.updatePartOrderItem(first.item!!.partOrderLineId, newQty = 2.0)!!
        assertTrue(edited.success)
        assertEquals(31000.0, edited.item!!.lineSubtotal, 0.01)

        val deleted = vm.deletePartOrderItem(second.item!!.partOrderLineId)!!
        assertTrue(deleted.success)
        assertEquals(1, vm.uiState.value.partOrderItems.size)

        // 3. Complete Step 3 (Pre-Site Checklist -> locks baseline READ-ONLY) + Step 4 (Travel & Site Arrival) -> Start Work
        unlockSiteArrivalAndPreChecklist(vm, timeSource)
        assertTrue(vm.transitionToInProgress())
        assertEquals(JobCardWorkflowScreen.ACTIVE_WORK, vm.uiState.value.currentScreen)
        assertTrue(vm.uiState.value.preDeparturePartsLocked)
        assertEquals(
            PartOrderLockState.LOCKED_READ_ONLY,
            vm.uiState.value.partOrderItems.first().lockState,
        )

        // 4. Subsequent direct mutations to locked baseline are rejected
        val editAfterLock = vm.updatePartOrderItem(first.item.partOrderLineId, newQty = 5.0)!!
        assertFalse(editAfterLock.success)
        assertTrue(editAfterLock.errorMessage!!.contains("LOCKED_READ_ONLY"))

        val deleteAfterLock = vm.deletePartOrderItem(first.item.partOrderLineId)!!
        assertFalse(deleteAfterLock.success)
        assertTrue(deleteAfterLock.errorMessage!!.contains("LOCKED_READ_ONLY"))

        val stageAfterLock = vm.stageBaselinePart(
            erpnextItemCode = "PART-EXTRA",
            itemName = "Late Baseline Attempt",
            qty = 1.0,
            erpUnitPrice = 1000.0,
            dashboardUnitPrice = 1000.0,
        )!!
        assertFalse(stageAfterLock.success)
        assertTrue(stageAfterLock.errorMessage!!.contains("LOCKED_READ_ONLY"))

        // 5. PART_ORDER_LOCKED card emitted to the asset channel
        val messages = chatRepo.listMessages(job.channelId)
        assertTrue(messages.any { it.messageKind == ChatMessageKind.PART_ORDER_LOCKED })
    }

    @Test
    fun additionalPartRequiresApprovalStartsDeliveryTimerAndRespectsCoverage() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo)
        val partOrderRepo = PartOrderRepository(
            store = InMemoryPartOrderLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )

        val job = buildJob(id = "jc-part-order-2")
        jobRepo.saveLocal(job)
        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            partOrderRepository = partOrderRepo,
            currentTechnicianId = { "tech-k-wasonga-1176" },
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(job.id)
        unlockSiteArrivalAndPreChecklist(vm, timeSource)
        assertTrue(vm.transitionToInProgress())

        val baselineGrandTotal = vm.uiState.value.liveCostBreakdown.grandTotal

        // Request 1: Billable additional part (2 × 4800 = 9600 KES)
        val reqBillable = vm.requestAdditionalPart(
            erpnextItemCode = "PART-SOL-VALVE",
            itemName = "24V Brass Solenoid Valve",
            qty = 2.0,
            erpUnitPrice = 4200.0,
            dashboardUnitPrice = 4800.0,
            coverageType = CoverageReason.BILLABLE,
            photoAttachmentId = "att-valve-001",
        )!!
        assertTrue(reqBillable.success)
        assertEquals(PartOrderOriginType.ADDITIONAL_REQUESTED, reqBillable.item!!.originType)
        assertEquals(PartApprovalStatus.PENDING_APPROVAL, reqBillable.item.approvalStatus)

        // Request 2: Warranty additional part (excluded from billable total)
        val reqWarranty = vm.requestAdditionalPart(
            erpnextItemCode = "PART-SEAL-KIT",
            itemName = "Pump Mechanical Seal",
            qty = 1.0,
            erpUnitPrice = 3000.0,
            dashboardUnitPrice = 3000.0,
            coverageType = CoverageReason.WARRANTY,
        )!!
        assertTrue(reqWarranty.success)

        // Request 3: To be rejected
        val reqReject = vm.requestAdditionalPart(
            erpnextItemCode = "PART-GAUGE",
            itemName = "Extra Pressure Gauge",
            qty = 1.0,
            erpUnitPrice = 2000.0,
            dashboardUnitPrice = 2200.0,
        )!!
        assertTrue(reqReject.success)

        // While PENDING_APPROVAL, none are included in billable totals
        assertEquals(0.0, vm.uiState.value.liveCostBreakdown.additionalPartsBillableTotal, 0.01)
        assertEquals(baselineGrandTotal, vm.uiState.value.liveCostBreakdown.grandTotal, 0.01)

        // Reject Request 3
        val rejected = vm.rejectAdditionalPart(
            partOrderLineId = reqReject.item!!.partOrderLineId,
            rejectionReason = "Not needed for current work order",
        )!!
        assertTrue(rejected.success)
        assertEquals(PartApprovalStatus.REJECTED, rejected.item!!.approvalStatus)

        // Approve Billable Request 1 -> immediately starts RUNNING_TO_SITE timer + updates billing + posts chat card
        val approved1 = vm.approveAdditionalPart(
            partOrderLineId = reqBillable.item.partOrderLineId,
            approvedById = "inv-mgr-01",
            approvedByName = "Grace Mwangi",
            deliveryPricingMode = DeliveryPricingMode.PER_HOUR,
            deliveryRate = 1500.0,
        )!!
        assertTrue(approved1.success)
        assertEquals(PartApprovalStatus.APPROVED, approved1.item!!.approvalStatus)
        assertNotNull(approved1.deliveryTimer)
        assertEquals(DeliveryTimerStatus.RUNNING_TO_SITE, approved1.deliveryTimer.timerStatus)
        assertTrue(vm.uiState.value.hasRunningDeliveryTimer)
        assertEquals(9600.0, vm.uiState.value.liveCostBreakdown.additionalPartsBillableTotal, 0.01)
        assertEquals(baselineGrandTotal + 9600.0, vm.uiState.value.liveCostBreakdown.grandTotal, 0.01)

        // Approve Warranty Request 2 -> covered total = 3000, billable remains 9600
        val approved2 = vm.approveAdditionalPart(
            partOrderLineId = reqWarranty.item!!.partOrderLineId,
            deliveryPricingMode = DeliveryPricingMode.FIXED_FEE,
            deliveryRate = 0.0,
        )!!
        assertTrue(approved2.success)
        assertEquals(9600.0, vm.uiState.value.liveCostBreakdown.additionalPartsBillableTotal, 0.01)
        assertEquals(3000.0, vm.uiState.value.liveCostBreakdown.additionalPartsCoveredTotal, 0.01)

        // ADDITIONAL_PART_APPROVED card posted to asset channel
        val messages = chatRepo.listMessages(job.channelId)
        assertTrue(messages.any { it.messageKind == ChatMessageKind.ADDITIONAL_PART_APPROVED })
    }

    @Test
    fun deliveryTimerBlocksOutsideGeofenceAndMockGpsThenCalculatesFeeAndRedactsOperatorChat() {
        val timeSource = FakeTimeSource()
        val clock = timeSource.buildClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore(), seedDemoJobsIfEmpty = false)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val travelRepo = TravelExpenseRepository(store = InMemoryTravelLocalStore(), chatRepository = chatRepo)
        val partOrderRepo = PartOrderRepository(
            store = InMemoryPartOrderLocalStore(),
            clock = timeSource,
            chatRepository = chatRepo,
        )

        val job = buildJob(id = "jc-part-order-3")
        jobRepo.saveLocal(job)
        val vm = JobCardViewModel(
            repository = jobRepo,
            clock = clock,
            travelRepository = travelRepo,
            partOrderRepository = partOrderRepo,
            currentTechnicianId = { "tech-k-wasonga-1176" },
            currentTechnicianName = { "Kevin Wasonga" },
        )
        vm.openJob(job.id)
        unlockSiteArrivalAndPreChecklist(vm, timeSource)
        assertTrue(vm.transitionToInProgress())

        val req = vm.requestAdditionalPart(
            erpnextItemCode = "PART-PUMP-IMP",
            itemName = "Booster Pump Impeller",
            qty = 1.0,
            erpUnitPrice = 6000.0,
            dashboardUnitPrice = 6500.0,
        )!!
        val approved = vm.approveAdditionalPart(
            partOrderLineId = req.item!!.partOrderLineId,
            deliveryPricingMode = DeliveryPricingMode.PER_HOUR,
            deliveryRate = 1500.0,
        )!!
        val timerId = approved.deliveryTimer!!.deliveryTimerId

        // Advance 90 minutes (1.5 hrs -> expected delivery fee = 2250.0 KES)
        timeSource.advanceMinutes(90)
        vm.refreshLiveDeliveryTimerTicks()
        assertEquals(90 * 60_000L, vm.uiState.value.liveDeliveryElapsedByTimerId[timerId])

        // 1. Stop attempt ~900m away from site -> MUST BE BLOCKED
        val blockedOutOfRange = vm.stopDeliveryTimerOnSiteArrival(
            deliveryTimerId = timerId,
            receivedByName = "Kevin Wasonga",
            fixOverride = GeoFix(lat = -1.1140, lng = 36.6430, accuracyMeters = 10.0f, isFromMockProvider = false),
        )!!
        assertFalse(blockedOutOfRange.success)
        assertEquals(DeliveryTimerStatus.RUNNING_TO_SITE, blockedOutOfRange.deliveryTimer!!.timerStatus)
        assertFalse(blockedOutOfRange.deliveryTimer.siteGeoMatched)
        assertEquals(0.0, vm.uiState.value.liveCostBreakdown.deliveryBillableAmount, 0.01)

        // 2. Stop attempt at site with MOCK GPS -> MUST BE BLOCKED
        val blockedMock = vm.stopDeliveryTimerOnSiteArrival(
            deliveryTimerId = timerId,
            receivedByName = "Kevin Wasonga",
            fixOverride = GeoFix(lat = -1.10602, lng = 36.64302, accuracyMeters = 6.0f, isFromMockProvider = true),
        )!!
        assertFalse(blockedMock.success)
        assertEquals(DeliveryTimerStatus.RUNNING_TO_SITE, blockedMock.deliveryTimer!!.timerStatus)
        assertTrue(blockedMock.deliveryTimer.isMockLocation)

        // 3. Stop attempt inside site geofence with genuine GPS -> SUCCEEDS & rolls into billing
        val arrived = vm.stopDeliveryTimerOnSiteArrival(
            deliveryTimerId = timerId,
            receivedByName = "Kevin Wasonga",
            fixOverride = GeoFix(lat = -1.10602, lng = 36.64302, accuracyMeters = 9.0f, isFromMockProvider = false),
        )!!
        assertTrue(arrived.success)
        val stoppedTimer = arrived.deliveryTimer!!
        assertEquals(DeliveryTimerStatus.ARRIVED_AT_SITE, stoppedTimer.timerStatus)
        assertTrue(stoppedTimer.siteGeoMatched)
        assertEquals(90 * 60_000L, stoppedTimer.elapsedDeliveryMs)
        assertEquals(2250.0, stoppedTimer.deliveryBillableAmount, 0.01)
        assertEquals(2250.0, vm.uiState.value.liveCostBreakdown.deliveryBillableAmount, 0.01)
        // Transport (2000) + Additional Part (6500) + Delivery Fee (2250) = 10750 KES
        assertEquals(10750.0, vm.uiState.value.liveCostBreakdown.grandTotal, 0.01)

        // 4. Verify ADDITIONAL_PART_ARRIVED card redaction for QR-scoped Operator
        val arrivedCard = chatRepo.listMessages(job.channelId)
            .firstOrNull { it.messageKind == ChatMessageKind.ADDITIONAL_PART_ARRIVED }
        assertNotNull(arrivedCard)
        val redacted = ChatPrivacyRedactor.redactMessageForViewer(arrivedCard, ChatViewerRole.OPERATOR)
        val redactedPayload = redacted.parsedPayload()
        assertFalse(redacted.bodyText.contains("KES"))
        assertFalse(redactedPayload.has("delivery_billable_amount"))
        assertEquals("ARRIVED_AT_SITE", redactedPayload.optString("timer_status"))
        assertEquals("Kevin Wasonga", redactedPayload.optString("received_by_name"))

        // 5. Verify all 3 delivery pricing modes
        assertEquals(
            3000.0,
            PartOrderEvaluator.computeDeliveryBillableAmount(
                elapsedMs = 120 * 60_000L,
                pricingMode = DeliveryPricingMode.PER_HOUR,
                deliveryRate = 1500.0,
            ),
            0.01,
        )
        assertEquals(
            2750.0,
            PartOrderEvaluator.computeDeliveryBillableAmount(
                elapsedMs = 90 * 60_000L,
                pricingMode = DeliveryPricingMode.FLAT_PLUS_PER_HOUR,
                deliveryRate = 1500.0,
                deliveryBaseFee = 500.0,
            ),
            0.01,
        )
        assertEquals(
            1800.0,
            PartOrderEvaluator.computeDeliveryBillableAmount(
                elapsedMs = 15 * 60_000L,
                pricingMode = DeliveryPricingMode.FIXED_FEE,
                deliveryRate = 1800.0,
            ),
            0.01,
        )
    }

    @Test
    fun offlineQueueReplaysPartOrderAndDeliveryActionsWithIdempotencyKeys() {
        val server = MockWebServer()
        server.start()
        try {
            val timeSource = FakeTimeSource()
            val transport = OkHttpPartOrderApiTransport(baseUrl = server.url("/").toString().trimEnd('/'))
            val repo = PartOrderRepository(
                store = InMemoryPartOrderLocalStore(),
                clock = timeSource,
                transport = transport,
            )
            val job = buildJob(id = "jc-sync-99")

            // Enqueue 4 offline actions: LOCK -> REQUEST_ADDITIONAL -> APPROVE -> ARRIVE
            val lockRes = repo.confirmPreSiteChecklistAndLock(job, confirmedByName = "Kevin Wasonga")
            assertTrue(lockRes.success)

            val reqRes = repo.requestAdditionalPart(
                jobCard = job,
                erpnextItemCode = "PART-UV-LAMP",
                itemName = "UV Sterilizer Lamp",
                qty = 1.0,
                erpUnitPrice = 5000.0,
                dashboardUnitPrice = 5500.0,
            )
            assertTrue(reqRes.success)

            val apprRes = repo.approveAdditionalPart(
                jobCard = job,
                partOrderLineId = reqRes.item!!.partOrderLineId,
                deliveryPricingMode = DeliveryPricingMode.FIXED_FEE,
                deliveryRate = 1200.0,
            )
            assertTrue(apprRes.success)

            timeSource.advanceMinutes(45)
            val arriveRes = repo.stopDeliveryTimerOnSiteArrival(
                jobCard = job,
                deliveryTimerId = apprRes.deliveryTimer!!.deliveryTimerId,
                fix = GeoFix(lat = -1.10601, lng = 36.64301, accuracyMeters = 7.0f, isFromMockProvider = false),
                receivedByName = "Kevin Wasonga",
            )
            assertTrue(arriveRes.success)
            assertEquals(4, repo.pendingSyncCount())

            repeat(4) {
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody(JSONObject().put("status", "ok").toString()),
                )
            }

            val outcome = repo.flushPendingPartOrderActions(
                accessToken = "tok-live-123",
                deviceId = "dev-pixel-09",
            )
            assertEquals(4, outcome.syncedCount)
            assertEquals(0, outcome.failedCount)
            assertEquals(0, repo.pendingSyncCount())

            val paths = (1..4).map {
                val r = server.takeRequest()
                assertEquals("Bearer tok-live-123", r.getHeader("Authorization"))
                assertEquals("dev-pixel-09", r.getHeader("X-Device-Id"))
                assertFalse(r.getHeader("X-Idempotency-Key").isNullOrBlank())
                r.path.orEmpty()
            }
            assertTrue(paths[0].endsWith("/part-orders/lock-pre-departure"))
            assertTrue(paths[1].endsWith("/part-orders/additional"))
            assertTrue(paths[2].endsWith("/approve"))
            assertTrue(paths[3].endsWith("/arrive"))
        } finally {
            server.shutdown()
        }
    }
}
