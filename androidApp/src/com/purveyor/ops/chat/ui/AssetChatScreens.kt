package com.purveyor.ops.chat.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.inventory.domain.AttachmentUploadStatus
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.JobAttachment
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.inventory.ui.JobPhotoAttachmentSheet
import com.purveyor.ops.inventory.ui.RequestInventorySheet
import com.purveyor.ops.inventory.ui.ZoomableImageViewerDialog
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.ui.PredictiveBackContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val TechBlue = Color(0xFF1565C0)
private val TechBlueBg = Color(0xFFE3F2FD)
private val OperatorGreen = Color(0xFF2E7D32)
private val OperatorGreenBg = Color(0xFFE8F5E9)
private val AdminPurple = Color(0xFF6A1B9A)
private val AdminPurpleBg = Color(0xFFF3E5F5)
private val InventoryTeal = Color(0xFF00695C)
private val InventoryTealBg = Color(0xFFE0F2F1)
private val EngineIndigo = Color(0xFF283593)
private val EngineIndigoBg = Color(0xFFE8EAF6)
private val AlertCoral = Color(0xFFC62828)
private val AlertCoralBg = Color(0xFFFFEBEE)
private val QueuedAmber = Color(0xFFE65100)
private val QueuedAmberBg = Color(0xFFFFF3E0)

/**
 * Top-level host routing cleanly across [ChannelsListScreen], [AssetChannelScreen],
 * and [JobCardThreadScreen].
 */
