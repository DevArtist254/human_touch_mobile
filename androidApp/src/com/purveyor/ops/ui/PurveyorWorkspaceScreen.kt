package com.purveyor.ops.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.purveyor.ops.network.LoginLocationInput
import com.purveyor.ops.network.OkHttpAuthApiClient
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.purveyor.ops.calendar.data.InMemoryCalendarCacheStore
import com.purveyor.ops.calendar.domain.CalendarViewerRole
import com.purveyor.ops.calendar.ui.CalendarViewModel
import com.purveyor.ops.calendar.ui.OperationsCalendarScreen
import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.ui.ChatViewModel
import com.purveyor.ops.chat.ui.PurveyorChatHost
import com.purveyor.ops.inventory.data.InMemoryInventoryAndAttachmentStore
import com.purveyor.ops.inventory.data.InventoryAndAttachmentRepository
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.inventory.ui.InventoryManagerQueueScreen
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.jobcard.ui.PurveyorJobCardHost
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsScreen
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsViewModel
import com.purveyor.ops.lifecycle.ui.CameraVolumeCaptureScreen
import com.purveyor.ops.lifecycle.ui.VolumeCaptureViewModel
import com.purveyor.ops.network.OfflineSyncQueue
import com.purveyor.ops.network.QueuedActionType
import com.purveyor.ops.operator.ScopedOperatorChecklistScreen
import com.purveyor.ops.planthealth.data.InMemoryPlantHealthStore
import com.purveyor.ops.planthealth.data.PlantHealthRepository
import com.purveyor.ops.planthealth.domain.PlantHealthSubTab
import com.purveyor.ops.planthealth.ui.PlantHealthViewModel
import com.purveyor.ops.planthealth.ui.PlantHealthWorkspaceScreen
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.LocationPermissionState
import com.purveyor.ops.security.LocationProvider
import com.purveyor.ops.security.LocationResult
import com.purveyor.ops.security.LocationTracker
import com.purveyor.ops.security.SubjectRole
import com.purveyor.ops.security.TokenStore
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.OkHttpClient
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private enum class TechnicianTab(
    val shortLabel: String,
    val title: String,
) {
    JOB_CARDS("Jobs", "Job Cards"),
    CHAT("Chat", "Asset Channels"),
    INVENTORY("Parts", "Inventory Requests"),
    CALENDAR("Cal", "Operations Calendar"),
    CAMERA_VOLUME("Plant", "Plant Health & Meter"),
    ADMIN_PROMPTS("Alerts", "Filter Alerts"),
}

private enum class ScopedOperatorTab(
    val shortLabel: String,
    val title: String,
) {
    PLANT_HEALTH("Health", "Plant Health"),
    METER_CAPTURE("Meter", "Meter Capture"),
    MACHINE_CHECKLIST("Checks", "Machine Checklist"),
    ASSET_CHAT("Chat", "Asset Chat"),
    ASSET_CALENDAR("Cal", "Asset Calendar"),
}

