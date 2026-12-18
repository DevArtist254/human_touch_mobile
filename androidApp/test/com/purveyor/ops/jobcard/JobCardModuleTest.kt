package com.purveyor.ops.jobcard

import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.JobCardSnapshotCodec
import com.purveyor.ops.jobcard.data.OkHttpJobCardApiTransport
import com.purveyor.ops.jobcard.domain.ActiveTimerController
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TimerSessionRecord
import com.purveyor.ops.jobcard.domain.TransportBillingMode
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.JobTimerPhase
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

class JobCardModuleTest {

    private class FakeTimeSource(
        var wallMs: Long = 1_770_000_000_000L,
        var monoMs: Long = 10_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
    }

    @Test
    fun billingCalculatorEnforcesActiveVsBreakTransportModesAndCoverageExclusions() {
        val sessions = listOf(
            TimerSessionRecord(
                activeMs = 2L * 3_600_000L, // 2.0h active
                breakMs = 30L * 60_000L, // 0.5h break
            ),
        )
        val workItems = listOf(
            WorkDoneItem(
                id = "w1",
                description = "RO Membrane CIP Flush",
                category = "RO Plant",
                serviceItemCode = "SVC-RO-CIP",
                qty = 1.0,
                unitRate = 150.0,
                isBillable = true,
                coverageReason = CoverageReason.BILLABLE,
            ),
            WorkDoneItem(
                id = "w2",
                description = "Pressure Sensor Re-Seal",
                category = "RO Plant",
                serviceItemCode = "SVC-RO-SEAL",
                qty = 1.0,
                unitRate = 95.0,
                isBillable = true,
                coverageReason = CoverageReason.WARRANTY, // excluded even if isBillable=true
            ),
            WorkDoneItem(
                id = "w3",
                description = "Quarterly AMC Inspection",
                category = "RO Plant",
                serviceItemCode = "SVC-AMC",
                qty = 1.0,
                unitRate = 80.0,
                isBillable = false,
                coverageReason = CoverageReason.AMC,
            ),
        )
        val parts = listOf(
            PartUsedItem(
                erpnextItemCode = "PART-SED-5M",
                itemName = "5-Micron Sediment Filter",
                qty = 2.0,
                unitRate = 30.0,
                isBillable = true,
                coverageReason = CoverageReason.BILLABLE,
            ),
            PartUsedItem(
                erpnextItemCode = "PART-ORING",
                itemName = "Viton O-Ring Kit",
                qty = 1.0,
                unitRate = 25.0,
                isBillable = true,
                coverageReason = CoverageReason.GOODWILL,
            ),
        )

        // 1. Default: Break excluded, Zone Flat Rate, 2 technicians @ 100/hr
        val zoneResult = BillingCalculator.calculate(
            timerSessions = sessions,
            workDoneItems = workItems,
            partsUsed = parts,
            config = BillingConfig(
                technicianCount = 2,
                hourlyLaborRate = 100.0,
                includeBreakInBilling = false,
                transportMode = TransportBillingMode.ZONE_FLAT,
                zoneFlatRate = 45.0,
            ),
        )
        assertEquals(2.0, zoneResult.billableHours)
        assertEquals(400.0, zoneResult.timeOnSiteTotal) // 2.0h * 2 techs * 100
        assertEquals(45.0, zoneResult.transportTotal)
        assertEquals(150.0, zoneResult.workDoneBillableTotal)
        assertEquals(175.0, zoneResult.workDoneCoveredTotal) // 95 + 80
        assertEquals(60.0, zoneResult.partsBillableTotal) // 2 * 30
        assertEquals(25.0, zoneResult.partsCoveredTotal)
        assertEquals(655.0, zoneResult.grandTotal) // 400 + 45 + 150 + 60

        // 2. Break explicitly approved + Distance mode (20 km * 2.5 = 50.0)
        val distanceResult = BillingCalculator.calculate(
            timerSessions = sessions,
            workDoneItems = workItems,
            partsUsed = parts,
            config = BillingConfig(
                technicianCount = 1,
                hourlyLaborRate = 100.0,
                includeBreakInBilling = true,
                breakBillingApprovalNote = "Client standby wait approved",
                transportMode = TransportBillingMode.DISTANCE,
                distanceKm = 20.0,
                ratePerKm = 2.5,
            ),
        )
        assertEquals(2.5, distanceResult.billableHours)
        assertEquals(250.0, distanceResult.timeOnSiteTotal)
        assertEquals(50.0, distanceResult.transportTotal)
        assertEquals(510.0, distanceResult.grandTotal) // 250 + 50 + 150 + 60

        // 3. Actual Receipt mode
        val receiptResult = BillingCalculator.calculate(
            timerSessions = sessions,
            workDoneItems = emptyList(),
            partsUsed = emptyList(),
            config = BillingConfig(
                technicianCount = 1,
                hourlyLaborRate = 120.0,
                transportMode = TransportBillingMode.ACTUAL_RECEIPT,
                actualReceiptCost = 73.5,
            ),
        )
        assertEquals(73.5, receiptResult.transportTotal)
        assertEquals(313.5, receiptResult.grandTotal)
    }