@Composable
fun PurveyorChatHost(
    viewModel: ChatViewModel,
    inventoryViewModel: InventoryAndAttachmentsViewModel? = null,
    accessToken: String? = null,
    deviceId: String? = null,
    onOpenJobCard: (jobCardId: String) -> Unit = {},
    onOpenCalendar: (assetId: String) -> Unit = {},
    onOpenMeterCamera: (assetId: String) -> Unit = {},
    onOpenAdminPrompts: (assetId: String) -> Unit = {},
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (jobCardId: String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    var showPhotoSheet by remember { mutableStateOf(false) }
    var showRequestPartsSheet by remember { mutableStateOf(false) }
    var zoomedPhoto by remember { mutableStateOf<JobAttachment?>(null) }

    val activeAssetId = state.activeChannel?.assetId ?: state.scopedAssetId ?: "RO-PLANT-01"
    val activeJobIdForSheets = state.activeJobCardId
        ?: state.taggedJobCardId
        ?: state.activeChannelJobCards.firstOrNull()?.id

    PredictiveBackContainer(
        isBackEnabled = state.canNavigateBack,
        onBackCompleted = { viewModel.navigateBack() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        when (state.destination) {
            ChatScreenDestination.CHANNELS_LIST -> ChannelsListScreen(
                state = state,
                onOpenChannel = { chId ->
                    viewModel.openChannel(chId)
                    if (!accessToken.isNullOrBlank()) {
                        viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId)
                    }
                },
                onSyncNow = { viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId) },
            )

            ChatScreenDestination.ASSET_CHANNEL -> AssetChannelScreen(
                state = state,
                accessToken = accessToken,
                deviceId = deviceId,
                onBackToChannels = if (state.viewerRole.isSingleAssetScoped) null else {
                    { viewModel.openChannelsList() }
                },
                onOpenJobThread = { chId, jobId ->
                    viewModel.openJobCardThread(chId, jobId)
                    if (!accessToken.isNullOrBlank()) {
                        viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId)
                    }
                },
                onOpenJobCard = onOpenJobCard,
                onOpenCalendar = onOpenCalendar,
                onOpenMeterCamera = onOpenMeterCamera,
                onOpenAdminPrompts = onOpenAdminPrompts,
                onOpenInventoryQueue = onOpenInventoryQueue,
                onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                onComposerTextChange = { viewModel.updateComposerText(it) },
                onAttachSamplePhoto = {
                    if (inventoryViewModel != null) {
                        showPhotoSheet = true
                    } else {
                        val asset = state.activeChannel?.assetId ?: "ASSET"
                        viewModel.attachPhoto("content://purveyor/chat/$asset-${System.currentTimeMillis()}.jpg")
                    }
                },
                onOpenRequestParts = if (inventoryViewModel != null && !state.viewerRole.isSingleAssetScoped) {
                    { showRequestPartsSheet = true }
                } else {
                    null
                },
                onInspectPhotoMessage = { msg -> zoomedPhoto = msg.toPreviewAttachment() },
                onClearAttachment = { viewModel.clearAttachment() },
                onSelectTaggedJobCard = { viewModel.setTaggedJobCard(it) },
                onSend = {
                    viewModel.sendMessage(accessToken = accessToken, deviceId = deviceId)
                    if (!accessToken.isNullOrBlank()) {
                        viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId)
                    }
                },
                onSyncNow = { viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId) },
                onLogFollowUpCall = { assetId ->
                    viewModel.emitFollowUpCallReminder(
                        assetId = assetId,
                        contactName = "Site Operator",
                        reason = "Check meter register & filter head status after service",
                        jobCardId = state.taggedJobCardId,
                    )
                },
            )

            ChatScreenDestination.JOB_CARD_THREAD -> JobCardThreadScreen(
                state = state,
                accessToken = accessToken,
                deviceId = deviceId,
                onBackToChannel = { viewModel.exitJobCardThread() },
                onOpenJobCard = onOpenJobCard,
                onOpenCalendar = onOpenCalendar,
                onOpenMeterCamera = onOpenMeterCamera,
                onOpenAdminPrompts = onOpenAdminPrompts,
                onOpenInventoryQueue = onOpenInventoryQueue,
                onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                onComposerTextChange = { viewModel.updateComposerText(it) },
                onAttachSamplePhoto = {
                    if (inventoryViewModel != null) {
                        showPhotoSheet = true
                    } else {
                        val jc = state.activeJobCardId ?: "JC"
                        viewModel.attachPhoto("content://purveyor/thread/$jc-${System.currentTimeMillis()}.jpg")
                    }
                },
                onOpenRequestParts = if (inventoryViewModel != null && !state.viewerRole.isSingleAssetScoped) {
                    { showRequestPartsSheet = true }
                } else {
                    null
                },
                onInspectPhotoMessage = { msg -> zoomedPhoto = msg.toPreviewAttachment() },
                onClearAttachment = { viewModel.clearAttachment() },
                onSend = {
                    viewModel.sendMessage(accessToken = accessToken, deviceId = deviceId)
                    if (!accessToken.isNullOrBlank()) {
                        viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId)
                    }
                },
                onSyncNow = { viewModel.syncNowAsync(accessToken = accessToken, deviceId = deviceId) },
            )
        }
    }

    if (showPhotoSheet && inventoryViewModel != null) {
        JobPhotoAttachmentSheet(
            viewModel = inventoryViewModel,
            assetId = activeAssetId,
            jobCardId = activeJobIdForSheets,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { showPhotoSheet = false },
            onPhotosAttached = { viewModel.refreshLocalProjection() },
        )
    }

    if (showRequestPartsSheet && inventoryViewModel != null && !activeJobIdForSheets.isNullOrBlank()) {
        RequestInventorySheet(
            viewModel = inventoryViewModel,
            jobCardId = activeJobIdForSheets,
            assetId = activeAssetId,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { showRequestPartsSheet = false },
            onRequestSubmitted = { viewModel.refreshLocalProjection() },
        )
    }

    zoomedPhoto?.let { photo ->
        ZoomableImageViewerDialog(
            attachment = photo,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { zoomedPhoto = null },
        )
    }
}

