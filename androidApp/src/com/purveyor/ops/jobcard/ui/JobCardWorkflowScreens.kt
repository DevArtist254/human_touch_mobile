package com.purveyor.ops.jobcard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.purveyor.ops.jobcard.domain.AssetDataSheet
import com.purveyor.ops.jobcard.domain.AssetDataSheetDocument
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.jobcard.domain.formatDurationHms
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.inventory.ui.JobCardInventoryAndGallerySection
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.time.JobTimerPhase
import androidx.compose.runtime.saveable.rememberSaveable
import com.purveyor.ops.ui.PredictiveBackContainer
import com.purveyor.ops.ui.PurveyorBackHandler
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorCompactSyncStrip
import com.purveyor.ops.ui.PurveyorEditProfileDialog
import com.purveyor.ops.ui.PurveyorFontFamily
import com.purveyor.ops.ui.PurveyorJobAcceptanceContextCard
import com.purveyor.ops.ui.PurveyorJobStepHeaderBar
import com.purveyor.ops.ui.PurveyorJobsKpiRow
import com.purveyor.ops.ui.PurveyorJobsProfileHeader
import com.purveyor.ops.ui.PurveyorJobsSearchBar
import com.purveyor.ops.ui.PurveyorJobsSearchModal
import com.purveyor.ops.ui.PurveyorNavIcons
import com.purveyor.ops.ui.PurveyorNextScheduledVisitCard
import com.purveyor.ops.ui.PurveyorTheme
import com.purveyor.ops.ui.PurveyorUpdateSiteImageDialog
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Top-level composable hosting the complete 7-screen Purveyor Technician Job Card flow.
 */
