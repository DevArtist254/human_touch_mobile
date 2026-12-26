package com.purveyor.ops.lifecycle

import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.domain.AdminFilterDecisionEngine
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.AutoHeadSchedule
import com.purveyor.ops.lifecycle.domain.FilterDecisionAction
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.RecoveryStatus
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsViewModel
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdminFilterDecisionTest {

    private class FakeClock(
        var wallMs: Long = 1_796_112_000_000L, // 2026-12-01T08:00:00Z
        var monoMs: Long = 50_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
    }

    @Test
    fun volumeAndBackwashPriSeparatesRoutineBackwashFromFilterChangePromptAndPreparesJobCard() {
        val store = InMemoryVolumeLifecycleStore()
        val sandUnit = FilterMediaLifecycleState(
            unitId = "FU-SAND-DEC",
            assetId = "ASSET-DEC-01",
            unitName = "Multimedia Sand Vessel",
            mediaType = "Quartz Sand",
            cumulativeVolumeM3 = 180.0,
            volumeSinceBackwashM3 = 75.0,
            ratedCapacityM3 = 1000.0,
            backwashVolumeThresholdM3 = 60.0,
            nominalFlowRateM3h = 2.0,
            latestFlowRateM3h = 1.65,
            dailyThroughputM3Day = 24.0,
            flowLossPct = 17.5,
            rulRemainingM3 = 820.0,
            rulEstimatedDays = 34.17,
            backwashRequired = true,
            technologyType = FilterTechnologyType.SAND_MULTIMEDIA,
            headType = FilterHeadType.MANUAL,
            recoveryStatus = RecoveryStatus.HEALTHY,
            replacementPartItemCode = "PART-SAND-25KG",
        )
        store.saveFilterUnit(sandUnit)
        store.saveReading(
            VolumeCaptureReading(
                readingId = "vol-dec-1",
                idempotencyKey = "idem-dec-1",
                assetId = "ASSET-DEC-01",
                filterUnitId = "FU-SAND-DEC",
                meterType = MeterType.MECHANICAL_REGISTER_M3,
                photoUri = "content://purveyor/meters/sand1.jpg",
                confirmedVolumeM3 = 180.0,
                deltaVolumeM3 = 75.0,
                derivedFlowRateM3h = 1.65,
                capturedAtDeviceIsoUtc = "2026-12-01T08:00:00.000Z",
                monotonicElapsedMs = 50_000L,
                verificationFlag = VolumeVerificationFlag.VERIFIED,
            ),
        )

        val clock = FakeClock().buildClock()
        val volRepo = VolumeLifecycleRepository(store = store)
        val promptRepo = AdminPromptRepository(volumeRepository = volRepo)
        val adminVm = AdminFilterPromptsViewModel(
            repository = promptRepo,
            clock = clock,
            initialAssetId = "ASSET-DEC-01",
        )

        // 1. Healthy recovery + ample RUL + backwash due -> routine maintenance ONLY, NO filter replacement prompt
        val initialEval = adminVm.uiState.value.latestEvaluations.single()
        assertEquals(FilterDecisionAction.PERFORM_BACKWASH_OR_MAINTENANCE, initialEval.decisionAction)
        assertFalse(initialEval.shouldReplaceFilter)
        assertTrue(adminVm.uiState.value.prompts.isEmpty())

        // 2. Backwash completes with poor recovery (PRI < 0.35 -> IRREVERSIBLE_EXHAUSTION) -> FILTER_CHANGE_DUE prompt!
        val bwEval = adminVm.logBackwashAndReEvaluate(
            unitId = "FU-SAND-DEC",
            preFlowM3h = 1.2,
            postFlowM3h = 1.25,
            preDeltaPBar = 1.4,
            postDeltaPBar = 1.35,
            postTurbidityNtu = 1.5,
        )
        assertNotNull(bwEval)
        assertEquals(FilterDecisionAction.REPLACE_FILTER, bwEval.decisionAction)
        assertTrue(bwEval.shouldReplaceFilter)

        val prompt = adminVm.uiState.value.prompts.single()
        assertEquals(AdminPromptReason.FILTER_CHANGE_DUE, prompt.promptReason)
        assertEquals(AdminPromptSeverity.CRITICAL, prompt.severity)
        assertEquals(AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD, prompt.quickActionType)
        assertEquals(1, prompt.evidenceSnapshot.backwashCycleCount)
        assertEquals(RecoveryStatus.IRREVERSIBLE_EXHAUSTION, prompt.evidenceSnapshot.recoveryStatus)
        assertTrue((prompt.evidenceSnapshot.latestPriScore ?: 1.0) < 0.35)

        // 3. One-click Create Filter Replacement Job Card -> opens directly in JobCardViewModel
        val draftJobCard = adminVm.createReplacementJobCard(prompt.promptId)
        assertNotNull(draftJobCard)
        assertEquals("PART-SAND-25KG", draftJobCard.partsUsed.single().erpnextItemCode)
        assertEquals(AdminPromptStatus.JOB_CARD_CREATED, adminVm.uiState.value.prompts.single().status)

        val jcVm = JobCardViewModel(
            repository = JobCardRepository(localStore = InMemoryJobCardLocalStore()),
            clock = clock,
        )
        jcVm.openPreparedReplacementJobCard(draftJobCard)
        assertEquals(JobCardWorkflowScreen.JOB_ACCEPTANCE, jcVm.uiState.value.currentScreen)
        assertEquals(draftJobCard.id, jcVm.uiState.value.activeJob?.id)

        // 4. Non-backwashable consumable Sediment_Cartridge hitting terminal ΔP immediately prompts FILTER_CHANGE_DUE
        val sedUnit = FilterMediaLifecycleState(
            unitId = "FU-SED-DP",
            assetId = "ASSET-SED",
            unitName = "5-Micron PP Cartridge",
            mediaType = "PP Cartridge",
            cumulativeVolumeM3 = 90.0,
            ratedCapacityM3 = 400.0,
            rulRemainingM3 = 310.0,
            technologyType = FilterTechnologyType.SEDIMENT_CARTRIDGE,
            headType = FilterHeadType.MANUAL,
            latestDeltaPBar = 1.65,
            maxDeltaPBar = 1.5,
            replacementPartItemCode = "PART-PP-5M",
        )
        val sedEval = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = sedUnit,
            latestReading = null,
            existingOpenPrompts = emptyList(),
            nowIsoUtc = "2026-12-01T08:00:00.000Z",
        )
        assertEquals(FilterDecisionAction.REPLACE_FILTER, sedEval.decisionAction)
        assertEquals(AdminPromptReason.FILTER_CHANGE_DUE, sedEval.createdPrompts.single().promptReason)
    }

    @Test
    fun autoHeadWeeklyBiWeeklyMismatchAndOverdueCheckGenerateAdminPrompts() {
        val softUnit = FilterMediaLifecycleState(
            unitId = "FU-SOFT-AUTO",
            assetId = "ASSET-AUTO-02",
            unitName = "Duplex Water Softener",
            mediaType = "Cation Resin",
            cumulativeVolumeM3 = 200.0,
            ratedCapacityM3 = 1200.0,
            rulRemainingM3 = 1000.0,
            technologyType = FilterTechnologyType.WATER_SOFTENER,
            headType = FilterHeadType.AUTOMATIC,
            autoHeadRecommendedSchedule = AutoHeadSchedule.WEEKLY,
            autoHeadConfiguredSchedule = AutoHeadSchedule.BI_WEEKLY,
            autoHeadLastCheckedAtIsoUtc = "2026-11-10T08:00:00.000Z", // 21 days ago (> 7d weekly interval)
            autoHeadCheckIntervalDays = 14,
        )

        val eval = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = softUnit,
            latestReading = null,
            existingOpenPrompts = emptyList(),
            nowIsoUtc = "2026-12-01T08:00:00.000Z",
        )

        val reasons = eval.createdPrompts.map { it.promptReason }.toSet()
        assertTrue(AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH in reasons)
        assertTrue(AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE in reasons)
        eval.createdPrompts.forEach { p ->
            assertEquals(FilterHeadType.AUTOMATIC, p.headType)
            assertEquals(AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE, p.quickActionType)
        }
    }

    @Test
    fun adminPromptDeduplicationThrottlesUnchangedStateAndEscalatesOnMaterialChange() {
        val baseUnit = FilterMediaLifecycleState(
            unitId = "FU-CARB-DEDUP",
            assetId = "ASSET-DEDUP-03",
            unitName = "Activated Carbon Vessel",
            mediaType = "GAC",
            cumulativeVolumeM3 = 100.0,
            ratedCapacityM3 = 500.0,
            rulRemainingM3 = 400.0,
            flowLossPct = 8.0,
            technologyType = FilterTechnologyType.ACTIVATED_CARBON,
            headType = FilterHeadType.AUTOMATIC,
            autoHeadRecommendedSchedule = AutoHeadSchedule.WEEKLY,
            autoHeadConfiguredSchedule = AutoHeadSchedule.BI_WEEKLY,
            autoHeadLastCheckedAtIsoUtc = "2026-11-30T08:00:00.000Z",
            autoHeadCheckIntervalDays = 14,
        )

        // 1. First evaluation creates 1 WARNING prompt
        val eval1 = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = baseUnit,
            latestReading = null,
            existingOpenPrompts = emptyList(),
            nowIsoUtc = "2026-12-01T08:00:00.000Z",
        )
        assertEquals(1, eval1.createdPrompts.size)
        val firstPrompt = eval1.createdPrompts.single()
        assertEquals(AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH, firstPrompt.promptReason)
        assertEquals(AdminPromptSeverity.WARNING, firstPrompt.severity)

        // 2. Re-evaluating with unchanged status -> deduplicated!
        val eval2 = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = baseUnit,
            latestReading = null,
            existingOpenPrompts = eval1.activePrompts,
            nowIsoUtc = "2026-12-01T09:00:00.000Z",
        )
        assertTrue(eval2.createdPrompts.isEmpty())
        assertTrue(eval2.updatedPrompts.isEmpty())
        assertEquals(listOf(AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH), eval2.deduplicatedReasons)
        assertEquals(1, eval2.activePrompts.single().occurrenceCount)

        // 3. Flow loss climbs to 28% -> severity escalates WARNING -> CRITICAL in place!
        val escalatedEval = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = baseUnit.copy(flowLossPct = 28.0, backwashRequired = true),
            latestReading = null,
            existingOpenPrompts = eval2.activePrompts,
            nowIsoUtc = "2026-12-01T14:00:00.000Z",
        )
        assertTrue(escalatedEval.createdPrompts.isEmpty())
        assertEquals(1, escalatedEval.updatedPrompts.size)
        val escalated = escalatedEval.updatedPrompts.single()
        assertEquals(firstPrompt.promptId, escalated.promptId)
        assertEquals(AdminPromptSeverity.CRITICAL, escalated.severity)
        assertEquals(2, escalated.occurrenceCount)

        // 4. Meter anomaly reading triggers METER_OR_FLOW_ANOMALY prompt
        val flaggedReading = VolumeCaptureReading(
            readingId = "vol-anom-99",
            idempotencyKey = "idem-anom-99",
            assetId = "ASSET-DEDUP-03",
            filterUnitId = "FU-CARB-DEDUP",
            photoUri = "content://purveyor/meters/anom.jpg",
            confirmedVolumeM3 = 50.0,
            capturedAtDeviceIsoUtc = "2026-12-01T15:00:00.000Z",
            monotonicElapsedMs = 99_000L,
            verificationFlag = VolumeVerificationFlag.NEEDS_REVIEW,
            anomalyFlags = listOf("NEGATIVE_DELTA_REVIEW"),
        )
        val anomalyEval = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = baseUnit,
            latestReading = flaggedReading,
            existingOpenPrompts = escalatedEval.activePrompts,
            nowIsoUtc = "2026-12-01T15:00:00.000Z",
        )
        val anomalyPrompt = anomalyEval.createdPrompts.single { it.promptReason == AdminPromptReason.METER_OR_FLOW_ANOMALY }
        assertEquals(AdminQuickActionType.INSPECT_METER_READING, anomalyPrompt.quickActionType)
    }

    @Test
    fun dispatchedJobCardPromptIsDeduplicatedAndLinksWorkDoneItem() {
        val unit = FilterMediaLifecycleState(
            unitId = "FU-SAND-AUTO-03",
            assetId = "RO-LIMURU-02",
            unitName = "FRP 1354 Multimedia Silica Sand Vessel",
            mediaType = "Sand / Multimedia",
            cumulativeVolumeM3 = 10.0,
            ratedCapacityM3 = 2400.0,
            rulRemainingM3 = 2400.0,
            technologyType = FilterTechnologyType.SAND_MULTIMEDIA,
            headType = FilterHeadType.AUTOMATIC,
            autoHeadCheckIntervalDays = 7,
            autoHeadLastCheckedAtIsoUtc = "2026-12-11T07:46:19.000Z",
        )

        val eval1 = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = unit,
            latestReading = null,
            existingOpenPrompts = emptyList(),
            nowIsoUtc = "2026-12-26T06:27:18.000Z",
        )
        val prompt = eval1.createdPrompts.single()
        assertEquals(AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE, prompt.promptReason)
        assertFalse(prompt.summary.contains("))"))

        val draft = AdminFilterDecisionEngine.buildReplacementJobCardDraft(prompt)
        assertEquals(prompt.promptId, draft.workDoneItems.single().linkedPromptId)
        assertTrue(draft.partsUsed.isEmpty())

        // Simulate prompt transitioned to JOB_CARD_CREATED -> re-evaluation must deduplicate, NOT spawn duplicate OPEN!
        val dispatchedPrompt = prompt.copy(
            status = AdminPromptStatus.JOB_CARD_CREATED,
            linkedJobCardId = draft.id,
        )
        val eval2 = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = unit,
            latestReading = null,
            existingOpenPrompts = listOf(dispatchedPrompt),
            nowIsoUtc = "2026-12-26T07:00:00.000Z",
        )
        assertTrue(eval2.createdPrompts.isEmpty())
        assertEquals(listOf(AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE), eval2.deduplicatedReasons)
        assertEquals(AdminPromptStatus.JOB_CARD_CREATED, eval2.activePrompts.single().status)
    }

    @Test
    fun technicianAlertsStrictlyScopedToAssignedAssetsOnly() {
        val store = InMemoryVolumeLifecycleStore()
        store.saveFilterUnit(
            FilterMediaLifecycleState(
                unitId = "FU-A-01",
                assetId = "ASSET-A",
                unitName = "Sand Vessel A",
                mediaType = "Quartz Sand",
                cumulativeVolumeM3 = 10.0,
                ratedCapacityM3 = 2400.0,
                rulRemainingM3 = 2390.0,
                technologyType = FilterTechnologyType.SAND_MULTIMEDIA,
                headType = FilterHeadType.AUTOMATIC,
                autoHeadCheckIntervalDays = 7,
                autoHeadLastCheckedAtIsoUtc = "2026-11-10T08:00:00.000Z",
            ),
        )
        store.saveFilterUnit(
            FilterMediaLifecycleState(
                unitId = "FU-B-01",
                assetId = "ASSET-B",
                unitName = "Carbon Vessel B",
                mediaType = "Activated Carbon",
                cumulativeVolumeM3 = 10.0,
                ratedCapacityM3 = 1800.0,
                rulRemainingM3 = 1790.0,
                technologyType = FilterTechnologyType.ACTIVATED_CARBON,
                headType = FilterHeadType.AUTOMATIC,
                autoHeadCheckIntervalDays = 7,
                autoHeadLastCheckedAtIsoUtc = "2026-11-10T08:00:00.000Z",
            ),
        )

        val clock = FakeClock().buildClock()
        val volRepo = VolumeLifecycleRepository(store = store)
        val promptRepo = AdminPromptRepository(volumeRepository = volRepo)
        val vm = AdminFilterPromptsViewModel(
            repository = promptRepo,
            clock = clock,
            initialAssetId = "",
            restrictToAssignedAssets = true,
        )

        // 1. Unassigned technician sees 0 alerts and cannot pull unassigned asset alerts
        assertTrue(vm.uiState.value.isUnassignedRestrictionActive)
        assertEquals(0, vm.uiState.value.openActiveAlertCount)
        assertTrue(vm.uiState.value.prompts.isEmpty())

        vm.evaluateAndRefresh("ASSET-A")
        assertTrue(vm.uiState.value.prompts.isEmpty())
        assertEquals(0, vm.uiState.value.openActiveAlertCount)

        // 2. Assigned to ASSET-A only -> sees ASSET-A alerts, never ASSET-B
        vm.syncAssignedAssets(assignedAssetIds = listOf("ASSET-A"), preferredAssetId = "ASSET-A")
        assertFalse(vm.uiState.value.isUnassignedRestrictionActive)
        assertEquals("ASSET-A", vm.uiState.value.assetId)
        assertTrue(vm.uiState.value.prompts.isNotEmpty())
        assertTrue(vm.uiState.value.prompts.all { it.assetId == "ASSET-A" })

        // Attempting to inspect unassigned ASSET-B is blocked
        vm.evaluateAndRefresh("ASSET-B")
        assertTrue(vm.uiState.value.prompts.all { it.assetId == "ASSET-A" })

        // 3. Assigned to both ASSET-A and ASSET-B -> All Assigned shows both, chip filters to one
        vm.syncAssignedAssets(assignedAssetIds = listOf("ASSET-A", "ASSET-B"), preferredAssetId = null)
        vm.selectAssignedAsset(null)
        assertEquals(setOf("ASSET-A", "ASSET-B"), vm.uiState.value.prompts.map { it.assetId }.toSet())

        vm.selectAssignedAsset("ASSET-B")
        assertEquals("ASSET-B", vm.uiState.value.assetId)
        assertTrue(vm.uiState.value.prompts.all { it.assetId == "ASSET-B" })

        // 4. All jobs completed -> assigned assets cleared -> alerts immediately drop to 0
        vm.syncAssignedAssets(assignedAssetIds = emptyList())
        assertTrue(vm.uiState.value.isUnassignedRestrictionActive)
        assertTrue(vm.uiState.value.prompts.isEmpty())
        assertTrue(vm.uiState.value.latestEvaluations.isEmpty())
        assertEquals(0, vm.uiState.value.openActiveAlertCount)
    }
}