/**
 * Top-level Purveyor Compose container hosting both distinct entry modes:
 * 1. Technician Mode (pre-registered Android device + role auth -> Job Cards, Asset/Job Chat, Operations Calendar, Plant Health & Camera Volume/RUL, Admin Prompts)
 * 2. Client / Operator Scoped Mode (QR + phone/email OTP strictly locked to a single asset_id & site geofence)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurveyorAppRoot(
    deviceIdentityProvider: DeviceIdentityProvider,
    tokenStore: TokenStore,
    timeClock: TimeAuthorityClock,
    syncQueue: OfflineSyncQueue,
    eventBus: AuthEventBus,
    locationProvider: LocationProvider? = null,
    sharedHttpClient: OkHttpClient? = null,
    jobCardViewModel: JobCardViewModel? = null,
    volumeCaptureViewModel: VolumeCaptureViewModel? = null,
    adminPromptsViewModel: AdminFilterPromptsViewModel? = null,
    calendarViewModel: CalendarViewModel? = null,
    chatViewModel: ChatViewModel? = null,
    inventoryViewModel: InventoryAndAttachmentsViewModel? = null,
    plantHealthViewModel: PlantHealthViewModel? = null,
) {
    val context = LocalContext.current
    val isPreview = LocalInspectionMode.current
    val coroutineScope = rememberCoroutineScope()
    val authApiClient = remember { OkHttpAuthApiClient(baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL) }
    val resolvedLocationProvider = remember(locationProvider, context, isPreview) {
        locationProvider ?: if (isPreview) null else LocationTracker(context.applicationContext)
    }
    var locationPermissionGranted by remember(context, isPreview) {
        mutableStateOf(
            if (isPreview) true else hasAnyLocationPermission(context),
        )
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        locationPermissionGranted =
            grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }
    val loginLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(loginLifecycleOwner, context, isPreview) {
        if (isPreview) return@DisposableEffect onDispose {}
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                locationPermissionGranted = hasAnyLocationPermission(context)
            }
        }
        loginLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { loginLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Clear legacy offline demo tokens so users always authenticate against live backend.devartist.art
    val initialSession = remember(tokenStore) {
        val existing = tokenStore.getSession()
        if (existing != null && (existing.accessToken == "demo-tech-access" || existing.accessToken == "demo-scoped-access")) {
            tokenStore.clearSession()
            null
        } else {
            existing
        }
    }

    var entryMode by remember {
        mutableStateOf(AppModeRouter.resolveEntryMode(initialSession))
    }
    var serverConnectionBanner by remember {
        mutableStateOf("Connecting to ${PurveyorApiConfig.DEFAULT_BASE_URL}…")
    }
    var serverConnected by remember { mutableStateOf(false) }
    var startupHydrated by remember { mutableStateOf(isPreview) }

    // Real tab navigation history stacks persisted across configuration changes
    var techTabStackCsv by rememberSaveable { mutableStateOf(TechnicianTab.JOB_CARDS.name) }
    val techTabStack = remember(techTabStackCsv) {
        TabBackStack.deserialize(techTabStackCsv, TechnicianTab.JOB_CARDS) { token ->
            runCatching { TechnicianTab.valueOf(token) }.getOrNull()
        }
    }
    val activeTechTab = techTabStack.current
    val navigateTechTab: (TechnicianTab) -> Unit = { target ->
        techTabStackCsv = techTabStack.navigateTo(target).serialize { it.name }
    }
    val popTechTab: () -> Boolean = {
        val popped = techTabStack.popBack()
        if (popped != null) {
            techTabStackCsv = popped.serialize { it.name }
            true
        } else {
            false
        }
    }
    val resetTechTabStack: () -> Unit = {
        techTabStackCsv = techTabStack.resetToHome().serialize { it.name }
    }

    var scopedTabStackCsv by rememberSaveable { mutableStateOf(ScopedOperatorTab.PLANT_HEALTH.name) }
    val scopedTabStack = remember(scopedTabStackCsv) {
        TabBackStack.deserialize(scopedTabStackCsv, ScopedOperatorTab.PLANT_HEALTH) { token ->
            runCatching { ScopedOperatorTab.valueOf(token) }.getOrNull()
        }
    }
    val activeScopedTab = scopedTabStack.current
    val navigateScopedTab: (ScopedOperatorTab) -> Unit = { target ->
        scopedTabStackCsv = scopedTabStack.navigateTo(target).serialize { it.name }
    }
    val popScopedTab: () -> Boolean = {
        val popped = scopedTabStack.popBack()
        if (popped != null) {
            scopedTabStackCsv = popped.serialize { it.name }
            true
        } else {
            false
        }
    }
    val resetScopedTabStack: () -> Unit = {
        scopedTabStackCsv = scopedTabStack.resetToHome().serialize { it.name }
    }
    val deviceMetadata = remember { deviceIdentityProvider.getDeviceMetadata() }
    val fallbackJobCardRepo = remember {
        JobCardRepository(localStore = InMemoryJobCardLocalStore())
    }
    val fallbackVolumeRepo = remember {
        VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
    }
    val fallbackAdminPromptRepo = remember {
        AdminPromptRepository(volumeRepository = fallbackVolumeRepo)
    }
    val fallbackChatRepo = remember {
        AssetChatRepository(store = InMemoryChatLocalStore())
    }
    val resolvedJobCardViewModel = remember(jobCardViewModel, timeClock) {
        jobCardViewModel ?: JobCardViewModel(
            repository = fallbackJobCardRepo,
            clock = timeClock,
        )
    }
    val resolvedVolumeViewModel = remember(volumeCaptureViewModel, timeClock, deviceMetadata.deviceId) {
        volumeCaptureViewModel ?: VolumeCaptureViewModel(
            repository = fallbackVolumeRepo,
            clock = timeClock,
            currentDeviceId = deviceMetadata.deviceId,
        )
    }
    val resolvedAdminPromptsViewModel = remember(adminPromptsViewModel, timeClock) {
        adminPromptsViewModel ?: AdminFilterPromptsViewModel(
            repository = fallbackAdminPromptRepo,
            clock = timeClock,
            initialAssetId = "",
            restrictToAssignedAssets = true,
        )
    }
    val resolvedCalendarViewModel = remember(calendarViewModel, timeClock) {
        calendarViewModel ?: CalendarViewModel(
            cacheStore = InMemoryCalendarCacheStore(),
            jobCardRepository = fallbackJobCardRepo,
            volumeRepository = fallbackVolumeRepo,
            adminPromptRepository = fallbackAdminPromptRepo,
            clock = timeClock,
        )
    }
    val resolvedChatViewModel = remember(chatViewModel, timeClock) {
        chatViewModel ?: ChatViewModel(
            chatRepository = fallbackChatRepo,
            jobCardRepository = fallbackJobCardRepo,
            volumeRepository = fallbackVolumeRepo,
            adminPromptRepository = fallbackAdminPromptRepo,
            clock = timeClock,
        )
    }
    val resolvedInventoryViewModel = remember(inventoryViewModel, timeClock, resolvedChatViewModel) {
        inventoryViewModel ?: InventoryAndAttachmentsViewModel(
            repository = InventoryAndAttachmentRepository(
                store = InMemoryInventoryAndAttachmentStore(),
                chatRepository = fallbackChatRepo,
            ),
            clock = timeClock,
            onChatFeedMutated = { resolvedChatViewModel.refreshLocalProjection() },
        )
    }
    val resolvedPlantHealthViewModel = remember(plantHealthViewModel, timeClock) {
        plantHealthViewModel ?: PlantHealthViewModel(
            repository = PlantHealthRepository(store = InMemoryPlantHealthStore()),
            clock = timeClock,
            initialAssetId = "RO-1000-001",
        )
    }
    DisposableEffect(resolvedVolumeViewModel, resolvedPlantHealthViewModel) {
        resolvedVolumeViewModel.setOnReadingRecordedListener { reading ->
            resolvedPlantHealthViewModel.onMeterReadingCaptured(reading)
        }
        onDispose {}
    }
    DisposableEffect(resolvedPlantHealthViewModel, resolvedChatViewModel, entryMode) {
        resolvedPlantHealthViewModel.setOnServerSyncedListener { _ ->
            when (val m = entryMode) {
                is AppEntryMode.TechnicianWorkspace -> resolvedChatViewModel.syncNowAsync(
                    accessToken = m.session.accessToken,
                    deviceId = m.deviceId,
                )
                is AppEntryMode.ClientOperatorScopedWorkspace -> resolvedChatViewModel.syncNowAsync(
                    accessToken = m.session.accessToken,
                    deviceId = null,
                )
                else -> Unit
            }
        }
        onDispose {
            resolvedPlantHealthViewModel.setOnServerSyncedListener(null)
        }
    }
    var techPlantSubMode by rememberSaveable { mutableStateOf("PLANT_HEALTH") }
    var techShiftWizardTrigger by rememberSaveable { mutableIntStateOf(0) }
    var techShiftLogsTrigger by rememberSaveable { mutableIntStateOf(0) }
    var scopedSignOffBanner by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(eventBus) {
        eventBus.events.collect { securityEvent ->
            resolvedJobCardViewModel.stopRealtimeSync()
            entryMode = AppModeRouter.handleSecurityEvent(securityEvent)
        }
    }

    // Sync authoritative server UTC clock on launch
    LaunchedEffect(isPreview) {
        if (isPreview) {
            serverConnectionBanner = "Preview Mode (${PurveyorApiConfig.DEFAULT_BASE_URL})"
            startupHydrated = true
            return@LaunchedEffect
        }
        val res = withTimeoutOrNull(2500L) {
            withContext(Dispatchers.IO) { authApiClient.fetchTimeAuthority() }
        }
        if (res != null) {
            res.onSuccess { authTime ->
                timeClock.syncFromServerEpochMs(authTime.serverEpochMs)
                serverConnected = true
                serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
            }.onFailure { err ->
                serverConnected = false
                serverConnectionBanner = "Live API Unreachable (${err.message ?: "offline"})"
            }
        } else {
            serverConnected = false
            serverConnectionBanner = "Live API Timed Out (offline)"
        }
        startupHydrated = true
    }

    // Kick off live sync whenever a real authenticated session is active
    LaunchedEffect(entryMode, isPreview) {
        if (isPreview) return@LaunchedEffect
        when (val mode = entryMode) {
            is AppEntryMode.TechnicianWorkspace -> {
                val sess = mode.session
                resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                resolvedChatViewModel.configureScope(ChatViewerRole.TECHNICIAN, null, sess.subjectId)
                resolvedInventoryViewModel.configureScope(
                    ChatViewerRole.TECHNICIAN,
                    null,
                    sess.subjectId,
                    "Technician (${sess.subjectId})",
                )
                resolvedJobCardViewModel.startRealtimeSync(
                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                    tokenProvider = { tokenStore.getSession()?.accessToken ?: sess.accessToken },
                )
                resolvedJobCardViewModel.syncFromBackendAsync(
                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                )
                resolvedChatViewModel.syncNowAsync(
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                )
                resolvedCalendarViewModel.refreshAsync(
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                )
                resolvedInventoryViewModel.syncFromBackendAsync(
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                )
                resolvedVolumeViewModel.syncFromBackendAsync(
                    accessToken = sess.accessToken,
                    deviceId = mode.deviceId,
                )
            }

            is AppEntryMode.ClientOperatorScopedWorkspace -> {
                val sess = mode.session
                val calRole = if (sess.role == SubjectRole.CLIENT_SIGNER) {
                    CalendarViewerRole.CLIENT_SIGNER
                } else {
                    CalendarViewerRole.OPERATOR
                }
                val chatRole = if (sess.role == SubjectRole.CLIENT_SIGNER) {
                    ChatViewerRole.CLIENT_SIGNER
                } else {
                    ChatViewerRole.OPERATOR
                }
                // Configure strict single-asset zero-pricing scopes BEFORE initial network sync
                resolvedCalendarViewModel.configureScope(calRole, mode.scopedAssetId)
                resolvedChatViewModel.configureScope(chatRole, mode.scopedAssetId, sess.subjectId)
                resolvedInventoryViewModel.configureScope(
                    chatRole,
                    mode.scopedAssetId,
                    sess.subjectId,
                    "${chatRole.wireName} (${sess.subjectId})",
                )
                resolvedChatViewModel.syncNowAsync(
                    accessToken = sess.accessToken,
                    deviceId = null,
                )
                resolvedCalendarViewModel.refreshAsync(
                    accessToken = sess.accessToken,
                    deviceId = null,
                )
                resolvedInventoryViewModel.syncFromBackendAsync(
                    accessToken = sess.accessToken,
                    deviceId = null,
                    assetId = mode.scopedAssetId,
                )
                resolvedVolumeViewModel.syncFromBackendAsync(
                    assetId = mode.scopedAssetId,
                    accessToken = sess.accessToken,
                    deviceId = null,
                )
            }

            else -> {
                resolvedJobCardViewModel.stopRealtimeSync()
            }
        }
    }

    val triggerReconnectAndFlush: () -> Unit = {
        val currentSession = tokenStore.getSession()
        when (val mode = entryMode) {
            is AppEntryMode.TechnicianWorkspace -> {
                val token = currentSession?.accessToken ?: mode.session.accessToken
                val devId = currentSession?.deviceId ?: mode.deviceId
                resolvedJobCardViewModel.startRealtimeSync(
                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                    accessToken = token,
                    deviceId = devId,
                    tokenProvider = { tokenStore.getSession()?.accessToken ?: token },
                )
                resolvedJobCardViewModel.flushOfflineQueueAsync(accessToken = token, deviceId = devId)
                resolvedJobCardViewModel.pullRealtimeEventsAsync(
                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                    accessToken = token,
                    deviceId = devId,
                )
                resolvedChatViewModel.syncNowAsync(accessToken = token, deviceId = devId)
                resolvedInventoryViewModel.syncFromBackendAsync(accessToken = token, deviceId = devId)
                resolvedVolumeViewModel.flushOfflineQueueAsync(accessToken = token, deviceId = devId)
            }

            is AppEntryMode.ClientOperatorScopedWorkspace -> {
                val token = currentSession?.accessToken ?: mode.session.accessToken
                resolvedChatViewModel.syncNowAsync(accessToken = token, deviceId = null)
                resolvedInventoryViewModel.syncFromBackendAsync(
                    accessToken = token,
                    deviceId = null,
                    assetId = mode.scopedAssetId,
                )
                resolvedVolumeViewModel.flushOfflineQueueAsync(accessToken = token, deviceId = null)
            }

            else -> Unit
        }
    }

    var isPullRefreshing by remember { mutableStateOf(false) }
    val pullToRefreshState = rememberPullToRefreshState()

    val performPullToRefresh: () -> Unit = {
        if (!isPullRefreshing) {
            isPullRefreshing = true
            coroutineScope.launch {
                val startedAtMs = android.os.SystemClock.elapsedRealtime()
                try {
                    if (!isPreview) {
                        withContext(Dispatchers.IO) {
                            authApiClient.fetchTimeAuthority().onSuccess { authTime ->
                                timeClock.syncFromServerEpochMs(authTime.serverEpochMs)
                                serverConnected = true
                                serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                            }.onFailure {
                                serverConnected = false
                                serverConnectionBanner = "Offline · Queuing changes locally"
                            }
                        }
                        triggerReconnectAndFlush()
                        val currentSession = tokenStore.getSession()
                        when (val mode = entryMode) {
                            is AppEntryMode.TechnicianWorkspace -> {
                                val token = currentSession?.accessToken ?: mode.session.accessToken
                                val devId = currentSession?.deviceId ?: mode.deviceId
                                val assignedAssetsNow = resolvedJobCardViewModel.uiState.value.allJobs
                                    .filter {
                                        it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                                            it.assetId.isNotBlank()
                                    }
                                    .map { it.assetId.trim() }
                                    .distinct()
                                val preferredAssignedAssetId = resolvedJobCardViewModel.uiState.value.activeJob
                                    ?.takeIf {
                                        it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                                            it.assetId.isNotBlank()
                                    }
                                    ?.assetId
                                    ?.trim()
                                    ?: assignedAssetsNow.firstOrNull()
                                    ?: ""
                                resolvedJobCardViewModel.syncFromBackendAsync(
                                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                                    accessToken = token,
                                    deviceId = devId,
                                )
                                resolvedCalendarViewModel.refreshAsync(accessToken = token, deviceId = devId)
                                assignedAssetsNow.forEach { assignedAsset ->
                                    resolvedVolumeViewModel.syncFromBackendAsync(
                                        assetId = assignedAsset,
                                        accessToken = token,
                                        deviceId = devId,
                                    )
                                }
                                resolvedAdminPromptsViewModel.syncAssignedAssets(
                                    assignedAssetIds = assignedAssetsNow,
                                    preferredAssetId = preferredAssignedAssetId.ifBlank { null },
                                )
                            }

                            is AppEntryMode.ClientOperatorScopedWorkspace -> {
                                val token = currentSession?.accessToken ?: mode.session.accessToken
                                resolvedCalendarViewModel.refreshAsync(accessToken = token, deviceId = null)
                                resolvedVolumeViewModel.syncFromBackendAsync(
                                    assetId = mode.scopedAssetId,
                                    accessToken = token,
                                    deviceId = null,
                                )
                            }

                            else -> Unit
                        }
                    }
                    // Ensure at least one full 1-second radial SVG animation cycle completes
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAtMs
                    val remaining = RadialPulseDotMath.ANIMATION_DURATION_MS - elapsed
                    if (remaining > 0L) {
                        delay(remaining)
                    }
                } finally {
                    isPullRefreshing = false
                }
            }
        }
    }

    // Reconnect WebSocket and flush pending queues whenever app returns to foreground (ON_RESUME)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, entryMode, isPreview) {
        if (isPreview) {
            onDispose { }
        } else {
            var hasPaused = false
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> hasPaused = true
                    Lifecycle.Event.ON_RESUME -> {
                        if (hasPaused) {
                            hasPaused = false
                            coroutineScope.launch(Dispatchers.IO) {
                                authApiClient.fetchTimeAuthority().onSuccess { authTime ->
                                    timeClock.syncFromServerEpochMs(authTime.serverEpochMs)
                                    serverConnected = true
                                    serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                                }
                            }
                            triggerReconnectAndFlush()
                        }
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // Reconnect WebSocket and flush offline queues immediately when network connectivity returns
    DisposableEffect(context, entryMode, isPreview) {
        if (isPreview || entryMode !is AppEntryMode.TechnicianWorkspace && entryMode !is AppEntryMode.ClientOperatorScopedWorkspace) {
            onDispose { }
        } else {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm == null) {
                onDispose { }
            } else {
                var wasDisconnected = false
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onLost(network: Network) {
                        wasDisconnected = true
                        serverConnected = false
                        serverConnectionBanner = "Offline · Queuing changes locally"
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        if (hasInternet && wasDisconnected) {
                            wasDisconnected = false
                            serverConnected = true
                            serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                            triggerReconnectAndFlush()
                        }
                    }

                    override fun onAvailable(network: Network) {
                        if (wasDisconnected) {
                            wasDisconnected = false
                            serverConnected = true
                            serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                            triggerReconnectAndFlush()
                        }
                    }
                }
                @SuppressLint("MissingPermission")
                fun registerSafely(): Boolean = runCatching {
                    cm.registerDefaultNetworkCallback(callback)
                    true
                }.getOrDefault(false)
                val registered = registerSafely()
                onDispose {
                    if (registered) {
                        runCatching { cm.unregisterNetworkCallback(callback) }
                    }
                }
            }
        }
    }

    val jobCardUiState by resolvedJobCardViewModel.uiState.collectAsState()

    // Assets strictly assigned to this technician via active (non-completed) Job Cards.
    // Technicians must ONLY see Filter & System Alerts for assets they are actively assigned to.
    val assignedTechAssetIds = remember(jobCardUiState.allJobs) {
        jobCardUiState.allJobs
            .filter {
                it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                    it.assetId.isNotBlank()
            }
            .map { it.assetId.trim() }
            .distinct()
    }
    val preferredAssignedTechAssetId = remember(jobCardUiState.activeJob, assignedTechAssetIds) {
        jobCardUiState.activeJob
            ?.takeIf {
                it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                    it.assetId.isNotBlank()
            }
            ?.assetId
            ?.trim()
            ?.takeIf { it in assignedTechAssetIds }
            ?: assignedTechAssetIds.firstOrNull()
    }

    // Keep Volume Capture synced only to assets actively assigned to this technician
    LaunchedEffect(assignedTechAssetIds, preferredAssignedTechAssetId, entryMode, isPreview) {
        if (isPreview) return@LaunchedEffect
        val mode = entryMode as? AppEntryMode.TechnicianWorkspace ?: return@LaunchedEffect
        if (assignedTechAssetIds.isNotEmpty()) {
            val primaryAsset = preferredAssignedTechAssetId ?: assignedTechAssetIds.first()
            val currentVolAsset = resolvedVolumeViewModel.uiState.value.assetId
            if (currentVolAsset.isBlank() || currentVolAsset == "RO-PLANT-01" || currentVolAsset !in assignedTechAssetIds) {
                resolvedVolumeViewModel.loadAsset(primaryAsset)
            }
            assignedTechAssetIds.forEach { assetId ->
                resolvedVolumeViewModel.syncFromBackendAsync(
                    assetId = assetId,
                    accessToken = mode.session.accessToken,
                    deviceId = mode.deviceId,
                )
            }
        }
    }

    val chatUiState by resolvedChatViewModel.uiState.collectAsState()
    val adminPromptsUiState by resolvedAdminPromptsViewModel.uiState.collectAsState()
    val inventoryUiState by resolvedInventoryViewModel.uiState.collectAsState()
    val plantHealthUiState by resolvedPlantHealthViewModel.uiState.collectAsState()
    val volumeUiState by resolvedVolumeViewModel.uiState.collectAsState()
    val calendarUiState by resolvedCalendarViewModel.uiState.collectAsState()

    // Strictly scope Filter Alerts to the technician's actively assigned assets whenever
    // job assignments or synced filter units change (clears to 0 alerts when unassigned).
    LaunchedEffect(
        assignedTechAssetIds,
        preferredAssignedTechAssetId,
        volumeUiState.filterUnits,
        entryMode,
        isPreview,
    ) {
        if (entryMode is AppEntryMode.TechnicianWorkspace) {
            resolvedAdminPromptsViewModel.syncAssignedAssets(
                assignedAssetIds = assignedTechAssetIds,
                preferredAssetId = preferredAssignedTechAssetId,
            )
        }
    }
    var showNotificationCenter by rememberSaveable { mutableStateOf(false) }
    var scopedOpenShiftWizardTrigger by rememberSaveable { mutableIntStateOf(0) }
    var readNotificationIdsCsv by rememberSaveable { mutableStateOf("") }
    val readNotificationIds = remember(readNotificationIdsCsv) {
        readNotificationIdsCsv.split('|').filter { it.isNotBlank() }.toSet()
    }
    val markNotificationRead: (String) -> Unit = { id ->
        if (id.isNotBlank() && id !in readNotificationIds) {
            readNotificationIdsCsv = (readNotificationIds + id).joinToString("|")
        }
    }
    val liveNotifications = remember(
        entryMode,
        jobCardUiState,
        assignedTechAssetIds,
        adminPromptsUiState,
        inventoryUiState,
        chatUiState,
        plantHealthUiState,
        volumeUiState,
        calendarUiState,
        serverConnected,
    ) {
        when (val activeMode = entryMode) {
            is AppEntryMode.ClientOperatorScopedWorkspace -> buildOperatorNotifications(
                scopedAssetId = activeMode.scopedAssetId,
                plantHealthState = plantHealthUiState,
                volumeState = volumeUiState,
                calendarState = calendarUiState,
                chatState = chatUiState,
                serverConnected = serverConnected,
            )
            else -> buildPurveyorNotifications(
                jobCardState = jobCardUiState,
                adminPromptsState = adminPromptsUiState,
                inventoryState = inventoryUiState,
                chatState = chatUiState,
                serverConnected = serverConnected,
                plantHealthState = plantHealthUiState,
                assignedAssetIds = assignedTechAssetIds.toSet(),
            )
        }
    }
    val unreadNotificationCount = remember(liveNotifications, readNotificationIds) {
        liveNotifications.count { it.id !in readNotificationIds }
    }
    val scrollState = rememberScrollState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // Dismiss open soft keyboard and reset scroll position whenever the user switches tabs or screens
    LaunchedEffect(
        entryMode,
        activeTechTab,
        activeScopedTab,
        jobCardUiState.currentScreen,
        chatUiState.destination,
    ) {
        focusManager.clearFocus()
        keyboardController?.hide()
        scrollState.scrollTo(0)
    }

    val selectTechnicianTabWithSync: (AppEntryMode.TechnicianWorkspace, TechnicianTab, String) -> Unit =
        { mode, tab, currentAssetId ->
            when (tab) {
                TechnicianTab.JOB_CARDS -> Unit
                TechnicianTab.CHAT -> {
                    resolvedChatViewModel.configureScope(
                        ChatViewerRole.TECHNICIAN,
                        null,
                        mode.session.subjectId,
                    )
                    resolvedChatViewModel.syncNowAsync(
                        accessToken = mode.session.accessToken,
                        deviceId = mode.deviceId,
                    )
                }
                TechnicianTab.INVENTORY -> {
                    resolvedInventoryViewModel.refresh()
                    resolvedInventoryViewModel.syncFromBackendAsync(
                        accessToken = mode.session.accessToken,
                        deviceId = mode.deviceId,
                    )
                }
                TechnicianTab.CALENDAR -> {
                    resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                }
                TechnicianTab.CAMERA_VOLUME -> {
                    val targetAsset = currentAssetId.ifBlank { "RO-1000-001" }
                    resolvedPlantHealthViewModel.loadAsset(
                        assetId = targetAsset,
                        isTechnicianMode = true,
                        actorName = mode.session.subjectId,
                    )
                    resolvedVolumeViewModel.loadAsset(currentAssetId)
                    resolvedVolumeViewModel.syncFromBackendAsync(
                        assetId = currentAssetId,
                        accessToken = mode.session.accessToken,
                        deviceId = mode.deviceId,
                    )
                }
                TechnicianTab.ADMIN_PROMPTS -> {
                    resolvedAdminPromptsViewModel.syncAssignedAssets(
                        assignedAssetIds = assignedTechAssetIds,
                        preferredAssetId = currentAssetId.takeIf { it.isNotBlank() && it in assignedTechAssetIds },
                    )
                }
            }
            navigateTechTab(tab)
        }

    // Unified top-bar navigation state & action mirroring native Android Back behavior
    val topBarCanGoBack = when (entryMode) {
        is AppEntryMode.TechnicianWorkspace -> when {
            activeTechTab == TechnicianTab.JOB_CARDS && jobCardUiState.canNavigateBack -> true
            activeTechTab == TechnicianTab.CHAT && chatUiState.canNavigateBack -> true
            else -> techTabStack.canGoBack
        }
        is AppEntryMode.ClientOperatorScopedWorkspace -> when {
            activeScopedTab == ScopedOperatorTab.ASSET_CHAT && chatUiState.canNavigateBack -> true
            else -> scopedTabStack.canGoBack
        }
        is AppEntryMode.SecurityLocked -> true
        is AppEntryMode.ModeSelector -> false
    }

    val performTopBarBack: () -> Unit = {
        when (entryMode) {
            is AppEntryMode.TechnicianWorkspace -> {
                val handledNested = when (activeTechTab) {
                    TechnicianTab.JOB_CARDS -> resolvedJobCardViewModel.navigateBack()
                    TechnicianTab.CHAT -> resolvedChatViewModel.navigateBack()
                    else -> false
                }
                if (!handledNested) {
                    popTechTab()
                }
            }
            is AppEntryMode.ClientOperatorScopedWorkspace -> {
                val handledNested = if (activeScopedTab == ScopedOperatorTab.ASSET_CHAT) {
                    resolvedChatViewModel.navigateBack()
                } else {
                    false
                }
                if (!handledNested) {
                    popScopedTab()
                }
            }
            is AppEntryMode.SecurityLocked -> {
                tokenStore.clearSession()
                entryMode = AppEntryMode.ModeSelector
            }
            is AppEntryMode.ModeSelector -> Unit
        }
    }

    val topBarTitle = when (val mode = entryMode) {
        is AppEntryMode.ModeSelector -> "Purveyor Field Operations"
        is AppEntryMode.SecurityLocked -> "Session Locked"
        is AppEntryMode.TechnicianWorkspace -> when {
            activeTechTab == TechnicianTab.JOB_CARDS && jobCardUiState.activeJob != null &&
                jobCardUiState.currentScreen != com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen.JOBS_LIST ->
                jobCardUiState.activeJob?.jobCardNo ?: activeTechTab.title
            activeTechTab == TechnicianTab.CHAT && chatUiState.activeJobCardId != null ->
                "Job Thread · ${chatUiState.activeJobCardId}"
            activeTechTab == TechnicianTab.CHAT && chatUiState.activeChannel != null &&
                chatUiState.destination != com.purveyor.ops.chat.ui.ChatScreenDestination.CHANNELS_LIST ->
                chatUiState.activeChannel?.displayHandle ?: activeTechTab.title
            else -> activeTechTab.title
        }
        is AppEntryMode.ClientOperatorScopedWorkspace -> when {
            activeScopedTab == ScopedOperatorTab.ASSET_CHAT && chatUiState.activeJobCardId != null ->
                "Job Thread · ${chatUiState.activeJobCardId}"
            else -> "${activeScopedTab.title} · ${mode.scopedAssetId}"
        }
    }

    val topBarSubtitle = when (val m = entryMode) {
        is AppEntryMode.TechnicianWorkspace ->
            "${if (serverConnected) "Online" else "Offline"} · ${m.session.subjectId}"
        is AppEntryMode.ClientOperatorScopedWorkspace -> {
            val radiusMeters = m.session.geofenceRadiusMeters?.roundToInt() ?: 250
            "${if (serverConnected) "Online" else "Offline"} · ${m.session.role.wireName} · ${m.session.subjectId} · Geofence ±${radiusMeters}m"
        }
        else -> serverConnectionBanner
    }

    PurveyorTheme {
        if (!startupHydrated) {
            // Keep the eos-icons:rotating-gear splash spinning smoothly until startup finishes loading
            PurveyorRotatingGearSplash()
            return@PurveyorTheme
        }

        if (entryMode is AppEntryMode.ModeSelector) {
            PurveyorLoginScreen(
                serverConnected = serverConnected,
                deviceId = deviceMetadata.deviceId,
                appVersion = deviceMetadata.appVersion,
                locationPermissionGranted = locationPermissionGranted,
                onRequestLocationPermission = {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                },
                onCopyDeviceId = { idToCopy ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Purveyor Device ID", idToCopy))
                },
                onTechnicianLogin = { username, password, onResult ->
                    coroutineScope.launch {
                        val location = resolveTechnicianLoginLocation(context, resolvedLocationProvider)
                        val result = withContext(Dispatchers.IO) {
                            authApiClient.loginTechnician(
                                username = username,
                                password = password,
                                deviceId = deviceMetadata.deviceId,
                                appVersion = deviceMetadata.appVersion,
                                location = location,
                                deviceTimestampIso = timeClock.currentDeviceTimestampIsoUtc(),
                                monotonicElapsedMs = timeClock.monotonicElapsedMs(),
                            )
                        }
                        result.onSuccess { session ->
                            session.serverIssuedAtIso?.let {
                                runCatching { timeClock.syncFromServerIsoUtc(it) }
                            }
                            serverConnected = true
                            serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                            tokenStore.saveSession(session)
                            entryMode = AppModeRouter.resolveEntryMode(session)
                            onResult(null)
                        }.onFailure { err ->
                            onResult(formatFriendlyAuthError(err, deviceMetadata.deviceId))
                        }
                    }
                },
                onRequestQrChallenge = { qrTokenId, assetId, contact, onResult ->
                    coroutineScope.launch {
                        val rawResult = withContext(Dispatchers.IO) {
                            authApiClient.requestQrChallenge(
                                qrTokenId = qrTokenId,
                                assetId = assetId,
                                contact = contact,
                                channel = if (contact.contains("@")) "email" else "sms",
                            )
                        }
                        val formatted = rawResult.fold(
                            onSuccess = { Result.success(it) },
                            onFailure = { err ->
                                val friendlyMsg = formatFriendlyAuthError(err, deviceMetadata.deviceId)
                                val wrapped = if (err is PurveyorApiException) {
                                    PurveyorApiException(
                                        httpStatus = err.httpStatus,
                                        errorCode = err.errorCode,
                                        message = friendlyMsg,
                                        details = err.details,
                                    )
                                } else {
                                    IllegalStateException(friendlyMsg, err)
                                }
                                Result.failure(wrapped)
                            },
                        )
                        onResult(formatted)
                    }
                },
                onVerifyQrOtp = { challengeId, otpCode, onResult ->
                    coroutineScope.launch {
                        when (val locRes = resolveFreshOperatorLocation(resolvedLocationProvider)) {
                            is OperatorLocationResolution.PermissionRequired -> {
                                locationPermissionGranted = false
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    ),
                                )
                                onResult(
                                    "Location permission is required to verify you are at the machine site. " +
                                        "Grant GPS access and tap Verify OTP again.",
                                )
                                return@launch
                            }

                            is OperatorLocationResolution.CoarsePermissionOnly -> {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    ),
                                )
                                onResult(
                                    "Precise GPS Location is disabled (Android Approximate Location offsets your position by ~2 km). " +
                                        "Enable Precise location for Purveyor in the permission prompt or Android App Settings, then tap Verify OTP again.",
                                )
                                return@launch
                            }

                            is OperatorLocationResolution.MockDetected -> {
                                onResult(
                                    "Mock/spoofed GPS location detected. Disable mock location apps in Android Developer Options and try again.",
                                )
                                return@launch
                            }

                            is OperatorLocationResolution.Unavailable -> {
                                onResult(
                                    "Unable to acquire a live GPS fix (${locRes.reason}). " +
                                        "Enable High Accuracy Location or move near an open area, then retry.",
                                )
                                return@launch
                            }

                            is OperatorLocationResolution.Ready -> {
                                val result = withContext(Dispatchers.IO) {
                                    authApiClient.verifyQrChallenge(
                                        challengeId = challengeId,
                                        otpCode = otpCode,
                                        location = locRes.location,
                                        deviceTimestampIso = timeClock.currentDeviceTimestampIsoUtc(),
                                        monotonicElapsedMs = timeClock.monotonicElapsedMs(),
                                    )
                                }
                                result.onSuccess { session ->
                                    session.serverIssuedAtIso?.let {
                                        runCatching { timeClock.syncFromServerIsoUtc(it) }
                                    }
                                    serverConnected = true
                                    serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
                                    tokenStore.saveSession(session)
                                    session.scopedAssetId?.let { resolvedVolumeViewModel.loadAsset(it) }
                                    entryMode = AppModeRouter.resolveEntryMode(session)
                                    onResult(null)
                                }.onFailure { err ->
                                    onResult(formatFriendlyAuthError(err, deviceMetadata.deviceId))
                                }
                            }
                        }
                    }
                },
            )
            return@PurveyorTheme
        }

        // Default Scaffold contentWindowInsets handles system bars (NOT IME).
        // Bottom PurveyorBottomBar hides while the soft keyboard is visible so inputs keep full vertical room,
        // and content consumes innerPadding before applying imePadding() exactly once (no double IME padding).
        val isMyJobsLandingScreen = entryMode is AppEntryMode.TechnicianWorkspace &&
            activeTechTab == TechnicianTab.JOB_CARDS &&
            jobCardUiState.currentScreen == com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen.JOBS_LIST

        val brandedStepHeaderInfo = if (
            entryMode is AppEntryMode.TechnicianWorkspace &&
            activeTechTab == TechnicianTab.JOB_CARDS &&
            jobCardUiState.activeJob != null
        ) {
            when (jobCardUiState.currentScreen) {
                com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen.JOB_ACCEPTANCE ->
                    Triple(jobCardUiState.activeJob!!, 2, jobCardUiState.activeJob!!.status.displayLabel)
                com.purveyor.ops.jobcard.ui.JobCardWorkflowScreen.PRE_SITE_CHECKLIST ->
                    Triple(jobCardUiState.activeJob!!, 3, "Pre-Site Checklist")
                else -> null
            }
        } else {
            null
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = PurveyorBrandColors.Canvas,
            topBar = {
                if (brandedStepHeaderInfo != null && entryMode is AppEntryMode.TechnicianWorkspace) {
                    val techMode = entryMode as AppEntryMode.TechnicianWorkspace
                    val stepJob = brandedStepHeaderInfo.first
                    val stepIndex = brandedStepHeaderInfo.second
                    val stepStatusLabel = brandedStepHeaderInfo.third
                    PurveyorJobStepHeaderBar(
                        jobCardNo = stepJob.jobCardNo,
                        stepIndex = stepIndex,
                        totalSteps = 7,
                        isOnline = serverConnected,
                        technicianLabel = techMode.session.subjectId,
                        statusLabel = stepStatusLabel,
                        unreadNotificationCount = unreadNotificationCount,
                        onOpenNotifications = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            showNotificationCenter = true
                        },
                        onNavigateBack = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            resolvedJobCardViewModel.navigateBack()
                        },
                        onBackToQueue = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            resolvedJobCardViewModel.navigateToQueue()
                        },
                        onSignOut = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            resolvedJobCardViewModel.clearSessionCache()
                            resetTechTabStack()
                            tokenStore.clearSession()
                            entryMode = AppEntryMode.ModeSelector
                        },
                    )
                } else if (!isMyJobsLandingScreen) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(
                                        text = topBarTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = PurveyorBrandColors.Ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = topBarSubtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PurveyorBrandColors.Charcoal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            navigationIcon = {
                                if (topBarCanGoBack) {
                                    IconButton(
                                        onClick = {
                                            focusManager.clearFocus()
                                            keyboardController?.hide()
                                            performTopBarBack()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = PurveyorNavIcons.BackChevron,
                                            contentDescription = "Navigate back",
                                            tint = PurveyorBrandColors.Jet,
                                        )
                                    }
                                }
                            },
                            actions = {
                                when (val activeMode = entryMode) {
                                    is AppEntryMode.TechnicianWorkspace -> {
                                        PurveyorNotificationBellButton(
                                            unreadCount = unreadNotificationCount,
                                            onClick = {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                showNotificationCenter = true
                                            },
                                            modifier = Modifier.padding(end = 6.dp),
                                        )
                                    }
                                    is AppEntryMode.ClientOperatorScopedWorkspace -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            modifier = Modifier.padding(end = 4.dp),
                                        ) {
                                            if (PermittedAction.SIGN_OFF_JOB_CARD in activeMode.allowedActions) {
                                                TextButton(
                                                    onClick = {
                                                        syncQueue.enqueue(
                                                            actionType = QueuedActionType.CLIENT_SIGN_OFF,
                                                            assetId = activeMode.scopedAssetId,
                                                            payload = mapOf("signer_contact" to activeMode.session.subjectId),
                                                        )
                                                        scopedSignOffBanner = "Queued client Job Card sign-off for ${activeMode.scopedAssetId}"
                                                    },
                                                ) {
                                                    Text(
                                                        text = "Sign Off",
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = PurveyorBrandColors.CyanDark,
                                                    )
                                                }
                                            }
                                            PurveyorNotificationBellButton(
                                                unreadCount = unreadNotificationCount,
                                                onClick = {
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                    showNotificationCenter = true
                                                },
                                            )
                                            TextButton(
                                                onClick = {
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                    scopedSignOffBanner = ""
                                                    resetScopedTabStack()
                                                    tokenStore.clearSession()
                                                    entryMode = AppEntryMode.ModeSelector
                                                },
                                            ) {
                                                Text(
                                                    text = "End",
                                                    color = PurveyorBrandColors.Crimson,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    else -> Unit
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = PurveyorBrandColors.Canvas,
                            ),
                        )
                        HorizontalDivider(thickness = 1.dp, color = PurveyorBrandColors.Hairline)
                    }
                }
            },
            bottomBar = {
                if (!isImeVisible) {
                    when (val mode = entryMode) {
                        is AppEntryMode.TechnicianWorkspace -> {
                            val currentAssetId = preferredAssignedTechAssetId ?: ""
                            val bottomNavTabs = listOf(
                                TechnicianTab.JOB_CARDS,
                                TechnicianTab.CHAT,
                                TechnicianTab.INVENTORY,
                                TechnicianTab.CALENDAR,
                                TechnicianTab.ADMIN_PROMPTS,
                            )
                            PurveyorBottomBar(
                                items = bottomNavTabs.map { tab ->
                                    val icon = when (tab) {
                                        TechnicianTab.JOB_CARDS -> PurveyorNavIcons.Jobs
                                        TechnicianTab.CHAT -> PurveyorNavIcons.Chat
                                        TechnicianTab.INVENTORY -> PurveyorNavIcons.Inventory
                                        TechnicianTab.CALENDAR -> PurveyorNavIcons.Calendar
                                        TechnicianTab.CAMERA_VOLUME -> PurveyorNavIcons.Meter
                                        TechnicianTab.ADMIN_PROMPTS -> PurveyorNavIcons.Alerts
                                    }
                                    val badgeCount = when (tab) {
                                        TechnicianTab.CHAT -> chatUiState.channels.sumOf { it.unreadAlertCount }
                                        TechnicianTab.ADMIN_PROMPTS -> adminPromptsUiState.openActiveAlertCount
                                        else -> 0
                                    }
                                    PurveyorBottomTabItem(
                                        label = tab.shortLabel,
                                        contentDescription = tab.title,
                                        icon = icon,
                                        selected = activeTechTab == tab ||
                                            (tab == TechnicianTab.JOB_CARDS && activeTechTab == TechnicianTab.CAMERA_VOLUME),
                                        badgeCount = badgeCount,
                                        onClick = { selectTechnicianTabWithSync(mode, tab, currentAssetId) },
                                    )
                                },
                            )
                        }

                        is AppEntryMode.ClientOperatorScopedWorkspace -> {
                            val calRole = if (mode.session.role == SubjectRole.CLIENT_SIGNER) {
                                CalendarViewerRole.CLIENT_SIGNER
                            } else {
                                CalendarViewerRole.OPERATOR
                            }
                            val chatRole = if (mode.session.role == SubjectRole.CLIENT_SIGNER) {
                                ChatViewerRole.CLIENT_SIGNER
                            } else {
                                ChatViewerRole.OPERATOR
                            }
                            val roAlertCount = plantHealthUiState.activeAlerts.size
                            val chatAlertCount = chatUiState.channels.sumOf { it.unreadAlertCount }
                            val dueCheckCount = plantHealthUiState.snapshot?.let {
                                it.overduePmCount + it.reviewRequiredPmCount
                            } ?: 0
                            PurveyorBottomBar(
                                items = ScopedOperatorTab.entries.map { tab ->
                                    val icon = when (tab) {
                                        ScopedOperatorTab.PLANT_HEALTH -> PurveyorNavIcons.PlantHealth
                                        ScopedOperatorTab.METER_CAPTURE -> PurveyorNavIcons.Meter
                                        ScopedOperatorTab.MACHINE_CHECKLIST -> PurveyorNavIcons.Checks
                                        ScopedOperatorTab.ASSET_CHAT -> PurveyorNavIcons.Chat
                                        ScopedOperatorTab.ASSET_CALENDAR -> PurveyorNavIcons.Calendar
                                    }
                                    val badgeCount = when (tab) {
                                        ScopedOperatorTab.PLANT_HEALTH -> roAlertCount
                                        ScopedOperatorTab.MACHINE_CHECKLIST -> dueCheckCount
                                        ScopedOperatorTab.ASSET_CHAT -> chatAlertCount
                                        else -> 0
                                    }
                                    PurveyorBottomTabItem(
                                        label = tab.shortLabel,
                                        contentDescription = tab.title,
                                        icon = icon,
                                        selected = activeScopedTab == tab,
                                        badgeCount = badgeCount,
                                        onClick = {
                                            when (tab) {
                                                ScopedOperatorTab.PLANT_HEALTH -> resolvedPlantHealthViewModel.loadAsset(
                                                    assetId = mode.scopedAssetId,
                                                    isTechnicianMode = false,
                                                    actorName = mode.session.subjectId,
                                                )
                                                ScopedOperatorTab.ASSET_CHAT -> resolvedChatViewModel.configureScope(
                                                    chatRole,
                                                    mode.scopedAssetId,
                                                    mode.session.subjectId,
                                                )
                                                ScopedOperatorTab.ASSET_CALENDAR -> resolvedCalendarViewModel.configureScope(
                                                    calRole,
                                                    mode.scopedAssetId,
                                                )
                                                else -> Unit
                                            }
                                            navigateScopedTab(tab)
                                        },
                                    )
                                },
                            )
                        }

                        else -> Unit
                    }
                }
            },
        ) { innerPadding ->
            val isPinnedChatConversation = (
                (entryMode is AppEntryMode.TechnicianWorkspace && activeTechTab == TechnicianTab.CHAT) ||
                    (entryMode is AppEntryMode.ClientOperatorScopedWorkspace && activeScopedTab == ScopedOperatorTab.ASSET_CHAT)
                ) && chatUiState.destination != com.purveyor.ops.chat.ui.ChatScreenDestination.CHANNELS_LIST

            PurveyorPullToRefreshBox(
                isRefreshing = isPullRefreshing,
                onRefresh = performPullToRefresh,
                state = pullToRefreshState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            ) {
                val contentColumnModifier = if (isPinnedChatConversation) {
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp)
                } else {
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .padding(16.dp)
                }
                Column(
                    modifier = contentColumnModifier,
                    verticalArrangement = Arrangement.spacedBy(if (isPinnedChatConversation) 0.dp else 12.dp),
                ) {
                RuntimePermissionsBanner()

                when (val mode = entryMode) {
                    is AppEntryMode.ModeSelector -> Unit

                    is AppEntryMode.TechnicianWorkspace -> {
                        // Top-level tab back handler with native predictive back gesture motion.
                        // Nested screens (Job Card workflow, Chat threads, CameraX, inline forms)
                        // register higher-priority LIFO handlers inside this container.
                        PredictiveBackContainer(
                            isBackEnabled = techTabStack.canGoBack,
                            onBackCompleted = { popTechTab() },
                            modifier = if (isPinnedChatConversation) {
                                Modifier.weight(1f).fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth()
                            },
                        ) {
                            ScopedTabNavigationContainer(isSelected = true) {
                                when (activeTechTab) {
                                    TechnicianTab.CHAT -> {
                                        val activeChannelHint = jobCardUiState.activeJob?.let { job ->
                                            job.channelId.takeIf { it.isNotBlank() }
                                                ?: job.assetId.takeIf { it.isNotBlank() }
                                                ?: job.id
                                        } ?: jobCardUiState.allJobs.firstOrNull {
                                            it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                                                it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.ASSIGNED
                                        }?.let { job ->
                                            job.channelId.takeIf { it.isNotBlank() }
                                                ?: job.assetId.takeIf { it.isNotBlank() }
                                                ?: job.id
                                        }
                                        PurveyorChatHost(
                                            viewModel = resolvedChatViewModel,
                                            inventoryViewModel = resolvedInventoryViewModel,
                                            accessToken = mode.session.accessToken,
                                            deviceId = mode.deviceId,
                                            activeChannelIdHint = activeChannelHint,
                                            onOpenJobCard = { jobCardId ->
                                                resolvedJobCardViewModel.openJob(jobCardId)
                                                navigateTechTab(TechnicianTab.JOB_CARDS)
                                            },
                                            onOpenCalendar = { assetId ->
                                                resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                                                resolvedCalendarViewModel.setAssetFilter(assetId)
                                                navigateTechTab(TechnicianTab.CALENDAR)
                                            },
                                            onOpenMeterCamera = { assetId ->
                                                resolvedVolumeViewModel.loadAsset(assetId)
                                                techPlantSubMode = "CAMERA_METER"
                                                navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                            },
                                            onOpenPlantHealth = { assetId, subTab ->
                                                val resolvedSubTab = resolvePlantHealthSubTab(subTab)
                                                resolvedPlantHealthViewModel.loadAsset(
                                                    assetId = assetId,
                                                    isTechnicianMode = true,
                                                    actorName = mode.session.subjectId,
                                                )
                                                if (resolvedSubTab == PlantHealthSubTab.SHIFT_LOG) {
                                                    resolvedVolumeViewModel.loadAsset(assetId)
                                                    techPlantSubMode = "CAMERA_METER"
                                                    techShiftLogsTrigger++
                                                } else {
                                                    resolvedPlantHealthViewModel.selectSubTab(resolvedSubTab)
                                                    techPlantSubMode = "PLANT_HEALTH"
                                                }
                                                navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                            },
                                            onOpenAdminPrompts = { assetId ->
                                                resolvedAdminPromptsViewModel.syncAssignedAssets(
                                                    assignedAssetIds = assignedTechAssetIds,
                                                    preferredAssetId = assetId.takeIf { it in assignedTechAssetIds },
                                                )
                                                navigateTechTab(TechnicianTab.ADMIN_PROMPTS)
                                            },
                                            onOpenInventoryQueue = {
                                                resolvedInventoryViewModel.refresh()
                                                navigateTechTab(TechnicianTab.INVENTORY)
                                            },
                                            onImportApprovedPartsFromChat = { jobCardId ->
                                                resolvedJobCardViewModel.openJob(jobCardId)
                                                resolvedJobCardViewModel.importApprovedInventoryParts(
                                                    resolvedInventoryViewModel.approvedPartsForJobCard(jobCardId),
                                                )
                                                navigateTechTab(TechnicianTab.JOB_CARDS)
                                            },
                                        )
                                    }

                                    TechnicianTab.INVENTORY -> InventoryManagerQueueScreen(
                                        viewModel = resolvedInventoryViewModel,
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                        onOpenJobCard = { jobCardId ->
                                            resolvedJobCardViewModel.openJob(jobCardId)
                                            navigateTechTab(TechnicianTab.JOB_CARDS)
                                        },
                                    )

                                    TechnicianTab.CALENDAR -> OperationsCalendarScreen(
                                        viewModel = resolvedCalendarViewModel,
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                        onOpenJobCard = { jobCardId ->
                                            resolvedJobCardViewModel.openJob(jobCardId)
                                            navigateTechTab(TechnicianTab.JOB_CARDS)
                                        },
                                        onOpenVolumeCapture = { assetId ->
                                            resolvedVolumeViewModel.loadAsset(assetId)
                                            navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                        },
                                        onOpenAdminPrompt = { assetId, _ ->
                                            resolvedAdminPromptsViewModel.syncAssignedAssets(
                                                assignedAssetIds = assignedTechAssetIds,
                                                preferredAssetId = assetId.takeIf { it in assignedTechAssetIds },
                                            )
                                            navigateTechTab(TechnicianTab.ADMIN_PROMPTS)
                                        },
                                    )

                                    TechnicianTab.CAMERA_VOLUME -> Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            androidx.compose.material3.FilterChip(
                                                selected = techPlantSubMode == "PLANT_HEALTH",
                                                onClick = { techPlantSubMode = "PLANT_HEALTH" },
                                                label = { Text("Plant Health & PM") },
                                                modifier = Modifier.weight(1f),
                                            )
                                            androidx.compose.material3.FilterChip(
                                                selected = techPlantSubMode == "CAMERA_METER",
                                                onClick = { techPlantSubMode = "CAMERA_METER" },
                                                label = { Text("Meter & Shift") },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        if (techPlantSubMode == "PLANT_HEALTH") {
                                            PlantHealthWorkspaceScreen(
                                                viewModel = resolvedPlantHealthViewModel,
                                                meterFilterUnits = volumeUiState.filterUnits,
                                                onRequestConsumableReorder = { _, _ ->
                                                    resolvedChatViewModel.syncNowAsync(
                                                        accessToken = mode.session.accessToken,
                                                        deviceId = mode.deviceId,
                                                    )
                                                    resolvedInventoryViewModel.refresh()
                                                    navigateTechTab(TechnicianTab.INVENTORY)
                                                },
                                                onOpenMeterCamera = { techPlantSubMode = "CAMERA_METER" },
                                                onOpenShiftReadings = {
                                                    techShiftWizardTrigger++
                                                    techPlantSubMode = "CAMERA_METER"
                                                },
                                                onOpenAssetChat = { assetId ->
                                                    resolvedChatViewModel.openAssetChannel(assetId)
                                                    resolvedChatViewModel.syncNowAsync(
                                                        accessToken = mode.session.accessToken,
                                                        deviceId = mode.deviceId,
                                                    )
                                                    navigateTechTab(TechnicianTab.CHAT)
                                                },
                                            )
                                        } else {
                                            CameraVolumeCaptureScreen(
                                                viewModel = resolvedVolumeViewModel,
                                                accessToken = mode.session.accessToken,
                                                deviceId = mode.deviceId,
                                                onBack = { techPlantSubMode = "PLANT_HEALTH" },
                                                plantHealthViewModel = resolvedPlantHealthViewModel,
                                                openShiftWizardTrigger = techShiftWizardTrigger,
                                                openShiftLogsTrigger = techShiftLogsTrigger,
                                            )
                                        }
                                    }

                                    TechnicianTab.ADMIN_PROMPTS -> AdminFilterPromptsScreen(
                                        viewModel = resolvedAdminPromptsViewModel,
                                        isTechnicianMode = true,
                                        onOpenLinkedJobCard = { linkedJobId ->
                                            resolvedJobCardViewModel.openJob(linkedJobId)
                                            navigateTechTab(TechnicianTab.JOB_CARDS)
                                        },
                                        onRequestDispatchInChat = { prompt ->
                                            resolvedChatViewModel.openAssetChannel(prompt.assetId)
                                            resolvedChatViewModel.syncNowAsync(
                                                accessToken = mode.session.accessToken,
                                                deviceId = mode.deviceId,
                                            )
                                            navigateTechTab(TechnicianTab.CHAT)
                                        },
                                        onOpenReplacementJobCard = { draftJobCard ->
                                            resolvedJobCardViewModel.openPreparedReplacementJobCard(draftJobCard)
                                            navigateTechTab(TechnicianTab.JOB_CARDS)
                                        },
                                        onInspectMeterReading = { assetId ->
                                            resolvedVolumeViewModel.loadAsset(assetId)
                                            navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                        },
                                    )

                                    TechnicianTab.JOB_CARDS -> PurveyorJobCardHost(
                                        viewModel = resolvedJobCardViewModel,
                                        technicianId = mode.session.subjectId,
                                        deviceId = mode.deviceId,
                                        accessToken = mode.session.accessToken,
                                        inventoryViewModel = resolvedInventoryViewModel,
                                        plantHealthViewModel = resolvedPlantHealthViewModel,
                                        meterFilterUnits = volumeUiState.filterUnits,
                                        onBindPlantAsset = { assetId ->
                                            resolvedVolumeViewModel.loadAsset(assetId)
                                        },
                                        onRequestPlantConsumableReorder = { _, _ ->
                                            resolvedChatViewModel.syncNowAsync(
                                                accessToken = mode.session.accessToken,
                                                deviceId = mode.deviceId,
                                            )
                                            resolvedInventoryViewModel.refresh()
                                            navigateTechTab(TechnicianTab.INVENTORY)
                                        },
                                        onOpenPlantMeterCamera = { assetId ->
                                            resolvedVolumeViewModel.loadAsset(assetId)
                                            techPlantSubMode = "CAMERA_METER"
                                            navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                        },
                                        onOpenPlantAssetChat = { assetId ->
                                            resolvedChatViewModel.openAssetChannel(assetId)
                                            resolvedChatViewModel.syncNowAsync(
                                                accessToken = mode.session.accessToken,
                                                deviceId = mode.deviceId,
                                            )
                                            navigateTechTab(TechnicianTab.CHAT)
                                        },
                                        onWorkDoneAlertCleared = { promptId, jobCardNo ->
                                            resolvedAdminPromptsViewModel.markPromptResolvedFromWorkDone(
                                                promptId = promptId,
                                                jobCardNo = jobCardNo,
                                            )
                                        },
                                        onHeaderQuickAction = {
                                            if (!popTechTab()) {
                                                navigateTechTab(TechnicianTab.CHAT)
                                            }
                                        },
                                        onSignOut = {
                                            resolvedJobCardViewModel.clearSessionCache()
                                            resolvedAdminPromptsViewModel.syncAssignedAssets(emptyList())
                                            resetTechTabStack()
                                            tokenStore.clearSession()
                                            entryMode = AppEntryMode.ModeSelector
                                        },
                                    )
                                }
                            }
                        }
                    }

                    is AppEntryMode.ClientOperatorScopedWorkspace -> ClientOperatorScopedView(
                        mode = mode,
                        tokenStore = tokenStore,
                        sharedHttpClient = sharedHttpClient,
                        activeScopedTab = activeScopedTab,
                        canGoBackTab = scopedTabStack.canGoBack,
                        onNavigateScopedTab = navigateScopedTab,
                        onPopScopedTab = { popScopedTab() },
                        syncQueue = syncQueue,
                        volumeViewModel = resolvedVolumeViewModel,
                        plantHealthViewModel = resolvedPlantHealthViewModel,
                        calendarViewModel = resolvedCalendarViewModel,
                        chatViewModel = resolvedChatViewModel,
                        inventoryViewModel = resolvedInventoryViewModel,
                        externalStatusBanner = scopedSignOffBanner,
                        onClearExternalStatusBanner = { scopedSignOffBanner = "" },
                        externalOpenShiftWizardTrigger = scopedOpenShiftWizardTrigger,
                        modifier = if (isPinnedChatConversation) {
                            Modifier.weight(1f).fillMaxWidth()
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    )

                    is AppEntryMode.SecurityLocked -> SecurityLockedView(
                        mode = mode,
                        onReturnToLogin = {
                            tokenStore.clearSession()
                            entryMode = AppEntryMode.ModeSelector
                        },
                    )
                }
            }
            }
        }

        if (showNotificationCenter && (
                entryMode is AppEntryMode.TechnicianWorkspace ||
                    entryMode is AppEntryMode.ClientOperatorScopedWorkspace
                )
        ) {
            val operatorMode = entryMode as? AppEntryMode.ClientOperatorScopedWorkspace
            PurveyorNotificationCenterDialog(
                notifications = liveNotifications,
                readIds = readNotificationIds,
                onDismiss = { showNotificationCenter = false },
                onMarkAllRead = {
                    val allIds = (readNotificationIds + liveNotifications.map { it.id })
                    readNotificationIdsCsv = allIds.joinToString("|")
                },
                onRefresh = {
                    performPullToRefresh()
                },
                title = if (operatorMode != null) "Operator Notification Center" else "Notification Center",
                subtitle = if (operatorMode != null) {
                    "Plant health alerts, meter & shift reminders, daily checks & asset chat."
                } else {
                    "Job assignments, parts & work approvals, filter alerts & chat updates."
                },
                assetBadge = operatorMode?.scopedAssetId,
                categories = if (operatorMode != null) {
                    OPERATOR_NOTIFICATION_CATEGORIES
                } else {
                    TECHNICIAN_NOTIFICATION_CATEGORIES
                },
                onSelectNotification = { item ->
                    markNotificationRead(item.id)
                    showNotificationCenter = false
                    when (val activeMode = entryMode) {
                        is AppEntryMode.TechnicianWorkspace -> {
                            val currentAssetId = preferredAssignedTechAssetId ?: ""
                            when (val target = item.target) {
                                is PurveyorNotificationTarget.OpenJob -> {
                                    resolvedJobCardViewModel.openJob(target.jobCardId)
                                    navigateTechTab(TechnicianTab.JOB_CARDS)
                                }
                                is PurveyorNotificationTarget.OpenChat -> {
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.CHAT, currentAssetId)
                                }
                                PurveyorNotificationTarget.OpenInventory -> {
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.INVENTORY, currentAssetId)
                                }
                                PurveyorNotificationTarget.OpenAlerts -> {
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.ADMIN_PROMPTS, currentAssetId)
                                }
                                is PurveyorNotificationTarget.OpenPlantHealth -> {
                                    resolvedPlantHealthViewModel.selectSubTab(target.subTab)
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.ADMIN_PROMPTS, currentAssetId)
                                }
                                is PurveyorNotificationTarget.OpenMeter -> {
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.CAMERA_VOLUME, currentAssetId)
                                }
                                PurveyorNotificationTarget.OpenCalendar -> {
                                    selectTechnicianTabWithSync(activeMode, TechnicianTab.CALENDAR, currentAssetId)
                                }
                                PurveyorNotificationTarget.TriggerSync -> {
                                    performPullToRefresh()
                                }
                                PurveyorNotificationTarget.OpenChecklist,
                                PurveyorNotificationTarget.DismissOnly,
                                -> Unit
                            }
                        }
                        is AppEntryMode.ClientOperatorScopedWorkspace -> {
                            val calRole = if (activeMode.session.role == SubjectRole.CLIENT_SIGNER) {
                                CalendarViewerRole.CLIENT_SIGNER
                            } else {
                                CalendarViewerRole.OPERATOR
                            }
                            val chatRole = if (activeMode.session.role == SubjectRole.CLIENT_SIGNER) {
                                ChatViewerRole.CLIENT_SIGNER
                            } else {
                                ChatViewerRole.OPERATOR
                            }
                            when (val target = item.target) {
                                is PurveyorNotificationTarget.OpenPlantHealth -> {
                                    resolvedPlantHealthViewModel.loadAsset(
                                        assetId = activeMode.scopedAssetId,
                                        isTechnicianMode = false,
                                        actorName = activeMode.session.subjectId,
                                    )
                                    resolvedPlantHealthViewModel.selectSubTab(target.subTab)
                                    navigateScopedTab(ScopedOperatorTab.PLANT_HEALTH)
                                }
                                is PurveyorNotificationTarget.OpenMeter -> {
                                    if (target.openShiftWizard) {
                                        scopedOpenShiftWizardTrigger++
                                    }
                                    navigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                                }
                                PurveyorNotificationTarget.OpenChecklist -> {
                                    navigateScopedTab(ScopedOperatorTab.MACHINE_CHECKLIST)
                                }
                                PurveyorNotificationTarget.OpenCalendar -> {
                                    resolvedCalendarViewModel.configureScope(calRole, activeMode.scopedAssetId)
                                    navigateScopedTab(ScopedOperatorTab.ASSET_CALENDAR)
                                }
                                is PurveyorNotificationTarget.OpenChat -> {
                                    resolvedChatViewModel.configureScope(
                                        chatRole,
                                        activeMode.scopedAssetId,
                                        activeMode.session.subjectId,
                                    )
                                    navigateScopedTab(ScopedOperatorTab.ASSET_CHAT)
                                }
                                PurveyorNotificationTarget.OpenAlerts -> {
                                    navigateScopedTab(ScopedOperatorTab.PLANT_HEALTH)
                                }
                                PurveyorNotificationTarget.TriggerSync -> {
                                    performPullToRefresh()
                                }
                                else -> Unit
                            }
                        }
                        else -> Unit
                    }
                },
            )
        }
    }
}

private sealed interface OperatorLocationResolution {
    data class Ready(val location: LoginLocationInput) : OperatorLocationResolution
    data object PermissionRequired : OperatorLocationResolution
    data object CoarsePermissionOnly : OperatorLocationResolution
    data object MockDetected : OperatorLocationResolution
    data class Unavailable(val reason: String) : OperatorLocationResolution
}

private fun hasAnyLocationPermission(context: Context): Boolean {
    val hasFine = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    return hasFine || hasCoarse
}

/**
 * Acquires a fresh on-site GPS fix via [LocationProvider] for Operator QR verification.
 * Intentionally NEVER falls back to hardcoded coordinates so geofence checks always use real GPS.
 */