    @Test
    fun activeTimerControllerRecoversAcrossProcessDeathAndResistsClockTampering() {
        val time = FakeTimeSource()
        val clock = time.buildClock()
        val store = InMemoryJobCardLocalStore()

        // Session 1: Start active work, run 30 minutes, take 15 minute break, resume active
        val controller1 = ActiveTimerController("jc-1", "JC-2026-01", clock, store)
        controller1.startOrResume()
        time.monoMs += 30L * 60_000L
        time.wallMs += 30L * 60_000L

        controller1.pauseForBreak()
        time.monoMs += 15L * 60_000L
        time.wallMs += 15L * 60_000L

        controller1.startOrResume()
        assertEquals(JobTimerPhase.ACTIVE, controller1.currentSnapshot().phase)

        // Simulate app process death + technician rolling phone clock BACKWARDS by 4 hours!
        time.wallMs -= 4L * 3_600_000L
        time.monoMs += 45L * 60_000L // 45 real monotonic minutes passed while backgrounded/killed

        // Re-instantiate controller from persisted checkpoint
        val recovered = ActiveTimerController("jc-1", "JC-2026-01", clock, store)
        val snap = recovered.currentSnapshot()
        assertEquals(JobTimerPhase.ACTIVE, snap.phase)
        assertEquals(75L * 60_000L, snap.activeDurationMs) // 30m + 45m
        assertEquals(15L * 60_000L, snap.breakDurationMs)

        // Audited manual adjustment rejects blank reason
        assertFailsWith<IllegalArgumentException> {
            recovered.adjustTimeWithReason(10L * 60_000L, "   ")
        }
        val adjusted = recovered.adjustTimeWithReason(15L * 60_000L, "Pre-commissioning diagnostic before tablet boot")
        assertEquals(90L * 60_000L, adjusted.activeDurationMs)

        val record = recovered.submit()
        assertEquals(90L * 60_000L, record.activeMs)
        assertEquals(15L * 60_000L, record.breakMs)
        assertEquals("Pre-commissioning diagnostic before tablet boot", record.adjustmentReason)
        assertEquals(null, store.loadTimerState("jc-1")) // cleared upon submit
    }

