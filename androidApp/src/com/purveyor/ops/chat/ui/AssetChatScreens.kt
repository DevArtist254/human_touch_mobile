package com.purveyor.ops.chat.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.inventory.domain.AttachmentUploadStatus
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.JobAttachment
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.inventory.ui.JobPhotoAttachmentSheet
import com.purveyor.ops.inventory.ui.RequestInventorySheet
import com.purveyor.ops.inventory.ui.ZoomableImageViewerDialog
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.ui.PredictiveBackContainer
import com.purveyor.ops.ui.PurveyorBackHandler
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorCloudSyncTile
import com.purveyor.ops.ui.PurveyorFontFamily
import com.purveyor.ops.ui.PurveyorNavIcons
import com.purveyor.ops.ui.PurveyorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val QueuedAmber = Color(0xFFD97706)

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
    activeChannelIdHint: String? = null,
    onOpenJobCard: (jobCardId: String) -> Unit = {},
    onOpenCalendar: (assetId: String) -> Unit = {},
    onOpenMeterCamera: (assetId: String) -> Unit = {},
    onOpenPlantHealth: ((assetId: String, subTab: String?) -> Unit)? = null,
    onOpenAdminPrompts: (assetId: String) -> Unit = {},
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (jobCardId: String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    var showPhotoSheet by remember { mutableStateOf(false) }
    var showRequestPartsSheet by remember { mutableStateOf(false) }
    var zoomedPhoto by remember { mutableStateOf<JobAttachment?>(null) }
    var zoomedPhotoIsVideo by remember { mutableStateOf(false) }

    val activeAssetId = state.activeChannel?.assetId ?: state.scopedAssetId ?: "RO-PLANT-01"
    val activeJobIdForSheets = state.activeJobCardId
        ?: state.taggedJobCardId
        ?: state.activeChannelJobCards.firstOrNull()?.id

    val isConversationDestination = state.destination != ChatScreenDestination.CHANNELS_LIST
    PredictiveBackContainer(
        isBackEnabled = state.canNavigateBack,
        onBackCompleted = { viewModel.navigateBack() },
        modifier = if (isConversationDestination) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
    ) {
        when (state.destination) {
            ChatScreenDestination.CHANNELS_LIST -> ChannelsListScreen(
                state = state,
                activeChannelIdHint = activeChannelIdHint,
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
                onOpenPlantHealth = onOpenPlantHealth,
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
                onInspectPhotoMessage = { msg ->
                    zoomedPhotoIsVideo = msg.isVideoAttachment()
                    zoomedPhoto = msg.toPreviewAttachment()
                },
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
                onOpenPlantHealth = onOpenPlantHealth,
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
                onInspectPhotoMessage = { msg ->
                    zoomedPhotoIsVideo = msg.isVideoAttachment()
                    zoomedPhoto = msg.toPreviewAttachment()
                },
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
            isVideoOverride = zoomedPhotoIsVideo,
            onDismiss = {
                zoomedPhoto = null
                zoomedPhotoIsVideo = false
            },
        )
    }
}

internal fun formatChannelSubtitle(channel: AssetChatChannel): String {
    val cleanAsset = channel.assetId.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    val cleanSite = channel.siteName.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    val cleanSystem = channel.systemType.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    val parts = listOfNotNull(cleanAsset, cleanSite, cleanSystem)
    return if (parts.isNotEmpty()) {
        parts.joinToString(" · ")
    } else if (!channel.jobCardNo.isNullOrBlank()) {
        "Job ${channel.jobCardNo}"
    } else {
        "Field Service Channel"
    }
}

@Composable
fun ChannelsListScreen(
    state: AssetChatUiState,
    onOpenChannel: (channelId: String) -> Unit,
    onSyncNow: () -> Unit,
    activeChannelIdHint: String? = null,
) {
    val highlightedChannelId = state.activeChannel?.channelId
        ?: activeChannelIdHint?.takeIf { it.isNotBlank() }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Purveyor Cyan Hero Header Card matching the Service Assistant Asset Channels Figma design
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Asset Channels",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = "${state.viewerRole.wireName} · Operator, Engine & Tech Sync",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.CyanSubtitle,
                        )
                    }
                    PurveyorCloudSyncTile(
                        label = if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync",
                        onClick = onSyncNow,
                    )
                }

                Text(
                    text = state.statusBanner ?: "Channel synchronized with Purveyor server.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.CyanInk,
                )
            }
        }

        if (state.channels.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.Blush,
            ) {
                Text(
                    text = "No asset channels available yet.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PurveyorBrandColors.BlushInk,
                )
            }
        } else {
            state.channels.forEach { channel ->
                val isActive = highlightedChannelId != null && (
                    channel.channelId.equals(highlightedChannelId, ignoreCase = true) ||
                        (channel.assetId.isNotBlank() && channel.assetId.equals(highlightedChannelId, ignoreCase = true)) ||
                        (!channel.jobCardId.isNullOrBlank() && channel.jobCardId.equals(highlightedChannelId, ignoreCase = true))
                    )
                ChannelRowCard(
                    channel = channel,
                    isActive = isActive,
                    onClick = { onOpenChannel(channel.channelId) },
                )
            }
        }
    }
}