private suspend fun resolveFreshOperatorLocation(
    locationProvider: LocationProvider?,
): OperatorLocationResolution {
    if (locationProvider == null) {
        return OperatorLocationResolution.Unavailable("Location service is not initialized")
    }
    when (locationProvider.checkPermissionState()) {
        LocationPermissionState.DENIED -> return OperatorLocationResolution.PermissionRequired
        LocationPermissionState.GRANTED_COARSE -> return OperatorLocationResolution.CoarsePermissionOnly
        LocationPermissionState.GRANTED_FINE -> Unit
    }
    val result = withTimeoutOrNull(12.seconds) {
        locationProvider.getCurrentFix()
    } ?: return OperatorLocationResolution.Unavailable("GPS fix timed out after 12 seconds")

    return when (result) {
        is LocationResult.PermissionDenied -> OperatorLocationResolution.PermissionRequired
        is LocationResult.Unavailable -> OperatorLocationResolution.Unavailable(result.reason)
        is LocationResult.Success -> {
            val fix = result.fix
            if (fix.isFromMockProvider) {
                OperatorLocationResolution.MockDetected
            } else {
                OperatorLocationResolution.Ready(
                    LoginLocationInput(
                        lat = fix.lat,
                        lng = fix.lng,
                        accuracyM = fix.accuracyMeters.toDouble().coerceAtLeast(1.0),
                        isMockLocation = false,
                    ),
                )
            }
        }
    }
}

