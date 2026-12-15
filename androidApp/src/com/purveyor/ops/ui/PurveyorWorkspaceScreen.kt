package com.purveyor.ops.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.purveyor.ops.network.LoginLocationInput
import com.purveyor.ops.network.OkHttpAuthApiClient
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorApiException
import com.purveyor.ops.network.QrChallengeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import com.purveyor.ops.security.SubjectRole
import com.purveyor.ops.security.TokenStore
import com.purveyor.ops.time.TimeAuthorityClock

private enum class TechnicianTab(
    val shortLabel: String,
    val title: String,
) {
    JOB_CARDS("Jobs", "Job Cards"),
    CHAT("Chat", "Asset & Job Chat"),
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
            return@LaunchedEffect
        }
        val res = withContext(Dispatchers.IO) { authApiClient.fetchTimeAuthority() }
        res.onSuccess { authTime ->
            timeClock.syncFromServerEpochMs(authTime.serverEpochMs)
            serverConnected = true
            serverConnectionBanner = "Live API Connected · ${PurveyorApiConfig.DEFAULT_BASE_URL}"
        }.onFailure { err ->
            serverConnected = false
            serverConnectionBanner = "Live API Unreachable (${err.message ?: "offline"})"
        }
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
                "#${chatUiState.activeChannel?.assetId ?: "asset"}"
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

    MaterialTheme {
        // Default Scaffold contentWindowInsets handles system bars (NOT IME).
        // Bottom NavigationBar hides while the soft keyboard is visible so inputs keep full vertical room,
        // and content consumes innerPadding before applying imePadding() exactly once (no double IME padding).
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = topBarTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = topBarSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    imageVector = PurveyorNavIcons.ArrowBack,
                                    contentDescription = "Navigate back",
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            },
            bottomBar = {
                if (!isImeVisible) {
                    when (val mode = entryMode) {
                    is AppEntryMode.TechnicianWorkspace -> {
                        val currentAssetId = jobCardUiState.activeJob?.assetId?.takeIf { it.isNotBlank() }
                            ?: jobCardUiState.liveAssets.firstOrNull()?.assetId
                            ?: jobCardUiState.allJobs.firstOrNull { it.assetId.isNotBlank() }?.assetId
                            ?: ""
                        NavigationBar {
                            TechnicianTab.entries.forEach { tab ->
                                val icon = when (tab) {
                                    TechnicianTab.JOB_CARDS -> PurveyorNavIcons.Jobs
                                    TechnicianTab.CHAT -> PurveyorNavIcons.Chat
                                    TechnicianTab.INVENTORY -> PurveyorNavIcons.Inventory
                                    TechnicianTab.CALENDAR -> PurveyorNavIcons.Calendar
                                    TechnicianTab.CAMERA_VOLUME -> PurveyorNavIcons.Meter
                                    TechnicianTab.ADMIN_PROMPTS -> PurveyorNavIcons.Alerts
                                }
                                NavigationBarItem(
                                    selected = activeTechTab == tab,
                                    onClick = { selectTechnicianTabWithSync(mode, tab, currentAssetId) },
                                    icon = { Icon(imageVector = icon, contentDescription = tab.title) },
                                    label = {
                                        Text(
                                            text = tab.shortLabel,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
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
                        NavigationBar {
                            ScopedOperatorTab.entries.forEach { tab ->
                                val icon = when (tab) {
                                    ScopedOperatorTab.METER_CAPTURE -> PurveyorNavIcons.Meter
                                    ScopedOperatorTab.MACHINE_CHECKLIST -> PurveyorNavIcons.Checks
                                    ScopedOperatorTab.ASSET_CHAT -> PurveyorNavIcons.Chat
                                    ScopedOperatorTab.ASSET_CALENDAR -> PurveyorNavIcons.Calendar
                                }
                                NavigationBarItem(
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
                                    icon = { Icon(imageVector = icon, contentDescription = tab.title) },
                                    label = {
                                        Text(
                                            text = tab.shortLabel,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    else -> Unit
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(scrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (entryMode is AppEntryMode.ModeSelector) {
                    // Live Server Connection Pill on Sign-In screen
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (serverConnected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = serverConnectionBanner,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (serverConnected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Text(
                                text = "Not signed in · Register device/user on ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                RuntimePermissionsBanner()

                when (val mode = entryMode) {
                    is AppEntryMode.ModeSelector -> ModeSelectorCard(
                        deviceId = deviceMetadata.deviceId,
                        appVersion = deviceMetadata.appVersion,
                        onCopyDeviceId = { idToCopy ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Purveyor Device ID", idToCopy))
                        },
                        onTechnicianLogin = { username, password, onResult ->
                            coroutineScope.launch {
                                val location = resolveBestAndroidLocation(context)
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
                                val result = withContext(Dispatchers.IO) {
                                    authApiClient.requestQrChallenge(
                                        qrTokenId = qrTokenId,
                                        assetId = assetId,
                                        contact = contact,
                                        channel = if (contact.contains("@")) "email" else "sms",
                                    )
                                }
                                onResult(result)
                            }
                        },
                        onVerifyQrOtp = { challengeId, otpCode, onResult ->
                            coroutineScope.launch {
                                val location = resolveBestAndroidLocation(context)
                                val result = withContext(Dispatchers.IO) {
                                    authApiClient.verifyQrChallenge(
                                        challengeId = challengeId,
                                        otpCode = otpCode,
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
                                    session.scopedAssetId?.let { resolvedVolumeViewModel.loadAsset(it) }
                                    entryMode = AppModeRouter.resolveEntryMode(session)
                                    onResult(null)
                                }.onFailure { err ->
                                    onResult(formatFriendlyAuthError(err, deviceMetadata.deviceId))
                                }
                            }
                        },
                    )

                    is AppEntryMode.TechnicianWorkspace -> {
                        // Top-level tab back handler with native predictive back gesture motion.
                        // Nested screens (Job Card workflow, Chat threads, CameraX, inline forms)
                        // register higher-priority LIFO handlers inside this container.
                        PredictiveBackContainer(
                            isBackEnabled = techTabStack.canGoBack,
                            onBackCompleted = { popTechTab() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ScopedTabNavigationContainer(isSelected = true) {
                                when (activeTechTab) {
                                    TechnicianTab.CHAT -> PurveyorChatHost(
                                        viewModel = resolvedChatViewModel,
                                        inventoryViewModel = resolvedInventoryViewModel,
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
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
                        activeScopedTab = activeScopedTab,
                        canGoBackTab = scopedTabStack.canGoBack,
                        onNavigateScopedTab = navigateScopedTab,
                        onPopScopedTab = { popScopedTab() },
                        syncQueue = syncQueue,
                        volumeViewModel = resolvedVolumeViewModel,
                        calendarViewModel = resolvedCalendarViewModel,
                        chatViewModel = resolvedChatViewModel,
                        inventoryViewModel = resolvedInventoryViewModel,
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
}

@Composable
private fun ModeSelectorCard(
    deviceId: String,
    appVersion: String,
    onCopyDeviceId: (String) -> Unit,
    onTechnicianLogin: (username: String, password: String, onResult: (String?) -> Unit) -> Unit,
    onRequestQrChallenge: (qrTokenId: String, assetId: String, contact: String, onResult: (Result<QrChallengeResult>) -> Unit) -> Unit,
    onVerifyQrOtp: (challengeId: String, otpCode: String, onResult: (String?) -> Unit) -> Unit,
) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var techLoading by remember { mutableStateOf(false) }
    var techError by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }

    var qrAssetId by rememberSaveable { mutableStateOf("") }
    var qrTokenId by rememberSaveable { mutableStateOf("") }
    var contactInput by rememberSaveable { mutableStateOf("") }
    var pendingChallenge by remember { mutableStateOf<QrChallengeResult?>(null) }
    var otpInput by rememberSaveable { mutableStateOf("") }
    var qrLoading by remember { mutableStateOf(false) }
    var qrStatus by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }

    // Pressing Back during QR OTP entry clears the OTP step instead of exiting the app
    PurveyorBackHandler(isBackEnabled = pendingChallenge != null) {
        pendingChallenge = null
        otpInput = ""
        qrStatus = null
        qrError = null
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Technician Sign-In (Live Server)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "X-Device-Id: $deviceId",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "App v$appVersion · ${PurveyorApiConfig.DEFAULT_BASE_URL}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                TextButton(
                    onClick = {
                        onCopyDeviceId(deviceId)
                        copiedNotice = true
                    },
                ) {
                    Text(if (copiedNotice) "Copied!" else "Copy ID")
                }
            }

            val focusManager = LocalFocusManager.current
            val keyboardController = LocalSoftwareKeyboardController.current

            fun submitTechnicianLogin() {
                if (techLoading) return
                if (username.isBlank() || password.isBlank()) {
                    techError = "Enter both technician username and password."
                    return
                }
                focusManager.clearFocus()
                keyboardController?.hide()
                techLoading = true
                techError = null
                onTechnicianLogin(username.trim(), password) { err ->
                    techLoading = false
                    techError = err
                }
            }

            OutlinedTextField(
                value = username,
                onValueChange = {
                    username = it
                    techError = null
                },
                label = { Text("Technician Username") },
                singleLine = true,
                enabled = !techLoading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    techError = null
                },
                label = { Text("Password") },
                singleLine = true,
                enabled = !techLoading,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { submitTechnicianLogin() },
                ),
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) {
                        Text(if (showPassword) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (techError != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Text(
                        text = techError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            Button(
                onClick = { submitTechnicianLogin() },
                enabled = !techLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (techLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text("Sign In to Live Server")
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        val qrFocusManager = LocalFocusManager.current
        val qrKeyboardController = LocalSoftwareKeyboardController.current

        fun submitQrOtpVerify() {
            val cid = pendingChallenge?.challengeId ?: return
            if (qrLoading) return
            if (otpInput.isBlank()) {
                qrError = "Enter the OTP code."
                return
            }
            qrFocusManager.clearFocus()
            qrKeyboardController?.hide()
            qrLoading = true
            qrError = null
            onVerifyQrOtp(cid, otpInput) { err ->
                qrLoading = false
                qrError = err
            }
        }

        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Client / Operator Mode (Live QR + OTP)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Strictly locked to the scanned machine asset and site geofence via /auth/qr/challenge and /auth/qr/verify.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = qrAssetId,
                onValueChange = { qrAssetId = it },
                label = { Text("Scanned Asset ID") },
                singleLine = true,
                enabled = !qrLoading,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { qrFocusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = qrTokenId,
                onValueChange = { qrTokenId = it },
                label = { Text("QR Token ID") },
                singleLine = true,
                enabled = !qrLoading,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { qrFocusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactInput,
                onValueChange = { contactInput = it },
                label = { Text("Verified Phone or Email") },
                singleLine = true,
                enabled = !qrLoading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        qrFocusManager.clearFocus()
                        qrKeyboardController?.hide()
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedButton(
                onClick = {
                    if (qrAssetId.isBlank() || qrTokenId.isBlank() || contactInput.isBlank()) {
                        qrError = "Asset ID, QR Token ID, and contact are required."
                        return@OutlinedButton
                    }
                    qrFocusManager.clearFocus()
                    qrKeyboardController?.hide()
                    qrLoading = true
                    qrError = null
                    qrStatus = null
                    onRequestQrChallenge(qrTokenId, qrAssetId, contactInput) { res ->
                        qrLoading = false
                        res.onSuccess { challenge ->
                            pendingChallenge = challenge
                            if (!challenge.debugOtp.isNullOrBlank()) {
                                otpInput = challenge.debugOtp
                            }
                            qrStatus = "OTP issued for ${challenge.role.wireName} on ${challenge.assetId}." +
                                (challenge.debugOtp?.let { " (Dev OTP: $it)" } ?: " Enter the code sent to your contact.")
                        }.onFailure { err ->
                            qrError = formatFriendlyAuthError(err, deviceId)
                        }
                    }
                },
                enabled = !qrLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (pendingChallenge == null) "Request Live OTP" else "Resend OTP")
            }

            if (pendingChallenge != null) {
                OutlinedTextField(
                    value = otpInput,
                    onValueChange = { otpInput = it },
                    label = { Text("6-Digit OTP Code") },
                    singleLine = true,
                    enabled = !qrLoading,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { submitQrOtpVerify() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { submitQrOtpVerify() },
                    enabled = !qrLoading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Verify OTP & Enter Scoped Mode")
                }
            }

            if (qrStatus != null) {
                Text(
                    text = qrStatus!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (qrError != null) {
                Text(
                    text = qrError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@SuppressLint("MissingPermission")
private fun resolveBestAndroidLocation(context: Context): LoginLocationInput {
    val hasFine = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasFine && !hasCoarse) {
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

private fun formatFriendlyAuthError(err: Throwable, deviceId: String): String {
    if (err is PurveyorApiException) {
        return when (err.errorCode) {
            "DEVICE_NOT_REGISTERED", "DEVICE_PENDING_APPROVAL" ->
                "${err.message}\nCopy X-Device-Id ($deviceId) and register/approve it under ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users."
            "INVALID_CREDENTIALS" ->
                "Invalid username or password on ${PurveyorApiConfig.DEFAULT_BASE_URL}. Create or reset this technician in ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users."
            else -> "[${err.errorCode}] ${err.message}"
        }
    }
    return err.message ?: "Unable to connect to ${PurveyorApiConfig.DEFAULT_BASE_URL}"
}

@Composable
private fun ClientOperatorScopedView(
    mode: AppEntryMode.ClientOperatorScopedWorkspace,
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
) {
    var statusMessage by remember { mutableStateOf("Geofence-locked to ${mode.scopedAssetId}") }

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
        modifier = Modifier.fillMaxWidth(),
    ) {
        ScopedTabNavigationContainer(isSelected = true) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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

                when (activeScopedTab) {
                    ScopedOperatorTab.MACHINE_CHECKLIST -> ScopedOperatorChecklistScreen(
                        assetId = mode.scopedAssetId,
                        accessToken = mode.session.accessToken,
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
                        accessToken = mode.session.accessToken,
                        deviceId = null,
                        onOpenCalendar = { onNavigateScopedTab(ScopedOperatorTab.ASSET_CALENDAR) },
                        onOpenMeterCamera = { onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                    )

                    ScopedOperatorTab.ASSET_CALENDAR -> OperationsCalendarScreen(
                        viewModel = calendarViewModel,
                        accessToken = mode.session.accessToken,
                        deviceId = null,
                        onOpenVolumeCapture = {
                            onNavigateScopedTab(ScopedOperatorTab.METER_CAPTURE)
                        },
                    )

                    ScopedOperatorTab.METER_CAPTURE -> {
                        if (PermittedAction.SUBMIT_OPERATOR_METER_LOG in mode.allowedActions) {
                            CameraVolumeCaptureScreen(
                                viewModel = volumeViewModel,
                                accessToken = mode.session.accessToken,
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
