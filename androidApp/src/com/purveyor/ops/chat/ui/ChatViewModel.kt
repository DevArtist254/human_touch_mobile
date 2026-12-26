package com.purveyor.ops.chat.ui

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.domain.LocalEngineChatCardFactory
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class ChatScreenDestination {
    CHANNELS_LIST,
    ASSET_CHANNEL,
    JOB_CARD_THREAD,
}

data class AssetChatUiState(
    val viewerRole: ChatViewerRole = ChatViewerRole.TECHNICIAN,
    val scopedAssetId: String? = null,
    val currentSubjectId: String = "tech_001",
    val destination: ChatScreenDestination = ChatScreenDestination.CHANNELS_LIST,
    val channels: List<AssetChatChannel> = emptyList(),
    val activeChannel: AssetChatChannel? = null,
    val activeJobCardId: String? = null,
    val activeChannelJobCards: List<JobCard> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val composerText: String = "",
    val pendingAttachmentUri: String? = null,
    val taggedJobCardId: String? = null,
    val pendingSyncCount: Int = 0,
    val statusBanner: String? = null,
) {
    val canNavigateBack: Boolean
        get() = destination == ChatScreenDestination.JOB_CARD_THREAD ||
            (destination == ChatScreenDestination.ASSET_CHANNEL && !viewerRole.isSingleAssetScoped)
}

/**
 * Unidirectional StateFlow controller for Purveyor's Slack-style Asset & Job Card Chat Layer.
 * Enforces single-asset channel locking and billing redaction for QR-scoped Operator/Client sessions
 * while keeping Technicians/Admins synchronized with Engine Program cards and Job Card threads.
 */