private suspend fun resolveTechnicianLoginLocation(
    context: Context,
    locationProvider: LocationProvider?,
): LoginLocationInput {
    if (locationProvider != null && locationProvider.checkPermissionState() != LocationPermissionState.DENIED) {
        val fresh = withTimeoutOrNull(4.seconds) { locationProvider.getCurrentFix() }
        if (fresh is LocationResult.Success) {
            return LoginLocationInput(
                lat = fresh.fix.lat,
                lng = fresh.fix.lng,
                accuracyM = fresh.fix.accuracyMeters.toDouble().coerceAtLeast(1.0),
                isMockLocation = fresh.fix.isFromMockProvider,
            )
        }
    }
    return resolveBestAndroidLocation(context)
}

@SuppressLint("MissingPermission")
private fun resolveBestAndroidLocation(context: Context): LoginLocationInput {
    if (!hasAnyLocationPermission(context)) {
        return LoginLocationInput()
    }
    return runCatching {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return LoginLocationInput()
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        val best = providers
            .mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() }
            .minByOrNull { if (it.accuracy > 0f) it.accuracy else Float.MAX_VALUE }
            ?: return LoginLocationInput()
        val isMock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            best.isMock
        } else {
            @Suppress("DEPRECATION")
            best.isFromMockProvider
        }
        LoginLocationInput(
            lat = best.latitude,
            lng = best.longitude,
            accuracyM = best.accuracy.toDouble().coerceAtLeast(1.0),
            isMockLocation = isMock,
        )
    }.getOrElse { LoginLocationInput() }
}

