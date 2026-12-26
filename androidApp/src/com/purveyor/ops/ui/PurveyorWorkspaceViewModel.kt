package com.purveyor.ops.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.purveyor.ops.calendar.data.OkHttpCalendarApiClient
import com.purveyor.ops.calendar.data.PurveyorCalendarDatabase
import com.purveyor.ops.calendar.data.RoomCalendarCacheStore
import com.purveyor.ops.calendar.ui.CalendarViewModel
import com.purveyor.ops.chat.data.AssetChatRepository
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
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.data.WorkManagerVolumeSyncScheduler
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsViewModel
import com.purveyor.ops.lifecycle.ui.VolumeCaptureViewModel
import com.purveyor.ops.network.OfflineSyncQueue
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.PurveyorSyncEventBus
import com.purveyor.ops.planthealth.data.OkHttpPlantHealthApiTransport
import com.purveyor.ops.planthealth.data.PlantHealthRepository
import com.purveyor.ops.planthealth.data.PurveyorPlantHealthDatabase
import com.purveyor.ops.planthealth.data.RoomPlantHealthStore
import com.purveyor.ops.planthealth.data.WorkManagerPlantHealthSyncScheduler
import com.purveyor.ops.planthealth.ui.PlantHealthViewModel
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.EncryptedTokenStore
import com.purveyor.ops.security.LocationTracker
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