@Composable
private fun ChannelRowCard(
    channel: AssetChatChannel,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (isActive) PurveyorBrandColors.Cyan else PurveyorBrandColors.Blush
    val titleColor = if (isActive) PurveyorBrandColors.CyanInk else PurveyorBrandColors.BlushInk
    val subtitleColor = if (isActive) {
        PurveyorBrandColors.CyanInk.copy(alpha = 0.80f)
    } else {
        PurveyorBrandColors.BlushSubtitle
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = channel.displayHandle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatChannelSubtitle(channel),
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (channel.unreadAlertCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.Crimson,
                    ) {
                        Text(
                            text = "${channel.unreadAlertCount} alerts",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (isActive) {
                    Text(
                        text = "Active",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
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
    onOpenPlantHealth: ((assetId: String, subTab: String?) -> Unit)? = null,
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
    val feedScrollState = rememberScrollState()
    var focusedEngineMessageId by remember(channel.channelId) { mutableStateOf<String?>(null) }
    val focusedEngineMessage = remember(state.messages, focusedEngineMessageId) {
        focusedEngineMessageId?.let { id -> state.messages.firstOrNull { it.messageId == id } }
    }

    PurveyorBackHandler(isBackEnabled = focusedEngineMessage != null) {
        focusedEngineMessageId = null
    }

    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        // 1. Scrollable Hero Card + Unified Message Feed (with click-to-focus Engine Spotlight)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(feedScrollState)
                    .padding(top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Jet-Black Channel Hero Card matching the Service Assistant Channel Figma design
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.Jet,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = channel.displayHandle,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = formatChannelSubtitle(channel),
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.88f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (onBackToChannels != null) {
                                Text(
                                    text = "All Channels",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = PurveyorBrandColors.Cyan,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onBackToChannels)
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }

                        // Quick Context White Action Buttons Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ChannelHeroWhiteAction(
                                label = "Calendar",
                                onClick = { onOpenCalendar(channel.assetId) },
                            )
                            ChannelHeroWhiteAction(
                                label = "Meter Camera",
                                onClick = { onOpenMeterCamera(channel.assetId) },
                            )
                            if (onOpenPlantHealth != null) {
                                ChannelHeroWhiteAction(
                                    label = "Plant Health",
                                    onClick = { onOpenPlantHealth(channel.assetId, "OVERVIEW") },
                                )
                            }
                            if (!state.viewerRole.isSingleAssetScoped && primaryJob != null) {
                                ChannelHeroWhiteAction(
                                    label = "Data Sheet / ${primaryJob.jobCardNo}",
                                    onClick = { onOpenJobCard(primaryJob.id) },
                                )
                            }
                            if (!state.viewerRole.isSingleAssetScoped) {
                                ChannelHeroWhiteAction(
                                    label = "+ Call Reminder",
                                    onClick = { onLogFollowUpCall(channel.assetId) },
                                )
                            }
                            if (state.pendingSyncCount > 0) {
                                ChannelHeroWhiteAction(
                                    label = "Sync (${state.pendingSyncCount})",
                                    onClick = onSyncNow,
                                )
                            }
                        }

                        // Job Threads Row with crisp white-outlined black pills
                        if (state.activeChannelJobCards.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Job Threads:",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                                state.activeChannelJobCards.forEach { jc ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.72f)),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onOpenJobThread(channel.channelId, jc.id) },
                                    ) {
                                        Text(
                                            text = jc.jobCardNo,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        )
                                    }
                                }
                            }
                        }

                        val syncBannerText = buildString {
                            append(state.statusBanner ?: "Channel synchronized with Purveyor server")
                            if (state.pendingSyncCount > 0) {
                                append(" · ${state.pendingSyncCount} pending (tap to sync)")
                            }
                        }
                        Text(
                            text = syncBannerText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = PurveyorBrandColors.HeroStatusRed,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onSyncNow)
                                .padding(vertical = 2.dp),
                        )
                    }
                }

                // Unified Message Stream (Engine timeline rows + Mint / Outlined / Blush Photo cards)
                if (state.messages.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.MintCard,
                    ) {
                        Text(
                            text = "No messages in ${channel.displayHandle} yet. Start the conversation below.",
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PurveyorBrandColors.Ink,
                        )
                    }
                } else {
                    state.messages.forEachIndexed { index, msg ->
                        val prevIsEngine = index > 0 && state.messages[index - 1].isEngineTimelineRow()
                        if (prevIsEngine && msg.isEngineTimelineRow()) {
                            EngineTimelineConnectorDot()
                        }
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
                                    onOpenPlantHealth = onOpenPlantHealth,
                                    onOpenAdminPrompts = onOpenAdminPrompts,
                                    onOpenInventoryQueue = onOpenInventoryQueue,
                                    onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                                )
                            },
                            onInspectPhoto = { onInspectPhotoMessage(msg) },
                            onEngineClick = {
                                focusedEngineMessageId = if (focusedEngineMessageId == msg.messageId) {
                                    null
                                } else {
                                    msg.messageId
                                }
                            },
                        )
                    }
                }
            }

            // Engine Click Spotlight Overlay: dims background & reveals Crimson Open Job Card + Thread pills
            focusedEngineMessage?.let { focusedMsg ->
                EngineFocusSpotlightOverlay(
                    message = focusedMsg,
                    canViewBilling = state.viewerRole.canViewBilling,
                    onDismiss = { focusedEngineMessageId = null },
                    onOpenThread = focusedMsg.jobCardId?.let { jId ->
                        {
                            focusedEngineMessageId = null
                            onOpenJobThread(channel.channelId, jId)
                        }
                    },
                    onPrimaryAction = { actionType ->
                        focusedEngineMessageId = null
                        routeCardQuickAction(
                            actionType = actionType,
                            message = focusedMsg,
                            onOpenJobCard = onOpenJobCard,
                            onOpenCalendar = onOpenCalendar,
                            onOpenMeterCamera = onOpenMeterCamera,
                            onOpenPlantHealth = onOpenPlantHealth,
                            onOpenAdminPrompts = onOpenAdminPrompts,
                            onOpenInventoryQueue = onOpenInventoryQueue,
                            onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                        )
                    },
                )
            }
        }

        // 2. Pinned Jet-Black Offline-First Chat Composer Dock (sits directly above PurveyorBottomBar)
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
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
        )
    }
}