internal fun formatFriendlyAuthError(err: Throwable, deviceId: String): String {
    if (err is PurveyorApiException) {
        return when (err.errorCode) {
            "DEVICE_NOT_REGISTERED", "DEVICE_PENDING_APPROVAL" ->
                "${err.message}\nCopy X-Device-Id ($deviceId) and register/approve it under ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users."
            "INVALID_CREDENTIALS" ->
                "Invalid username or password on ${PurveyorApiConfig.DEFAULT_BASE_URL}. Create or reset this technician in ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users."
            "OUTSIDE_GEOFENCE" -> {
                val distRaw = (err.details["distance_from_site_m"] ?: err.details["distance_m"])?.toDoubleOrNull()
                val radiusRaw = (err.details["geofence_radius_m"] ?: err.details["allowed_radius_m"])?.toDoubleOrNull()
                val deviceLat = err.details["device_lat"]?.toDoubleOrNull()
                val deviceLng = err.details["device_lng"]?.toDoubleOrNull()
                val siteLat = err.details["site_lat"]?.toDoubleOrNull()
                val siteLng = err.details["site_lng"]?.toDoubleOrNull()
                val accuracyM = err.details["accuracy_m"]?.toDoubleOrNull()?.roundToInt()

                val distLabel = when {
                    distRaw == null -> null
                    distRaw >= 1000.0 -> String.format(java.util.Locale.US, "%.2f km", distRaw / 1000.0)
                    else -> "${distRaw.roundToInt()}m"
                }
                val radiusLabel = radiusRaw?.roundToInt()?.let { "${it}m" }

                buildString {
                    if (distLabel != null && radiusLabel != null) {
                        append("You appear to be $distLabel from the registered machine site (allowed geofence: $radiusLabel).")
                    } else {
                        append("You appear to be outside the machine's registered site geofence.")
                    }
                    if (deviceLat != null && deviceLng != null) {
                        val accPart = accuracyM?.let { " (±${it}m)" } ?: ""
                        append(
                            String.format(
                                java.util.Locale.US,
                                "\nYour GPS: %.5f, %.5f%s",
                                deviceLat,
                                deviceLng,
                                accPart,
                            ),
                        )
                    }
                    if (siteLat != null && siteLng != null) {
                        append(
                            String.format(
                                java.util.Locale.US,
                                "\nMachine site GPS: %.5f, %.5f",
                                siteLat,
                                siteLng,
                            ),
                        )
                    }
                    append(
                        "\nIf you are standing at the machine, ask Purveyor Admin to update its Site GPS in Dashboard → Products (or Users) → View QR Sticker → Edit Site GPS.",
                    )
                }
            }
            "MOCK_LOCATION_DETECTED" ->
                "Mock or spoofed GPS location detected. Turn off mock location apps in Android Developer Options and try again."
            "LOCATION_ACCURACY_TOO_LOW" -> {
                val accuracyM = err.details["accuracy_m"]?.toDoubleOrNull()?.roundToInt()
                if (accuracyM != null) {
                    "GPS accuracy is currently too weak (±${accuracyM}m) to verify your on-site position. Enable Precise Location / High Accuracy GPS or step near an open area and retry."
                } else {
                    "GPS accuracy is currently too weak to verify your on-site position. Enable Precise Location / High Accuracy GPS or step outside briefly and retry."
                }
            }
            "CONTACT_NOT_AUTHORIZED" ->
                "This phone number or email is not authorized for this machine. Ask your Purveyor Admin to add your contact in Users & Devices."
            "QR_ASSET_MISMATCH" ->
                "The scanned QR token does not belong to that Asset ID. Re-scan the sticker mounted on the machine."
            "QR_ACCESS_INVALID" ->
                "This machine QR code was not recognized. Re-scan the sticker or ask Purveyor Admin to print a fresh QR sticker."
            "QR_ACCESS_EXPIRED" ->
                "This machine QR code has expired. Ask Purveyor Admin to issue a new QR sticker."
            "QR_ACCESS_REVOKED" ->
                "Access for this machine QR code has been deactivated or rotated by an administrator. Please scan the latest machine sticker."
            "OTP_INVALID" ->
                "Incorrect 6-digit OTP code. Double-check the message and try again."
            "OTP_EXPIRED" ->
                "That OTP code has expired. Tap Resend Live OTP to receive a fresh code."
            "OTP_ALREADY_CONSUMED" ->
                "That OTP code was already used. Request a new OTP to sign in."
            "OTP_TOO_MANY_ATTEMPTS" ->
                "Too many incorrect OTP attempts. Request a fresh OTP code to continue."
            "OTP_RESEND_COOLDOWN" -> {
                val wait = err.details["retry_after_seconds"]?.toIntOrNull()
                if (wait != null && wait > 0) {
                    "Please wait ${wait}s before requesting another OTP."
                } else {
                    "An OTP was just sent. Please wait a moment before requesting another code."
                }
            }
            "OTP_RATE_LIMITED" ->
                "Too many OTP requests for this machine in the last hour. Please wait and try again shortly."
            "OTP_PROVIDER_NOT_CONFIGURED" ->
                "Live SMS/Email OTP delivery is not configured on the server yet. Ask Purveyor Admin to configure an OTP provider or approve your contact for Sandbox Direct Code in Dashboard Settings."
            "SANDBOX_CONTACT_NOT_APPROVED" ->
                "Your phone number or email is not approved for Sandbox Direct Code sign-in. Ask Purveyor Admin to approve it under Settings → Approved Sandbox Contacts."
            "SANDBOX_OTP_NOT_GENERATED" ->
                "No active sandbox OTP code was found for your contact. Ask Purveyor Admin to generate one under Settings → OTP Test Generator."
            "OTP_DELIVERY_FAILED" ->
                "We couldn't deliver your OTP right now. Check your phone/email or try the alternate channel, or contact Purveyor Admin."
            else -> "[${err.errorCode}] ${err.message}"
        }
    }
    return err.message ?: "Unable to connect to ${PurveyorApiConfig.DEFAULT_BASE_URL}"
}

