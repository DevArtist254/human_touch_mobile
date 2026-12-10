package com.purveyor.ops.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.purveyor.ops.calendar.data.OkHttpCalendarApiClient
import com.purveyor.ops.calendar.data.PurveyorCalendarDatabase
import com.purveyor.ops.calendar.data.RoomCalendarCacheStore
import com.purveyor.ops.calendar.ui.CalendarViewModel
import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.ChatSyncWorker
import com.purveyor.ops.chat.data.OkHttpChatApiTransport
import com.purveyor.ops.chat.data.PurveyorChatDatabase
import com.purveyor.ops.chat.data.RoomChatLocalStore
import com.purveyor.ops.chat.data.WorkManagerChatSyncScheduler
import com.purveyor.ops.chat.ui.ChatViewModel
import com.purveyor.ops.inventory.data.InventoryAndAttachmentRepository
import com.purveyor.ops.inventory.data.OkHttpInventoryAndAttachmentApiTransport
import com.purveyor.ops.inventory.data.PurveyorInventoryDatabase
import com.purveyor.ops.inventory.data.RoomInventoryAndAttachmentStore
import com.purveyor.ops.inventory.data.WorkManagerInventorySyncScheduler
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.JobCardSyncWorker
import com.purveyor.ops.jobcard.data.OkHttpJobCardApiTransport
import com.purveyor.ops.jobcard.data.PurveyorJobCardDatabase
import com.purveyor.ops.jobcard.data.RoomJobCardLocalStore
import com.purveyor.ops.jobcard.data.WorkManagerJobCardSyncScheduler
import com.purveyor.ops.jobcard.domain.AndroidOngoingTimerNotifier
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.OkHttpVolumeCaptureApiTransport
import com.purveyor.ops.lifecycle.data.PurveyorVolumeDatabase
import com.purveyor.ops.lifecycle.data.RoomVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeCaptureSyncWorker
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.data.WorkManagerVolumeSyncScheduler
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsViewModel
import com.purveyor.ops.lifecycle.ui.VolumeCaptureViewModel
import com.purveyor.ops.network.OfflineSyncQueue
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.EncryptedTokenStore
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PurveyorWorkspaceDependencies(
    val deviceIdentityProvider: DeviceIdentityProvider,
    val tokenStore: EncryptedTokenStore,
    val timeClock: TimeAuthorityClock,
    val syncQueue: OfflineSyncQueue,
    val eventBus: AuthEventBus,
    val jobCardViewModel: JobCardViewModel,
    val volumeCaptureViewModel: VolumeCaptureViewModel,
    val adminPromptsViewModel: AdminFilterPromptsViewModel,
    val calendarViewModel: CalendarViewModel,
    val chatViewModel: ChatViewModel,
    val inventoryViewModel: InventoryAndAttachmentsViewModel,
)

sealed interface WorkspaceInitState {
    data object Loading : WorkspaceInitState
    data class Ready(val dependencies: PurveyorWorkspaceDependencies) : WorkspaceInitState
    data class Failed(val message: String) : WorkspaceInitState
}

/**
 * Lifecycle-aware [AndroidViewModel] retaining all Purveyor repositories and feature ViewModels
 * across configuration changes (screen rotation, foldables, window resizing) while performing
 * EncryptedSharedPreferences and Room database hydration strictly on [Dispatchers.IO].
 */
class PurveyorWorkspaceViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val _initState = MutableStateFlow<WorkspaceInitState>(WorkspaceInitState.Loading)
    val initState: StateFlow<WorkspaceInitState> = _initState.asStateFlow()

    init {
        initializeAsync()
    }

    private fun initializeAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val appContext = getApplication<Application>().applicationContext

                val deviceIdentityProvider = DeviceIdentityProvider.create(appContext)
                val tokenStore = EncryptedTokenStore.create(appContext)
                // Warm Keystore / EncryptedSharedPreferences off the main thread
                val deviceId = deviceIdentityProvider.getDeviceMetadata().deviceId
                tokenStore.getSession()

                val timeClock = TimeAuthorityClock()
                val syncQueue = OfflineSyncQueue(timeClock)
                val eventBus = AuthEventBus()

                val jobCardStore = RoomJobCardLocalStore(PurveyorJobCardDatabase.getInstance(appContext))
                jobCardStore.preloadOnIo()
                val jobCardRepository = JobCardRepository(
                    localStore = jobCardStore,
                    transport = OkHttpJobCardApiTransport(baseUrl = JobCardSyncWorker.DEFAULT_BASE_URL),
                    scheduler = WorkManagerJobCardSyncScheduler(appContext),
                    baseUrl = JobCardSyncWorker.DEFAULT_BASE_URL,
                )
                val jobCardViewModel = JobCardViewModel(
                    repository = jobCardRepository,
                    clock = timeClock,
                    timerNotifier = AndroidOngoingTimerNotifier(appContext),
                )

                val volumeStore = RoomVolumeLifecycleStore(PurveyorVolumeDatabase.getInstance(appContext))
                volumeStore.preloadOnIo()
                val volumeRepository = VolumeLifecycleRepository(
                    store = volumeStore,
                    transport = OkHttpVolumeCaptureApiTransport(baseUrl = VolumeCaptureSyncWorker.DEFAULT_BASE_URL),
                    scheduler = WorkManagerVolumeSyncScheduler(appContext),
                    baseUrl = VolumeCaptureSyncWorker.DEFAULT_BASE_URL,
                )
                val volumeViewModel = VolumeCaptureViewModel(
                    repository = volumeRepository,
                    clock = timeClock,
                    currentDeviceId = deviceId,
                )
                val adminPromptRepository = AdminPromptRepository(volumeRepository = volumeRepository)
                val adminPromptsViewModel = AdminFilterPromptsViewModel(
                    repository = adminPromptRepository,
                    clock = timeClock,
                )

                val calendarStore = RoomCalendarCacheStore(PurveyorCalendarDatabase.getInstance(appContext))
                calendarStore.preloadOnIo()
                val calendarViewModel = CalendarViewModel(
                    cacheStore = calendarStore,
                    jobCardRepository = jobCardRepository,
                    volumeRepository = volumeRepository,
                    adminPromptRepository = adminPromptRepository,
                    clock = timeClock,
                    apiClient = OkHttpCalendarApiClient(baseUrl = JobCardSyncWorker.DEFAULT_BASE_URL),
                )

                val chatStore = RoomChatLocalStore(PurveyorChatDatabase.getInstance(appContext))
                chatStore.preloadOnIo()
                val chatRepository = AssetChatRepository(
                    store = chatStore,
                    transport = OkHttpChatApiTransport(baseUrl = ChatSyncWorker.DEFAULT_BASE_URL),
                    scheduler = WorkManagerChatSyncScheduler(appContext),
                    baseUrl = ChatSyncWorker.DEFAULT_BASE_URL,
                )
                val chatViewModel = ChatViewModel(
                    chatRepository = chatRepository,
                    jobCardRepository = jobCardRepository,
                    volumeRepository = volumeRepository,
                    adminPromptRepository = adminPromptRepository,
                    clock = timeClock,
                )

                val inventoryStore = RoomInventoryAndAttachmentStore(
                    PurveyorInventoryDatabase.getInstance(appContext).inventoryDao(),
                )
                inventoryStore.preloadOnIo()
                val inventoryRepository = InventoryAndAttachmentRepository(
                    store = inventoryStore,
                    chatRepository = chatRepository,
                    apiTransport = OkHttpInventoryAndAttachmentApiTransport(baseUrl = ChatSyncWorker.DEFAULT_BASE_URL),
                    syncScheduler = WorkManagerInventorySyncScheduler(appContext),
                    syncBaseUrl = ChatSyncWorker.DEFAULT_BASE_URL,
                )
                val inventoryViewModel = InventoryAndAttachmentsViewModel(
                    repository = inventoryRepository,
                    clock = timeClock,
                    onChatFeedMutated = { chatViewModel.refreshLocalProjection() },
                )

                _initState.value = WorkspaceInitState.Ready(
                    PurveyorWorkspaceDependencies(
                        deviceIdentityProvider = deviceIdentityProvider,
                        tokenStore = tokenStore,
                        timeClock = timeClock,
                        syncQueue = syncQueue,
                        eventBus = eventBus,
                        jobCardViewModel = jobCardViewModel,
                        volumeCaptureViewModel = volumeViewModel,
                        adminPromptsViewModel = adminPromptsViewModel,
                        calendarViewModel = calendarViewModel,
                        chatViewModel = chatViewModel,
                        inventoryViewModel = inventoryViewModel,
                    ),
                )
            } catch (t: Throwable) {
                _initState.value = WorkspaceInitState.Failed(
                    t.message ?: "Failed to initialize Purveyor local workspace.",
                )
            }
        }
    }

    override fun onCleared() {
        val ready = _initState.value as? WorkspaceInitState.Ready
        ready?.dependencies?.let { deps ->
            deps.jobCardViewModel.close()
            deps.volumeCaptureViewModel.close()
            deps.calendarViewModel.close()
            deps.chatViewModel.close()
            deps.inventoryViewModel.close()
        }
        super.onCleared()
    }
}