@Composable
private fun ChannelHeroWhiteAction(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = PurveyorBrandColors.Jet,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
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
    onOpenPlantHealth: ((assetId: String, subTab: String?) -> Unit)? = null,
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
    val feedScrollState = rememberScrollState()
    var focusedEngineMessageId by remember(jobId) { mutableStateOf<String?>(null) }
    val focusedEngineMessage = remember(state.messages, focusedEngineMessageId) {
        focusedEngineMessageId?.let { id -> state.messages.firstOrNull { it.messageId == id } }
    }

    PurveyorBackHandler(isBackEnabled = focusedEngineMessage != null) {
        focusedEngineMessageId = null
    }

    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(feedScrollState)
                    .padding(top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.Jet,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "Job Thread · ${linkedJob?.jobCardNo ?: jobId}",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (linkedJob != null) {
                                    Text(
                                        text = "${linkedJob.jobType.wireName} · ${linkedJob.status.displayLabel}",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.85f),
                                    )
                                }
                            }
                            Text(
                                text = channel.displayHandle,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Cyan,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onBackToChannel)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!state.viewerRole.isSingleAssetScoped) {
                                ChannelHeroWhiteAction(
                                    label = "Open Full Job Card",
                                    onClick = { onOpenJobCard(jobId) },
                                )
                            }
                            ChannelHeroWhiteAction(
                                label = if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync",
                                onClick = onSyncNow,
                            )
                        }

                        Text(
                            text = state.statusBanner ?: "Channel synchronized with Purveyor server",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = PurveyorBrandColors.HeroStatusRed,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onSyncNow)
                                .padding(vertical = 2.dp),
                        )
                    }
                }

                if (state.messages.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.MintCard,
                    ) {
                        Text(
                            text = "No replies in this Job Card thread yet. Post an update or site photo below.",
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PurveyorBrandColors.Ink,
                        )
                    }
                } else {
                    state.messages.forEachIndexed { index, msg ->
                        val prevIsEngine = index > 0 && state.messages[index - 1].isEngineTimelineRow()
                        if (prevIsEngine && msg.isEngineTimelineRow()) {
                            EngineTimelineConnectorDot()
                        }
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
                                    onOpenPlantHealth = onOpenPlantHealth,
                                    onOpenAdminPrompts = onOpenAdminPrompts,
                                    onOpenInventoryQueue = onOpenInventoryQueue,
                                    onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                                )
                            },
                            onInspectPhoto = { onInspectPhotoMessage(msg) },
                            onEngineClick = {
                                focusedEngineMessageId = if (focusedEngineMessageId == msg.messageId) {
                                    null
                                } else {
                                    msg.messageId
                                }
                            },
                        )
                    }
                }
            }

            focusedEngineMessage?.let { focusedMsg ->
                EngineFocusSpotlightOverlay(
                    message = focusedMsg,
                    canViewBilling = state.viewerRole.canViewBilling,
                    onDismiss = { focusedEngineMessageId = null },
                    onOpenThread = null,
                    onPrimaryAction = { actionType ->
                        focusedEngineMessageId = null
                        routeCardQuickAction(
                            actionType = actionType,
                            message = focusedMsg,
                            onOpenJobCard = onOpenJobCard,
                            onOpenCalendar = onOpenCalendar,
                            onOpenMeterCamera = onOpenMeterCamera,
                            onOpenPlantHealth = onOpenPlantHealth,
                            onOpenAdminPrompts = onOpenAdminPrompts,
                            onOpenInventoryQueue = onOpenInventoryQueue,
                            onImportApprovedPartsFromChat = onImportApprovedPartsFromChat,
                        )
                    },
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
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
        )
    }
}

private enum class EngineVisualVariant {
    DEFAULT_DARK,
    NAVY_LOCKED,
    CYAN_PENDING,
    ALERT,
}

private fun ChatMessage.hasInlinePhotoAttachment(): Boolean {
    val payload = parsedPayload()
    val attachmentId = payload.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" }
    val remotePhotoUrl = attachmentUrl
        ?: payload.optString("remote_url").takeIf { it.isNotBlank() && it != "null" }
        ?: payload.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" }
        ?: attachmentId?.takeIf { it.startsWith("att-") }
    val localPhotoUri = payload.optString("local_file_uri").takeIf { it.isNotBlank() && it != "null" }
        ?: attachmentLocalUri
    return !remotePhotoUrl.isNullOrBlank() || !localPhotoUri.isNullOrBlank()
}