@Composable
fun PurveyorJobCardHost(
    viewModel: JobCardViewModel,
    technicianId: String,
    deviceId: String,
    accessToken: String?,
    onSignOut: () -> Unit,
    inventoryViewModel: InventoryAndAttachmentsViewModel? = null,
    onHeaderQuickAction: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsState()

    // Live 1-second UI tick while the Active/Break monotonic timer is running
    LaunchedEffect(state.currentScreen, state.liveTimerSnapshot?.phase) {
        val phase = state.liveTimerSnapshot?.phase
        if (state.currentScreen == JobCardWorkflowScreen.ACTIVE_WORK &&
            (phase == JobTimerPhase.ACTIVE || phase == JobTimerPhase.BREAK)
        ) {
            while (true) {
                delay(1_000L)
                viewModel.refreshLiveTimerTick()
            }
        }
    }

    // Live 1-second UI tick while the Departure -> Arrival monotonic travel timer is running
    LaunchedEffect(state.currentScreen, state.activeTravelSession?.isTimerRunning) {
        if (state.currentScreen == JobCardWorkflowScreen.TRAVEL_MILESTONES &&
            state.activeTravelSession?.isTimerRunning == true
        ) {
            while (true) {
                delay(1_000L)
                viewModel.refreshLiveTravelTick()
            }
        }
    }

    // Live 1-second UI tick while any Additional Part Delivery Timer is RUNNING_TO_SITE
    LaunchedEffect(state.hasRunningDeliveryTimer) {
        if (state.hasRunningDeliveryTimer) {
            while (true) {
                delay(1_000L)
                viewModel.refreshLiveDeliveryTimerTicks()
            }
        }
    }

    val onPullLiveUpdatesAction = {
        viewModel.syncFromBackendAsync(
            baseUrl = com.purveyor.ops.network.PurveyorApiConfig.DEFAULT_BASE_URL,
            accessToken = accessToken,
            deviceId = deviceId,
        )
    }
    val onSyncPendingAction = {
        if (state.totalPendingSyncCount > 0) {
            viewModel.flushOfflineQueueAsync(accessToken, deviceId)
        } else {
            onPullLiveUpdatesAction()
        }
    }

    val context = LocalContext.current
    val mediaScope = rememberCoroutineScope()
    var showEditProfileDialog by rememberSaveable { mutableStateOf(false) }
    var siteImageTargetJobId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCaptureMode by remember { mutableStateOf<String?>(null) } // "PROFILE" or "SITE"
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    val techProfile = state.technicianProfile(technicianId)
    val techDisplayName = techProfile?.fullName?.takeIf { it.isNotBlank() } ?: technicianId
    val techProfilePhotoUrl = techProfile?.profilePhotoUrl
    val siteImageTargetJob = siteImageTargetJobId?.let { targetId ->
        state.allJobs.firstOrNull { it.id == targetId }
    }

    fun deliverPickedMedia(localPath: String) {
        when (pendingCaptureMode) {
            "PROFILE" -> {
                viewModel.updateTechnicianProfileAsync(
                    technicianId = technicianId,
                    fullName = null,
                    localPhotoUri = localPath,
                    clearPhoto = false,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                )
            }
            "SITE" -> {
                val targetJob = siteImageTargetJob
                if (targetJob != null) {
                    viewModel.updateSiteImageAsync(
                        job = targetJob,
                        localPhotoUri = localPath,
                        accessToken = accessToken,
                        deviceId = deviceId,
                        context = context,
                    )
                    siteImageTargetJobId = null
                }
            }
        }
        pendingCaptureMode = null
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            mediaScope.launch {
                val compressed = withContext(Dispatchers.IO) {
                    BackendMediaClient.compressImageFileInPlace(file)
                }
                deliverPickedMedia(compressed)
            }
        } else {
            pendingCaptureMode = null
        }
    }

    fun launchMediaCameraNow(mode: String, assetRef: String) {
        pendingCaptureMode = mode
        runCatching {
            val captureTarget = BackendMediaClient.createCameraCaptureTarget(
                context = context,
                assetId = assetRef,
            )
            pendingCameraFile = captureTarget.first
            takePictureLauncher.launch(captureTarget.second)
        }.onFailure {
            pendingCaptureMode = null
            pendingCameraFile = null
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val mode = pendingCaptureMode
        if (granted && mode != null) {
            val assetRef = if (mode == "PROFILE") {
                technicianId.ifBlank { "user_profile" }
            } else {
                siteImageTargetJob?.assetId?.ifBlank { siteImageTargetJob.jobCardNo } ?: "site_photo"
            }
            launchMediaCameraNow(mode, assetRef)
        } else {
            pendingCaptureMode = null
        }
    }

    fun requestCameraFor(mode: String, assetRef: String) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchMediaCameraNow(mode, assetRef)
        } else {
            pendingCaptureMode = mode
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        val mode = pendingCaptureMode
        if (uri != null && mode != null) {
            val assetRef = if (mode == "PROFILE") {
                technicianId.ifBlank { "user_profile" }
            } else {
                siteImageTargetJob?.assetId?.ifBlank { siteImageTargetJob.jobCardNo } ?: "site_photo"
            }
            mediaScope.launch {
                val localPath = withContext(Dispatchers.IO) {
                    BackendMediaClient.copyAndCompressGalleryUri(
                        context = context,
                        sourceUri = uri,
                        assetId = assetRef,
                    )
                }
                if (!localPath.isNullOrBlank()) {
                    deliverPickedMedia(localPath)
                } else {
                    pendingCaptureMode = null
                }
            }
        } else {
            pendingCaptureMode = null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val activeJob = state.activeJob
        val isBrandedStepScreen = (
            state.currentScreen == JobCardWorkflowScreen.JOB_ACCEPTANCE ||
                state.currentScreen == JobCardWorkflowScreen.PRE_SITE_CHECKLIST
            ) && activeJob != null

        // Branded Technician Profile & Live Sync header on the Jobs landing screen;
        // Steps 2 (Job Acceptance) and 3 (Pre-Site Checklist) render their dedicated pinned
        // PurveyorJobStepHeaderBar (with Notification Center bell) in the workspace Scaffold;
        // compact sync strip renders on workflow steps 4-7 where TopAppBar is shown.
        if (state.currentScreen == JobCardWorkflowScreen.JOBS_LIST) {
            PurveyorJobsProfileHeader(
                technicianId = technicianId,
                deviceId = deviceId,
                lastRealtimeSeq = state.lastRealtimeSeq,
                pendingSyncCount = state.totalPendingSyncCount,
                onSignOut = onSignOut,
                onPullLiveUpdates = onPullLiveUpdatesAction,
                onSyncPending = onSyncPendingAction,
                displayName = techDisplayName,
                profilePhotoUrl = techProfilePhotoUrl,
                accessToken = accessToken,
                onEditProfile = { showEditProfileDialog = true },
                onQuickAction = onHeaderQuickAction,
            )
        } else if (!isBrandedStepScreen) {
            PurveyorCompactSyncStrip(
                technicianId = technicianId,
                deviceId = deviceId,
                lastRealtimeSeq = state.lastRealtimeSeq,
                pendingSyncCount = state.totalPendingSyncCount,
                onSignOut = onSignOut,
                onPullLiveUpdates = onPullLiveUpdatesAction,
                onSyncPending = onSyncPendingAction,
                displayName = techDisplayName,
                profilePhotoUrl = techProfilePhotoUrl,
                accessToken = accessToken,
                onEditProfile = { showEditProfileDialog = true },
            )
        }

        state.errorMessage?.let { err ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = PurveyorBrandColors.CrimsonSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.Crimson.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = err,
                    color = PurveyorBrandColors.Crimson,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        state.bannerMessage?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = PurveyorBrandColors.CyanSoftContainer,
                border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = msg,
                    color = PurveyorBrandColors.CyanInk,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        PredictiveBackContainer(
            isBackEnabled = state.canNavigateBack,
            onBackCompleted = { viewModel.navigateBack() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.currentScreen != JobCardWorkflowScreen.JOBS_LIST &&
                    !isBrandedStepScreen &&
                    activeJob != null
                ) {
                    WorkflowStepNavigator(
                        currentScreen = state.currentScreen,
                        job = activeJob,
                        hasPreviousStep = state.screenBackStack.any { it != JobCardWorkflowScreen.JOBS_LIST },
                        onNavigateBack = { viewModel.navigateBack() },
                        onBackToQueue = { viewModel.navigateToQueue() },
                    )
                }

                when (state.currentScreen) {
            JobCardWorkflowScreen.JOBS_LIST -> JobsListScreen(
                state = state,
                accessToken = accessToken,
                deviceId = deviceId,
                onSearchChange = viewModel::updateSearchQuery,
                onStatusFilterChange = viewModel::updateStatusFilter,
                onSystemTypeFilterChange = viewModel::updateSystemTypeFilter,
                onSelectJob = viewModel::openJob,
                onEditSiteImage = { targetJob -> siteImageTargetJobId = targetJob.id },
            )

            JobCardWorkflowScreen.JOB_ACCEPTANCE -> if (activeJob != null) {
                JobAcceptanceScreen(
                    state = state,
                    job = activeJob,
                    showDataSheet = state.showDataSheet,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    onToggleDataSheet = viewModel::toggleDataSheet,
                    onAcceptJob = { viewModel.acceptJob(technicianId, deviceId) },
                    onSearchChange = viewModel::updateSearchQuery,
                    onStatusFilterChange = viewModel::updateStatusFilter,
                    onSystemTypeFilterChange = viewModel::updateSystemTypeFilter,
                    onSelectJob = viewModel::openJob,
                    onEditSiteImage = { targetJob -> siteImageTargetJobId = targetJob.id },
                )
            }

            JobCardWorkflowScreen.PRE_SITE_CHECKLIST -> if (activeJob != null) {
                PreSiteChecklistScreen(
                    job = activeJob,
                    onToggleItem = viewModel::togglePreChecklistItem,
                    onUpdateRecommendation = viewModel::updatePreChecklistRecommendation,
                    onApprove = {
                        viewModel.confirmPreSiteChecklistAndProceedToDeparture()
                    },
                )
                WorkDoneOrdersSection(
                    job = activeJob,
                    preDepartureLocked = state.preDepartureWorkDoneLocked,
                    workDoneOrders = state.workDoneOrders,
                    allowPhotoCompletion = false,
                    showAdditionalFirst = true,
                    onRequestAdditionalWorkOrder = { title, desc, cat, qty, photoId, photoUri, linkedCode, linkedUnitId, outReason ->
                        viewModel.requestAdditionalWorkOrder(
                            title = title,
                            description = desc,
                            category = cat,
                            qty = qty,
                            requestEvidencePhotoId = photoId,
                            requestEvidencePhotoUri = photoUri,
                            linkedComponentCode = linkedCode,
                            linkedFilterUnitId = linkedUnitId,
                            outOfBomReason = outReason,
                        )
                    },
                    onCompleteWorkDoneWithPhoto = { workItemId, photoId, localUri ->
                        viewModel.completeWorkDoneWithPhoto(
                            workItemId = workItemId,
                            completionPhotoId = photoId,
                            completionPhotoLocalUri = localUri,
                        )
                    },
                )
                PartOrderAndDeliverySection(
                    jobCardId = activeJob.id,
                    preDepartureLocked = state.preDeparturePartsLocked,
                    partOrderItems = state.partOrderItems,
                    deliveryTimers = state.deliveryTimers,
                    liveDeliveryElapsedByTimerId = state.liveDeliveryElapsedByTimerId,
                    allowBaselineStaging = true,
                    showAdditionalRequestsAndTimers = false,
                    defaultReceiverName = technicianId,
                    assetId = activeJob.assetId,
                    assetBomComponents = activeJob.assetBomComponents,
                    onUpdateBaselineQty = { lineId, newQty ->
                        viewModel.updateBaselinePartQuantity(
                            partOrderLineId = lineId,
                            newQty = newQty,
                        )
                    },
                )
            }

            JobCardWorkflowScreen.TRAVEL_MILESTONES -> if (activeJob != null) {
                TravelAndReceiptsScreen(
                    job = activeJob,
                    session = state.activeTravelSession,
                    liveTravelElapsedMs = state.liveTravelElapsedMs,
                    gate = state.startWorkGate,
                    pendingTravelSyncCount = state.pendingTravelSyncCount,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    onDepartForSite = { note, fix ->
                        viewModel.departForSite(
                            note = note,
                            fixOverride = fix,
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                    onMarkArrivedAndSyncGeo = { fix ->
                        viewModel.markArrivedAndSyncGeo(
                            fixOverride = fix,
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                    onRequestSupervisorGeoOverride = { reason, approvedBy, fix ->
                        viewModel.requestSupervisorGeoOverride(
                            reason = reason,
                            approvedBy = approvedBy,
                            fixOverride = fix,
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                    onAddOrUpdateReceipt = { amount, category, note, localUri, compressedUri, editId ->
                        viewModel.addOrUpdateTransportReceipt(
                            amount = amount,
                            category = category,
                            note = note,
                            localPhotoUri = localUri,
                            compressedPhotoUri = compressedUri,
                            receiptIdOverride = editId,
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                    onRemoveReceipt = { receiptId ->
                        viewModel.removeTransportReceipt(
                            receiptId = receiptId,
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                    onLogWaypointOrRest = { type, label ->
                        viewModel.logTravelMilestone(type, label)
                    },
                    onStartOnSiteWork = {
                        viewModel.transitionToInProgress(
                            accessToken = accessToken,
                            deviceId = deviceId,
                        )
                    },
                )
            }

            JobCardWorkflowScreen.ACTIVE_WORK -> if (activeJob != null) {
                if (inventoryViewModel != null) {
                    JobCardInventoryAndGallerySection(
                        viewModel = inventoryViewModel,
                        jobCardId = activeJob.id,
                        assetId = activeJob.assetId,
                        accessToken = accessToken,
                        deviceId = deviceId,
                        onImportApprovedParts = { parts ->
                            viewModel.importApprovedInventoryParts(parts)
                        },
                    )
                }
                PartOrderAndDeliverySection(
                    jobCardId = activeJob.id,
                    preDepartureLocked = state.preDeparturePartsLocked,
                    partOrderItems = state.partOrderItems,
                    deliveryTimers = state.deliveryTimers,
                    liveDeliveryElapsedByTimerId = state.liveDeliveryElapsedByTimerId,
                    allowBaselineStaging = false,
                    showAdditionalRequestsAndTimers = true,
                    defaultReceiverName = technicianId,
                    assetId = activeJob.assetId,
                    assetBomComponents = activeJob.assetBomComponents,
                    onRequestAdditionalPart = { code, name, qty, uom, erp, dash, cov, photoRef, allowOverride, outReason ->
                        viewModel.requestAdditionalPart(
                            erpnextItemCode = code,
                            itemName = name,
                            qty = qty,
                            uom = uom,
                            erpUnitPrice = erp,
                            dashboardUnitPrice = dash,
                            coverageType = cov,
                            photoAttachmentId = photoRef,
                            allowOutOfBomOverride = allowOverride,
                            outOfBomReason = outReason,
                        )
                    },
                    onApproveAdditionalPart = { lineId, mode, rate, baseFee ->
                        viewModel.approveAdditionalPart(
                            partOrderLineId = lineId,
                            deliveryPricingMode = mode,
                            deliveryRate = rate,
                            deliveryBaseFee = baseFee,
                        )
                    },
                    onRejectAdditionalPart = { lineId, reason ->
                        viewModel.rejectAdditionalPart(
                            partOrderLineId = lineId,
                            rejectionReason = reason,
                        )
                    },
                    onStopDeliveryTimer = { timerId, receiverName, adminOverride, overrideReason ->
                        viewModel.stopDeliveryTimerOnSiteArrival(
                            deliveryTimerId = timerId,
                            receivedByName = receiverName,
                            receivedByRoleOrId = technicianId,
                            adminGeoOverride = adminOverride,
                            geoOverrideReason = overrideReason,
                            geoOverrideBy = if (adminOverride) "Supervisor" else null,
                        )
                    },
                )
                ActiveWorkScreen(
                    job = activeJob,
                    state = state,
                    onStartOrResume = viewModel::startOrResumeTimer,
                    onBreak = viewModel::pauseTimerForBreak,
                    onAdjustTime = viewModel::adjustTimerWithReason,
                    onUpdateBeforeTelemetry = viewModel::updateBeforeTelemetry,
                    onUpdateAfterTelemetry = viewModel::updateAfterTelemetry,
                    onRequestAdditionalWorkOrder = { title, desc, cat, qty, photoId, photoUri, linkedCode, linkedUnitId, outReason ->
                        viewModel.requestAdditionalWorkOrder(
                            title = title,
                            description = desc,
                            category = cat,
                            qty = qty,
                            requestEvidencePhotoId = photoId,
                            requestEvidencePhotoUri = photoUri,
                            linkedComponentCode = linkedCode,
                            linkedFilterUnitId = linkedUnitId,
                            outOfBomReason = outReason,
                        )
                    },
                    onCompleteWorkDoneWithPhoto = { workItemId, photoId, localUri ->
                        viewModel.completeWorkDoneWithPhoto(
                            workItemId = workItemId,
                            completionPhotoId = photoId,
                            completionPhotoLocalUri = localUri,
                        )
                    },
                    onAddPart = viewModel::addPartUsed,
                    onRemovePart = viewModel::removePartUsed,
                    onSubmitWork = viewModel::submitActiveWorkAndProceed,
                )
            }

            JobCardWorkflowScreen.POST_SITE_CHECKLIST -> if (activeJob != null) {
                PostSiteChecklistScreen(
                    job = activeJob,
                    onToggleItem = viewModel::togglePostChecklistItem,
                    onUpdateRecommendation = viewModel::updatePostChecklistRecommendation,
                    onSendForApproval = viewModel::sendPostChecklistForApproval,
                )
            }

            JobCardWorkflowScreen.SIGN_OFF_AND_BILLING -> if (activeJob != null) {
                if (inventoryViewModel != null) {
                    JobCardInventoryAndGallerySection(
                        viewModel = inventoryViewModel,
                        jobCardId = activeJob.id,
                        assetId = activeJob.assetId,
                        accessToken = accessToken,
                        deviceId = deviceId,
                        onImportApprovedParts = { parts ->
                            viewModel.importApprovedInventoryParts(parts)
                        },
                    )
                }
                SignOffAndBillingScreen(
                    job = activeJob,
                    costBreakdown = state.liveCostBreakdown,
                    clientPrivacyMode = state.clientPrivacyMode,
                    partOrderItems = state.partOrderItems,
                    deliveryTimers = state.deliveryTimers,
                    workDoneOrders = state.workDoneOrders,
                    onTogglePrivacyMode = viewModel::setClientPrivacyMode,
                    onUpdateBillingConfig = viewModel::updateBillingConfig,
                    onCaptureTechnicianSignoff = viewModel::recordTechnicianSignature,
                    onCaptureClientSignoff = viewModel::recordClientSignature,
                    onCompleteJobCard = { viewModel.completeJobCard(accessToken, deviceId, autoSync = true) },
                    onSubmitPendingClientSignOff = { viewModel.submitPendingClientSignOff(accessToken, deviceId, autoSync = true) },
                )
            }
                }
            }
        }
    }

    if (showEditProfileDialog) {
        PurveyorEditProfileDialog(
            technicianId = technicianId,
            currentDisplayName = techDisplayName,
            currentPhotoUrl = techProfilePhotoUrl,
            accessToken = accessToken,
            deviceId = deviceId,
            isUpdating = state.isUpdatingMediaProfile,
            onSaveName = { newName ->
                viewModel.updateTechnicianProfileAsync(
                    technicianId = technicianId,
                    fullName = newName,
                    localPhotoUri = null,
                    clearPhoto = false,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                )
            },
            onCapturePhoto = {
                requestCameraFor("PROFILE", technicianId.ifBlank { "user_profile" })
            },
            onPickGalleryPhoto = {
                pendingCaptureMode = "PROFILE"
                galleryPickerLauncher.launch("image/*")
            },
            onClearPhoto = {
                viewModel.updateTechnicianProfileAsync(
                    technicianId = technicianId,
                    fullName = null,
                    localPhotoUri = null,
                    clearPhoto = true,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                )
            },
            onDismiss = { showEditProfileDialog = false },
        )
    }

    if (siteImageTargetJob != null) {
        PurveyorUpdateSiteImageDialog(
            job = siteImageTargetJob,
            currentSiteImageUrl = state.resolveSiteImageUrl(siteImageTargetJob),
            accessToken = accessToken,
            deviceId = deviceId,
            isUpdating = state.isUpdatingMediaProfile,
            onCaptureSitePhoto = {
                requestCameraFor(
                    mode = "SITE",
                    assetRef = siteImageTargetJob.assetId.ifBlank { siteImageTargetJob.jobCardNo },
                )
            },
            onPickGalleryPhoto = {
                pendingCaptureMode = "SITE"
                galleryPickerLauncher.launch("image/*")
            },
            onDismiss = { siteImageTargetJobId = null },
        )
    }
}

@Composable
private fun WorkflowStepNavigator(
    currentScreen: JobCardWorkflowScreen,
    job: JobCard,
    hasPreviousStep: Boolean,
    onNavigateBack: () -> Unit,
    onBackToQueue: () -> Unit,
) {
    val stepIndex = when (currentScreen) {
        JobCardWorkflowScreen.JOBS_LIST -> 1
        JobCardWorkflowScreen.JOB_ACCEPTANCE -> 2
        JobCardWorkflowScreen.PRE_SITE_CHECKLIST -> 3
        JobCardWorkflowScreen.TRAVEL_MILESTONES -> 4
        JobCardWorkflowScreen.ACTIVE_WORK -> 5
        JobCardWorkflowScreen.POST_SITE_CHECKLIST -> 6
        JobCardWorkflowScreen.SIGN_OFF_AND_BILLING -> 7
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onNavigateBack) {
                Text(if (hasPreviousStep) "← Back" else "← Queue")
            }
            if (hasPreviousStep) {
                TextButton(onClick = onBackToQueue) {
                    Text("Queue")
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${job.jobCardNo} • Step $stepIndex/7",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Status: ${job.status.displayLabel}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// =========================================================================
// Screen 1: Assigned Jobs Queue (JobsListScreen — "My Jobs" Landing Theme)
// =========================================================================
@Composable
fun JobsListScreen(
    state: JobCardUiState,
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onSystemTypeFilterChange: (String) -> Unit,
    onSelectJob: (String) -> Unit,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    var showSearchModal by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = "My Jobs",
            fontFamily = PurveyorFontFamily,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = PurveyorBrandColors.Jet,
        )

        // 4-column interactive KPI strip (tapping any tile opens the search modal filtered to it)
        PurveyorJobsKpiRow(
            assignedCount = state.assignedCount,
            inProgressCount = state.inProgressCount,
            pendingSignOffCount = state.pendingSignOffCount,
            completedCount = state.completedCount,
            activeStatusFilter = if (showSearchModal) state.statusFilter else "ALL",
            onToggleStatusFilter = { filterKey ->
                onStatusFilterChange(filterKey)
                showSearchModal = true
            },
        )

        // Featured Next Scheduled Visit Blush Card with linked/default site photo & crimson CTA
        val nextJob = state.upcomingJob
        if (nextJob != null) {
            PurveyorNextScheduledVisitCard(
                job = nextJob,
                onOpenJob = onSelectJob,
                siteImageUrl = state.resolveSiteImageUrl(nextJob),
                accessToken = accessToken,
                deviceId = deviceId,
                onEditSiteImage = onEditSiteImage,
            )
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = PurveyorBrandColors.SurfaceTint),
                border = BorderStroke(1.dp, PurveyorBrandColors.BorderLight),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "No live Job Cards assigned yet",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Job Cards dispatched to your account from the Purveyor Dashboard appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        // Clean outlined search bar — tapping/starting to search opens the full Jobs popup module
        PurveyorJobsSearchBar(
            query = state.searchQuery,
            onQueryChange = onSearchChange,
            onActivateSearch = { showSearchModal = true },
        )
    }

    if (showSearchModal) {
        PurveyorJobsSearchModal(
            state = state,
            onSearchChange = onSearchChange,
            onStatusFilterChange = onStatusFilterChange,
            onSystemTypeFilterChange = onSystemTypeFilterChange,
            onSelectJob = onSelectJob,
            onDismiss = { showSearchModal = false },
            autoFocusSearch = true,
            accessToken = accessToken,
            deviceId = deviceId,
            onEditSiteImage = onEditSiteImage,
        )
    }
}

/**
 * Clearly separates Client, Site, and Asset so technicians never mix up similar names
 * (e.g., Highlands Dairy Ltd -> Limuru Bottling Plant -> RO-PLANT-01 vs. MILK-ATM-07).
 */
@Composable
fun ClientSiteAssetIdentityBlock(job: JobCard) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SoftCardSurface,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "CLIENT: ${job.clientName} (${job.erpnextCustomerId})",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = PurveyorBrandColors.Ink,
            )
            Text(
                "SITE: ${job.siteName} — ${job.siteLocation}",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Charcoal,
            )
            if (job.hasAsset) {
                Text(
                    "ASSET: [${job.assetId}] ${job.assetName} (${job.systemType})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
            } else {
                Text(
                    "ASSET: Standalone Job — No Asset Linked (${job.systemType})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
            }
            Text(
                "CHANNEL: ${job.channelHandle} (${if (job.channelScope == "JOB_CARD") "Standalone Job Channel" else "Asset Channel"})",
                style = MaterialTheme.typography.labelSmall,
                color = PurveyorBrandColors.CyanDark,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

// =========================================================================
// Screen 2: Job Acceptance & Asset Context (JobAcceptanceScreen)
// =========================================================================
@Composable
fun JobAcceptanceScreen(
    state: JobCardUiState,
    job: JobCard,
    showDataSheet: Boolean,
    accessToken: String? = null,
    deviceId: String? = null,
    onToggleDataSheet: (Boolean) -> Unit,
    onAcceptJob: () -> Unit,
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onSystemTypeFilterChange: (String) -> Unit,
    onSelectJob: (String) -> Unit,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    var showSearchModal by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Jobs Acceptance & Asset Context",
            fontFamily = PurveyorFontFamily,
            fontSize = 28.sp,
            lineHeight = 34.sp,
            fontWeight = FontWeight.Bold,
            color = PurveyorBrandColors.Jet,
        )

        PurveyorJobAcceptanceContextCard(
            job = job,
            siteImageUrl = state.resolveSiteImageUrl(job),
            accessToken = accessToken,
            deviceId = deviceId,
            onRequestDataSheet = { onToggleDataSheet(true) },
            onAcceptJob = onAcceptJob,
            onEditSiteImage = onEditSiteImage,
        )

        PurveyorJobsSearchBar(
            query = state.searchQuery,
            onQueryChange = onSearchChange,
            onActivateSearch = { showSearchModal = true },
        )
    }

    if (showSearchModal) {
        PurveyorJobsSearchModal(
            state = state,
            onSearchChange = onSearchChange,
            onStatusFilterChange = onStatusFilterChange,
            onSystemTypeFilterChange = onSystemTypeFilterChange,
            onSelectJob = onSelectJob,
            onDismiss = { showSearchModal = false },
            autoFocusSearch = true,
            accessToken = accessToken,
            deviceId = deviceId,
            onEditSiteImage = onEditSiteImage,
        )
    }

    if (showDataSheet) {
        val resolvedSheet = job.dataSheet ?: AssetDataSheet(
            assetId = job.assetId.ifBlank { job.jobCardNo },
            assetName = if (job.hasAsset) job.assetName else "Standalone Job (${job.systemType})",
            systemType = job.systemType,
            serialNumber = job.assetId.ifBlank { "Not linked" },
            capacitySpec = job.systemType,
            lastServiceSummary = job.previousContextNote.ifBlank { "No previous service summary recorded." },
            previousTelemetry = TelemetryReading(),
            filterUnits = emptyList(),
        )
        AssetDataSheetDialog(
            dataSheet = resolvedSheet,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { onToggleDataSheet(false) },
        )
    }
}

@Composable
private fun AssetDataSheetDialog(
    dataSheet: AssetDataSheet,
    accessToken: String? = null,
    deviceId: String? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var liveDatasheets by remember(dataSheet.assetId) { mutableStateOf(dataSheet.datasheets) }
    var loadingSheets by remember(dataSheet.assetId) { mutableStateOf(true) }
    var loadingDocId by remember(dataSheet.assetId) { mutableStateOf<String?>(null) }
    var previewTitle by remember(dataSheet.assetId) { mutableStateOf<String?>(null) }
    var previewBitmaps by remember(dataSheet.assetId) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var previewError by remember(dataSheet.assetId) { mutableStateOf<String?>(null) }

    LaunchedEffect(dataSheet.assetId, accessToken) {
        loadingSheets = true
        val fetched = withContext(Dispatchers.IO) {
            BackendMediaClient.fetchAssetDatasheets(
                assetId = dataSheet.assetId,
                accessToken = accessToken,
                deviceId = deviceId,
            )
        }
        if (fetched.isNotEmpty()) {
            liveDatasheets = fetched
        }
        loadingSheets = false
    }

    fun openDocumentFromBackend(doc: AssetDataSheetDocument) {
        loadingDocId = doc.datasheetId
        previewError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val downloaded = BackendMediaClient.fetchBinaryMedia(
                    rawUrl = doc.contentUrl,
                    accessToken = accessToken,
                    deviceId = deviceId,
                ) ?: return@withContext null
                BackendMediaClient.decodeMediaPreviewBitmaps(context, downloaded)
            }
            loadingDocId = null
            if (result != null && result.isNotEmpty()) {
                previewTitle = doc.title
                previewBitmaps = result
            } else {
                previewError = "Could not load ${doc.filename} from backend volume."
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Asset Data Sheet • ${dataSheet.assetId}") },
        text = {
            // ComponentDialog automatically provides NavigationEventDispatcherOwner;
            // close inline PDF/image preview first before dismissing the entire dialog.
            PurveyorBackHandler(isBackEnabled = previewBitmaps.isNotEmpty()) {
                previewBitmaps = emptyList()
                previewTitle = null
            }
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${dataSheet.assetName} (${dataSheet.systemType})", fontWeight = FontWeight.Bold)
                Text("Serial: ${dataSheet.serialNumber}", style = MaterialTheme.typography.bodySmall)
                Text("Specs: ${dataSheet.capacitySpec}", style = MaterialTheme.typography.bodySmall)
                Text("Last Service: ${dataSheet.lastServiceSummary}", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text("Previous Telemetry:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Text(
                    "Pressure: ${dataSheet.previousTelemetry.pressureBar ?: "-"} bar | " +
                        "Flow: ${dataSheet.previousTelemetry.flowLph ?: "-"} LPH | " +
                        "TDS: ${dataSheet.previousTelemetry.tdsPpm ?: "-"} ppm",
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                Text("Filter / Media Units:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                dataSheet.filterUnits.forEach { u ->
                    Text(
                        "• ${u.unitName} (${u.mediaType}): ${u.cyclesSinceReset}/${u.serviceIntervalDays} days",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider()
                Text(
                    "Uploaded Data Sheets (Backend Volume):",
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelMedium,
                )
                if (loadingSheets) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.height(16.dp))
                        Text("Fetching data sheets from backend...", style = MaterialTheme.typography.bodySmall)
                    }
                } else if (liveDatasheets.isEmpty()) {
                    Text(
                        dataSheet.specSheetUrl?.let { "Linked Spec: $it" }
                            ?: "No uploaded PDF/image data sheets on server for this asset yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    liveDatasheets.forEach { doc ->
                        OutlinedButton(
                            onClick = { openDocumentFromBackend(doc) },
                            enabled = loadingDocId == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val sizeKb = maxOf(1, doc.fileSizeBytes / 1024)
                            val label = if (loadingDocId == doc.datasheetId) {
                                "Loading ${doc.filename}..."
                            } else {
                                "View ${doc.title} ($sizeKb KB)"
                            }
                            Text(label)
                        }
                    }
                }
                previewError?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (previewBitmaps.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "Preview: ${previewTitle.orEmpty()} (${previewBitmaps.size} page(s))",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    previewBitmaps.forEachIndexed { idx, bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Data sheet page ${idx + 1}",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 380.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        },
    )
}

// =========================================================================
// Screen 3: Travel to Site Milestones (TravelMilestonesScreen)
// =========================================================================
@Composable
fun TravelMilestonesScreen(
    job: JobCard,
    onLogMilestone: (TravelMilestoneType, String, Double, String, String?) -> Unit,
    onProceedToPreChecklist: () -> Unit,
) {
    var waypointLabel by remember { mutableStateOf("") }
    var costInput by remember { mutableStateOf("") }
    var receiptNote by remember { mutableStateOf("") }
    var attachPhoto by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Travel to Site Milestones", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Estimated Arrival Time (ETA): ${job.etaLabel} • Site: ${job.siteName}", style = MaterialTheme.typography.bodyMedium)
            ClientSiteAssetIdentityBlock(job)

            OutlinedTextField(
                value = waypointLabel,
                onValueChange = { waypointLabel = it },
                label = { Text("Place / Waypoint / Rest Note") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = costInput,
                    onValueChange = { costInput = it },
                    label = { Text("Transport Cost") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = receiptNote,
                    onValueChange = { receiptNote = it },
                    label = { Text("Receipt / Fuel Ref") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = attachPhoto, onCheckedChange = { attachPhoto = it })
                Text("Attach transport receipt photo (captured locally)", style = MaterialTheme.typography.bodySmall)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        onLogMilestone(
                            TravelMilestoneType.DEPARTED,
                            waypointLabel.ifBlank { "Departed Depot" },
                            costInput.toDoubleOrNull() ?: 0.0,
                            receiptNote,
                            if (attachPhoto) "content://purveyor/receipts/dep_${job.id}.jpg" else null,
                        )
                        waypointLabel = ""
                        costInput = ""
                        receiptNote = ""
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Departed") }

                OutlinedButton(
                    onClick = {
                        onLogMilestone(
                            TravelMilestoneType.WAYPOINT,
                            waypointLabel.ifBlank { "Transit Waypoint" },
                            costInput.toDoubleOrNull() ?: 0.0,
                            receiptNote,
                            if (attachPhoto) "content://purveyor/receipts/wp_${job.id}.jpg" else null,
                        )
                        waypointLabel = ""
                        costInput = ""
                        receiptNote = ""
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Waypoint") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        onLogMilestone(
                            TravelMilestoneType.REST_REQUEST,
                            waypointLabel.ifBlank { "Safety Rest Stop" },
                            0.0,
                            receiptNote,
                            null,
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Rest Request") }

                Button(
                    onClick = {
                        onLogMilestone(
                            TravelMilestoneType.SITE_ARRIVAL,
                            "Arrived at ${job.siteName}",
                            costInput.toDoubleOrNull() ?: 0.0,
                            receiptNote,
                            if (attachPhoto) "content://purveyor/receipts/arr_${job.id}.jpg" else null,
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Site Arrival →") }
            }

            if (job.travelMilestones.isNotEmpty()) {
                HorizontalDivider()
                Text("Logged Milestones (${job.travelMilestones.size})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                job.travelMilestones.forEach { m ->
                    Text(
                        text = "• [${m.type.label}] ${m.label} (${String.format(Locale.US, "%.4f, %.4f", m.lat, m.lng)} ±${m.accuracyMeters.toInt()}m)" +
                            if (m.transportCost > 0) " • Cost: KES ${String.format(Locale.US, "%,.2f", m.transportCost)}" else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            OutlinedButton(
                onClick = onProceedToPreChecklist,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Start On-Site Work →")
            }
        }
    }
}

// =========================================================================
// Screen 3: Pre-Site Safety & Readiness Checklist (PreSiteChecklistScreen)
// =========================================================================
@Composable
fun PreSiteChecklistScreen(
    job: JobCard,
    onToggleItem: (String, Boolean, String?) -> Unit,
    onUpdateRecommendation: (String) -> Unit = {},
    onApprove: () -> Unit,
) {
    val allRequiredChecked = JobCardStateMachine.canApprovePreChecklist(job.preChecklist)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = PurveyorBrandColors.Cyan,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Pre-Site Safety & Readiness Checklist",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                Text(
                    text = "System-aware checks for ${job.systemType} (${job.assetId.ifBlank { job.jobCardNo }})",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = Color.White.copy(alpha = 0.85f),
            )

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                job.preChecklist.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Checkbox) {
                                onToggleItem(item.id, !item.checked, null)
                            }
                            .padding(vertical = 2.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (item.checked) Color.White else Color.Transparent)
                                .border(2.dp, Color.White, RoundedCornerShape(4.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (item.checked) {
                                Icon(
                                    imageVector = PurveyorNavIcons.CheckMark,
                                    contentDescription = "Checked",
                                    tint = PurveyorBrandColors.CyanDark,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            Text(
                                text = item.label,
                                fontFamily = PurveyorFontFamily,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = PurveyorBrandColors.Ink,
                            )
                            Text(
                                text = "${item.category}${if (item.required) " • Required" else ""}",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = job.preChecklistRecommendation,
                onValueChange = onUpdateRecommendation,
                placeholder = {
                    Text(
                        text = "Recommendations - from calling the client ....",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.5.sp,
                        color = Color(0xFF9CA3AF),
                    )
                },
                minLines = 3,
                maxLines = 5,
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color.White,
                    focusedBorderColor = Color.White,
                    unfocusedBorderColor = Color.White,
                    focusedTextColor = PurveyorBrandColors.Ink,
                    unfocusedTextColor = PurveyorBrandColors.Ink,
                    cursorColor = PurveyorBrandColors.CyanDark,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 84.dp),
            )

            Button(
                onClick = onApprove,
                enabled = allRequiredChecked,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PurveyorBrandColors.Crimson,
                    contentColor = Color.White,
                    disabledContainerColor = Color.White,
                    disabledContentColor = PurveyorBrandColors.Crimson,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = when {
                        !allRequiredChecked -> "Complete All Required Checks to Start Work"
                        job.preChecklistApproved -> "Proceed to Departure & Arrival Timer →"
                        else -> "Confirm Pre-Site Checklist & Start Travel →"
                    },
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

// =========================================================================
// Screen 5: Live Active/Break Timer, Telemetry, Work Done & Parts (ActiveWorkScreen)
// =========================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveWorkScreen(
    job: JobCard,
    state: JobCardUiState,
    onStartOrResume: () -> Unit,
    onBreak: () -> Unit,
    onAdjustTime: (Int, String) -> Unit,
    onUpdateBeforeTelemetry: (TelemetryReading) -> Unit,
    onUpdateAfterTelemetry: (TelemetryReading) -> Unit,
    onRequestAdditionalWorkOrder: (String, String, String, Double, String?, String?, String?, String?, String?) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    onCompleteWorkDoneWithPhoto: (String, String, String) -> Unit = { _, _, _ -> },
    onAddPart: (String, String, Double, String, Double, CoverageReason, String?) -> Unit,
    onRemovePart: (String) -> Unit,
    onSubmitWork: () -> Unit,
) {
    val snap = state.liveTimerSnapshot
    val phase = snap?.phase ?: JobTimerPhase.IDLE
    var showAdjustDialog by remember { mutableStateOf(false) }

    // Telemetry form state
    var beforePressure by remember(job.id) { mutableStateOf(job.beforeTelemetry.pressureBar?.toString().orEmpty()) }
    var beforeFlow by remember(job.id) { mutableStateOf(job.beforeTelemetry.flowLph?.toString().orEmpty()) }
    var beforeTds by remember(job.id) { mutableStateOf(job.beforeTelemetry.tdsPpm?.toString().orEmpty()) }
    var afterPressure by remember(job.id) { mutableStateOf(job.afterTelemetry.pressureBar?.toString().orEmpty()) }
    var afterFlow by remember(job.id) { mutableStateOf(job.afterTelemetry.flowLph?.toString().orEmpty()) }
    var afterTds by remember(job.id) { mutableStateOf(job.afterTelemetry.tdsPpm?.toString().orEmpty()) }

    // Parts builder state (pricing is set exclusively on Dashboard/ERPNext)
    var partCode by remember { mutableStateOf("PART-SED-5M") }
    var partName by remember { mutableStateOf("5-Micron Sediment Filter") }
    var partQty by remember { mutableStateOf("1") }
    var partCoverage by remember { mutableStateOf(CoverageReason.BILLABLE) }
    var selectedFilterResetId by remember { mutableStateOf(job.dataSheet?.filterUnits?.firstOrNull()?.unitId.orEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Live Monotonic Active vs. Break Timer Card (Teal Hero + Dark Telemetry Strip)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Live Monotonic On-Site Timer (${phase.name})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF0E141B),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Active: ${formatDurationHms(snap?.activeDurationMs ?: 0L)}   |   Break: ${formatDurationHms(snap?.breakDurationMs ?: 0L)}",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        state.liveAdjustmentReason?.let { note ->
                            Text(
                                "Audit Note: $note",
                                style = MaterialTheme.typography.bodySmall,
                                color = PurveyorBrandColors.Cyan,
                            )
                        }
                    }
                }
                val gateUnlocked = state.startWorkGate.workStartUnlocked || job.status == JobCardStatus.IN_PROGRESS
                if (!gateUnlocked) {
                    StartWorkGateBanner(gate = state.startWorkGate)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onStartOrResume,
                        enabled = phase != JobTimerPhase.ACTIVE && gateUnlocked,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Emerald,
                            contentColor = Color.White,
                            disabledContainerColor = Color.White.copy(alpha = 0.25f),
                            disabledContentColor = Color.White.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier.weight(1f),
                    ) { Text(if (phase == JobTimerPhase.BREAK) "Resume" else "Start", fontWeight = FontWeight.Bold) }

                    OutlinedButton(
                        onClick = onBreak,
                        enabled = phase == JobTimerPhase.ACTIVE,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f)),
                        modifier = Modifier.weight(1f),
                    ) { Text("Break", color = Color.White) }

                    OutlinedButton(
                        onClick = { showAdjustDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f)),
                        modifier = Modifier.weight(1f),
                    ) { Text("Adjust", color = Color.White) }
                }
            }
        }

        // 2. Before vs. After Telemetry Readings
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Before vs. After Water / System Telemetry",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                val decimalOpts = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = beforePressure, onValueChange = { beforePressure = it }, label = { Text("Before Bar") }, singleLine = true, keyboardOptions = decimalOpts, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = beforeFlow, onValueChange = { beforeFlow = it }, label = { Text("Before LPH") }, singleLine = true, keyboardOptions = decimalOpts, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = beforeTds, onValueChange = { beforeTds = it }, label = { Text("Before TDS") }, singleLine = true, keyboardOptions = decimalOpts, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = afterPressure, onValueChange = { afterPressure = it }, label = { Text("After Bar") }, singleLine = true, keyboardOptions = decimalOpts, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = afterFlow, onValueChange = { afterFlow = it }, label = { Text("After LPH") }, singleLine = true, keyboardOptions = decimalOpts, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = afterTds, onValueChange = { afterTds = it }, label = { Text("After TDS") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), modifier = Modifier.weight(1f))
                }
                OutlinedButton(
                    onClick = {
                        onUpdateBeforeTelemetry(
                            TelemetryReading(
                                pressureBar = beforePressure.toDoubleOrNull(),
                                flowLph = beforeFlow.toDoubleOrNull(),
                                tdsPpm = beforeTds.toDoubleOrNull(),
                                photoUri = "content://purveyor/work/before_${job.id}.jpg",
                            ),
                        )
                        onUpdateAfterTelemetry(
                            TelemetryReading(
                                pressureBar = afterPressure.toDoubleOrNull(),
                                flowLph = afterFlow.toDoubleOrNull(),
                                tdsPpm = afterTds.toDoubleOrNull(),
                                photoUri = "content://purveyor/work/after_${job.id}.jpg",
                            ),
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save Before/After Readings & Photos", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold) }
            }
        }

        // 3. Locked Pre-Departure Work Done, Additional Orders & Photo-Gated Completion
        WorkDoneOrdersSection(
            job = job,
            preDepartureLocked = state.preDepartureWorkDoneLocked,
            workDoneOrders = state.workDoneOrders,
            allowPhotoCompletion = true,
            onRequestAdditionalWorkOrder = onRequestAdditionalWorkOrder,
            onCompleteWorkDoneWithPhoto = onCompleteWorkDoneWithPhoto,
        )

        // 4. Filter / Media & Spare Parts Replaced (Asset BOM Quick-Pick + ERPNext Stock Issue + Filter Reset)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Replaced Parts & Filter Media (${job.partsUsed.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                if (job.assetBomComponents.isNotEmpty()) {
                    Text(
                        "Tap an assigned Asset BOM component (${job.assetId}):",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.EmeraldDark,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        job.assetBomComponents.forEach { comp ->
                            FilterChip(
                                selected = partCode.equals(comp.erpnextItemCode, ignoreCase = true),
                                onClick = {
                                    partCode = comp.erpnextItemCode
                                    partName = comp.itemName
                                    if (!comp.spawnedFilterUnitId.isNullOrBlank()) {
                                        selectedFilterResetId = comp.spawnedFilterUnitId
                                    }
                                },
                                label = {
                                    Text(
                                        "${comp.itemName} (BOM: ${if (comp.qty % 1.0 == 0.0) comp.qty.toInt() else comp.qty})",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = partCode, onValueChange = { partCode = it }, label = { Text("ERP Item Code") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.weight(1f))
                    OutlinedTextField(value = partName, onValueChange = { partName = it }, label = { Text("Part Name") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.weight(1f))
                }
                OutlinedTextField(
                    value = partQty,
                    onValueChange = { partQty = it },
                    label = { Text("Qty") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                val filterUnits = job.dataSheet?.filterUnits.orEmpty()
                if (filterUnits.isNotEmpty()) {
                    Text("Reset Filter Unit Counter on Sync:", style = MaterialTheme.typography.labelSmall, color = PurveyorBrandColors.Muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = selectedFilterResetId.isEmpty(),
                            onClick = { selectedFilterResetId = "" },
                            label = { Text("None") },
                        )
                        filterUnits.forEach { fu ->
                            FilterChip(
                                selected = selectedFilterResetId == fu.unitId,
                                onClick = { selectedFilterResetId = fu.unitId },
                                label = { Text(fu.unitId) },
                            )
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CoverageReason.entries.forEach { reason ->
                        FilterChip(
                            selected = partCoverage == reason,
                            onClick = { partCoverage = reason },
                            label = { Text(reason.wireName) },
                        )
                    }
                }
                Button(
                    onClick = {
                        onAddPart(
                            partCode,
                            partName,
                            partQty.toDoubleOrNull() ?: 1.0,
                            "Nos",
                            0.0,
                            partCoverage,
                            selectedFilterResetId.ifBlank { null },
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Cyan,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Add Replaced Part / Filter", fontWeight = FontWeight.SemiBold) }

                job.partsUsed.forEach { p ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.SoftCardSurface,
                        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${p.itemName} (${p.erpnextItemCode}) × ${p.qty}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PurveyorBrandColors.Ink,
                                )
                                Text(
                                    "${p.coverageReason.wireName} • ${p.uom}" +
                                        (p.resetsFilterUnitId?.let { " • Resets $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PurveyorBrandColors.Muted,
                                )
                            }
                            TextButton(onClick = { onRemovePart(p.erpnextItemCode) }) {
                                Text("Remove", color = PurveyorBrandColors.Crimson)
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = onSubmitWork,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = PurveyorBrandColors.Emerald,
                contentColor = Color.White,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Submit Timer & Work → Post-Site Checklist", fontWeight = FontWeight.Bold)
        }
    }

    if (showAdjustDialog) {
        AdjustTimeAuditDialog(
            onDismiss = { showAdjustDialog = false },
            onConfirm = { deltaMins, reason ->
                onAdjustTime(deltaMins, reason)
                showAdjustDialog = false
            },
        )
    }
}

@Composable
private fun AdjustTimeAuditDialog(
    onDismiss: () -> Unit,
    onConfirm: (Int, String) -> Unit,
) {
    var deltaInput by remember { mutableStateOf("15") }
    var reasonInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Adjust / Note Active Time") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Manual adjustments are permanently recorded in the Purveyor time audit log.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = deltaInput,
                    onValueChange = { deltaInput = it },
                    label = { Text("Delta Minutes (e.g., 15 or -10)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                )
                OutlinedTextField(
                    value = reasonInput,
                    onValueChange = { reasonInput = it },
                    label = { Text("Required Audit Reason Note") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(deltaInput.toIntOrNull() ?: 0, reasonInput) },
                enabled = reasonInput.isNotBlank(),
            ) { Text("Apply Audited Adjustment") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

// =========================================================================
// Screen 6: Post-Site Checklist (PostSiteChecklistScreen)
// =========================================================================
@Composable
fun PostSiteChecklistScreen(
    job: JobCard,
    onToggleItem: (String, Boolean, String?) -> Unit,
    onUpdateRecommendation: (String) -> Unit = {},
    onSendForApproval: () -> Unit,
) {
    val allRequiredChecked = JobCardStateMachine.canApprovePostChecklist(job.postChecklist)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Post-Site Verification & Handover",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = PurveyorBrandColors.Ink,
            )
            Text(
                "Verify leaks, pressure, control panel & cleanup before sending for approval.",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Muted,
            )
            HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
            job.postChecklist.forEach { item ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (item.checked) PurveyorBrandColors.MintCard else PurveyorBrandColors.SoftCardSurface,
                    border = BorderStroke(
                        1.dp,
                        if (item.checked) PurveyorBrandColors.Emerald.copy(alpha = 0.55f) else PurveyorBrandColors.NeutralBorder,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = item.checked,
                            onCheckedChange = { onToggleItem(item.id, it, null) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.bodyMedium, color = PurveyorBrandColors.Ink)
                            Text(item.category, style = MaterialTheme.typography.labelSmall, color = PurveyorBrandColors.Muted)
                        }
                    }
                }
            }
            HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Recommendation",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = PurveyorBrandColors.Ink,
                )
                AssistChip(
                    onClick = {},
                    enabled = false,
                    label = { Text("Optional", style = MaterialTheme.typography.labelSmall) },
                )
            }
            OutlinedTextField(
                value = job.postChecklistRecommendation,
                onValueChange = onUpdateRecommendation,
                label = { Text("Post-site recommendation (optional)") },
                placeholder = {
                    Text("e.g., Follow-up membrane replacement, operator training, or next service recommendations...")
                },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onSendForApproval,
                enabled = allRequiredChecked,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PurveyorBrandColors.Emerald,
                    contentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Send for Approval → Billing & Dual Sign-Off", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 860)
@Composable
private fun PreSiteChecklistStep3Preview() {
    val sampleJob = JobCard(
        id = "jc-preview-1",
        jobCardNo = "JC-20261217-101",
        assetId = "RO-LIMURU-03",
        assetName = "Commercial RO Bottling Plant 1000 LPH",
        clientName = "Highlands Dairy Ltd",
        erpnextCustomerId = "CUST-HIGHLANDS",
        siteName = "Limuru Bottling Plant",
        siteLocation = "Limuru Industrial Park, Gate B",
        systemType = "RO Plant",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.NORMAL,
        status = JobCardStatus.ACCEPTED,
        scheduledTimeLabel = "2026-12-17T09:00:00+03:00",
        idempotencyKey = "preview-jc-1",
        workDoneItems = listOf(
            WorkDoneItem(
                id = "wd-1",
                description = "Replacement of membranes",
                category = "Preventive",
                serviceItemCode = "SRV-MEMB-REPL",
                qty = 1.0,
                coverageReason = CoverageReason.BILLABLE,
            ),
            WorkDoneItem(
                id = "wd-2",
                description = "Replacement of filter cartridge",
                category = "Preventive",
                serviceItemCode = "SRV-FILT-REPL",
                qty = 1.0,
                coverageReason = CoverageReason.BILLABLE,
            ),
        ),
    )
    PurveyorTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PurveyorBrandColors.Canvas),
        ) {
            PurveyorJobStepHeaderBar(
                jobCardNo = sampleJob.jobCardNo,
                stepIndex = 3,
                isOnline = true,
                technicianLabel = "tech-k-wasonga-1176",
                statusLabel = "Pre-Site Checklist",
                unreadNotificationCount = 3,
                onOpenNotifications = {},
                onNavigateBack = {},
                onBackToQueue = {},
                onSignOut = {},
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PreSiteChecklistScreen(
                    job = sampleJob,
                    onToggleItem = { _, _, _ -> },
                    onUpdateRecommendation = {},
                    onApprove = {},
                )
                WorkDoneOrdersSection(
                    job = sampleJob,
                    preDepartureLocked = false,
                    workDoneOrders = emptyList(),
                    allowPhotoCompletion = false,
                    showAdditionalFirst = true,
                    onRequestAdditionalWorkOrder = { _, _, _, _, _, _, _, _, _ -> },
                    onCompleteWorkDoneWithPhoto = { _, _, _ -> },
                )
                PartOrderAndDeliverySection(
                    jobCardId = sampleJob.id,
                    preDepartureLocked = false,
                    partOrderItems = emptyList(),
                    deliveryTimers = emptyList(),
                    liveDeliveryElapsedByTimerId = emptyMap(),
                    allowBaselineStaging = true,
                    showAdditionalRequestsAndTimers = false,
                )
            }
        }
    }
}

