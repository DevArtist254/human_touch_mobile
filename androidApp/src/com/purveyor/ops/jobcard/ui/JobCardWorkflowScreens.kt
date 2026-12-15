package com.purveyor.ops.jobcard.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.purveyor.ops.jobcard.domain.AssetDataSheet
import com.purveyor.ops.jobcard.domain.AssetDataSheetDocument
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStateMachine
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.formatDurationHms
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.inventory.ui.JobCardInventoryAndGallerySection
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.time.JobTimerPhase
import com.purveyor.ops.ui.PredictiveBackContainer
import com.purveyor.ops.ui.PurveyorBackHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header strip with Technician & Device identity + Sync badge
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Technician: $technicianId",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = onSignOut) {
                        Text("Sign Out")
                    }
                }
                Text(
                    text = "Device: $deviceId • ${if (state.totalPendingSyncCount == 0) "Online · Synced" else "Pending Sync: ${state.totalPendingSyncCount}"} • Live Seq: #${state.lastRealtimeSeq}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.totalPendingSyncCount > 0) {
                        OutlinedButton(
                            onClick = { viewModel.flushOfflineQueueAsync(accessToken, deviceId) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Sync ${state.totalPendingSyncCount} Pending")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.syncFromBackendAsync(
                                baseUrl = com.purveyor.ops.network.PurveyorApiConfig.DEFAULT_BASE_URL,
                                accessToken = accessToken,
                                deviceId = deviceId,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Pull Live Updates")
                    }
                }
            }
        }

        state.errorMessage?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        state.bannerMessage?.let { msg ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        val activeJob = state.activeJob
        PredictiveBackContainer(
            isBackEnabled = state.canNavigateBack,
            onBackCompleted = { viewModel.navigateBack() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.currentScreen != JobCardWorkflowScreen.JOBS_LIST && activeJob != null) {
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
                onSearchChange = viewModel::updateSearchQuery,
                onStatusFilterChange = viewModel::updateStatusFilter,
                onSystemTypeFilterChange = viewModel::updateSystemTypeFilter,
                onSelectJob = viewModel::openJob,
            )

            JobCardWorkflowScreen.JOB_ACCEPTANCE -> if (activeJob != null) {
                JobAcceptanceScreen(
                    job = activeJob,
                    showDataSheet = state.showDataSheet,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    onToggleDataSheet = viewModel::toggleDataSheet,
                    onAcceptJob = { viewModel.acceptJob(technicianId, deviceId) },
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
                    onProceedToPreChecklist = viewModel::proceedToPreChecklist,
                )
            }

            JobCardWorkflowScreen.PRE_SITE_CHECKLIST -> if (activeJob != null) {
                PartOrderAndDeliverySection(
                    jobCardId = activeJob.id,
                    preDepartureLocked = state.preDeparturePartsLocked,
                    partOrderItems = state.partOrderItems,
                    deliveryTimers = state.deliveryTimers,
                    liveDeliveryElapsedByTimerId = state.liveDeliveryElapsedByTimerId,
                    allowBaselineStaging = true,
                    showAdditionalRequestsAndTimers = false,
                    defaultReceiverName = technicianId,
                    onStageBaselinePart = { code, name, qty, uom, erp, dash, cov ->
                        viewModel.stageBaselinePart(
                            erpnextItemCode = code,
                            itemName = name,
                            qty = qty,
                            uom = uom,
                            erpUnitPrice = erp,
                            dashboardUnitPrice = dash,
                            coverageType = cov,
                        )
                    },
                    onDeleteDraftPart = { lineId -> viewModel.deletePartOrderItem(lineId) },
                )
                WorkDoneOrdersSection(
                    job = activeJob,
                    preDepartureLocked = state.preDepartureWorkDoneLocked,
                    workDoneOrders = state.workDoneOrders,
                    allowPhotoCompletion = false,
                    onRequestAdditionalWorkOrder = { title, desc, cat, qty, photoId, photoUri ->
                        viewModel.requestAdditionalWorkOrder(
                            title = title,
                            description = desc,
                            category = cat,
                            qty = qty,
                            requestEvidencePhotoId = photoId,
                            requestEvidencePhotoUri = photoUri,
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
                PreSiteChecklistScreen(
                    job = activeJob,
                    gate = state.startWorkGate,
                    onToggleItem = viewModel::togglePreChecklistItem,
                    onApprove = {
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
                    onRequestAdditionalPart = { code, name, qty, uom, erp, dash, cov, photoRef ->
                        viewModel.requestAdditionalPart(
                            erpnextItemCode = code,
                            itemName = name,
                            qty = qty,
                            uom = uom,
                            erpUnitPrice = erp,
                            dashboardUnitPrice = dash,
                            coverageType = cov,
                            photoAttachmentId = photoRef,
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
                    onRequestAdditionalWorkOrder = { title, desc, cat, qty, photoId, photoUri ->
                        viewModel.requestAdditionalWorkOrder(
                            title = title,
                            description = desc,
                            category = cat,
                            qty = qty,
                            requestEvidencePhotoId = photoId,
                            requestEvidencePhotoUri = photoUri,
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
        JobCardWorkflowScreen.TRAVEL_MILESTONES -> 3
        JobCardWorkflowScreen.PRE_SITE_CHECKLIST -> 4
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
// Screen 1: Assigned Jobs Queue (JobsListScreen)
// =========================================================================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JobsListScreen(
    state: JobCardUiState,
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onSystemTypeFilterChange: (String) -> Unit,
    onSelectJob: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Jobs Assigned To Me",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )

        // Summary KPI row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SummaryMetricTile("Assigned", state.assignedCount.toString(), Modifier.weight(1f))
            SummaryMetricTile("In Progress", state.inProgressCount.toString(), Modifier.weight(1f))
            SummaryMetricTile("Pending Sign", state.pendingSignOffCount.toString(), Modifier.weight(1f))
            SummaryMetricTile("Done", state.completedCount.toString(), Modifier.weight(1f))
        }

        // Upcoming schedule highlight
        state.upcomingJob?.let { next ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "NEXT SCHEDULED VISIT",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${next.scheduledTimeLabel} • ${next.jobType.wireName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    ClientSiteAssetIdentityBlock(job = next)
                    Button(
                        onClick = { onSelectJob(next.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open ${next.jobCardNo} (${next.status.displayLabel})")
                    }
                }
            }
        }

        // Search + Status & System Type filters
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            label = { Text("Search Client, Site, Asset ID, or Job #") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to "All", "ASSIGNED" to "Assigned", "ACTIVE" to "Active", "PENDING_SIGN_OFF" to "Pending Sign-Off", "COMPLETED" to "Completed").forEach { (key, label) ->
                FilterChip(
                    selected = state.statusFilter == key,
                    onClick = { onStatusFilterChange(key) },
                    label = { Text(label) },
                )
            }
        }

        val dynamicSystemFilters = buildList {
            add("ALL" to "All Systems")
            state.allJobs
                .map { it.systemType.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
                .sorted()
                .forEach { type -> add(type to type) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            dynamicSystemFilters.forEach { (key, label) ->
                FilterChip(
                    selected = state.systemTypeFilter.equals(key, ignoreCase = true),
                    onClick = { onSystemTypeFilterChange(key) },
                    label = { Text(label) },
                )
            }
        }

        if (state.filteredJobs.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (state.allJobs.isEmpty()) {
                            "No live Job Cards assigned yet"
                        } else {
                            "No Job Cards match your current filters"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (state.allJobs.isEmpty()) {
                            "Job Cards dispatched to your account from the Purveyor Dashboard appear here automatically."
                        } else {
                            "Clear your search or status filter to view your assigned Job Cards."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        state.filteredJobs.forEach { job ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(job.jobCardNo, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${job.urgency.wireName} • ${job.status.displayLabel}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    ClientSiteAssetIdentityBlock(job = job)
                    if (job.assignedTechnicians.isNotEmpty()) {
                        val assignedNames = job.assignedTechnicians.joinToString(", ") { state.technicianDisplayName(it) }
                        Text(
                            text = "Assigned: $assignedNames",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(
                        text = "${job.jobType.wireName} • ${job.scheduledTimeLabel}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = { onSelectJob(job.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (job.status.wireName == "Assigned") "Review & Accept Job" else "Continue Workflow")
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/**
 * Clearly separates Client, Site, and Asset so technicians never mix up similar names
 * (e.g., Highlands Dairy Ltd -> Limuru Bottling Plant -> RO-PLANT-01 vs. MILK-ATM-07).
 */
@Composable
fun ClientSiteAssetIdentityBlock(job: JobCard) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("CLIENT: ${job.clientName} (${job.erpnextCustomerId})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            Text("SITE: ${job.siteName} — ${job.siteLocation}", style = MaterialTheme.typography.bodySmall)
            if (job.hasAsset) {
                Text("ASSET: [${job.assetId}] ${job.assetName} (${job.systemType})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            } else {
                Text("ASSET: Standalone Job — No Asset Linked (${job.systemType})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
            Text(
                "CHANNEL: ${job.channelHandle} (${if (job.channelScope == "JOB_CARD") "Standalone Job Channel" else "Asset Channel"})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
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
    job: JobCard,
    showDataSheet: Boolean,
    accessToken: String? = null,
    deviceId: String? = null,
    onToggleDataSheet: (Boolean) -> Unit,
    onAcceptJob: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Job Acceptance & Asset Context", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(job.assetPhotoLabel, style = MaterialTheme.typography.labelSmall)
                    Text("${job.assetName} (${job.assetId})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Job Type: ${job.jobType.wireName} • Urgency: ${job.urgency.wireName}", style = MaterialTheme.typography.bodySmall)
                }
            }
            ClientSiteAssetIdentityBlock(job)
            Text("Previous Work & Service Context:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(job.previousContextNote.ifBlank { "No prior fault remarks." }, style = MaterialTheme.typography.bodyMedium)

            OutlinedButton(
                onClick = { onToggleDataSheet(true) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Request Data Sheet (Specs, Telemetry & Volume PDFs)")
            }

            Button(
                onClick = onAcceptJob,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Accept & Start Job (Stamp Server Time + GPS)")
            }
        }
    }

    if (showDataSheet && job.dataSheet != null) {
        AssetDataSheetDialog(
            dataSheet = job.dataSheet,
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

    Card(modifier = Modifier.fillMaxWidth()) {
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
                Text("Proceed to Pre-Site Checklist")
            }
        }
    }
}

// =========================================================================
// Screen 4: Pre-Site Checklist (PreSiteChecklistScreen)
// =========================================================================
@Composable
fun PreSiteChecklistScreen(
    job: JobCard,
    gate: com.purveyor.ops.jobcard.domain.StartWorkGateStatus = com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator.evaluateStartWorkGate(
        session = job.travelSession,
        siteGeofenceRadiusM = job.geofenceRadiusM,
    ),
    onToggleItem: (String, Boolean, String?) -> Unit,
    onApprove: () -> Unit,
) {
    val allRequiredChecked = JobCardStateMachine.canApprovePreChecklist(job.preChecklist)
    val canStartWork = allRequiredChecked && gate.workStartUnlocked
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StartWorkGateBanner(gate = gate)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pre-Site Safety & Readiness Checklist", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("System-aware checks for ${job.systemType} (${job.assetId.ifBlank { job.jobCardNo }})", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                job.preChecklist.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = item.checked,
                            onCheckedChange = { onToggleItem(item.id, it, null) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${item.category}${if (item.required) " • Required" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onApprove,
                    enabled = canStartWork,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            !gate.workStartUnlocked -> "Start Work Locked — Sync Site Location First"
                            !allRequiredChecked -> "Complete All Required Checks to Start Work"
                            else -> "Approve Pre-Site Checklist & Start Work"
                        },
                    )
                }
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
    onRequestAdditionalWorkOrder: (String, String, String, Double, String?, String?) -> Unit = { _, _, _, _, _, _ -> },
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
        // 1. Live Monotonic Active vs. Break Timer Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Live Monotonic On-Site Timer (${phase.name})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "Active: ${formatDurationHms(snap?.activeDurationMs ?: 0L)}   |   Break: ${formatDurationHms(snap?.breakDurationMs ?: 0L)}",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                state.liveAdjustmentReason?.let { note ->
                    Text("Audit Note: $note", style = MaterialTheme.typography.bodySmall)
                }
                val gateUnlocked = state.startWorkGate.workStartUnlocked || job.status == JobCardStatus.IN_PROGRESS
                if (!gateUnlocked) {
                    StartWorkGateBanner(gate = state.startWorkGate)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onStartOrResume,
                        enabled = phase != JobTimerPhase.ACTIVE && gateUnlocked,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (phase == JobTimerPhase.BREAK) "Resume" else "Start") }

                    OutlinedButton(
                        onClick = onBreak,
                        enabled = phase == JobTimerPhase.ACTIVE,
                        modifier = Modifier.weight(1f),
                    ) { Text("Break") }

                    OutlinedButton(
                        onClick = { showAdjustDialog = true },
                        modifier = Modifier.weight(1f),
                    ) { Text("Adjust") }
                }
            }
        }

        // 2. Before vs. After Telemetry Readings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Before vs. After Water / System Telemetry", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save Before/After Readings & Photos") }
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

        // 4. Filter / Media & Spare Parts Replaced (ERPNext Stock Issue + Filter Reset)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Replaced Parts & Filter Media (${job.partsUsed.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                    Text("Reset Filter Unit Counter on Sync:", style = MaterialTheme.typography.labelSmall)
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
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Add Replaced Part / Filter") }

                job.partsUsed.forEach { p ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${p.itemName} (${p.erpnextItemCode}) × ${p.qty}", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${p.coverageReason.wireName} • ${p.uom}" +
                                    (p.resetsFilterUnitId?.let { " • Resets $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { onRemovePart(p.erpnextItemCode) }) { Text("Remove") }
                    }
                }
            }
        }

        Button(
            onClick = onSubmitWork,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Submit Timer & Work → Post-Site Checklist")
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
    onSendForApproval: () -> Unit,
) {
    val allRequiredChecked = JobCardStateMachine.canApprovePostChecklist(job.postChecklist)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Post-Site Verification & Handover", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Verify leaks, pressure, control panel & cleanup before sending for approval.", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            job.postChecklist.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = item.checked,
                        onCheckedChange = { onToggleItem(item.id, it, null) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.label, style = MaterialTheme.typography.bodyMedium)
                        Text(item.category, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onSendForApproval,
                enabled = allRequiredChecked,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Send for Approval → Billing & Dual Sign-Off")
            }
        }
    }
}