private fun ChatMessage.isEngineTimelineRow(): Boolean =
    senderType == ChatSenderType.ENGINE_PROGRAM && !hasInlinePhotoAttachment()

private fun ChatMessage.engineVisualVariant(): EngineVisualVariant {
    if (messageKind.isAlertKind) return EngineVisualVariant.ALERT
    val title = cardTitle().orEmpty()
    val combined = "$title $bodyText"
    return when {
        messageKind == ChatMessageKind.WORK_DONE_LOCKED ||
            messageKind == ChatMessageKind.PART_ORDER_LOCKED ||
            messageKind == ChatMessageKind.WORK_DONE_ORDER_REQUESTED ||
            messageKind == ChatMessageKind.INVENTORY_REQUEST_CARD ||
            title.contains("Locked", ignoreCase = true) -> EngineVisualVariant.NAVY_LOCKED
        messageKind == ChatMessageKind.TRAVEL_DEPARTED ||
            messageKind == ChatMessageKind.TRAVEL_ARRIVED ||
            messageKind == ChatMessageKind.VOLUME_CAPTURE_CARD ||
            combined.contains("Pending_Client_Sign_Off", ignoreCase = true) ||
            combined.contains("In_Progress", ignoreCase = true) ||
            combined.contains("Pending", ignoreCase = true) -> EngineVisualVariant.CYAN_PENDING
        else -> EngineVisualVariant.DEFAULT_DARK
    }
}

private fun buildMetricPills(message: ChatMessage, canViewBilling: Boolean): List<String> {
    val payload = message.parsedPayload()
    return buildList {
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
}

@Composable
private fun EngineTimelineConnectorDot() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 66.5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(PurveyorBrandColors.Jet),
        )
    }
}

/**
 * Click-to-focus Engine spotlight overlay matching the Service Assistant Figma design:
 * dims the feed behind the focused Engine event and presents it in a vibrant Purveyor Cyan
 * highlight card with solid Crimson primary action (`Open Job Card`) and Crimson-outlined `Thread`.
 */