data class PurveyorWorkspaceDependencies(
    val deviceIdentityProvider: DeviceIdentityProvider,
    val tokenStore: EncryptedTokenStore,
    val timeClock: TimeAuthorityClock,
    val syncQueue: OfflineSyncQueue,
    val eventBus: AuthEventBus,
    val locationTracker: LocationTracker,
    val sharedHttpClient: OkHttpClient,
    val jobCardViewModel: JobCardViewModel,
    val volumeCaptureViewModel: VolumeCaptureViewModel,
    val adminPromptsViewModel: AdminFilterPromptsViewModel,
    val calendarViewModel: CalendarViewModel,
    val chatViewModel: ChatViewModel,
    val inventoryViewModel: InventoryAndAttachmentsViewModel,
    val plantHealthViewModel: PlantHealthViewModel,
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

                val apiBaseUrl = PurveyorApiConfig.DEFAULT_BASE_URL
                val locationTracker = LocationTracker(appContext)
                val sharedHttpClient = PurveyorHttpClientFactory.create(
                    baseUrl = apiBaseUrl,
                    tokenStore = tokenStore,
                    deviceIdentityProvider = deviceIdentityProvider,
                    locationProvider = locationTracker,
                    timeClock = timeClock,
                    eventBus = eventBus,
                )
                val jobCardDb = PurveyorJobCardDatabase.getInstance(appContext)
                val jobCardStore = RoomJobCardLocalStore(jobCardDb)
                jobCardStore.preloadOnIo()
                val jobCardSyncScheduler = WorkManagerJobCardSyncScheduler(appContext)
                val jobCardRepository = JobCardRepository(
                    localStore = jobCardStore,
                    transport = OkHttpJobCardApiTransport(baseUrl = apiBaseUrl, client = sharedHttpClient),
                    scheduler = jobCardSyncScheduler,
                    baseUrl = apiBaseUrl,
                    seedDemoJobsIfEmpty = false,
                )

                val volumeStore = RoomVolumeLifecycleStore(PurveyorVolumeDatabase.getInstance(appContext))
                volumeStore.preloadOnIo()
                val volumeRepository = VolumeLifecycleRepository(
                    store = volumeStore,
                    transport = OkHttpVolumeCaptureApiTransport(
                        baseUrl = apiBaseUrl,
                        client = sharedHttpClient,
                        appContext = appContext,
                    ),
                    scheduler = WorkManagerVolumeSyncScheduler(appContext),
                    baseUrl = apiBaseUrl,
                    seedDemoDataIfEmpty = false,
                )
                val volumeViewModel = VolumeCaptureViewModel(
                    repository = volumeRepository,
                    clock = timeClock,
                    initialAssetId = "",
                    currentDeviceId = deviceId,
                )
                val adminPromptRepository = AdminPromptRepository(volumeRepository = volumeRepository)
                val adminPromptsViewModel = AdminFilterPromptsViewModel(
                    repository = adminPromptRepository,
                    clock = timeClock,
                    initialAssetId = "",
                    restrictToAssignedAssets = true,
                )

                val plantHealthStore = RoomPlantHealthStore(PurveyorPlantHealthDatabase.getInstance(appContext))
                plantHealthStore.preloadOnIo()
                val plantHealthRepository = PlantHealthRepository(
                    store = plantHealthStore,
                    syncScheduler = WorkManagerPlantHealthSyncScheduler(appContext),
                    apiTransport = OkHttpPlantHealthApiTransport(
                        baseUrl = apiBaseUrl,
                        client = sharedHttpClient,
                    ),
                    baseUrl = apiBaseUrl,
                    deviceId = deviceId,
                )
                val plantHealthViewModel = PlantHealthViewModel(
                    repository = plantHealthRepository,
                    clock = timeClock,
                    initialAssetId = "RO-1000-001",
                    accessTokenProvider = { tokenStore.getSession()?.accessToken },
                    onCriticalSnapshot = { snapshot ->
                        val activeSession = tokenStore.getSession()
                        val isTechnician = activeSession?.role == com.purveyor.ops.security.SubjectRole.TECHNICIAN
                        val canNotify = !isTechnician || jobCardRepository.listJobCards().any { jc ->
                            jc.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                                jc.assetId.equals(snapshot.assetId, ignoreCase = true)
                        }
                        if (canNotify) {
                            com.purveyor.ops.planthealth.data.RoPlantAlertNotifier.notifyIfCritical(
                                appContext,
                                snapshot,
                            )
                        }
                    },
                )
                volumeViewModel.setOnReadingRecordedListener { reading ->
                    plantHealthViewModel.onMeterReadingCaptured(reading)
                }

                val calendarStore = RoomCalendarCacheStore(PurveyorCalendarDatabase.getInstance(appContext))
                calendarStore.preloadOnIo()
                val calendarViewModel = CalendarViewModel(
                    cacheStore = calendarStore,
                    jobCardRepository = jobCardRepository,
                    volumeRepository = volumeRepository,
                    adminPromptRepository = adminPromptRepository,
                    clock = timeClock,
                    apiClient = OkHttpCalendarApiClient(baseUrl = apiBaseUrl, client = sharedHttpClient),
                    seedDemoEventsIfEmpty = false,
                )

                val chatStore = RoomChatLocalStore(PurveyorChatDatabase.getInstance(appContext))
                chatStore.preloadOnIo()
                val chatRepository = AssetChatRepository(
                    store = chatStore,
                    transport = OkHttpChatApiTransport(
                        baseUrl = apiBaseUrl,
                        client = sharedHttpClient,
                        appContext = appContext,
                    ),
                    scheduler = WorkManagerChatSyncScheduler(appContext),
                    baseUrl = apiBaseUrl,
                )
                val chatViewModel = ChatViewModel(
                    chatRepository = chatRepository,
                    jobCardRepository = jobCardRepository,
                    volumeRepository = volumeRepository,
                    adminPromptRepository = adminPromptRepository,
                    clock = timeClock,
                    initialSubjectId = "",
                    seedDemoCardsIfEmpty = false,
                )

                val travelStore = com.purveyor.ops.jobcard.data.RoomTravelLocalStore(jobCardDb)
                travelStore.preloadOnIo()
                val travelRepository = com.purveyor.ops.jobcard.data.TravelExpenseRepository(
                    store = travelStore,
                    transport = com.purveyor.ops.jobcard.data.OkHttpTravelApiTransport(
                        baseUrl = apiBaseUrl,
                        appContext = appContext,
                        client = sharedHttpClient,
                    ),
                    syncScheduler = jobCardSyncScheduler,
                    chatRepository = chatRepository,
                    baseUrl = apiBaseUrl,
                )
                val partOrderStore = com.purveyor.ops.jobcard.data.RoomPartOrderLocalStore(jobCardDb)
                partOrderStore.preloadOnIo()
                val partOrderRepository = com.purveyor.ops.jobcard.data.PartOrderRepository(
                    store = partOrderStore,
                    transport = com.purveyor.ops.jobcard.data.OkHttpPartOrderApiTransport(
                        baseUrl = apiBaseUrl,
                        client = sharedHttpClient,
                    ),
                    chatRepository = chatRepository,
                    syncScheduler = jobCardSyncScheduler,
                    baseUrl = apiBaseUrl,
                )
                val workDoneStore = com.purveyor.ops.jobcard.data.RoomWorkDoneLocalStore(jobCardDb)
                workDoneStore.preloadOnIo()
                val workDoneRepository = com.purveyor.ops.jobcard.data.WorkDoneRepository(
                    store = workDoneStore,
                    transport = com.purveyor.ops.jobcard.data.OkHttpWorkDoneApiTransport(
                        baseUrl = apiBaseUrl,
                        client = sharedHttpClient,
                        appContext = appContext,
                    ),
                    chatRepository = chatRepository,
                    syncScheduler = jobCardSyncScheduler,
                    baseUrl = apiBaseUrl,
                )
                val inventoryStore = RoomInventoryAndAttachmentStore(
                    PurveyorInventoryDatabase.getInstance(appContext).inventoryDao(),
                )
                inventoryStore.preloadOnIo()
                val inventoryRepository = InventoryAndAttachmentRepository(
                    store = inventoryStore,
                    chatRepository = chatRepository,
                    apiTransport = OkHttpInventoryAndAttachmentApiTransport(
                        baseUrl = apiBaseUrl,
                        httpClient = sharedHttpClient,
                        appContext = appContext,
                    ),
                    syncScheduler = WorkManagerInventorySyncScheduler(appContext),
                    syncBaseUrl = apiBaseUrl,
                )
                val inventoryViewModel = InventoryAndAttachmentsViewModel(
                    repository = inventoryRepository,
                    clock = timeClock,
                    onChatFeedMutated = { chatViewModel.refreshLocalProjection() },
                )

                val jobCardViewModel = JobCardViewModel(
                    repository = jobCardRepository,
                    clock = timeClock,
                    timerNotifier = AndroidOngoingTimerNotifier(appContext),
                    travelRepository = travelRepository,
                    partOrderRepository = partOrderRepository,
                    workDoneRepository = workDoneRepository,
                    currentTechnicianId = { tokenStore.getSession()?.subjectId ?: "tech-01" },
                    currentTechnicianName = { tokenStore.getSession()?.subjectId ?: "Field Technician" },
                    onChatFeedMutated = { chatViewModel.refreshLocalProjection() },
                    httpClient = sharedHttpClient,
                    appContext = appContext,
                    onChatMessageReceived = {
                        val sess = tokenStore.getSession()
                        if (sess != null) {
                            chatViewModel.syncNowAsync(
                                accessToken = sess.accessToken,
                                deviceId = sess.deviceId,
                            )
                        }
                    },
                    onJobCardDeleted = { deletedJobId, channelId, channelScope, channelDeleted ->
                        val sess = tokenStore.getSession()
                        chatViewModel.handleJobCardDeleted(
                            jobCardId = deletedJobId,
                            channelId = channelId,
                            channelScope = channelScope,
                            channelDeleted = channelDeleted,
                            accessToken = sess?.accessToken,
                            deviceId = sess?.deviceId,
                        )
                    },
                    onBaselineShortfallInventoryRequest = { job, shortfallItems ->
                        val sess = tokenStore.getSession()
                        inventoryViewModel.submitAutoShortfallInventoryRequest(
                            jobCardId = job.id,
                            jobCardNo = job.jobCardNo,
                            assetId = job.assetId,
                            shortfallItems = shortfallItems,
                            accessToken = sess?.accessToken,
                            deviceId = sess?.deviceId,
                        )
                    },
                )

                // Re-hydrate in-memory Room caches whenever a background WorkManager worker finishes
                // mutating SQLite, preventing split-brain state between worker & foreground UI.
                viewModelScope.launch(Dispatchers.IO) {
                    PurveyorSyncEventBus.workerSynced.collect { domain ->
                        when (domain) {
                            "job_card" -> {
                                jobCardStore.preloadOnIo()
                                travelStore.preloadOnIo()
                                partOrderStore.preloadOnIo()
                                workDoneStore.preloadOnIo()
                                jobCardViewModel.reloadFromStore()
                                chatViewModel.refreshLocalProjection()
                            }
                            "chat" -> {
                                chatStore.preloadOnIo()
                                chatViewModel.refreshLocalProjection()
                            }
                            "volume" -> {
                                volumeStore.preloadOnIo()
                                val activeAsset = volumeViewModel.uiState.value.assetId
                                if (activeAsset.isNotBlank()) {
                                    volumeViewModel.loadAsset(activeAsset)
                                }
                            }
                            "inventory" -> {
                                inventoryStore.preloadOnIo()
                                inventoryViewModel.refresh()
                                chatViewModel.refreshLocalProjection()
                            }
                            "plant_health" -> {
                                plantHealthStore.preloadOnIo()
                                plantHealthViewModel.onBackgroundSyncCompleted()
                            }
                        }
                    }
                }

                _initState.value = WorkspaceInitState.Ready(
                    PurveyorWorkspaceDependencies(
                        deviceIdentityProvider = deviceIdentityProvider,
                        tokenStore = tokenStore,
                        timeClock = timeClock,
                        syncQueue = syncQueue,
                        eventBus = eventBus,
                        locationTracker = locationTracker,
                        sharedHttpClient = sharedHttpClient,
                        jobCardViewModel = jobCardViewModel,
                        volumeCaptureViewModel = volumeViewModel,
                        adminPromptsViewModel = adminPromptsViewModel,
                        calendarViewModel = calendarViewModel,
                        chatViewModel = chatViewModel,
                        inventoryViewModel = inventoryViewModel,
                        plantHealthViewModel = plantHealthViewModel,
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