@Composable
fun ChannelsListScreen(
    state: AssetChatUiState,
    onOpenChannel: (channelId: String) -> Unit,
    onSyncNow: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Asset Channels",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${state.viewerRole.wireName} • Operator, Engine & Tech Sync",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onSyncNow) {
                        Text(if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync")
                    }
                }
                state.statusBanner?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (state.channels.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No asset channels available yet.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            state.channels.forEach { channel ->
                ChannelRowCard(channel = channel, onClick = { onOpenChannel(channel.channelId) })
            }
        }
    }
}

@Composable
private fun ChannelRowCard(
    channel: AssetChatChannel,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "#${channel.channelName}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${channel.assetId} • ${channel.siteName} • ${channel.systemType}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (channel.unreadAlertCount > 0) {
                Surface(shape = RoundedCornerShape(12.dp), color = AlertCoralBg) {
                    Text(
                        text = "${channel.unreadAlertCount} alerts",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = AlertCoral,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun AssetChannelScreen(
    state: AssetChatUiState,
    accessToken: String? = null,
    deviceId: String? = null,
    onBackToChannels: (() -> Unit)?,
    onOpenJobThread: (channelId: String, jobCardId: String) -> Unit,
    onOpenJobCard: (jobCardId: String) -> Unit,
    onOpenCalendar: (assetId: String) -> Unit,
    onOpenMeterCamera: (assetId: String) -> Unit,
    onOpenAdminPrompts: (assetId: String) -> Unit,
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (jobCardId: String) -> Unit = {},
    onComposerTextChange: (String) -> Unit,
    onAttachSamplePhoto: () -> Unit,
    onOpenRequestParts: (() -> Unit)? = null,
    onInspectPhotoMessage: (ChatMessage) -> Unit = {},
    onClearAttachment: () -> Unit,
    onSelectTaggedJobCard: (String?) -> Unit,
    onSend: () -> Unit,
    onSyncNow: () -> Unit,
    onLogFollowUpCall: (assetId: String) -> Unit,
) {
    val channel = state.activeChannel
    if (channel == null) {
        Text("No active asset channel selected.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val primaryJob = state.activeChannelJobCards.firstOrNull()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Compact Asset & Job Context Bar
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = channel.displayHandle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${if (channel.channelScope == "JOB_CARD") "Standalone Job ${channel.jobCardNo.orEmpty()}" else channel.assetId} • ${channel.siteName} • ${channel.systemType}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (onBackToChannels != null) {
                        TextButton(onClick = onBackToChannels) {
                            Text("All Channels")
                        }
                    }
                }

                // Quick Context Links Bar (Data Sheet / Job Card, Calendar, Meter Camera, Sync)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(onClick = { onOpenCalendar(channel.assetId) }) {
                        Text("Calendar")
                    }
                    OutlinedButton(onClick = { onOpenMeterCamera(channel.assetId) }) {
                        Text("Meter Camera")
                    }
                    if (!state.viewerRole.isSingleAssetScoped && primaryJob != null) {
                        OutlinedButton(onClick = { onOpenJobCard(primaryJob.id) }) {
                            Text("Data Sheet / ${primaryJob.jobCardNo}")
                        }
                    }
                    if (!state.viewerRole.isSingleAssetScoped) {
                        OutlinedButton(onClick = { onLogFollowUpCall(channel.assetId) }) {
                            Text("+ Call Reminder")
                        }
                    }
                    OutlinedButton(onClick = onSyncNow) {
                        Text(if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync")
                    }
                }

                // Expandable Job Card Threads Bar
                if (state.activeChannelJobCards.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Job Threads:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        state.activeChannelJobCards.forEach { jc ->
                            FilterChip(
                                selected = false,
                                onClick = { onOpenJobThread(channel.channelId, jc.id) },
                                label = { Text("${jc.jobCardNo} (${jc.status.displayLabel})") },
                            )
                        }
                    }
                }

                state.statusBanner?.let { banner ->
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.pendingSyncCount > 0) QueuedAmber else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 2. Unified Message Stream (Human + Engine Program + Job Card Cards)
        if (state.messages.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No messages in ${channel.displayHandle} yet. Start the conversation below.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            state.messages.forEach { msg ->
                ChatMessageCard(
                    message = msg,
                    canViewBilling = state.viewerRole.canViewBilling,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    onOpenThread = msg.jobCardId?.let { jId ->
                        { onOpenJobThread(channel.channelId, jId) }
                    },
                    onActionClick = { actionType ->
                        routeCardQuickAction(
                            actionType = actionType,
                            message = msg,
                            onOpenJobCard = onOpenJobCard,
                            onOpenCalendar = onOpenCalendar,
                            onOpenMeterCamera = onOpenMeterCamera,
                            onOpenAdminPrompts = onOpenAdminPrompts,
                            onOpenInventoryQueue = onOpenInventoryQueue,
                            onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                        )
                    },
                    onInspectPhoto = { onInspectPhotoMessage(msg) },
                )
            }
        }

        // 3. Offline-First Composer with Photo Attachment, Request Parts & Job Card Context Tag
        ChatComposerCard(
            composerText = state.composerText,
            pendingAttachmentUri = state.pendingAttachmentUri,
            availableJobCards = state.activeChannelJobCards,
            taggedJobCardId = state.taggedJobCardId,
            lockJobCardTag = false,
            onTextChange = onComposerTextChange,
            onAttachPhoto = onAttachSamplePhoto,
            onRequestParts = onOpenRequestParts,
            onClearAttachment = onClearAttachment,
            onSelectTaggedJobCard = onSelectTaggedJobCard,
            onSend = onSend,
        )
    }
}

@Composable
fun JobCardThreadScreen(
    state: AssetChatUiState,
    accessToken: String? = null,
    deviceId: String? = null,
    onBackToChannel: () -> Unit,
    onOpenJobCard: (jobCardId: String) -> Unit,
    onOpenCalendar: (assetId: String) -> Unit,
    onOpenMeterCamera: (assetId: String) -> Unit,
    onOpenAdminPrompts: (assetId: String) -> Unit,
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (jobCardId: String) -> Unit = {},
    onComposerTextChange: (String) -> Unit,
    onAttachSamplePhoto: () -> Unit,
    onOpenRequestParts: (() -> Unit)? = null,
    onInspectPhotoMessage: (ChatMessage) -> Unit = {},
    onClearAttachment: () -> Unit,
    onSend: () -> Unit,
    onSyncNow: () -> Unit,
) {
    val channel = state.activeChannel ?: return
    val jobId = state.activeJobCardId ?: return
    val linkedJob = state.activeChannelJobCards.firstOrNull { it.id == jobId }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = TechBlueBg),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onBackToChannel) {
                        Text("< ${channel.displayHandle}")
                    }
                    OutlinedButton(onClick = onSyncNow) {
                        Text(if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync")
                    }
                }
                Text(
                    text = "Job Card Thread: ${linkedJob?.jobCardNo ?: jobId}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = TechBlue,
                )
                if (linkedJob != null) {
                    Text(
                        text = "${linkedJob.jobType.wireName} • Status: ${linkedJob.status.displayLabel}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!state.viewerRole.isSingleAssetScoped) {
                    Button(onClick = { onOpenJobCard(jobId) }) {
                        Text("Open Full Job Card")
                    }
                }
            }
        }

        if (state.messages.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No replies in this Job Card thread yet. Post an update or site photo below.",
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            state.messages.forEach { msg ->
                ChatMessageCard(
                    message = msg,
                    canViewBilling = state.viewerRole.canViewBilling,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    onOpenThread = null,
                    onActionClick = { actionType ->
                        routeCardQuickAction(
                            actionType = actionType,
                            message = msg,
                            onOpenJobCard = onOpenJobCard,
                            onOpenCalendar = onOpenCalendar,
                            onOpenMeterCamera = onOpenMeterCamera,
                            onOpenAdminPrompts = onOpenAdminPrompts,
                            onOpenInventoryQueue = onOpenInventoryQueue,
                            onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                        )
                    },
                    onInspectPhoto = { onInspectPhotoMessage(msg) },
                )
            }
        }

        ChatComposerCard(
            composerText = state.composerText,
            pendingAttachmentUri = state.pendingAttachmentUri,
            availableJobCards = listOfNotNull(linkedJob),
            taggedJobCardId = jobId,
            lockJobCardTag = true,
            onTextChange = onComposerTextChange,
            onAttachPhoto = onAttachSamplePhoto,
            onRequestParts = onOpenRequestParts,
            onClearAttachment = onClearAttachment,
            onSelectTaggedJobCard = {},
            onSend = onSend,
        )
    }
}