@Composable
private fun EngineFocusSpotlightOverlay(
    message: ChatMessage,
    canViewBilling: Boolean,
    onDismiss: () -> Unit,
    onOpenThread: (() -> Unit)?,
    onPrimaryAction: (String) -> Unit,
) {
    val metricPills = buildMetricPills(message, canViewBilling)
    val explicitActionType = message.quickActionType()
    val explicitActionLabel = message.quickActionLabel()
    val primaryActionType = explicitActionType ?: if (!message.jobCardId.isNullOrBlank()) "OPEN_JOB_CARD" else null
    val primaryActionLabel = explicitActionLabel ?: if (!message.jobCardId.isNullOrBlank()) "Open Job Card" else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(onClick = onDismiss),
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .clickable(onClick = {}),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier
                        .width(64.dp)
                        .padding(end = 10.dp, top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "${message.senderRoleBadge}:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.Ink,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = message.syncStatus.label,
                        fontSize = 10.sp,
                        color = PurveyorBrandColors.Ink.copy(alpha = 0.80f),
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }

                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(PurveyorBrandColors.Jet),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    message.cardTitle()?.let { title ->
                        Text(
                            text = title,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PurveyorBrandColors.Ink,
                        )
                    }
                    Text(
                        text = message.bodyText,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = PurveyorBrandColors.Ink.copy(alpha = 0.85f),
                    )
                    if (metricPills.isNotEmpty()) {
                        Text(
                            text = metricPills.joinToString(" • "),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = PurveyorBrandColors.CyanInk,
                        )
                    }

                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!primaryActionType.isNullOrBlank() && !primaryActionLabel.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = PurveyorBrandColors.Crimson,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPrimaryAction(primaryActionType) },
                            ) {
                                Text(
                                    text = primaryActionLabel,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                )
                            }
                        }
                        if (onOpenThread != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, PurveyorBrandColors.Crimson),
                                modifier = Modifier
                                    .widthIn(min = 84.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onOpenThread),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Thread",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = PurveyorBrandColors.Crimson,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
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
    onEngineClick: (() -> Unit)? = null,
) {
    val isEngine = message.senderType == ChatSenderType.ENGINE_PROGRAM
    val isAlert = message.messageKind.isAlertKind
    val payload = message.parsedPayload()

    val timeLabel = if (message.occurredAtDeviceIsoUtc.length >= 16) {
        "${message.occurredAtDeviceIsoUtc.substring(11, 16)} UTC"
    } else {
        message.occurredAtDeviceIsoUtc
    }

    val metricPills = buildMetricPills(message, canViewBilling)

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

    val actionType = message.quickActionType()
    val actionLabel = message.quickActionLabel()

    // Layout A: Clean Editorial Engine Timeline Row — buttons stay hidden until clicked!
    if (isEngine && !hasPhoto) {
        val variant = message.engineVisualVariant()
        val accentColor = when (variant) {
            EngineVisualVariant.ALERT -> PurveyorBrandColors.Crimson
            EngineVisualVariant.NAVY_LOCKED -> PurveyorBrandColors.EngineNavy
            EngineVisualVariant.CYAN_PENDING -> PurveyorBrandColors.Cyan
            EngineVisualVariant.DEFAULT_DARK -> PurveyorBrandColors.Jet
        }
        val titleColor = when (variant) {
            EngineVisualVariant.ALERT -> PurveyorBrandColors.Crimson
            EngineVisualVariant.NAVY_LOCKED -> PurveyorBrandColors.EngineNavy
            EngineVisualVariant.CYAN_PENDING -> PurveyorBrandColors.Cyan
            EngineVisualVariant.DEFAULT_DARK -> PurveyorBrandColors.Ink
        }
        val bodyColor = when (variant) {
            EngineVisualVariant.NAVY_LOCKED -> PurveyorBrandColors.EngineNavy.copy(alpha = 0.88f)
            EngineVisualVariant.CYAN_PENDING -> PurveyorBrandColors.Cyan.copy(alpha = 0.90f)
            EngineVisualVariant.ALERT -> PurveyorBrandColors.Ink.copy(alpha = 0.90f)
            EngineVisualVariant.DEFAULT_DARK -> PurveyorBrandColors.Ink.copy(alpha = 0.82f)
        }
        val showPendingSubLabel = variant == EngineVisualVariant.NAVY_LOCKED ||
            variant == EngineVisualVariant.CYAN_PENDING ||
            message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .then(if (onEngineClick != null) Modifier.clickable(onClick = onEngineClick) else Modifier),
            shape = RoundedCornerShape(10.dp),
            color = if (variant == EngineVisualVariant.ALERT) PurveyorBrandColors.CrimsonSoft else Color.Transparent,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = if (variant == EngineVisualVariant.ALERT) 10.dp else 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier
                        .width(64.dp)
                        .padding(end = 10.dp, top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "${message.senderRoleBadge}:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (showPendingSubLabel) {
                        Text(
                            text = "Pending",
                            fontSize = 10.sp,
                            color = if (message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE) QueuedAmber else titleColor,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        text = message.syncStatus.label,
                        fontSize = 10.sp,
                        color = when {
                            message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE -> QueuedAmber
                            variant == EngineVisualVariant.NAVY_LOCKED || variant == EngineVisualVariant.CYAN_PENDING -> titleColor
                            else -> PurveyorBrandColors.Charcoal
                        },
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }

                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(accentColor),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    message.cardTitle()?.let { title ->
                        Text(
                            text = title,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = titleColor,
                        )
                    }
                    Text(
                        text = message.bodyText,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = bodyColor,
                    )
                    if (metricPills.isNotEmpty()) {
                        Text(
                            text = metricPills.joinToString(" • "),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (variant == EngineVisualVariant.ALERT) {
                                PurveyorBrandColors.Crimson
                            } else {
                                PurveyorBrandColors.EngineLinkBlue
                            },
                        )
                    }
                }
            }
        }
        return
    }

    // Layout B: Role-styled Human & Photo Card (Mint Admin, White Outlined Operator/Client, Blush Tech)
    val isTechCard = message.senderType == ChatSenderType.HUMAN_TECH
    val isOutlinedOperatorCard = message.senderType == ChatSenderType.HUMAN_OPERATOR && !isAlert
    val cardContainerColor = when {
        isAlert -> PurveyorBrandColors.CrimsonSoft
        isTechCard -> PurveyorBrandColors.Blush
        isOutlinedOperatorCard -> PurveyorBrandColors.Canvas
        message.senderType == ChatSenderType.HUMAN_ADMIN -> PurveyorBrandColors.MintCard
        hasPhoto -> PurveyorBrandColors.MintCard
        else -> PurveyorBrandColors.SurfaceTint
    }
    val cardBorder = if (isOutlinedOperatorCard) BorderStroke(1.dp, PurveyorBrandColors.Jet) else null
    val photoTag = payload.optString("photo_tag", "").replace("_", " ").takeIf { it.isNotBlank() }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = cardContainerColor,
        border = cardBorder,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (hasPhoto) {
                val context = LocalContext.current
                val visibilityRaw = payload.optString("visibility", "Shared_Asset_Thread")
                val visibilityLabel = when (visibilityRaw) {
                    "Internal_Ops_Only" -> "Internal Ops Only"
                    else -> "Shared Asset Thread"
                }
                val fileSizeLabel = payload.optInt("file_size_bytes", 0).let { bytes ->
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
                    val loaded = withContext(Dispatchers.IO) {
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
                    inlineBitmap = loaded.first
                    isLoadingPhoto = false
                }

                val isVideoAttachment = BackendMediaClient.isVideoFileOrUrl(
                    uriOrPath = localPhotoUri ?: remotePhotoUrl,
                    mediaType = payload.optString("media_type").takeIf { it.isNotBlank() && it != "null" },
                    attachmentId = payload.optString("completion_photo_id").takeIf { it.isNotBlank() && it != "null" }
                        ?: attachmentId,
                )
                val clipDurationSec = payload.optInt("clip_duration_sec", 0).takeIf { it > 0 }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1F2937))
                        .clickable { onInspectPhoto() },
                ) {
                    val bmp = inlineBitmap
                    when {
                        isLoadingPhoto -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.5.dp,
                                    color = PurveyorBrandColors.Cyan,
                                )
                                Text(
                                    text = if (isVideoAttachment) "Loading video preview..." else "Loading photo...",
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.85f),
                                )
                            }
                        }
                        bmp != null -> {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = message.bodyText.ifBlank { photoTag ?: "Shared media" },
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        else -> {
                            Text(
                                text = if (isVideoAttachment) "Tap to play video clip" else "Tap to load & zoom photo",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }

                    if (isVideoAttachment) {
                        Surface(
                            modifier = Modifier.align(Alignment.Center),
                            shape = RoundedCornerShape(10.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.55f)),
                        ) {
                            Text(
                                text = if (clipDurationSec != null) {
                                    "▶ Play Video (${clipDurationSec}s)"
                                } else {
                                    "▶ Play Video Clip"
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }

                    // Bottom dark gradient overlay for crisp Figma-style metadata typography
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                                ),
                            ),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = photoTag ?: "Photo",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = timeLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            if (fileSizeLabel != null) {
                                Text(
                                    text = fileSizeLabel,
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.92f),
                                )
                            }
                            Text(
                                text = visibilityLabel,
                                fontSize = 11.sp,
                                fontWeight = if (visibilityRaw == "Internal_Ops_Only") FontWeight.Bold else FontWeight.Normal,
                                color = if (visibilityRaw == "Internal_Ops_Only") Color(0xFFFCA5A5) else Color.White.copy(alpha = 0.92f),
                            )
                        }
                    }
                }
            }

            // Card footer: Sender heading + message copy on left, Thread button + Sync status on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val senderHeader = when {
                        message.senderType == ChatSenderType.HUMAN_ADMIN -> message.senderRoleBadge
                        isTechCard && message.senderId.isNotBlank() && !message.senderName.contains("(") ->
                            "${message.senderRoleBadge} (${message.senderId})"
                        message.senderName.isBlank() || message.senderName.equals(message.senderRoleBadge, ignoreCase = true) ->
                            message.senderRoleBadge
                        else -> message.senderName
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = senderHeader,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!hasPhoto) {
                            Text(
                                text = timeLabel,
                                fontSize = 11.sp,
                                color = PurveyorBrandColors.Charcoal,
                            )
                        }
                    }
                    if (isTechCard && hasPhoto && !photoTag.isNullOrBlank()) {
                        Text(
                            text = "Photo - $photoTag",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = PurveyorBrandColors.Ink,
                        )
                    }
                    message.cardTitle()?.let { title ->
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isAlert) PurveyorBrandColors.Crimson else PurveyorBrandColors.Ink,
                        )
                    }
                    Text(
                        text = message.bodyText,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = PurveyorBrandColors.Ink,
                    )
                    if (metricPills.isNotEmpty()) {
                        Text(
                            text = metricPills.joinToString(" • "),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isAlert) PurveyorBrandColors.Crimson else PurveyorBrandColors.EngineLinkBlue,
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (onOpenThread != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.Crimson,
                            modifier = Modifier
                                .widthIn(min = 96.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenThread),
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                Text(
                                    text = "Thread",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                    val syncStatusDisplay = if (message.syncStatus == ChatSyncStatus.QUEUED_OFFLINE) {
                        "Pending Sync"
                    } else {
                        message.syncStatus.label
                    }
                    Text(
                        text = syncStatusDisplay,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                }
            }

            if (!actionType.isNullOrBlank() && !actionLabel.isNullOrBlank()) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isAlert) PurveyorBrandColors.Crimson else PurveyorBrandColors.Jet,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onActionClick(actionType) },
                    ) {
                        Text(
                            text = actionLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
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
    onClearAttachment: () -> Unit,
    onSelectTaggedJobCard: (String?) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestParts: (() -> Unit)? = null,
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

    // Jet-Black Composer Dock pinned directly above the bottom navigation bar
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Jet,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!lockJobCardTag && availableJobCards.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Tag Job:",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    ComposerTagChip(
                        label = "Channel",
                        selected = taggedJobCardId == null,
                        onClick = { onSelectTaggedJobCard(null) },
                    )
                    availableJobCards.forEach { jc ->
                        ComposerTagChip(
                            label = jc.jobCardNo,
                            selected = taggedJobCardId == jc.id,
                            onClick = { onSelectTaggedJobCard(jc.id) },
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
                        fontSize = 11.sp,
                        color = PurveyorBrandColors.Cyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "Remove",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.HeroStatusRed,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onClearAttachment)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            // Pure White Rounded Input Surface matching the Service Assistant Figma design
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                ) {
                    if (composerText.isEmpty()) {
                        Text(
                            text = if (lockJobCardTag) {
                                "Reply to Job Card thread..."
                            } else {
                                "Message channel, operator, Asset ID or Job #..."
                            },
                            fontSize = 13.sp,
                            color = Color(0xFF9CA3AF),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = composerText,
                        onValueChange = onTextChange,
                        textStyle = TextStyle(
                            color = PurveyorBrandColors.Ink,
                            fontSize = 14.sp,
                            fontFamily = PurveyorFontFamily,
                        ),
                        cursorBrush = SolidColor(PurveyorBrandColors.Crimson),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitMessage() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Action Row: White Attach Photo & Request Parts pills on left, Crimson Send button on right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onAttachPhoto),
                ) {
                    Text(
                        text = "Attach Photo",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.Jet,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                if (onRequestParts != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onRequestParts),
                    ) {
                        Text(
                            text = "Request Parts",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = PurveyorBrandColors.Jet,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (canSend) PurveyorBrandColors.Crimson else PurveyorBrandColors.Crimson.copy(alpha = 0.65f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = canSend, onClick = submitMessage),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Send",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        Icon(
                            imageVector = PurveyorNavIcons.SendPlane,
                            contentDescription = "Send message",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerTagChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) PurveyorBrandColors.TagPillSelected else Color.Transparent,
        border = if (selected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.72f)),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (selected) PurveyorBrandColors.Jet else Color.White,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
        )
    }
}