    @Test
    fun stateMachineEnforcesChecklistGatesAndValidTransitions() {
        val repo = JobCardRepository(InMemoryJobCardLocalStore())
        val job = repo.listJobCards().first()
        assertEquals(JobCardStatus.ASSIGNED, job.status)

        // Cannot jump straight from Assigned -> In_Progress or Accepted -> En_Route before Pre-Site Checklist
        assertFalse(JobCardStateMachine.canTransition(JobCardStatus.ASSIGNED, JobCardStatus.IN_PROGRESS))
        assertFalse(JobCardStateMachine.canTransition(JobCardStatus.ACCEPTED, JobCardStatus.EN_ROUTE))

        val acceptedJob = job.copy(status = JobCardStatus.ACCEPTED)
        // Step 3: Accepted -> Pre_Checklist is blocked until all required Pre-Site items are checked
        assertFailsWith<IllegalArgumentException> {
            JobCardStateMachine.transition(acceptedJob, JobCardStatus.PRE_CHECKLIST)
        }

        val checkedAccepted = acceptedJob.copy(preChecklist = acceptedJob.preChecklist.map { it.copy(checked = true) })
        val preChecklistDone = JobCardStateMachine.transition(checkedAccepted, JobCardStatus.PRE_CHECKLIST)
        assertEquals(JobCardStatus.PRE_CHECKLIST, preChecklistDone.status)
        assertTrue(preChecklistDone.preChecklistApproved)

        // Step 4 -> Step 5: Pre_Checklist -> En_Route -> Arrived -> In_Progress
        val enRoute = JobCardStateMachine.transition(preChecklistDone, JobCardStatus.EN_ROUTE)
        assertEquals(JobCardStatus.EN_ROUTE, enRoute.status)
        val arrived = JobCardStateMachine.transition(enRoute, JobCardStatus.ARRIVED)
        assertEquals(JobCardStatus.ARRIVED, arrived.status)
        val inProgress = JobCardStateMachine.transition(arrived, JobCardStatus.IN_PROGRESS)
        assertEquals(JobCardStatus.IN_PROGRESS, inProgress.status)

        val postChecklistJob = JobCardStateMachine.transition(inProgress, JobCardStatus.POST_CHECKLIST)
        // Blocked until all required Post-Site items are checked
        assertFailsWith<IllegalArgumentException> {
            JobCardStateMachine.transition(postChecklistJob, JobCardStatus.SIGN_OFF)
        }

        val checkedPost = postChecklistJob.copy(postChecklist = postChecklistJob.postChecklist.map { it.copy(checked = true) })
        val signOff = JobCardStateMachine.transition(checkedPost, JobCardStatus.SIGN_OFF)
        val pendingClient = JobCardStateMachine.transition(signOff, JobCardStatus.PENDING_CLIENT_SIGN_OFF)
        val completed = JobCardStateMachine.transition(pendingClient, JobCardStatus.COMPLETED)
        assertEquals(JobCardStatus.COMPLETED, completed.status)
    }

    @Test
    fun offlineMutationQueueRetriesAndSyncsIdempotentlyWithMockWebServer() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString()
            val store = InMemoryJobCardLocalStore()
            val repo = JobCardRepository(
                localStore = store,
                transport = OkHttpJobCardApiTransport(baseUrl = baseUrl),
                baseUrl = baseUrl,
            )
            val original = repo.listJobCards().first().copy(
                status = JobCardStatus.COMPLETED,
                timerSessions = listOf(TimerSessionRecord(activeMs = 3_600_000L, breakMs = 0L)),
            )

            // Verify lossless snapshot codec round-trip
            val roundTripped = JobCardSnapshotCodec.decode(JobCardSnapshotCodec.encode(original))
            assertEquals(original.id, roundTripped.id)
            assertEquals(original.assetId, roundTripped.assetId)
            assertEquals(original.clientName, roundTripped.clientName)
            assertEquals(original.siteName, roundTripped.siteName)

            repo.saveAndQueueForSync(original, accessToken = "tok-tech-1", deviceId = "DEV-ANDROID-01")
            assertEquals(1, repo.pendingMutationCount())

