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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
    CAMERA_VOLUME("Meter", "Volume & Filter RUL"),
    ADMIN_PROMPTS("Alerts", "Filter Alerts"),
}

private enum class ScopedOperatorTab(
    val shortLabel: String,
    val title: String,
) {
    METER_CAPTURE("Meter", "Meter Capture"),
    MACHINE_CHECKLIST("Checks", "Machine Checklist"),
    ASSET_CHAT("Chat", "Asset Chat"),
    ASSET_CALENDAR("Cal", "Asset Calendar"),
}

/**
 * Top-level Purveyor Compose container hosting both distinct entry modes:
 * 1. Technician Mode (pre-registered Android device + role auth -> Job Cards, Asset/Job Chat, Operations Calendar, Camera Volume/RUL, Admin Prompts)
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

    var scopedTabStackCsv by rememberSaveable { mutableStateOf(ScopedOperatorTab.METER_CAPTURE.name) }
    val scopedTabStack = remember(scopedTabStackCsv) {
        TabBackStack.deserialize(scopedTabStackCsv, ScopedOperatorTab.METER_CAPTURE) { token ->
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
                                val activeAssetId = resolvedJobCardViewModel.uiState.value.activeJob?.assetId
                                    ?.takeIf { it.isNotBlank() }
                                    ?: resolvedJobCardViewModel.uiState.value.liveAssets.firstOrNull()?.assetId
                                    ?: ""
                                resolvedJobCardViewModel.syncFromBackendAsync(
                                    baseUrl = PurveyorApiConfig.DEFAULT_BASE_URL,
                                    accessToken = token,
                                    deviceId = devId,
                                )
                                resolvedCalendarViewModel.refreshAsync(accessToken = token, deviceId = devId)
                                if (activeAssetId.isNotBlank()) {
                                    resolvedVolumeViewModel.syncFromBackendAsync(
                                        assetId = activeAssetId,
                                        accessToken = token,
                                        deviceId = devId,
                                    )
                                    resolvedAdminPromptsViewModel.evaluateAndRefresh(activeAssetId)
                                }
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

    // Keep Volume Capture synced to the first live commissioned asset whenever live assets arrive
    LaunchedEffect(jobCardUiState.liveAssets, entryMode, isPreview) {
        if (isPreview) return@LaunchedEffect
        val mode = entryMode as? AppEntryMode.TechnicianWorkspace ?: return@LaunchedEffect
        val preferredAssetId = jobCardUiState.activeJob?.assetId?.takeIf { it.isNotBlank() }
            ?: jobCardUiState.liveAssets.firstOrNull()?.assetId
            ?: jobCardUiState.allJobs.firstOrNull { it.assetId.isNotBlank() }?.assetId
        if (!preferredAssetId.isNullOrBlank()) {
            val currentVolAsset = resolvedVolumeViewModel.uiState.value.assetId
            if (currentVolAsset.isBlank() || currentVolAsset == "RO-PLANT-01") {
                resolvedVolumeViewModel.loadAsset(preferredAssetId)
                resolvedVolumeViewModel.syncFromBackendAsync(
                    assetId = preferredAssetId,
                    accessToken = mode.session.accessToken,
                    deviceId = mode.deviceId,
                )
            }
        }
    }

    val chatUiState by resolvedChatViewModel.uiState.collectAsState()
    val adminPromptsUiState by resolvedAdminPromptsViewModel.uiState.collectAsState()
    val inventoryUiState by resolvedInventoryViewModel.uiState.collectAsState()
    var showNotificationCenter by rememberSaveable { mutableStateOf(false) }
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
        jobCardUiState,
        adminPromptsUiState,
        inventoryUiState,
        chatUiState,
        serverConnected,
    ) {
        buildPurveyorNotifications(
            jobCardState = jobCardUiState,
            adminPromptsState = adminPromptsUiState,
            inventoryState = inventoryUiState,
            chatState = chatUiState,
            serverConnected = serverConnected,
        )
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
                    resolvedVolumeViewModel.loadAsset(currentAssetId)
                    resolvedVolumeViewModel.syncFromBackendAsync(
                        assetId = currentAssetId,
                        accessToken = mode.session.accessToken,
                        deviceId = mode.deviceId,
                    )
                }
                TechnicianTab.ADMIN_PROMPTS -> {
                    resolvedAdminPromptsViewModel.evaluateAndRefresh(currentAssetId)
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
        is AppEntryMode.ClientOperatorScopedWorkspace ->
            "${if (serverConnected) "Online" else "Offline"} · ${m.session.role.wireName}"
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
                                if (entryMode is AppEntryMode.TechnicianWorkspace) {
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
                            val currentAssetId = jobCardUiState.activeJob?.assetId?.takeIf { it.isNotBlank() }
                                ?: jobCardUiState.liveAssets.firstOrNull()?.assetId
                                ?: jobCardUiState.allJobs.firstOrNull { it.assetId.isNotBlank() }?.assetId
                                ?: ""
                            PurveyorBottomBar(
                                items = TechnicianTab.entries.map { tab ->
                                    val icon = when (tab) {
                                        TechnicianTab.JOB_CARDS -> PurveyorNavIcons.Jobs
                                        TechnicianTab.CHAT -> PurveyorNavIcons.Chat
                                        TechnicianTab.INVENTORY -> PurveyorNavIcons.Inventory
                                        TechnicianTab.CALENDAR -> PurveyorNavIcons.Calendar
                                        TechnicianTab.CAMERA_VOLUME -> PurveyorNavIcons.Meter
                                        TechnicianTab.ADMIN_PROMPTS -> PurveyorNavIcons.Alerts
                                    }
                                    PurveyorBottomTabItem(
                                        label = tab.shortLabel,
                                        contentDescription = tab.title,
                                        icon = icon,
                                        selected = activeTechTab == tab,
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
                            PurveyorBottomBar(
                                items = ScopedOperatorTab.entries.map { tab ->
                                    val icon = when (tab) {
                                        ScopedOperatorTab.METER_CAPTURE -> PurveyorNavIcons.Meter
                                        ScopedOperatorTab.MACHINE_CHECKLIST -> PurveyorNavIcons.Checks
                                        ScopedOperatorTab.ASSET_CHAT -> PurveyorNavIcons.Chat
                                        ScopedOperatorTab.ASSET_CALENDAR -> PurveyorNavIcons.Calendar
                                    }
                                    PurveyorBottomTabItem(
                                        label = tab.shortLabel,
                                        contentDescription = tab.title,
                                        icon = icon,
                                        selected = activeScopedTab == tab,
                                        onClick = {
                                            when (tab) {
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
                                                navigateTechTab(TechnicianTab.CAMERA_VOLUME)
                                            },
                                            onOpenAdminPrompts = { assetId ->
                                                resolvedAdminPromptsViewModel.evaluateAndRefresh(assetId)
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
                                            resolvedAdminPromptsViewModel.evaluateAndRefresh(assetId)
                                            navigateTechTab(TechnicianTab.ADMIN_PROMPTS)
                                        },
                                    )

                                    TechnicianTab.CAMERA_VOLUME -> CameraVolumeCaptureScreen(
                                        viewModel = resolvedVolumeViewModel,
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                        onBack = {
                                            if (!popTechTab()) {
                                                navigateTechTab(TechnicianTab.JOB_CARDS)
                                            }
                                        },
                                    )

                                    TechnicianTab.ADMIN_PROMPTS -> AdminFilterPromptsScreen(
                                        viewModel = resolvedAdminPromptsViewModel,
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
                                        onHeaderQuickAction = {
                                            if (!popTechTab()) {
                                                navigateTechTab(TechnicianTab.CHAT)
                                            }
                                        },
                                        onSignOut = {
                                            resolvedJobCardViewModel.clearSessionCache()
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
                        calendarViewModel = resolvedCalendarViewModel,
                        chatViewModel = resolvedChatViewModel,
                        inventoryViewModel = resolvedInventoryViewModel,
                        modifier = if (isPinnedChatConversation) {
                            Modifier.weight(1f).fillMaxWidth()
                        } else {
                            Modifier.fillMaxWidth()
                        },
                        onExitScopedSession = {
                            resetScopedTabStack()
                            tokenStore.clearSession()
                            entryMode = AppEntryMode.ModeSelector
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

        if (showNotificationCenter && entryMode is AppEntryMode.TechnicianWorkspace) {
            val techMode = entryMode as AppEntryMode.TechnicianWorkspace
            val currentAssetId = jobCardUiState.activeJob?.assetId?.takeIf { it.isNotBlank() }
                ?: jobCardUiState.liveAssets.firstOrNull()?.assetId
                ?: jobCardUiState.allJobs.firstOrNull { it.assetId.isNotBlank() }?.assetId
                ?: ""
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
                onSelectNotification = { item ->
                    markNotificationRead(item.id)
                    showNotificationCenter = false
                    when (val target = item.target) {
                        is PurveyorNotificationTarget.OpenJob -> {
                            resolvedJobCardViewModel.openJob(target.jobCardId)
                            navigateTechTab(TechnicianTab.JOB_CARDS)
                        }
                        is PurveyorNotificationTarget.OpenChat -> {
                            selectTechnicianTabWithSync(techMode, TechnicianTab.CHAT, currentAssetId)
                        }
                        PurveyorNotificationTarget.OpenInventory -> {
                            selectTechnicianTabWithSync(techMode, TechnicianTab.INVENTORY, currentAssetId)
                        }
                        PurveyorNotificationTarget.OpenAlerts -> {
                            selectTechnicianTabWithSync(techMode, TechnicianTab.ADMIN_PROMPTS, currentAssetId)
                        }
                        PurveyorNotificationTarget.TriggerSync -> {
                            performPullToRefresh()
                        }
                        PurveyorNotificationTarget.DismissOnly -> Unit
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
    calendarViewModel: CalendarViewModel,
    chatViewModel: ChatViewModel,
    inventoryViewModel: InventoryAndAttachmentsViewModel,
    onExitScopedSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val radiusLabel = mode.session.geofenceRadiusMeters?.roundToInt()?.let { " (±${it}m)" } ?: ""
    var statusMessage by remember(mode.scopedAssetId, radiusLabel) {
        mutableStateOf("Geofence-locked to ${mode.scopedAssetId}$radiusLabel")
    }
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
        calendarViewModel.configureScope(calRole, mode.scopedAssetId)
        chatViewModel.configureScope(chatRole, mode.scopedAssetId, mode.session.subjectId)
        inventoryViewModel.configureScope(chatRole, mode.scopedAssetId, mode.session.subjectId, "${chatRole.wireName} (${mode.session.subjectId})")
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
                if (activeScopedTab != ScopedOperatorTab.ASSET_CHAT) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Scoped ${mode.session.role.wireName} Workspace",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text("Locked Asset: ${mode.scopedAssetId}", style = MaterialTheme.typography.bodyMedium)
                            Text("Verified Contact: ${mode.session.subjectId}", style = MaterialTheme.typography.bodySmall)
                            Text(statusMessage, style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider()

                            if (PermittedAction.SIGN_OFF_JOB_CARD in mode.allowedActions) {
                                Button(
                                    onClick = {
                                        syncQueue.enqueue(
                                            actionType = QueuedActionType.CLIENT_SIGN_OFF,
                                            assetId = mode.scopedAssetId,
                                            payload = mapOf("signer_contact" to mode.session.subjectId),
                                        )
                                        statusMessage = "Queued client Job Card sign-off for ${mode.scopedAssetId}"
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Sign Off Job Card (${mode.scopedAssetId})")
                                }
                            }

                            OutlinedButton(onClick = onExitScopedSession, modifier = Modifier.fillMaxWidth()) {
                                Text("End Scoped QR Session")
                            }
                        }
                    }
                }

                when (activeScopedTab) {
                    ScopedOperatorTab.MACHINE_CHECKLIST -> ScopedOperatorChecklistScreen(
                        assetId = mode.scopedAssetId,
                        accessToken = liveAccessToken,
                        httpClient = sharedHttpClient,
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                        onSubmitChecklist = { entries, lowAlerts ->
                            syncQueue.enqueue(
                                actionType = QueuedActionType.METER_LOG,
                                assetId = mode.scopedAssetId,
                                payload = mapOf(
                                    "type" to "operator_checklist",
                                    "completed_count" to entries.count { it.checked }.toString(),
                                    "low_chemical_alerts" to lowAlerts.size.toString(),
                                ),
                            )
                            statusMessage = "Checklist submitted for ${mode.scopedAssetId} (${lowAlerts.size} chemical alert(s))"
                        },
                    )

                    ScopedOperatorTab.ASSET_CHAT -> PurveyorChatHost(
                        viewModel = chatViewModel,
                        inventoryViewModel = inventoryViewModel,
                        accessToken = liveAccessToken,
                        deviceId = null,
                        onOpenCalendar = { onNavigateScopedTab(ScopedOperatorTab.ASSET_CALENDAR) },
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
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
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Session Locked: ${mode.lockReasonCode}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = mode.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                if (mode.requiresDeviceReApproval) {
                    Text(
                        text = "Contact Purveyor Ops Admin to re-authorize this Android device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Button(onClick = onReturnToLogin, modifier = Modifier.fillMaxWidth()) {
                    Text("Return to Re-Authentication")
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

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Device Permissions Recommended",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = "Enable ${labels.joinToString(", ")} for geofenced check-ins, camera volume verification, and active timer alerts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { launcher.launch(missingPermissions.toTypedArray()) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Grant Permissions")
                }
                OutlinedButton(onClick = { dismissed = true }) {
                    Text("Later")
                }
            }
        }
    }
}