private fun ChatMessage.isVideoAttachment(): Boolean {
    val payload = parsedPayload()
    val mediaType = payload.optString("media_type", "")
    if (mediaType.startsWith("video/", ignoreCase = true)) return true
    val completionPhotoId = payload.optString("completion_photo_id").takeIf { it.isNotBlank() && it != "null" }
    val resolvedAttachmentId = payload.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" }
        ?: completionPhotoId
    val resolvedUri = attachmentLocalUri
        ?: payload.optString("local_file_uri").takeIf { it.isNotBlank() && it != "null" }
        ?: attachmentUrl
        ?: payload.optString("remote_url").takeIf { it.isNotBlank() && it != "null" }
    return BackendMediaClient.isVideoFileOrUrl(
        uriOrPath = resolvedUri,
        attachmentId = resolvedAttachmentId,
    )
}

private fun ChatMessage.toPreviewAttachment(): JobAttachment {
    val payload = parsedPayload()
    val resolvedAttachmentId = payload.optString("attachment_id").takeIf { it.isNotBlank() && it != "null" }
        ?: payload.optString("completion_photo_id").takeIf { it.isNotBlank() && it != "null" }
        ?: messageId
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
    onOpenPlantHealth: ((assetId: String, subTab: String?) -> Unit)? = null,
    onOpenAdminPrompts: (String) -> Unit,
    onOpenInventoryQueue: () -> Unit = {},
    onImportApprovedPartsFromChat: (String) -> Unit = {},
) {
    when (actionType.uppercase(Locale.US)) {
        "OPEN_JOB_CARD" -> message.jobCardId?.let(onOpenJobCard)
        "OPEN_VOLUME_CAPTURE", "INSPECT_METER_READING" -> onOpenMeterCamera(message.assetId)
        "OPEN_CALENDAR", "LOG_FOLLOW_UP_CALL" -> onOpenCalendar(message.assetId)
        "OPEN_PLANT_HEALTH", "OPEN_PLANT_HEALTH_OVERVIEW" ->
            onOpenPlantHealth?.invoke(message.assetId, "OVERVIEW") ?: onOpenCalendar(message.assetId)
        "OPEN_PLANT_HEALTH_PM" ->
            onOpenPlantHealth?.invoke(message.assetId, "PM_SCHEDULE") ?: onOpenCalendar(message.assetId)
        "OPEN_PLANT_HEALTH_SERVICE" ->
            onOpenPlantHealth?.invoke(message.assetId, "MAJOR_SERVICE") ?: onOpenCalendar(message.assetId)
        "OPEN_PLANT_HEALTH_SHIFT" ->
            onOpenPlantHealth?.invoke(message.assetId, "SHIFT_LOG") ?: onOpenCalendar(message.assetId)
        "OPEN_INVENTORY_QUEUE", "CREATE_INVENTORY_REQUEST" -> onOpenInventoryQueue()
        "CREATE_WORK_ORDER" ->
            onOpenPlantHealth?.invoke(message.assetId, "OVERVIEW") ?: onOpenAdminPrompts(message.assetId)
        "IMPORT_APPROVED_PARTS" -> message.jobCardId?.let(onImportApprovedPartsFromChat)
        "CREATE_REPLACEMENT_JOB_CARD",
        "ASSIGN_TECHNICIAN",
        "REVIEW_AUTO_HEAD_SCHEDULE",
        "OPEN_ADMIN_PROMPTS",
        -> onOpenAdminPrompts(message.assetId)
        else -> onOpenCalendar(message.assetId)
    }
}

