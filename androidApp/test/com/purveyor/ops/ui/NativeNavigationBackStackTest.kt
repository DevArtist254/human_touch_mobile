package com.purveyor.ops.ui

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.ui.ChatScreenDestination
import com.purveyor.ops.chat.ui.ChatViewModel
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeNavigationBackStackTest {

    private fun fixedClock(): TimeAuthorityClock = TimeAuthorityClock(
        clockSource = object : ClockSource {
            override fun wallClockEpochMs(): Long = 1_796_803_200_000L
            override fun elapsedRealtimeMs(): Long = 120_000L
        },
    )

    private enum class SampleTab {
        JOBS,
        CHAT,
        CALENDAR,
        METER,
    }

    @Test
    fun tabBackStackPreservesCrossTabHistoryDeduplicatesAndYieldsAtHome() {
        var stack = TabBackStack(home = SampleTab.JOBS)
        assertEquals(SampleTab.JOBS, stack.current)
        assertFalse(stack.canGoBack)
        assertNull(stack.popBack())

        // Navigating to active tab is a no-op
        stack = stack.navigateTo(SampleTab.JOBS)
        assertEquals(listOf(SampleTab.JOBS), stack.entries)

        // Cross-tab path: JOBS -> CHAT -> METER -> CALENDAR
        stack = stack
            .navigateTo(SampleTab.CHAT)
            .navigateTo(SampleTab.METER)
            .navigateTo(SampleTab.CALENDAR)

        assertEquals(SampleTab.CALENDAR, stack.current)
        assertEquals(SampleTab.METER, stack.previous)
        assertTrue(stack.canGoBack)

        // Round-trip saveable serialization
        val serialized = stack.serialize { it.name }
        val restored = TabBackStack.deserialize(serialized, SampleTab.JOBS) {
            runCatching { SampleTab.valueOf(it) }.getOrNull()
        }
        assertEquals(stack, restored)

        // Pop step by step back to root JOBS
        stack = assertNotNull(restored.popBack())
        assertEquals(SampleTab.METER, stack.current)
        stack = assertNotNull(stack.popBack())
        assertEquals(SampleTab.CHAT, stack.current)
        stack = assertNotNull(stack.popBack())
        assertEquals(SampleTab.JOBS, stack.current)
        assertFalse(stack.canGoBack)
        assertNull(stack.popBack())
    }

    @Test
    fun jobCardViewModelBackNavigationUnwindsOverlaysPrivacyAndVisitedSteps() {
        val store = InMemoryJobCardLocalStore()
        val job = JobCard(
            id = "jc-nav-1",
            jobCardNo = "JC-2026-NAV1",
            assetId = "RO-NAIROBI-01",
            assetName = "Nairobi RO 1000",
            systemType = "RO Plant",
            clientName = "Purveyor Test Client",
            erpnextCustomerId = "CUST-NAIROBI-01",
            siteName = "Westlands Plant",
            siteLocation = "Nairobi",
            scheduledTimeLabel = "09:00",
            siteLat = -1.267,
            siteLng = 36.811,
            geofenceRadiusM = 200.0,
            jobType = JobType.QUARTERLY_PREVENTIVE,
            urgency = JobUrgency.HIGH,
            status = JobCardStatus.ASSIGNED,
            idempotencyKey = "idem-jc-nav-1",
        )
        store.saveJobCard(job)

        val vm = JobCardViewModel(
            repository = JobCardRepository(localStore = store, seedDemoJobsIfEmpty = false),
            clock = fixedClock(),
        )

        // At queue root, Back is not consumed
        assertFalse(vm.uiState.value.canNavigateBack)
        assertFalse(vm.navigateBack())

        // Open job -> JOB_ACCEPTANCE -> toggle data sheet
        vm.openJob(job.id)
        assertEquals(JobCardWorkflowScreen.JOB_ACCEPTANCE, vm.uiState.value.currentScreen)
        assertTrue(vm.uiState.value.canNavigateBack)

        vm.toggleDataSheet(true)
        assertTrue(vm.uiState.value.showDataSheet)

        // First Back closes Asset Data Sheet without leaving JOB_ACCEPTANCE
        assertTrue(vm.navigateBack())
        assertFalse(vm.uiState.value.showDataSheet)
        assertEquals(JobCardWorkflowScreen.JOB_ACCEPTANCE, vm.uiState.value.currentScreen)

        // Advance through workflow steps and verify LIFO unwinding + privacy mode dismissal
        vm.navigateToStep(JobCardWorkflowScreen.TRAVEL_MILESTONES)
        vm.navigateToStep(JobCardWorkflowScreen.SIGN_OFF_AND_BILLING)
        vm.setClientPrivacyMode(true)
        assertTrue(vm.uiState.value.clientPrivacyMode)

        // First Back exits Client Privacy Mode
        assertTrue(vm.navigateBack())
        assertFalse(vm.uiState.value.clientPrivacyMode)
        assertEquals(JobCardWorkflowScreen.SIGN_OFF_AND_BILLING, vm.uiState.value.currentScreen)

        // Next Backs unwind SIGN_OFF_AND_BILLING -> TRAVEL_MILESTONES -> JOB_ACCEPTANCE -> JOBS_LIST
        assertTrue(vm.navigateBack())
        assertEquals(JobCardWorkflowScreen.TRAVEL_MILESTONES, vm.uiState.value.currentScreen)

        assertTrue(vm.navigateBack())
        assertEquals(JobCardWorkflowScreen.JOB_ACCEPTANCE, vm.uiState.value.currentScreen)

        assertTrue(vm.navigateBack())
        assertEquals(JobCardWorkflowScreen.JOBS_LIST, vm.uiState.value.currentScreen)
        assertFalse(vm.uiState.value.canNavigateBack)
        assertFalse(vm.navigateBack())
    }

    @Test
    fun chatViewModelBackNavigationRespectsTechnicianAndScopedOperatorHierarchy() {
        val jobStore = InMemoryJobCardLocalStore()
        val jobRepo = JobCardRepository(localStore = jobStore, seedDemoJobsIfEmpty = false)
        val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore(), seedDemoDataIfEmpty = false)
        val promptRepo = AdminPromptRepository(volumeRepository = volRepo)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        chatRepo.ensureChannel("RO-NAIROBI-01")

        val vm = ChatViewModel(
            chatRepository = chatRepo,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = promptRepo,
            clock = fixedClock(),
            initialViewerRole = ChatViewerRole.TECHNICIAN,
            seedDemoCardsIfEmpty = false,
        )

        val channelId = ChatPrivacyRedactor.channelIdForAsset("RO-NAIROBI-01")
        assertEquals(ChatScreenDestination.CHANNELS_LIST, vm.uiState.value.destination)
        assertFalse(vm.uiState.value.canNavigateBack)
        assertFalse(vm.navigateBack())

        // Technician: CHANNELS_LIST -> ASSET_CHANNEL -> JOB_CARD_THREAD
        vm.openChannel(channelId)
        assertEquals(ChatScreenDestination.ASSET_CHANNEL, vm.uiState.value.destination)
        assertTrue(vm.uiState.value.canNavigateBack)

        vm.openJobCardThread(channelId, "jc-nav-1")
        assertEquals(ChatScreenDestination.JOB_CARD_THREAD, vm.uiState.value.destination)
        assertTrue(vm.uiState.value.canNavigateBack)

        // Back 1: JOB_CARD_THREAD -> ASSET_CHANNEL
        assertTrue(vm.navigateBack())
        assertEquals(ChatScreenDestination.ASSET_CHANNEL, vm.uiState.value.destination)

        // Back 2: ASSET_CHANNEL -> CHANNELS_LIST
        assertTrue(vm.navigateBack())
        assertEquals(ChatScreenDestination.CHANNELS_LIST, vm.uiState.value.destination)
        assertFalse(vm.navigateBack())

        // Scoped Operator: locked to ASSET_CHANNEL -> JOB_CARD_THREAD -> ASSET_CHANNEL -> yields false (never CHANNELS_LIST)
        vm.configureScope(ChatViewerRole.OPERATOR, "RO-NAIROBI-01", "+254700000111")
        assertEquals(ChatScreenDestination.ASSET_CHANNEL, vm.uiState.value.destination)
        assertFalse(vm.uiState.value.canNavigateBack)
        assertFalse(vm.navigateBack())

        vm.openJobCardThread(channelId, "jc-nav-1")
        assertEquals(ChatScreenDestination.JOB_CARD_THREAD, vm.uiState.value.destination)
        assertTrue(vm.uiState.value.canNavigateBack)

        assertTrue(vm.navigateBack())
        assertEquals(ChatScreenDestination.ASSET_CHANNEL, vm.uiState.value.destination)
        assertFalse(vm.uiState.value.canNavigateBack)
        assertFalse(vm.navigateBack())
    }
}
