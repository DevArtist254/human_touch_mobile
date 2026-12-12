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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

private enum class TechnicianTab {
    JOB_CARDS,
    CHAT,
    INVENTORY,
    CALENDAR,
    CAMERA_VOLUME,
    ADMIN_PROMPTS,
}

private enum class ScopedOperatorTab {
    METER_CAPTURE,
    MACHINE_CHECKLIST,
    ASSET_CHAT,
    ASSET_CALENDAR,
}

/**
 * Top-level Purveyor Compose container hosting both distinct entry modes:
 * 1. Technician Mode (pre-registered Android device + role auth -> Job Cards, Asset/Job Chat, Operations Calendar, Camera Volume/RUL, Admin Prompts)
 * 2. Client / Operator Scoped Mode (QR + phone/email OTP strictly locked to a single asset_id & site geofence)
 */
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
    var activeTechTabName by rememberSaveable { mutableStateOf(TechnicianTab.JOB_CARDS.name) }
    val activeTechTab = runCatching { TechnicianTab.valueOf(activeTechTabName) }
        .getOrDefault(TechnicianTab.JOB_CARDS)
    val setActiveTechTab: (TechnicianTab) -> Unit = { activeTechTabName = it.name }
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

    MaterialTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Purveyor Field Operations",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )

                // Live Server Connection Pill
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
                        val activeSession = when (val m = entryMode) {
                            is AppEntryMode.TechnicianWorkspace -> "Authenticated JWT: ${m.session.subjectId} (${m.session.role.wireName})"
                            is AppEntryMode.ClientOperatorScopedWorkspace -> "Scoped QR JWT: ${m.session.subjectId} · Asset ${m.scopedAssetId}"
                            else -> "Not signed in · Register device/user on ${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users"
                        }
                        Text(
                            text = activeSession,
                            style = MaterialTheme.typography.bodySmall,
                        )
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
                        val currentAssetId = jobCardUiState.activeJob?.assetId?.takeIf { it.isNotBlank() }
                            ?: jobCardUiState.liveAssets.firstOrNull()?.assetId
                            ?: jobCardUiState.allJobs.firstOrNull { it.assetId.isNotBlank() }?.assetId
                            ?: ""
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            Button(
                                onClick = { setActiveTechTab(TechnicianTab.JOB_CARDS) },
                                enabled = activeTechTab != TechnicianTab.JOB_CARDS,
                            ) { Text("Jobs") }
                            Button(
                                onClick = {
                                    resolvedChatViewModel.configureScope(
                                        ChatViewerRole.TECHNICIAN,
                                        null,
                                        mode.session.subjectId,
                                    )
                                    resolvedChatViewModel.syncNowAsync(
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                    )
                                    setActiveTechTab(TechnicianTab.CHAT)
                                },
                                enabled = activeTechTab != TechnicianTab.CHAT,
                            ) { Text("Chat") }
                            Button(
                                onClick = {
                                    resolvedInventoryViewModel.refresh()
                                    resolvedInventoryViewModel.syncFromBackendAsync(
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                    )
                                    setActiveTechTab(TechnicianTab.INVENTORY)
                                },
                                enabled = activeTechTab != TechnicianTab.INVENTORY,
                            ) { Text("Inventory") }
                            Button(
                                onClick = {
                                    resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                                    setActiveTechTab(TechnicianTab.CALENDAR)
                                },
                                enabled = activeTechTab != TechnicianTab.CALENDAR,
                            ) { Text("Calendar") }
                            Button(
                                onClick = {
                                    resolvedVolumeViewModel.loadAsset(currentAssetId)
                                    resolvedVolumeViewModel.syncFromBackendAsync(
                                        assetId = currentAssetId,
                                        accessToken = mode.session.accessToken,
                                        deviceId = mode.deviceId,
                                    )
                                    setActiveTechTab(TechnicianTab.CAMERA_VOLUME)
                                },
                                enabled = activeTechTab != TechnicianTab.CAMERA_VOLUME,
                            ) { Text("Volume m³") }
                            Button(
                                onClick = {
                                    resolvedAdminPromptsViewModel.evaluateAndRefresh(currentAssetId)
                                    setActiveTechTab(TechnicianTab.ADMIN_PROMPTS)
                                },
                                enabled = activeTechTab != TechnicianTab.ADMIN_PROMPTS,
                            ) { Text("Admin") }
                        }

                        when (activeTechTab) {
                            TechnicianTab.CHAT -> PurveyorChatHost(
                                viewModel = resolvedChatViewModel,
                                inventoryViewModel = resolvedInventoryViewModel,
                                accessToken = mode.session.accessToken,
                                deviceId = mode.deviceId,
                                onOpenJobCard = { jobCardId ->
                                    resolvedJobCardViewModel.openJob(jobCardId)
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                },
                                onOpenCalendar = { assetId ->
                                    resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                                    resolvedCalendarViewModel.setAssetFilter(assetId)
                                    setActiveTechTab(TechnicianTab.CALENDAR)
                                },
                                onOpenMeterCamera = { assetId ->
                                    resolvedVolumeViewModel.loadAsset(assetId)
                                    setActiveTechTab(TechnicianTab.CAMERA_VOLUME)
                                },
                                onOpenAdminPrompts = { assetId ->
                                    resolvedAdminPromptsViewModel.evaluateAndRefresh(assetId)
                                    setActiveTechTab(TechnicianTab.ADMIN_PROMPTS)
                                },
                                onOpenInventoryQueue = {
                                    resolvedInventoryViewModel.refresh()
                                    setActiveTechTab(TechnicianTab.INVENTORY)
                                },
                                onImportApprovedPartsFromChat = { jobCardId ->
                                    resolvedJobCardViewModel.openJob(jobCardId)
                                    resolvedJobCardViewModel.importApprovedInventoryParts(
                                        resolvedInventoryViewModel.approvedPartsForJobCard(jobCardId),
                                    )
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                },
                            )

                            TechnicianTab.INVENTORY -> InventoryManagerQueueScreen(
                                viewModel = resolvedInventoryViewModel,
                                accessToken = mode.session.accessToken,
                                deviceId = mode.deviceId,
                                onOpenJobCard = { jobCardId ->
                                    resolvedJobCardViewModel.openJob(jobCardId)
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                },
                            )

                            TechnicianTab.CALENDAR -> OperationsCalendarScreen(
                                viewModel = resolvedCalendarViewModel,
                                accessToken = mode.session.accessToken,
                                deviceId = mode.deviceId,
                                onOpenJobCard = { jobCardId ->
                                    resolvedJobCardViewModel.openJob(jobCardId)
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                },
                                onOpenVolumeCapture = { assetId ->
                                    resolvedVolumeViewModel.loadAsset(assetId)
                                    setActiveTechTab(TechnicianTab.CAMERA_VOLUME)
                                },
                                onOpenAdminPrompt = { assetId, _ ->
                                    resolvedAdminPromptsViewModel.evaluateAndRefresh(assetId)
                                    setActiveTechTab(TechnicianTab.ADMIN_PROMPTS)
                                },
                            )

                            TechnicianTab.CAMERA_VOLUME -> CameraVolumeCaptureScreen(
                                viewModel = resolvedVolumeViewModel,
                                accessToken = mode.session.accessToken,
                                deviceId = mode.deviceId,
                                onBack = { setActiveTechTab(TechnicianTab.JOB_CARDS) },
                            )

                            TechnicianTab.ADMIN_PROMPTS -> AdminFilterPromptsScreen(
                                viewModel = resolvedAdminPromptsViewModel,
                                onOpenReplacementJobCard = { draftJobCard ->
                                    resolvedJobCardViewModel.openPreparedReplacementJobCard(draftJobCard)
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                },
                                onInspectMeterReading = { assetId ->
                                    resolvedVolumeViewModel.loadAsset(assetId)
                                    setActiveTechTab(TechnicianTab.CAMERA_VOLUME)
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
                                    setActiveTechTab(TechnicianTab.JOB_CARDS)
                                    tokenStore.clearSession()
                                    entryMode = AppEntryMode.ModeSelector
                                },
                            )
                        }
                    }

                    is AppEntryMode.ClientOperatorScopedWorkspace -> ClientOperatorScopedView(
                        mode = mode,
                        syncQueue = syncQueue,
                        volumeViewModel = resolvedVolumeViewModel,
                        calendarViewModel = resolvedCalendarViewModel,
                        chatViewModel = resolvedChatViewModel,
                        inventoryViewModel = resolvedInventoryViewModel,
                        onExitScopedSession = {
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

            OutlinedTextField(
                value = username,
                onValueChange = {
                    username = it
                    techError = null
                },
                label = { Text("Technician Username") },
                singleLine = true,
                enabled = !techLoading,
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
                onClick = {
                    if (username.isBlank() || password.isBlank()) {
                        techError = "Enter both technician username and password."
                        return@Button
                    }
                    techLoading = true
                    techError = null
                    onTechnicianLogin(username.trim(), password) { err ->
                        techLoading = false
                        techError = err
                    }
                },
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
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = qrTokenId,
                onValueChange = { qrTokenId = it },
                label = { Text("QR Token ID") },
                singleLine = true,
                enabled = !qrLoading,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactInput,
                onValueChange = { contactInput = it },
                label = { Text("Verified Phone or Email") },
                singleLine = true,
                enabled = !qrLoading,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedButton(
                onClick = {
                    if (qrAssetId.isBlank() || qrTokenId.isBlank() || contactInput.isBlank()) {
                        qrError = "Asset ID, QR Token ID, and contact are required."
                        return@OutlinedButton
                    }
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
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val cid = pendingChallenge?.challengeId ?: return@Button
                        if (otpInput.isBlank()) {
                            qrError = "Enter the OTP code."
                            return@Button
                        }
                        qrLoading = true
                        qrError = null
                        onVerifyQrOtp(cid, otpInput) { err ->
                            qrLoading = false
                            qrError = err
                        }
                    },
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
    syncQueue: OfflineSyncQueue,
    volumeViewModel: VolumeCaptureViewModel,
    calendarViewModel: CalendarViewModel,
    chatViewModel: ChatViewModel,
    inventoryViewModel: InventoryAndAttachmentsViewModel,
    onExitScopedSession: () -> Unit,
) {
    var statusMessage by remember { mutableStateOf("Geofence-locked to ${mode.scopedAssetId}") }
    var activeScopedTabName by rememberSaveable { mutableStateOf(ScopedOperatorTab.METER_CAPTURE.name) }
    val activeScopedTab = runCatching { ScopedOperatorTab.valueOf(activeScopedTabName) }
        .getOrDefault(ScopedOperatorTab.METER_CAPTURE)
    val setActiveScopedTab: (ScopedOperatorTab) -> Unit = { activeScopedTabName = it.name }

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

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { setActiveScopedTab(ScopedOperatorTab.METER_CAPTURE) },
                        enabled = activeScopedTab != ScopedOperatorTab.METER_CAPTURE,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Meter")
                    }
                    Button(
                        onClick = { setActiveScopedTab(ScopedOperatorTab.MACHINE_CHECKLIST) },
                        enabled = activeScopedTab != ScopedOperatorTab.MACHINE_CHECKLIST,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Checks")
                    }
                    Button(
                        onClick = {
                            chatViewModel.configureScope(chatRole, mode.scopedAssetId, mode.session.subjectId)
                            setActiveScopedTab(ScopedOperatorTab.ASSET_CHAT)
                        },
                        enabled = activeScopedTab != ScopedOperatorTab.ASSET_CHAT,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Chat")
                    }
                    Button(
                        onClick = {
                            calendarViewModel.configureScope(calRole, mode.scopedAssetId)
                            setActiveScopedTab(ScopedOperatorTab.ASSET_CALENDAR)
                        },
                        enabled = activeScopedTab != ScopedOperatorTab.ASSET_CALENDAR,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Cal")
                    }
                }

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
                onOpenMeterCamera = { setActiveScopedTab(ScopedOperatorTab.METER_CAPTURE) },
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
                onOpenCalendar = { setActiveScopedTab(ScopedOperatorTab.ASSET_CALENDAR) },
                onOpenMeterCamera = { setActiveScopedTab(ScopedOperatorTab.METER_CAPTURE) },
            )

            ScopedOperatorTab.ASSET_CALENDAR -> OperationsCalendarScreen(
                viewModel = calendarViewModel,
                accessToken = mode.session.accessToken,
                deviceId = null,
                onOpenVolumeCapture = {
                    setActiveScopedTab(ScopedOperatorTab.METER_CAPTURE)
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

@Composable
private fun SecurityLockedView(
    mode: AppEntryMode.SecurityLocked,
    onReturnToLogin: () -> Unit,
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