class ChatViewModel(
    private val chatRepository: AssetChatRepository,
    private val jobCardRepository: JobCardRepository,
    private val volumeRepository: VolumeLifecycleRepository,
    private val adminPromptRepository: AdminPromptRepository,
    private val clock: TimeAuthorityClock,
    initialViewerRole: ChatViewerRole = ChatViewerRole.TECHNICIAN,
    initialScopedAssetId: String? = null,
    initialSubjectId: String = "tech_001",
    private val seedDemoCardsIfEmpty: Boolean = true,
) {
    private val _uiState = MutableStateFlow(
        AssetChatUiState(
            viewerRole = initialViewerRole,
            scopedAssetId = if (initialViewerRole.isSingleAssetScoped) initialScopedAssetId else null,
            currentSubjectId = initialSubjectId,
            destination = if (initialViewerRole.isSingleAssetScoped) {
                ChatScreenDestination.ASSET_CHANNEL
            } else {
                ChatScreenDestination.CHANNELS_LIST
            },
        ),
    )
    val uiState: StateFlow<AssetChatUiState> = _uiState.asStateFlow()

    init {
        if (seedDemoCardsIfEmpty) {
            seedInitialEngineCardsIfEmpty()
        } else {
            chatRepository.store.deleteMessageByIdempotencyKey("seed-chat-call-ro1")
            chatRepository.store.deleteMessageByIdempotencyKey("seed-chat-head-ro1")
        }
        refreshLocalProjection()
    }

    fun configureScope(
        viewerRole: ChatViewerRole,
        scopedAssetId: String?,
        subjectId: String = _uiState.value.currentSubjectId,
    ) {
        val enforcedAsset = if (viewerRole.isSingleAssetScoped) scopedAssetId else null
        if (!enforcedAsset.isNullOrBlank()) {
            chatRepository.ensureChannel(assetId = enforcedAsset)
        }
        _uiState.update { state ->
            val targetDest = if (viewerRole.isSingleAssetScoped) {
                ChatScreenDestination.ASSET_CHANNEL
            } else {
                ChatScreenDestination.CHANNELS_LIST
            }
            val targetChannelId = enforcedAsset?.let(ChatPrivacyRedactor::channelIdForAsset)
            state.copy(
                viewerRole = viewerRole,
                scopedAssetId = enforcedAsset,
                currentSubjectId = subjectId,
                destination = targetDest,
                activeChannel = targetChannelId?.let { chatRepository.store.getChannel(it) },
                activeJobCardId = null,
                taggedJobCardId = null,
            )
        }
        refreshLocalProjection()
    }

    fun openChannelsList() {
        if (_uiState.value.viewerRole.isSingleAssetScoped) return
        _uiState.update {
            it.copy(
                destination = ChatScreenDestination.CHANNELS_LIST,
                activeJobCardId = null,
            )
        }
        refreshLocalProjection()
    }

    fun openChannel(channelId: String) {
        val state = _uiState.value
        val channel = chatRepository.store.getChannel(channelId) ?: return
        if (state.viewerRole.isSingleAssetScoped && channel.assetId != state.scopedAssetId) {
            _uiState.update { it.copy(statusBanner = "Access denied: channel restricted to ${state.scopedAssetId}.") }
            return
        }
        _uiState.update {
            it.copy(
                destination = ChatScreenDestination.ASSET_CHANNEL,
                activeChannel = channel,
                activeJobCardId = null,
                taggedJobCardId = null,
                statusBanner = null,
            )
        }
        refreshLocalProjection()
    }

    fun openAssetChannel(assetId: String) {
        val cleanId = assetId.trim()
        if (cleanId.isEmpty()) return
        val state = _uiState.value
        if (state.viewerRole.isSingleAssetScoped && cleanId != state.scopedAssetId) {
            _uiState.update { it.copy(statusBanner = "Access denied: channel restricted to ${state.scopedAssetId}.") }
            return
        }
        val channel = chatRepository.ensureChannel(assetId = cleanId)
        _uiState.update {
            it.copy(
                destination = ChatScreenDestination.ASSET_CHANNEL,
                activeChannel = channel,
                activeJobCardId = null,
                taggedJobCardId = null,
                statusBanner = null,
            )
        }
        refreshLocalProjection()
    }

    fun openJobCardThread(channelId: String, jobCardId: String) {
        val state = _uiState.value
        val channel = chatRepository.store.getChannel(channelId) ?: return
        if (state.viewerRole.isSingleAssetScoped && channel.assetId != state.scopedAssetId) {
            return
        }
        _uiState.update {
            it.copy(
                destination = ChatScreenDestination.JOB_CARD_THREAD,
                activeChannel = channel,
                activeJobCardId = jobCardId,
                taggedJobCardId = jobCardId,
                statusBanner = null,
            )
        }
        refreshLocalProjection()
    }

    fun exitJobCardThread() {
        _uiState.update {
            it.copy(
                destination = ChatScreenDestination.ASSET_CHANNEL,
                activeJobCardId = null,
                taggedJobCardId = null,
            )
        }
        refreshLocalProjection()
    }

    /**
     * Handles native Android Back navigation inside the Asset & Job Card Chat module:
     * `JOB_CARD_THREAD -> ASSET_CHANNEL -> CHANNELS_LIST` (Technicians/Admins).
     * Returns `false` when already at the root chat destination so the parent tab stack can pop.
     */
    fun navigateBack(): Boolean {
        val state = _uiState.value
        return when (state.destination) {
            ChatScreenDestination.JOB_CARD_THREAD -> {
                exitJobCardThread()
                true
            }
            ChatScreenDestination.ASSET_CHANNEL -> {
                if (state.viewerRole.isSingleAssetScoped) {
                    false
                } else {
                    openChannelsList()
                    true
                }
            }
            ChatScreenDestination.CHANNELS_LIST -> false
        }
    }

    fun updateComposerText(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun attachPhoto(localUri: String) {
        _uiState.update { it.copy(pendingAttachmentUri = localUri) }
    }

    fun clearAttachment() {
        _uiState.update { it.copy(pendingAttachmentUri = null) }
    }

    fun setTaggedJobCard(jobCardId: String?) {
        _uiState.update { it.copy(taggedJobCardId = jobCardId) }
    }

    /**
     * Composes a human message/photo note offline-first into Room with an idempotency key.
     * Displays `Queued • Will sync` until flushed to backend.
     */
    fun sendMessage(
        accessToken: String? = null,
        deviceId: String? = null,
        idempotencyKey: String? = null,
    ): ChatMessage? {
        val state = _uiState.value
        val channel = state.activeChannel ?: state.channels.firstOrNull() ?: return null
        if (state.viewerRole.isSingleAssetScoped && channel.assetId != state.scopedAssetId) {
            return null
        }
        val text = state.composerText.trim()
        val attachment = state.pendingAttachmentUri
        if (text.isBlank() && attachment.isNullOrBlank()) return null

        val targetJobId = if (state.destination == ChatScreenDestination.JOB_CARD_THREAD) {
            state.activeJobCardId
        } else {
            state.taggedJobCardId
        }

        val senderName = when (state.viewerRole) {
            ChatViewerRole.ADMIN -> "Purveyor Admin"
            ChatViewerRole.INVENTORY_MANAGER -> "Inventory Manager (${state.currentSubjectId})"
            ChatViewerRole.TECHNICIAN -> "Technician (${state.currentSubjectId})"
            ChatViewerRole.OPERATOR -> "Site Operator (${state.currentSubjectId})"
            ChatViewerRole.CLIENT_SIGNER -> "Client (${state.currentSubjectId})"
        }

        val sent = if (idempotencyKey != null) {
            chatRepository.sendHumanMessage(
                assetId = channel.assetId,
                senderType = state.viewerRole.senderType,
                senderId = state.currentSubjectId,
                senderName = senderName,
                senderRoleBadge = state.viewerRole.roleBadge,
                bodyText = text.ifBlank { "Photo attachment" },
                occurredAtDeviceIsoUtc = clock.estimatedServerTimestampIsoUtc(),
                monotonicElapsedMs = clock.monotonicElapsedMs(),
                jobCardId = targetJobId,
                attachmentLocalUri = attachment,
                idempotencyKey = idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
        } else {
            chatRepository.sendHumanMessage(
                assetId = channel.assetId,
                senderType = state.viewerRole.senderType,
                senderId = state.currentSubjectId,
                senderName = senderName,
                senderRoleBadge = state.viewerRole.roleBadge,
                bodyText = text.ifBlank { "Photo attachment" },
                occurredAtDeviceIsoUtc = clock.estimatedServerTimestampIsoUtc(),
                monotonicElapsedMs = clock.monotonicElapsedMs(),
                jobCardId = targetJobId,
                attachmentLocalUri = attachment,
                accessToken = accessToken,
                deviceId = deviceId,
            )
        }

        _uiState.update {
            it.copy(
                composerText = "",
                pendingAttachmentUri = null,
                statusBanner = if (!accessToken.isNullOrBlank()) {
                    "Sending message…"
                } else {
                    "Saved locally (${sent.syncStatus.label})."
                },
            )
        }
        refreshLocalProjection()
        return sent
    }

    fun emitFollowUpCallReminder(
        assetId: String,
        contactName: String,
        reason: String,
        jobCardId: String? = null,
    ) {
        if (_uiState.value.viewerRole.isSingleAssetScoped) return
        val card = LocalEngineChatCardFactory.followUpCallReminder(
            assetId = assetId,
            contactName = contactName,
            reason = reason,
            occurredAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            jobCardId = jobCardId,
        )
        chatRepository.saveEngineMessage(card)
        _uiState.update { it.copy(statusBanner = "Follow-Up Call Reminder posted by Purveyor Engine.") }
        refreshLocalProjection()
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun close() {
        ioScope.cancel()
    }

    fun syncNowAsync(accessToken: String? = null, deviceId: String? = null) {
        _uiState.update { it.copy(statusBanner = "Syncing chat messages…") }
        ioScope.launch {
            syncNow(accessToken = accessToken, deviceId = deviceId)
        }
    }

    fun syncNow(accessToken: String? = null, deviceId: String? = null) {
        val flush = chatRepository.flushPendingMessages(accessToken = accessToken, deviceId = deviceId)
        val pulledChannels = chatRepository.pullRemoteChannels(
            accessToken = accessToken,
            deviceId = deviceId,
        )
        val activeId = _uiState.value.activeChannel?.channelId
            ?: chatRepository.listChannels().firstOrNull()?.channelId
        val pulledMessages = if (activeId != null) {
            chatRepository.pullRemoteChannelMessages(
                channelId = activeId,
                jobCardId = if (_uiState.value.destination == ChatScreenDestination.JOB_CARD_THREAD) {
                    _uiState.value.activeJobCardId
                } else {
                    null
                },
                accessToken = accessToken,
                deviceId = deviceId,
                refreshChannels = false,
            )
        } else {
            false
        }
        val pulled = pulledMessages || pulledChannels
        val banner = when {
            flush.failedCount > 0 ->
                "Offline fallback: ${flush.remainingPending} message(s) saved locally and will retry."
            flush.syncedCount > 0 ->
                "Synced ${flush.syncedCount} message(s)" +
                    (if (flush.duplicateCount > 0) " (${flush.duplicateCount} deduplicated)." else ".")
            pulled -> "Channel synchronized with Purveyor server."
            else -> if (flush.remainingPending == 0) {
                "Channel up to date."
            } else {
                "Pending sync: ${flush.remainingPending} message(s)."
            }
        }
        _uiState.update { it.copy(statusBanner = banner) }
        refreshLocalProjection()
    }

    /**
     * Reconciles local chat channels and messages immediately when Admin deletes a Job Card:
     * - Standalone JOB_CARD channels (`#job-<no>`) are removed locally along with their messages.
     * - Shared ASSET channels (`#asset-<id>`) drop stale automated cards for that Job Card and
     *   sync the server's deletion notice card.
     */
    fun handleJobCardDeleted(
        jobCardId: String,
        channelId: String?,
        channelScope: String?,
        channelDeleted: Boolean,
        accessToken: String? = null,
        deviceId: String? = null,
    ) {
        val isStandaloneDeleted = channelDeleted || channelScope.equals("JOB_CARD", ignoreCase = true)
        if (isStandaloneDeleted) {
            chatRepository.deleteStandaloneChannelsForJobCard(jobCardId = jobCardId, channelId = channelId)
            _uiState.update { state ->
                val activeRemoved = state.activeChannel != null && (
                    (!channelId.isNullOrBlank() && state.activeChannel.channelId == channelId) ||
                        (state.activeChannel.channelScope == "JOB_CARD" && state.activeChannel.jobCardId == jobCardId)
                    )
                if (activeRemoved) {
                    state.copy(
                        destination = if (state.viewerRole.isSingleAssetScoped) {
                            ChatScreenDestination.ASSET_CHANNEL
                        } else {
                            ChatScreenDestination.CHANNELS_LIST
                        },
                        activeChannel = null,
                        activeJobCardId = null,
                        taggedJobCardId = null,
                        statusBanner = "Job Card channel was deleted by Admin.",
                    )
                } else {
                    state
                }
            }
            refreshLocalProjection()
        } else {
            chatRepository.purgeDeletedJobCardFromAssetChannel(jobCardId)
            _uiState.update { state ->
                if (state.activeJobCardId == jobCardId) {
                    state.copy(
                        destination = ChatScreenDestination.ASSET_CHANNEL,
                        activeJobCardId = null,
                        taggedJobCardId = if (state.taggedJobCardId == jobCardId) null else state.taggedJobCardId,
                        statusBanner = "Job Card was deleted by Admin.",
                    )
                } else {
                    state
                }
            }
            refreshLocalProjection()
            if (!accessToken.isNullOrBlank()) {
                syncNowAsync(accessToken = accessToken, deviceId = deviceId)
            }
        }
    }

    fun refreshLocalProjection() {
        val state = _uiState.value
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val jobs = jobCardRepository.listJobCards()
        val rawPrompts = adminPromptRepository.listPrompts(assetId = null, includeResolved = true)
        val prompts = if (state.viewerRole == ChatViewerRole.TECHNICIAN) {
            val activeAssignedAssets = jobs
                .filter {
                    it.status != com.purveyor.ops.jobcard.domain.JobCardStatus.COMPLETED &&
                        it.assetId.isNotBlank()
                }
                .map { it.assetId.trim() }
                .toSet()
            rawPrompts.filter { it.assetId.trim() in activeAssignedAssets }
        } else {
            rawPrompts
        }

        val knownAssets = linkedSetOf<String>()
        state.scopedAssetId?.let { knownAssets.add(it) }
        if (seedDemoCardsIfEmpty) {
            knownAssets.add("RO-PLANT-01")
        }
        jobs.map { it.assetId }.filter { it.isNotBlank() }.forEach { knownAssets.add(it) }
        prompts.map { it.assetId }.filter { it.isNotBlank() }.forEach { knownAssets.add(it) }
        chatRepository.listChannels().map { it.assetId }.filter { it.isNotBlank() }.forEach { knownAssets.add(it) }

        val readings = knownAssets.flatMap { asset ->
            volumeRepository.listReadings(assetId = asset, filterUnitId = null)
        }.distinctBy { it.readingId }

        chatRepository.ingestLocalOperationalEvents(
            jobCards = jobs,
            volumeReadings = readings,
            adminPrompts = prompts,
            fallbackNowIsoUtc = nowIso,
        )

        val visibleChannels = ChatPrivacyRedactor.filterChannelsForViewer(
            channels = chatRepository.listChannels(),
            viewerRole = state.viewerRole,
            scopedAssetId = state.scopedAssetId,
        )

        val resolvedChannel = when {
            state.viewerRole.isSingleAssetScoped -> visibleChannels.firstOrNull()
            state.activeChannel != null -> visibleChannels.firstOrNull { it.channelId == state.activeChannel.channelId }
                ?: visibleChannels.firstOrNull()
            else -> visibleChannels.firstOrNull()
        }

        val activeChannelJobs = if (resolvedChannel != null) {
            jobs.filter { it.assetId == resolvedChannel.assetId }
        } else {
            emptyList()
        }

        val rawMessages = if (resolvedChannel != null) {
            val threadId = if (state.destination == ChatScreenDestination.JOB_CARD_THREAD) {
                state.activeJobCardId
            } else {
                null
            }
            chatRepository.listMessages(resolvedChannel.channelId, jobCardId = threadId)
        } else {
            emptyList()
        }

        val redactedMessages = ChatPrivacyRedactor.filterMessagesForViewer(
            rawMessages,
            state.viewerRole,
        )

        _uiState.update {
            it.copy(
                channels = visibleChannels,
                activeChannel = resolvedChannel,
                activeChannelJobCards = activeChannelJobs,
                messages = redactedMessages,
                pendingSyncCount = chatRepository.pendingCount(),
            )
        }
    }

    private fun seedInitialEngineCardsIfEmpty() {
        // Prune legacy duplicate seed card on existing devices so only 1 local template card remains.
        chatRepository.store.deleteMessageByIdempotencyKey("seed-chat-call-ro1")
        val chId = ChatPrivacyRedactor.channelIdForAsset("RO-PLANT-01")
        if (chatRepository.listMessages(chId).isNotEmpty()) return
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        chatRepository.ensureChannel(
            assetId = "RO-PLANT-01",
            channelName = "ro-1000lph-nairobi-west",
            siteName = "Nairobi West Plant",
            systemType = "RO Plant",
        )
        val backwashPayload = JSONObject()
            .put("card_title", "Bi-Weekly Auto-Head Check Due")
            .put("head_type", "AUTOMATIC")
            .put("cycle_count", 14)
            .put("recommended_schedule", "WEEKLY")
            .put("quick_action", "OPEN_ADMIN_PROMPTS")
            .put("quick_action_label", "Review Auto-Head Check")
        chatRepository.saveEngineMessage(
            ChatMessage(
                messageId = "seed-chat-head-ro1",
                idempotencyKey = "seed-chat-head-ro1",
                channelId = chId,
                assetId = "RO-PLANT-01",
                senderType = ChatSenderType.ENGINE_PROGRAM,
                senderId = "purveyor_engine",
                senderName = "Purveyor Engine",
                senderRoleBadge = "Engine",
                messageKind = ChatMessageKind.BACKWASH_OR_HEAD_CARD,
                bodyText = "Automatic head accrued 14 backwash cycles — Bi-Weekly timer inspection recommended.",
                structuredPayloadJson = backwashPayload.toString(),
                occurredAtDeviceIsoUtc = nowIso,
                serverReceivedAtIsoUtc = nowIso,
                syncStatus = ChatSyncStatus.SYNCED,
            ),
        )
    }
}
