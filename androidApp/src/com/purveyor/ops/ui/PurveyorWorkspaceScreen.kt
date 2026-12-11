package com.purveyor.ops.ui

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import com.purveyor.ops.security.StoredAuthSession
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
    var entryMode by remember {
        mutableStateOf(AppModeRouter.resolveEntryMode(tokenStore.getSession()))
    }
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
            entryMode = AppModeRouter.handleSecurityEvent(securityEvent)
        }
    }

    val jobCardUiState by resolvedJobCardViewModel.uiState.collectAsState()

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

                RuntimePermissionsBanner()

                when (val mode = entryMode) {
                    is AppEntryMode.ModeSelector -> ModeSelectorCard(
                        deviceId = deviceMetadata.deviceId,
                        onEnterTechnician = { techId ->
                            val session = StoredAuthSession(
                                sessionId = "sess-tech-local",
                                subjectId = techId,
                                role = SubjectRole.TECHNICIAN,
                                accessToken = "demo-tech-access",
                                refreshToken = "demo-tech-refresh",
                                deviceId = deviceMetadata.deviceId,
                            )
                            tokenStore.saveSession(session)
                            resolvedCalendarViewModel.configureScope(CalendarViewerRole.TECHNICIAN, null)
                            resolvedChatViewModel.configureScope(ChatViewerRole.TECHNICIAN, null, techId)
                            resolvedInventoryViewModel.configureScope(ChatViewerRole.TECHNICIAN, null, techId, "Technician ($techId)")
                            entryMode = AppModeRouter.resolveEntryMode(session)
                        },
                        onEnterScopedMode = { assetId, contact, role ->
                            val session = StoredAuthSession(
                                sessionId = "sess-qr-local",
                                subjectId = contact,
                                role = role,
                                accessToken = "demo-scoped-access",
                                refreshToken = "demo-scoped-refresh",
                                scopedAssetId = assetId,
                                geofenceRadiusMeters = 200.0,
                            )
                            tokenStore.saveSession(session)
                            resolvedVolumeViewModel.loadAsset(assetId)
                            val calRole = if (role == SubjectRole.CLIENT_SIGNER) {
                                CalendarViewerRole.CLIENT_SIGNER
                            } else {
                                CalendarViewerRole.OPERATOR
                            }
                            val chatRole = if (role == SubjectRole.CLIENT_SIGNER) {
                                ChatViewerRole.CLIENT_SIGNER
                            } else {
                                ChatViewerRole.OPERATOR
                            }
                            resolvedCalendarViewModel.configureScope(calRole, assetId)
                            resolvedChatViewModel.configureScope(chatRole, assetId, contact)
                            resolvedInventoryViewModel.configureScope(chatRole, assetId, contact, "${chatRole.wireName} ($contact)")
                            entryMode = AppModeRouter.resolveEntryMode(session)
                        },
                    )

                    is AppEntryMode.TechnicianWorkspace -> {
                        val currentAssetId = jobCardUiState.activeJob?.assetId ?: "RO-PLANT-01"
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
                                    setActiveTechTab(TechnicianTab.CHAT)
                                },
                                enabled = activeTechTab != TechnicianTab.CHAT,
                            ) { Text("Chat") }
                            Button(
                                onClick = {
                                    resolvedInventoryViewModel.refresh()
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
    onEnterTechnician: (String) -> Unit,
    onEnterScopedMode: (assetId: String, contact: String, role: SubjectRole) -> Unit,
) {
    var qrAssetId by remember { mutableStateOf("RO-PLANT-01") }
    var contactInput by remember { mutableStateOf("+254700111222") }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Technician Mode (Pre-Registered Device)", style = MaterialTheme.typography.titleMedium)
            Text("X-Device-Id: $deviceId", style = MaterialTheme.typography.bodySmall)
            Text(
                "Full 7-step Job Card workflow + CameraX Volume (m³) Capture & Filter Lifecycle/RUL Engine.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { onEnterTechnician("tech_001") },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Sign In as Registered Technician")
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Client / Operator Mode (QR + OTP Scoped)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Strictly locked to the scanned machine asset and site geofence. Supports camera meter volume capture (m³) & client sign-off.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = qrAssetId,
                onValueChange = { qrAssetId = it },
                label = { Text("Scanned Asset ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactInput,
                onValueChange = { contactInput = it },
                label = { Text("Verified Phone or Email") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { onEnterScopedMode(qrAssetId.trim(), contactInput.trim(), SubjectRole.OPERATOR) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Operator QR")
                }
                OutlinedButton(
                    onClick = { onEnterScopedMode(qrAssetId.trim(), contactInput.trim(), SubjectRole.CLIENT_SIGNER) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Client Signer")
                }
            }
        }
    }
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