@Preview(name = "Asset Channels — Service Assistant Theme", showBackground = true, widthDp = 412, heightDp = 760)
@Composable
fun AssetChannelsThemePreview() {
    PurveyorTheme {
        val sampleChannels = listOf(
            AssetChatChannel(
                channelId = "job-jc-20261212-110",
                assetId = "",
                channelName = "job-jc-20261212-110",
                siteName = "Limuru Bottling Plant",
                systemType = "RO Plant",
                channelScope = "JOB_CARD",
                jobCardNo = "jc-20261212-110",
            ),
            AssetChatChannel(
                channelId = "job-jc-20261212-111",
                assetId = "",
                channelName = "job-jc-20261212-111",
                siteName = "Limuru Bottling Plant",
                systemType = "RO Plant",
                channelScope = "JOB_CARD",
                jobCardNo = "jc-20261212-111",
            ),
            AssetChatChannel(
                channelId = "asset-RO-PLANT-04",
                assetId = "RO-PLANT-04",
                channelName = "job-jc-20261212-112",
                siteName = "Limuru Bottling Plant",
                systemType = "RO Plant",
                channelScope = "ASSET",
            ),
            AssetChatChannel(
                channelId = "job-jc-20261212-113",
                assetId = "",
                channelName = "job-jc-20261212-113",
                siteName = "Limuru Bottling Plant",
                systemType = "RO Plant",
                channelScope = "JOB_CARD",
                jobCardNo = "jc-20261212-113",
            ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PurveyorBrandColors.Canvas)
                .padding(16.dp),
        ) {
            ChannelsListScreen(
                state = AssetChatUiState(
                    viewerRole = ChatViewerRole.TECHNICIAN,
                    channels = sampleChannels,
                    statusBanner = "Channel synchronized with Purveyor server.",
                ),
                activeChannelIdHint = "asset-RO-PLANT-04",
                onOpenChannel = {},
                onSyncNow = {},
            )
        }
    }
}