@Composable
private fun ChatMessageCard(
    message: ChatMessage,
    canViewBilling: Boolean,
    accessToken: String? = null,
    deviceId: String? = null,
    onOpenThread: (() -> Unit)?,
    onActionClick: (String) -> Unit,
    onInspectPhoto: () -> Unit = {},
) {
    val isEngine = message.senderType == ChatSenderType.ENGINE_PROGRAM
    val isAlert = message.messageKind.isAlertKind

    val containerColor = when {
        isAlert -> AlertCoralBg
        message.messageKind == ChatMessageKind.INVENTORY_REQUEST_CARD -> InventoryTealBg
        message.messageKind == ChatMessageKind.JOB_CARD_EVENT -> TechBlueBg
        message.messageKind == ChatMessageKind.TRAVEL_DEPARTED -> TechBlueBg
        message.messageKind == ChatMessageKind.TRAVEL_ARRIVED -> OperatorGreenBg
        message.messageKind == ChatMessageKind.TRANSPORT_COST_UPDATE -> InventoryTealBg
        message.messageKind == ChatMessageKind.PART_ORDER_LOCKED -> EngineIndigoBg
        message.messageKind == ChatMessageKind.ADDITIONAL_PART_APPROVED -> InventoryTealBg
        message.messageKind == ChatMessageKind.ADDITIONAL_PART_ARRIVED -> OperatorGreenBg
        message.messageKind == ChatMessageKind.WORK_DONE_LOCKED -> EngineIndigoBg
        message.messageKind == ChatMessageKind.WORK_DONE_ORDER_REQUESTED -> TechBlueBg
        message.messageKind == ChatMessageKind.WORK_DONE_ORDER_APPROVED -> InventoryTealBg
        message.messageKind == ChatMessageKind.WORK_DONE_PHOTO_COMPLETED -> OperatorGreenBg
        isEngine -> EngineIndigoBg
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }

    val badgeColors = when (message.senderType) {
        ChatSenderType.HUMAN_TECH -> TechBlueBg to TechBlue
        ChatSenderType.HUMAN_OPERATOR -> OperatorGreenBg to OperatorGreen
        ChatSenderType.HUMAN_ADMIN -> AdminPurpleBg to AdminPurple
        ChatSenderType.HUMAN_INVENTORY_MANAGER -> InventoryTealBg to InventoryTeal
        ChatSenderType.ENGINE_PROGRAM -> (if (isAlert) AlertCoralBg else EngineIndigoBg) to (if (isAlert) AlertCoral else EngineIndigo)
    }

    val timeLabel = if (message.occurredAtDeviceIsoUtc.length >= 16) {
        "${message.occurredAtDeviceIsoUtc.substring(11, 16)} UTC"
    } else {
        message.occurredAtDeviceIsoUtc
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Sender Header + Role Badge + Sync Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(shape = RoundedCornerShape(6.dp), color = badgeColors.first) {
                        Text(
                            text = message.senderRoleBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColors.second,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Structured Card Title for Engine & Job Card Cards
            message.cardTitle()?.let { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isAlert) AlertCoral else Color(0xFF1A1A1A),
                )
            }

            Text(
                text = message.bodyText,
                style = MaterialTheme.typography.bodyMedium,
            )

            // Structured Metrics Strip (RUL, Flow, Billing for permitted roles)
            val payload = message.parsedPayload()
            val metricPills = buildList {
                if (payload.has("rul_remaining_m3") && !payload.isNull("rul_remaining_m3")) {
                    add("RUL: ${String.format(Locale.US, "%.1f", payload.optDouble("rul_remaining_m3"))} m³")
                }
                if (payload.has("rul_estimated_days") && !payload.isNull("rul_estimated_days")) {
                    add("~${String.format(Locale.US, "%.0f", payload.optDouble("rul_estimated_days"))} days")
                }
                if (payload.has("cycle_count")) {
                    add("Cycles: ${payload.optInt("cycle_count")}")
                }
                if (payload.has("status") && message.messageKind == ChatMessageKind.INVENTORY_REQUEST_CARD) {
                    add("Status: ${payload.optString("status").replace("_", " ")}")
                }
                if (payload.has("operator_checklist_count")) {
                    add("Checklist: ${payload.optInt("operator_checklist_count")} items")
                }
                if (canViewBilling) {
                    val currency = payload.optString("currency").takeIf { it.isNotBlank() && it != "null" } ?: "KES"
                    message.billableTotalOrNull()?.let { total ->
                        add("Billable: $currency ${String.format(Locale.US, "%,.2f", total)}")
                    }
                    if (payload.has("total_asset_build_value") && !payload.isNull("total_asset_build_value")) {
                        val buildVal = payload.optDouble("total_asset_build_value")
                        if (!buildVal.isNaN()) {
                            add("Build Value: $currency ${String.format(Locale.US, "%,.2f", buildVal)}")
                        }
                    }
                    payload.optString("erpnext_sales_invoice_id").takeIf { it.isNotBlank() && it != "null" }?.let {
                        add("ERPNext Draft: $it")
                    }
                    payload.optString("erpnext_bom_id").takeIf { it.isNotBlank() && it != "null" }?.let {
                        add("ERPNext BOM: $it")
                    }
                    payload.optString("erpnext_material_request_id").takeIf { it.isNotBlank() && it != "null" }?.let {
                        add("ERPNext MR: $it")
                    }
                }
            }
            if (metricPills.isNotEmpty()) {
                Text(
                    text = metricPills.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isAlert) AlertCoral else EngineIndigo,
                )
            }

            // Inline Shared/Internal Photo Preview (loads authenticated binary from backend Docker volume or local cache)
            val attachmentId = payload.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" }
            val remotePhotoUrl = message.attachmentUrl
                ?: payload.optString("remote_url").takeIf { it.isNotBlank() && it != "null" }
                ?: payload.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" }
                ?: attachmentId?.takeIf { it.startsWith("att-") }?.let {
                    BackendMediaClient.resolveAttachmentContentUrl(it, null)
                }
            val localPhotoUri = payload.optString("local_file_uri").takeIf { it.isNotBlank() && it != "null" }
                ?: message.attachmentLocalUri
            val compressedPhotoUri = payload.optString("compressed_file_uri").takeIf { it.isNotBlank() && it != "null" }
            val hasPhoto = !remotePhotoUrl.isNullOrBlank() || !localPhotoUri.isNullOrBlank()
            if (hasPhoto) {
                val context = LocalContext.current
                val photoTag = payload.optString("photo_tag", "").replace("_", " ").takeIf { it.isNotBlank() }
                val visibilityRaw = payload.optString("visibility", "Shared_Asset_Thread")
                val visibilityLabel = when (visibilityRaw) {
                    "Internal_Ops_Only" -> "Internal Ops Only"
                    else -> "Shared Asset Thread"
                }
                val fileSizeKb = payload.optInt("file_size_bytes", 0).let { bytes ->
                    if (bytes >= 1024) "${(bytes + 512) / 1024} KB" else if (bytes > 0) "$bytes B" else null
                }

                var inlineBitmap by remember(message.messageId, remotePhotoUrl, localPhotoUri) {
                    mutableStateOf<Bitmap?>(null)
                }
                var isLoadingPhoto by remember(message.messageId, remotePhotoUrl, localPhotoUri) {
                    mutableStateOf(true)
                }

                LaunchedEffect(message.messageId, remotePhotoUrl, localPhotoUri, accessToken) {
                    isLoadingPhoto = true
                    val (bmp, _) = withContext(Dispatchers.IO) {
                        BackendMediaClient.loadPhotoBitmap(
                            remoteUrl = remotePhotoUrl,
                            attachmentId = attachmentId,
                            localUri = localPhotoUri,
                            compressedUri = compressedPhotoUri,
                            accessToken = accessToken,
                            deviceId = deviceId,
                            context = context,
                            maxDimension = 1000,
                        )
                    }
                    inlineBitmap = bmp
                    isLoadingPhoto = false
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onInspectPhoto() },
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = photoTag ?: "Photo Attachment",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = TechBlue,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (visibilityRaw == "Internal_Ops_Only") AlertCoralBg else OperatorGreenBg,
                                ) {
                                    Text(
                                        text = visibilityLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (visibilityRaw == "Internal_Ops_Only") AlertCoral else OperatorGreen,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                if (fileSizeKb != null) {
                                    Text(
                                        text = fileSizeKb,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF101822)),
                            contentAlignment = Alignment.Center,
                        ) {
                            val bmp = inlineBitmap
                            when {
                                isLoadingPhoto -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(28.dp),
                                            strokeWidth = 2.5.dp,
                                            color = Color(0xFF80CBC4),
                                        )
                                        Text(
                                            text = "Loading photo...",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFB0BEC5),
                                        )
                                    }
                                }
                                bmp != null -> {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = message.bodyText.ifBlank { photoTag ?: "Shared photo" },
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                else -> {
                                    Text(
                                        text = "Tap to load & zoom photo",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color(0xFFB0BEC5),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            // Footer: Sync Indicator + Thread / One-Tap Engine Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE) QueuedAmberBg else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = message.syncStatus.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE) QueuedAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onOpenThread != null) {
                        OutlinedButton(onClick = onOpenThread) {
                            Text("Thread")
                        }
                    }
                    val actionType = message.quickActionType()
                    val actionLabel = message.quickActionLabel()
                    if (!actionType.isNullOrBlank() && !actionLabel.isNullOrBlank()) {
                        Button(onClick = { onActionClick(actionType) }) {
                            Text(actionLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatComposerCard(
    composerText: String,
    pendingAttachmentUri: String?,
    availableJobCards: List<JobCard>,
    taggedJobCardId: String?,
    lockJobCardTag: Boolean,
    onTextChange: (String) -> Unit,
    onAttachPhoto: () -> Unit,
    onRequestParts: (() -> Unit)? = null,
    onClearAttachment: () -> Unit,
    onSelectTaggedJobCard: (String?) -> Unit,
    onSend: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val canSend = composerText.isNotBlank() || !pendingAttachmentUri.isNullOrBlank()
    val submitMessage: () -> Unit = {
        if (canSend) {
            onSend()
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!lockJobCardTag && availableJobCards.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Tag Job:", style = MaterialTheme.typography.labelSmall)
                    FilterChip(
                        selected = taggedJobCardId == null,
                        onClick = { onSelectTaggedJobCard(null) },
                        label = { Text("Channel") },
                    )
                    availableJobCards.forEach { jc ->
                        FilterChip(
                            selected = taggedJobCardId == jc.id,
                            onClick = { onSelectTaggedJobCard(jc.id) },
                            label = { Text(jc.jobCardNo) },
                        )
                    }
                }
            }

            if (!pendingAttachmentUri.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Photo ready: $pendingAttachmentUri",
                        style = MaterialTheme.typography.labelSmall,
                        color = OperatorGreen,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearAttachment) {
                        Text("Remove")
                    }
                }
            }

            OutlinedTextField(
                value = composerText,
                onValueChange = onTextChange,
                label = {
                    Text(
                        if (lockJobCardTag) "Reply to Job Card thread..." else "Message operator, tech, or log site note...",
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitMessage() }),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onAttachPhoto) {
                    Text("Attach Photo")
                }
                if (onRequestParts != null) {
                    OutlinedButton(onClick = onRequestParts) {
                        Text("Request Parts")
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = submitMessage,
                    enabled = canSend,
                ) {
                    Text("Send")
                }
            }
        }
    }
}

private fun ChatMessage.toPreviewAttachment(): JobAttachment {
    val payload = parsedPayload()
    val resolvedAttachmentId = payload.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" } ?: messageId
    val resolvedRemote = attachmentUrl
        ?: payload.optString("remote_url").takeIf { it.isNotBlank() && it != "null" }
        ?: payload.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" }
    val resolvedLocal = payload.optString("local_file_uri").takeIf { it.isNotBlank() && it != "null" }
        ?: attachmentLocalUri
    val resolvedCompressed = payload.optString("compressed_file_uri").takeIf { it.isNotBlank() && it != "null" }
        ?: attachmentLocalUri
    return JobAttachment(
        attachmentId = resolvedAttachmentId,
        idempotencyKey = idempotencyKey,
        assetId = assetId,
        jobCardId = jobCardId,
        chatMessageId = messageId,
        uploadedById = senderId,
        uploadedByRole = senderRoleBadge,
        photoTag = PhotoTag.fromWireName(payload.optString("photo_tag", "General")),
        caption = payload.optString("caption", bodyText),
        localFileUri = resolvedLocal,
        compressedFileUri = resolvedCompressed,
        remoteUrl = resolvedRemote,
        thumbnailUrl = payload.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" } ?: resolvedRemote,
        fileSizeBytes = payload.optInt("file_size_bytes", 0),
        sha256Hash = payload.optString("sha256_hash").takeIf { it.isNotBlank() && it != "null" },
        visibility = AttachmentVisibility.fromWireName(payload.optString("visibility", "Shared_Asset_Thread")),
        capturedAtDeviceIsoUtc = occurredAtDeviceIsoUtc,
        monotonicElapsedMs = monotonicElapsedMs,
        serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
        uploadStatus = if (syncStatus == ChatSyncStatus.SYNCED) AttachmentUploadStatus.SYNCED else AttachmentUploadStatus.QUEUED,
    )
}

private fun routeCardQuickAction(
    actionType: String,
    message: ChatMessage,
    onOpenJobCard: (String) -> Unit,
    onOpenCalendar: (String) -> Unit,
    onOpenMeterCamera: (String) -> Unit,
    onOpenAdminPrompts: (String) -> Unit,
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (String) -> Unit = {},
) {
    when (actionType.uppercase(Locale.US)) {
        "OPEN_JOB_CARD" -> message.jobCardId?.let(onOpenJobCard)
        "OPEN_VOLUME_CAPTURE", "INSPECT_METER_READING" -> onOpenMeterCamera(message.assetId)
        "OPEN_CALENDAR", "LOG_FOLLOW_UP_CALL" -> onOpenCalendar(message.assetId)
        "OPEN_INVENTORY_QUEUE" -> onOpenInventoryQueue()
        "IMPORT_APPROVED_PARTS" -> message.jobCardId?.let(onImportApprovedPartsFromChat)
        "CREATE_REPLACEMENT_JOB_CARD",
        "ASSIGN_TECHNICIAN",
        "REVIEW_AUTO_HEAD_SCHEDULE",
        "OPEN_ADMIN_PROMPTS",
        -> onOpenAdminPrompts(message.assetId)
        else -> onOpenCalendar(message.assetId)
    }
}