            // Attempt 1: Server temporarily unavailable (503) -> mutation retained for retry
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"upstream busy"}"""))
            val failedOutcome = repo.flushPendingMutations(accessToken = "tok-tech-1", deviceId = "DEV-ANDROID-01")
            assertEquals(0, failedOutcome.syncedCount)
            assertEquals(1, failedOutcome.failedCount)
            assertEquals(1, repo.pendingMutationCount())
            assertEquals(1, store.getPendingMutations().first().attemptCount)

            // Attempt 2: Server accepts with 200 and server_received_at
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"job_card_id":"${original.id}","server_received_at":"2026-04-12T10:15:00Z"}"""),
            )
            val successOutcome = repo.flushPendingMutations(accessToken = "tok-tech-1", deviceId = "DEV-ANDROID-01")
            assertEquals(1, successOutcome.syncedCount)
            assertEquals(0, successOutcome.failedCount)
            assertEquals(0, repo.pendingMutationCount())

            // Skip first request (503) and inspect second request (200)
            server.takeRequest()
            val syncedRequest = server.takeRequest()
            assertEquals("/job-cards", syncedRequest.path)
            assertEquals("Bearer tok-tech-1", syncedRequest.getHeader("Authorization"))
            assertEquals("DEV-ANDROID-01", syncedRequest.getHeader("X-Device-Id"))
            assertEquals(original.idempotencyKey, syncedRequest.getHeader("X-Idempotency-Key"))
            val bodyJson = JSONObject(syncedRequest.body.readUtf8())
            assertEquals(original.assetId, bodyJson.getString("asset_id"))
            assertEquals(true, bodyJson.getBoolean("is_offline_queued"))
            assertNotNull(bodyJson.getJSONObject("cost_breakdown"))

            val storedAfter = repo.getJobCard(original.id)
            assertNotNull(storedAfter)
            assertTrue(storedAfter.isSynced)
            assertEquals("2026-04-12T10:15:00Z", storedAfter.serverReceivedAtIsoUtc)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun viewModelExecutesCompleteSevenStepJobCardWorkflowAndPrivacyToggle() {
        val time = FakeTimeSource()
        val repo = JobCardRepository(InMemoryJobCardLocalStore())
        val vm = JobCardViewModel(repository = repo, clock = time.buildClock())

        // Step 1: Queue filtering distinguishes Client vs. Site vs. Asset (1 template per system type)
        assertEquals(2, vm.uiState.value.allJobs.size)
        vm.updateSystemTypeFilter("Milk ATM")
        assertEquals(1, vm.uiState.value.filteredJobs.size)
        assertEquals("MILK-ATM-07", vm.uiState.value.filteredJobs.first().assetId)
        vm.updateSystemTypeFilter("ALL")

        // Step 2: Open RO Plant Job -> Data Sheet -> Accept
        val targetId = "jc-ro-101"
        vm.openJob(targetId)
        assertEquals(JobCardWorkflowScreen.JOB_ACCEPTANCE, vm.uiState.value.currentScreen)
        vm.toggleDataSheet(true)
        assertTrue(vm.uiState.value.showDataSheet)
        vm.toggleDataSheet(false)
        vm.acceptJob(technicianId = "tech_001", deviceId = "DEV-01")
        assertEquals(JobCardWorkflowScreen.PRE_SITE_CHECKLIST, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.ACCEPTED, vm.uiState.value.activeJob?.status)

        // Step 3: Pre-Site Safety & Readiness Checklist gate (before departing for site) + optional recommendation
        assertFalse(vm.confirmPreSiteChecklistAndProceedToDeparture())
        assertNotNull(vm.uiState.value.errorMessage) // blocked because items unchecked
        vm.uiState.value.activeJob!!.preChecklist.forEach { item ->
            vm.togglePreChecklistItem(item.id, true)
        }
        vm.updatePreChecklistRecommendation("Carry spare 5-micron cartridges and pressure gauge adapter")
        assertEquals(
            "Carry spare 5-micron cartridges and pressure gauge adapter",
            vm.uiState.value.activeJob?.preChecklistRecommendation,
        )
        assertTrue(vm.confirmPreSiteChecklistAndProceedToDeparture())
        assertEquals(JobCardWorkflowScreen.TRAVEL_MILESTONES, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.PRE_CHECKLIST, vm.uiState.value.activeJob?.status)

        // Step 4: Departure & Arrival Timer -> Departed -> Site Arrival -> Start On-Site Work
        vm.logTravelMilestone(TravelMilestoneType.DEPARTED, "Left Nairobi Depot")
        assertEquals(JobCardStatus.EN_ROUTE, vm.uiState.value.activeJob?.status)
        vm.logTravelMilestone(TravelMilestoneType.SITE_ARRIVAL, "Arrived Limuru Gate B", transportCost = 30.0)
        assertEquals(JobCardWorkflowScreen.TRAVEL_MILESTONES, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.ARRIVED, vm.uiState.value.activeJob?.status)
        assertTrue(vm.transitionToInProgress())
        assertEquals(JobCardWorkflowScreen.ACTIVE_WORK, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.IN_PROGRESS, vm.uiState.value.activeJob?.status)

        // Step 5: Live Active/Break timer + Before/After Telemetry + Work Done + Parts
        vm.startOrResumeTimer()
        time.monoMs += 60L * 60_000L // 1 hour active
        vm.pauseTimerForBreak()
        time.monoMs += 15L * 60_000L // 15 min break
        vm.updateBeforeTelemetry(TelemetryReading(pressureBar = 9.5, flowLph = 1800.0, tdsPpm = 172.0))
        vm.updateAfterTelemetry(TelemetryReading(pressureBar = 11.2, flowLph = 2010.0, tdsPpm = 38.0))
        vm.addWorkDoneItem("Membrane Flush & Sanitization", "RO Plant", "SVC-RO-CIP", 1.0, 2500.0, CoverageReason.BILLABLE)
        vm.addPartUsed("PART-SED-5M", "5-Micron Sediment Filter", 2.0, "Nos", 1500.0, CoverageReason.BILLABLE, resetsFilterUnitId = "FU-SED-01")
        vm.submitActiveWorkAndProceed()
        assertEquals(JobCardWorkflowScreen.POST_SITE_CHECKLIST, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.POST_CHECKLIST, vm.uiState.value.activeJob?.status)

        // Step 6: Post-Site Checklist gate + optional recommendation
        vm.uiState.value.activeJob!!.postChecklist.forEach { item ->
            vm.togglePostChecklistItem(item.id, true)
        }
        vm.updatePostChecklistRecommendation("Schedule RO membrane replacement on next quarterly service")
        assertEquals(
            "Schedule RO membrane replacement on next quarterly service",
            vm.uiState.value.activeJob?.postChecklistRecommendation,
        )
        vm.sendPostChecklistForApproval()
        assertEquals(JobCardWorkflowScreen.SIGN_OFF_AND_BILLING, vm.uiState.value.currentScreen)
        assertEquals(JobCardStatus.SIGN_OFF, vm.uiState.value.activeJob?.status)

        // Step 7: Billing calculation (KES) + Client Privacy Toggle + Dual Signatures + Complete
        val breakdown = vm.uiState.value.liveCostBreakdown
        assertEquals("KES", breakdown.currency)
        assertEquals(1.0, breakdown.billableHours)
        assertEquals(3500.0, breakdown.timeOnSiteTotal) // 1h * 1 tech * KES 3,500
        assertEquals(2500.0, breakdown.transportTotal) // Zone flat rate KES 2,500
        assertEquals(2500.0, breakdown.workDoneBillableTotal)
        assertEquals(3000.0, breakdown.partsBillableTotal) // 2 * KES 1,500
        assertEquals(11500.0, breakdown.grandTotal)

        vm.setClientPrivacyMode(true)
        assertTrue(vm.uiState.value.clientPrivacyMode)
        vm.recordTechnicianSignature("Samuel Kamau", "tech-sig-hash-abc123")
        vm.recordClientSignature("Grace Wanjiku", "Highlands Dairy Ltd", "Operations Manager", "client-sig-hash-xyz789")
        vm.completeJobCard(accessToken = "tok-1", deviceId = "DEV-01")

        assertEquals(JobCardWorkflowScreen.JOBS_LIST, vm.uiState.value.currentScreen)
        assertEquals(1, vm.uiState.value.completedCount)
        assertEquals(1, vm.uiState.value.pendingSyncCount)
        val completed = repo.getJobCard(targetId)
        assertEquals(JobCardStatus.COMPLETED, completed?.status)
        assertEquals(
            "Carry spare 5-micron cartridges and pressure gauge adapter",
            completed?.preChecklistRecommendation,
        )
        assertEquals(
            "Schedule RO membrane replacement on next quarterly service",
            completed?.postChecklistRecommendation,
        )
    }

    @Test
    fun pendingClientSignOffPathQueuesOfflineAndAllowsLaterClientCompletion() {
        val time = FakeTimeSource()
        val repo = JobCardRepository(InMemoryJobCardLocalStore())
        val vm = JobCardViewModel(repository = repo, clock = time.buildClock())

        // Fast-forward milk ATM job to SIGN_OFF
        val job = repo.getJobCard("jc-milk-204")!!
        repo.saveLocal(job.copy(status = JobCardStatus.SIGN_OFF))
        vm.reloadFromStore()
        vm.openJob("jc-milk-204")

        // Technician signs, client signer is unavailable -> Pending Client Sign-Off
        vm.recordTechnicianSignature("David Otieno", "tech-sig-991")
        vm.submitPendingClientSignOff(accessToken = "tok-1", deviceId = "DEV-01")
        assertEquals(JobCardStatus.PENDING_CLIENT_SIGN_OFF, repo.getJobCard("jc-milk-204")?.status)
        assertEquals(1, vm.uiState.value.pendingSignOffCount)
        assertEquals(1, vm.uiState.value.pendingSyncCount)

        // Later, client signs -> Completed
        vm.openJob("jc-milk-204")
        vm.recordClientSignature("Peter Njoroge", "Highlands Dairy Ltd", "Kiosk Supervisor", "client-sig-882")
        vm.completeJobCard(accessToken = "tok-1", deviceId = "DEV-01")
        assertEquals(JobCardStatus.COMPLETED, repo.getJobCard("jc-milk-204")?.status)
    }
}