@Preview(name = "Asset Channel Chat — Service Assistant Theme", showBackground = true, widthDp = 412, heightDp = 860)
@Composable
fun AssetChannelThemePreview() {
    PurveyorTheme {
        val channel = AssetChatChannel(
            channelId = "asset-RO-LIMURU-02",
            assetId = "RO-LIMURU",
            channelName = "RO-LIMURU-02",
            siteName = "Limuru Bottling Plant",
            systemType = "RO Plant",
        )
        val sampleJobs = listOf(
            JobCard(
                id = "jc-101",
                jobCardNo = "JC-20261212-101",
                assetId = "RO-LIMURU",
                assetName = "Commercial RO Bottling Plant",
                systemType = "RO Plant",
                clientName = "Limuru Bottling",
                erpnextCustomerId = "CUST-01",
                siteName = "Limuru Bottling Plant",
                siteLocation = "Limuru",
                scheduledTimeLabel = "09:00",
                jobType = JobType.QUARTERLY_PREVENTIVE,
                urgency = JobUrgency.NORMAL,
                status = JobCardStatus.IN_PROGRESS,
                idempotencyKey = "idem-jc-101",
            ),
            JobCard(
                id = "jc-102",
                jobCardNo = "JC-20261212-102",
                assetId = "RO-LIMURU",
                assetName = "Commercial RO Bottling Plant",
                systemType = "RO Plant",
                clientName = "Limuru Bottling",
                erpnextCustomerId = "CUST-01",
                siteName = "Limuru Bottling Plant",
                siteLocation = "Limuru",
                scheduledTimeLabel = "14:00",
                jobType = JobType.INSTALLATION_COMMISSIONING,
                urgency = JobUrgency.HIGH,
                status = JobCardStatus.ASSIGNED,
                idempotencyKey = "idem-jc-102",
            ),
        )
        val sampleMessages = listOf(
            ChatMessage(
                messageId = "msg-engine-1",
                idempotencyKey = "idem-engine-1",
                channelId = channel.channelId,
                assetId = channel.assetId,
                senderType = ChatSenderType.ENGINE_PROGRAM,
                senderId = "engine",
                senderName = "Purveyor Engine",
                senderRoleBadge = "Engine",
                messageKind = ChatMessageKind.ASSET_COMMISSIONED_CARD,
                bodyText = "Asset Commissioned: Commercial RO Bottling Plant 1000 LPH (Line 2) (RO-LIMURU-02) at Limuru Bottling Plant - 3 filters unit(s) (2 Auto / 1 Manual) - 4 operator checklist item(s) (1 chemical tank monitor(s)) - Baseline: 0.00 m3",
                structuredPayloadJson = """{"card_title":"Asset Commissioned: Commercial RO Bottling Plant 1000 LPH (Line 2)","operator_checklist_count":4}""",
                occurredAtDeviceIsoUtc = "2026-12-12T05:00:00Z",
                syncStatus = ChatSyncStatus.SYNCED,
            ),
            ChatMessage(
                messageId = "msg-admin-1",
                idempotencyKey = "idem-admin-1",
                channelId = channel.channelId,
                assetId = channel.assetId,
                senderType = ChatSenderType.HUMAN_ADMIN,
                senderId = "admin-1",
                senderName = "Admin",
                senderRoleBadge = "Admin",
                messageKind = ChatMessageKind.PHOTO_NOTE,
                bodyText = "Love the work you did here",
                attachmentLocalUri = "content://purveyor/preview-before.jpg",
                structuredPayloadJson = """{"photo_tag":"Before work","file_size_bytes":100,"visibility":"Shared_Asset_Thread"}""",
                occurredAtDeviceIsoUtc = "2026-12-12T05:06:00Z",
                syncStatus = ChatSyncStatus.SYNCED,
            ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PurveyorBrandColors.Canvas)
                .padding(14.dp),
        ) {
            AssetChannelScreen(
                state = AssetChatUiState(
                    viewerRole = ChatViewerRole.TECHNICIAN,
                    activeChannel = channel,
                    activeChannelJobCards = sampleJobs,
                    messages = sampleMessages,
                    statusBanner = "Channel synchronized with Purveyor server",
                ),
                onBackToChannels = {},
                onOpenJobThread = { _, _ -> },
                onOpenJobCard = {},
                onOpenCalendar = {},
                onOpenMeterCamera = {},
                onOpenAdminPrompts = {},
                onComposerTextChange = {},
                onAttachSamplePhoto = {},
                onOpenRequestParts = {},
                onClearAttachment = {},
                onSelectTaggedJobCard = {},
                onSend = {},
                onSyncNow = {},
                onLogFollowUpCall = {},
            )
        }
    }
}