@Composable
private fun ClientOperatorScopedView(
    mode: AppEntryMode.ClientOperatorScopedWorkspace,
    tokenStore: TokenStore,
    sharedHttpClient: OkHttpClient?,
    activeScopedTab: ScopedOperatorTab,
    canGoBackTab: Boolean,
    onNavigateScopedTab: (ScopedOperatorTab) -> Unit,
    onPopScopedTab: () -> Unit,
    syncQueue: OfflineSyncQueue,
    volumeViewModel: VolumeCaptureViewModel,
    plantHealthViewModel: PlantHealthViewModel,
    calendarViewModel: CalendarViewModel,
    chatViewModel: ChatViewModel,
    inventoryViewModel: InventoryAndAttachmentsViewModel,
    modifier: Modifier = Modifier,
    externalStatusBanner: String = "",
    onClearExternalStatusBanner: () -> Unit = {},
    externalOpenShiftWizardTrigger: Int = 0,
) {
    var statusMessage by remember(mode.scopedAssetId) { mutableStateOf("") }
    var meterOpenShiftWizardTrigger by rememberSaveable { mutableIntStateOf(0) }
    var meterOpenShiftLogsTrigger by rememberSaveable { mutableIntStateOf(0) }
    val activeStatusBanner = externalStatusBanner.ifBlank { statusMessage }
    val liveAccessToken = tokenStore.getSession()?.accessToken ?: mode.session.accessToken

    val calRole = if (mode.session.role == SubjectRole.CLIENT_SIGNER) {
        CalendarViewerRole.CLIENT_SIGNER
    } else {
        CalendarViewerRole.OPERATOR
    }
    val chatRole = if (mode.session.role == SubjectRole.CLIENT_SIGNER) {
        ChatViewerRole.CLIENT_SIGNER
    } else {
        ChatViewerRole.OPERATOR
    }

    LaunchedEffect(mode.scopedAssetId, mode.session.role) {
        volumeViewModel.loadAsset(mode.scopedAssetId)
        plantHealthViewModel.loadAsset(
            assetId = mode.scopedAssetId,
            isTechnicianMode = false,
            actorName = mode.session.subjectId,
        )
        calendarViewModel.configureScope(calRole, mode.scopedAssetId)
        chatViewModel.configureScope(chatRole, mode.scopedAssetId, mode.session.subjectId)
        inventoryViewModel.configureScope(chatRole, mode.scopedAssetId, mode.session.subjectId, "${chatRole.wireName} (${mode.session.subjectId})")
    }

    val plantState by plantHealthViewModel.uiState.collectAsState()
    val volumeState by volumeViewModel.uiState.collectAsState()
    val completedPmCodesToday = remember(plantState.snapshot) {
        val snap = plantState.snapshot ?: return@remember emptySet()
        snap.pmTasks
            .filter { it.lastCompletedDateIso == snap.reviewDateIso }
            .map { it.code }
            .toSet()
    }
    val criticalAlerts = remember(plantState.activeAlerts) {
        plantState.activeAlerts.filter { it.severity == com.purveyor.ops.planthealth.data.RoAlertSeverity.CRITICAL }
    }

    PredictiveBackContainer(
        isBackEnabled = canGoBackTab,
        onBackCompleted = onPopScopedTab,
        modifier = modifier,
    ) {
        ScopedTabNavigationContainer(isSelected = true) {
            Column(
                modifier = if (activeScopedTab == ScopedOperatorTab.ASSET_CHAT) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(if (activeScopedTab == ScopedOperatorTab.ASSET_CHAT) 0.dp else 12.dp),
            ) {
                if (activeScopedTab != ScopedOperatorTab.ASSET_CHAT && plantState.activeAlerts.isNotEmpty()) {
                    val topAlert = criticalAlerts.firstOrNull() ?: plantState.activeAlerts.first()
                    val isCritical = criticalAlerts.isNotEmpty()
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isCritical) MaterialTheme.colorScheme.errorContainer else Color(0xFFFFF3E0),
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "${if (isCritical) "CRITICAL" else "ALERT"} (${plantState.activeAlerts.size}) · ${topAlert.title}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCritical) MaterialTheme.colorScheme.onErrorContainer else Color(0xFFE65100),
                                )
                                Text(
                                    text = topAlert.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isCritical) MaterialTheme.colorScheme.onErrorContainer else Color(0xFFBF360C),
                                )
                            }
                            TextButton(
                                onClick = {
                                    if (topAlert.targetSubTab == PlantHealthSubTab.SHIFT_LOG) {
                                        meterOpenShiftWizardTrigger++
                                        onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                                    } else {
                                        plantHealthViewModel.selectSubTab(topAlert.targetSubTab)
                                        onNavigateScopedTab(ScopedOperatorTab.PLANT_HEALTH)
                                    }
                                },
                            ) {
                                Text("Inspect", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (activeScopedTab != ScopedOperatorTab.ASSET_CHAT && activeStatusBanner.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.CyanSoftContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = activeStatusBanner,
                                style = MaterialTheme.typography.bodySmall,
                                color = PurveyorBrandColors.CyanInk,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    statusMessage = ""
                                    onClearExternalStatusBanner()
                                },
                            ) {
                                Text("OK", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                when (activeScopedTab) {
                    ScopedOperatorTab.PLANT_HEALTH -> PlantHealthWorkspaceScreen(
                        viewModel = plantHealthViewModel,
                        meterFilterUnits = volumeState.filterUnits,
                        onRequestConsumableReorder = { assetId, category ->
                            chatViewModel.syncNowAsync(accessToken = liveAccessToken, deviceId = null)
                            statusMessage = "Reorder request sent to #asset-$assetId & Operations for ${category.displayTitle} (${category.defaultPartCode})"
                        },
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                        onOpenShiftReadings = {
                            meterOpenShiftWizardTrigger++
                            onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                        },
                        onOpenAssetChat = {
                            chatViewModel.syncNowAsync(accessToken = liveAccessToken, deviceId = null)
                            onNavigateScopedTab(ScopedOperatorTab.ASSET_CHAT)
                        },
                    )

                    ScopedOperatorTab.MACHINE_CHECKLIST -> ScopedOperatorChecklistScreen(
                        assetId = mode.scopedAssetId,
                        accessToken = liveAccessToken,
                        httpClient = sharedHttpClient,
                        externalDraftEntries = plantState.checklistDraftEntries,
                        onDraftEntryChanged = plantHealthViewModel::updateChecklistDraftEntry,
                        completedPmCodesToday = completedPmCodesToday,
                        meterCapturedSummary = plantState.lastMeterCaptureSummary,
                        leakFlagged = plantState.checklistLeakFlagged,
                        onLeakFlagChanged = plantHealthViewModel::updateChecklistLeakFlag,
                        operatorNotes = plantState.checklistNotes,
                        onOperatorNotesChanged = plantHealthViewModel::updateChecklistNotes,
                        onOpenFullShiftLog = {
                            meterOpenShiftWizardTrigger++
                            onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                        },
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                        onSubmitChecklist = { _, _ -> },
                        onSubmitChecklistWithDefinitions = { items, entries, lowAlerts, thresholdAlerts ->
                            val pmUpdated = plantHealthViewModel.applyOperatorChecklistSubmission(items, entries)
                            val totalAlerts = lowAlerts.size + thresholdAlerts.size + if (plantState.checklistLeakFlagged) 1 else 0
                            syncQueue.enqueue(
                                actionType = QueuedActionType.METER_LOG,
                                assetId = mode.scopedAssetId,
                                payload = mapOf(
                                    "type" to "operator_checklist",
                                    "completed_count" to entries.count { it.checked }.toString(),
                                    "low_chemical_alerts" to lowAlerts.size.toString(),
                                    "threshold_alerts" to thresholdAlerts.size.toString(),
                                    "leak_flagged" to plantState.checklistLeakFlagged.toString(),
                                    "pm_codes_updated" to pmUpdated.joinToString(","),
                                ),
                            )
                            chatViewModel.syncNowAsync(accessToken = liveAccessToken, deviceId = null)
                            statusMessage = "Checklist synced to RO Plant Health (${pmUpdated.size} PM task(s) updated · $totalAlerts alert(s))"
                        },
                    )

                    ScopedOperatorTab.ASSET_CHAT -> PurveyorChatHost(
                        viewModel = chatViewModel,
                        inventoryViewModel = inventoryViewModel,
                        accessToken = liveAccessToken,
                        deviceId = null,
                        onOpenCalendar = { onNavigateScopedTab(ScopedOperatorTab.ASSET_CALENDAR) },
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                        onOpenPlantHealth = { _, subTab ->
                            val resolvedSubTab = resolvePlantHealthSubTab(subTab)
                            if (resolvedSubTab == PlantHealthSubTab.SHIFT_LOG) {
                                meterOpenShiftLogsTrigger++
                                onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                            } else {
                                plantHealthViewModel.selectSubTab(resolvedSubTab)
                                onNavigateScopedTab(ScopedOperatorTab.PLANT_HEALTH)
                            }
                        },
                        onOpenInventoryQueue = {
                            plantHealthViewModel.selectSubTab(PlantHealthSubTab.HEALTH)
                            onNavigateScopedTab(ScopedOperatorTab.PLANT_HEALTH)
                        },
                    )

                    ScopedOperatorTab.ASSET_CALENDAR -> OperationsCalendarScreen(
                        viewModel = calendarViewModel,
                        accessToken = liveAccessToken,
                        deviceId = null,
                        onOpenVolumeCapture = {
                            onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                        },
                    )

                    ScopedOperatorTab.METER_CAPTURE -> {
                        if (PermittedAction.SUBMIT_OPERATOR_METER_LOG in mode.allowedActions) {
                            CameraVolumeCaptureScreen(
                                viewModel = volumeViewModel,
                                accessToken = liveAccessToken,
                                deviceId = null,
                                plantHealthViewModel = plantHealthViewModel,
                                openShiftWizardTrigger = meterOpenShiftWizardTrigger + externalOpenShiftWizardTrigger,
                                openShiftLogsTrigger = meterOpenShiftLogsTrigger,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityLockedView(
    mode: AppEntryMode.SecurityLocked,
    onReturnToLogin: () -> Unit,
) {
    PredictiveBackContainer(
        isBackEnabled = true,
        onBackCompleted = onReturnToLogin,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.5.dp, PurveyorBrandColors.Crimson),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = PurveyorBrandColors.CrimsonSoft,
                ) {
                    Text(
                        text = "SECURITY LOCK • ${mode.lockReasonCode}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Crimson,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = "Session Locked",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                Text(
                    text = mode.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = PurveyorBrandColors.Charcoal,
                )
                if (mode.requiresDeviceReApproval) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.CrimsonSoft,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Contact Purveyor Ops Admin to re-authorize this Android device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Crimson,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                Button(
                    onClick = onReturnToLogin,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Crimson,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Return to Re-Authentication", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun RuntimePermissionsBanner() {
    if (LocalInspectionMode.current) return
    val context = LocalContext.current
    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    fun computeMissing(): List<String> = requiredPermissions.filter { perm ->
        ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
    }

    var missingPermissions by remember { mutableStateOf(computeMissing()) }
    var dismissed by rememberSaveable { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        missingPermissions = computeMissing()
    }

    if (missingPermissions.isEmpty() || dismissed) return

    val labels = buildList {
        if (Manifest.permission.ACCESS_FINE_LOCATION in missingPermissions) add("Location (Geofence)")
        if (Manifest.permission.CAMERA in missingPermissions) add("Camera (Meter Capture)")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            Manifest.permission.POST_NOTIFICATIONS in missingPermissions
        ) {
            add("Notifications (Job Timer)")
        }
    }
    if (labels.isEmpty()) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = PurveyorBrandColors.CyanSoftContainer,
        border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.5f)),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Device Permissions Recommended",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = PurveyorBrandColors.CyanInk,
            )
            Text(
                text = "Enable ${labels.joinToString(", ")} for geofenced check-ins, camera volume verification, and active timer alerts.",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Charcoal,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { launcher.launch(missingPermissions.toTypedArray()) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Cyan,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Grant Permissions", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { dismissed = true },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                ) {
                    Text("Later", color = PurveyorBrandColors.Ink)
                }
            }
        }
    }
}

private fun resolvePlantHealthSubTab(subTab: String?): PlantHealthSubTab = when (subTab?.trim()?.uppercase()) {
    "PM_SCHEDULE", "PM_TASKS", "PM" -> PlantHealthSubTab.PM_TASKS
    "SHIFT_LOG", "SHIFT" -> PlantHealthSubTab.SHIFT_LOG
    "MAJOR_SERVICE", "SERVICE_HISTORY", "SERVICE" -> PlantHealthSubTab.SERVICE_HISTORY
    else -> PlantHealthSubTab.HEALTH
}

