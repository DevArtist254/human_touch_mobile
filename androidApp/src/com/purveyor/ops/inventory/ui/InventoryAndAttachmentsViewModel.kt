package com.purveyor.ops.inventory.ui

import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.inventory.data.InventoryAndAttachmentRepository
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.ErpNextCatalogItem
import com.purveyor.ops.inventory.domain.InventoryDecisionAction
import com.purveyor.ops.inventory.domain.InventoryFulfillmentMode
import com.purveyor.ops.inventory.domain.InventoryLineDecision
import com.purveyor.ops.inventory.domain.InventoryPartRequest
import com.purveyor.ops.inventory.domain.InventoryRequestLine
import com.purveyor.ops.inventory.domain.InventoryRequestUrgency
import com.purveyor.ops.inventory.domain.JobAttachment
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.PartUsedItem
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
import java.util.UUID

data class InventoryAndAttachmentsUiState(
    val viewerRole: ChatViewerRole = ChatViewerRole.TECHNICIAN,
    val scopedAssetId: String? = null,
    val actorId: String = "tech_001",
    val actorName: String = "Field Technician",
    val attachments: List<JobAttachment> = emptyList(),
    val inventoryRequests: List<InventoryPartRequest> = emptyList(),
    val catalogQuery: String = "",
    val catalogResults: List<ErpNextCatalogItem> = emptyList(),
    val draftPhotoUris: List<String> = emptyList(),
    val selectedPhotoTag: PhotoTag = PhotoTag.FAULT_EVIDENCE,
    val photoCaption: String = "",
    val selectedVisibility: AttachmentVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
    val draftRequestLines: List<InventoryRequestLine> = emptyList(),
    val draftUrgency: InventoryRequestUrgency = InventoryRequestUrgency.IMMEDIATE_ON_SITE,
    val draftFulfillmentMode: InventoryFulfillmentMode = InventoryFulfillmentMode.TECH_PICKUP,
    val draftRequestNotes: String = "",
    val draftReferencePhotoIds: Set<String> = emptySet(),
    val zoomedAttachment: JobAttachment? = null,
    val pendingSyncCount: Int = 0,
    val statusBanner: String? = null,
)

class InventoryAndAttachmentsViewModel(
    private val repository: InventoryAndAttachmentRepository,
    private val clock: TimeAuthorityClock,
    private val onChatFeedMutated: () -> Unit = {},
) {
    private val _uiState = MutableStateFlow(
        InventoryAndAttachmentsUiState(
            catalogResults = repository.searchCatalog(""),
            pendingSyncCount = repository.pendingSyncCount(),
        ),
    )
    val uiState: StateFlow<InventoryAndAttachmentsUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun configureScope(
        viewerRole: ChatViewerRole,
        scopedAssetId: String?,
        actorId: String,
        actorName: String = viewerRole.wireName,
    ) {
        val enforcedScope = if (viewerRole.isSingleAssetScoped) scopedAssetId else null
        _uiState.update {
            it.copy(
                viewerRole = viewerRole,
                scopedAssetId = enforcedScope,
                actorId = actorId,
                actorName = actorName,
                selectedVisibility = if (viewerRole.isSingleAssetScoped) {
                    AttachmentVisibility.SHARED_ASSET_THREAD
                } else {
                    it.selectedVisibility
                },
            )
        }
        refresh()
    }

    fun refresh() {
        val current = _uiState.value
        val visibleAttachments = repository.listAttachmentsForViewer(
            viewerRole = current.viewerRole,
            scopedAssetId = current.scopedAssetId,
        )
        val requests = if (current.viewerRole.isSingleAssetScoped) {
            emptyList()
        } else {
            repository.listInventoryRequests()
        }
        _uiState.update {
            it.copy(
                attachments = visibleAttachments,
                inventoryRequests = requests,
                catalogResults = repository.searchCatalog(it.catalogQuery),
                pendingSyncCount = repository.pendingSyncCount(),
            )
        }
    }

    // --- Photo Attachment Sheet State ---

    fun addDraftPhotoUri(uri: String) {
        if (uri.isBlank()) return
        _uiState.update { it.copy(draftPhotoUris = (it.draftPhotoUris + uri).distinct()) }
    }

    fun removeDraftPhotoUri(uri: String) {
        _uiState.update { it.copy(draftPhotoUris = it.draftPhotoUris.filterNot { u -> u == uri }) }
    }

    fun selectPhotoTag(tag: PhotoTag) {
        _uiState.update { state ->
            val defaultVis = if (tag == PhotoTag.RECEIPT && !state.viewerRole.isSingleAssetScoped) {
                AttachmentVisibility.INTERNAL_OPS_ONLY
            } else {
                state.selectedVisibility
            }
            state.copy(selectedPhotoTag = tag, selectedVisibility = defaultVis)
        }
    }

    fun updatePhotoCaption(caption: String) {
        _uiState.update { it.copy(photoCaption = caption) }
    }

    fun selectVisibility(visibility: AttachmentVisibility) {
        val state = _uiState.value
        val enforced = if (state.viewerRole.isSingleAssetScoped) {
            AttachmentVisibility.SHARED_ASSET_THREAD
        } else {
            visibility
        }
        _uiState.update { it.copy(selectedVisibility = enforced) }
    }

    fun submitDraftPhotos(
        assetId: String,
        jobCardId: String?,
        accessToken: String? = null,
        deviceId: String? = null,
        autoSync: Boolean = false,
    ): List<JobAttachment> {
        val state = _uiState.value
        if (state.viewerRole.isSingleAssetScoped && state.scopedAssetId != assetId) {
            _uiState.update { it.copy(statusBanner = "Blocked: Session is locked to ${state.scopedAssetId}") }
            return emptyList()
        }
        val uris = state.draftPhotoUris.ifEmpty {
            listOf("content://purveyor/camera/${assetId}_${clock.monotonicElapsedMs()}.jpg")
        }
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val queued = uris.map { uri ->
            repository.queueJobPhotoAttachment(
                assetId = assetId,
                jobCardId = jobCardId,
                viewerRole = state.viewerRole,
                actorId = state.actorId,
                actorName = state.actorName,
                photoTag = state.selectedPhotoTag,
                caption = state.photoCaption.trim(),
                localFileUri = uri,
                requestedVisibility = state.selectedVisibility,
                capturedAtDeviceIsoUtc = nowIso,
                monotonicElapsedMs = monoMs,
                accessToken = accessToken,
                deviceId = deviceId,
            )
        }
        _uiState.update {
            it.copy(
                draftPhotoUris = emptyList(),
                photoCaption = "",
                statusBanner = if (autoSync && !accessToken.isNullOrBlank()) {
                    "Uploading ${queued.size} ${state.selectedPhotoTag.label} photo(s)…"
                } else {
                    "Saved ${queued.size} ${state.selectedPhotoTag.label} photo(s) — pending sync."
                },
            )
        }
        refresh()
        onChatFeedMutated()
        if (autoSync && !accessToken.isNullOrBlank()) {
            syncPendingAsync(accessToken = accessToken, deviceId = deviceId)
        }
        return queued
    }

    /**
     * Auto-shares a 30-second Work Done verification video clip directly onto the job/asset's
     * shared channel and uploads the MP4 bytes immediately when online.
     */
    fun shareWorkDoneVideoClipToChannel(
        assetId: String,
        jobCardId: String,
        taskTitle: String,
        localVideoPath: String,
        durationSec: Int,
        accessToken: String? = null,
        deviceId: String? = null,
    ): JobAttachment? {
        val state = _uiState.value
        val targetAsset = assetId.ifBlank { jobCardId }
        if (state.viewerRole.isSingleAssetScoped && state.scopedAssetId != targetAsset) {
            _uiState.update { it.copy(statusBanner = "Blocked: Session is locked to ${state.scopedAssetId}") }
            return null
        }
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val monoMs = clock.monotonicElapsedMs()
        val attachment = repository.queueJobPhotoAttachment(
            assetId = targetAsset,
            jobCardId = jobCardId,
            viewerRole = state.viewerRole,
            actorId = state.actorId,
            actorName = state.actorName,
            photoTag = PhotoTag.AFTER_WORK,
            caption = "Work Done Video Clip (${durationSec}s): $taskTitle",
            localFileUri = localVideoPath,
            requestedVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
            capturedAtDeviceIsoUtc = nowIso,
            monotonicElapsedMs = monoMs,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        _uiState.update {
            it.copy(
                statusBanner = if (!accessToken.isNullOrBlank()) {
                    "Sharing ${durationSec}s work-done video clip to channel…"
                } else {
                    "Saved ${durationSec}s work-done video clip — queued to share on channel."
                },
            )
        }
        refresh()
        onChatFeedMutated()
        if (!accessToken.isNullOrBlank()) {
            syncPendingAsync(accessToken = accessToken, deviceId = deviceId)
        }
        return attachment
    }

    fun openZoomViewer(attachment: JobAttachment) {
        _uiState.update { it.copy(zoomedAttachment = attachment) }
    }

    fun closeZoomViewer() {
        _uiState.update { it.copy(zoomedAttachment = null) }
    }

    // --- Inventory Part Request Builder ---

    fun updateCatalogQuery(query: String) {
        _uiState.update {
            it.copy(
                catalogQuery = query,
                catalogResults = repository.searchCatalog(query),
            )
        }
    }

    fun addCatalogItemToDraft(
        item: ErpNextCatalogItem,
        qty: Double = 1.0,
        coverageHint: CoverageReason = CoverageReason.BILLABLE,
    ) {
        _uiState.update { state ->
            val existingIdx = state.draftRequestLines.indexOfFirst { it.erpnextItemCode == item.itemCode }
            val updated = if (existingIdx >= 0) {
                state.draftRequestLines.toMutableList().also { list ->
                    val current = list[existingIdx]
                    list[existingIdx] = current.copy(requestedQty = current.requestedQty + qty)
                }
            } else {
                state.draftRequestLines + InventoryRequestLine(
                    lineId = "line-${UUID.randomUUID().toString().take(8)}",
                    erpnextItemCode = item.itemCode,
                    itemName = item.itemName,
                    requestedQty = qty.coerceAtLeast(1.0),
                    uom = item.uom,
                    warehouse = item.defaultWarehouse,
                    unitRateHint = item.unitRate,
                    isCustomUnlistedItem = false,
                    coverageHint = coverageHint,
                )
            }
            state.copy(draftRequestLines = updated)
        }
    }

    fun addCustomUnlistedItemToDraft(
        itemName: String,
        qty: Double = 1.0,
        uom: String = "Nos",
        coverageHint: CoverageReason = CoverageReason.BILLABLE,
    ) {
        if (itemName.isBlank()) return
        _uiState.update { state ->
            state.copy(
                draftRequestLines = state.draftRequestLines + InventoryRequestLine(
                    lineId = "line-${UUID.randomUUID().toString().take(8)}",
                    erpnextItemCode = null,
                    itemName = itemName.trim(),
                    requestedQty = qty.coerceAtLeast(1.0),
                    uom = uom.ifBlank { "Nos" },
                    isCustomUnlistedItem = true,
                    coverageHint = coverageHint,
                ),
            )
        }
    }

    fun updateDraftLineQty(lineId: String, delta: Double) {
        _uiState.update { state ->
            val updated = state.draftRequestLines.mapNotNull { line ->
                if (line.lineId != lineId) {
                    line
                } else {
                    val nextQty = line.requestedQty + delta
                    if (nextQty <= 0.0) null else line.copy(requestedQty = nextQty)
                }
            }
            state.copy(draftRequestLines = updated)
        }
    }

    fun updateDraftLineCoverage(lineId: String, coverage: CoverageReason) {
        _uiState.update { state ->
            state.copy(
                draftRequestLines = state.draftRequestLines.map { line ->
                    if (line.lineId == lineId) line.copy(coverageHint = coverage) else line
                },
            )
        }
    }

    fun selectDraftUrgency(urgency: InventoryRequestUrgency) {
        _uiState.update { it.copy(draftUrgency = urgency) }
    }

    fun selectDraftFulfillmentMode(mode: InventoryFulfillmentMode) {
        _uiState.update { it.copy(draftFulfillmentMode = mode) }
    }

    fun updateDraftRequestNotes(notes: String) {
        _uiState.update { it.copy(draftRequestNotes = notes) }
    }

    fun toggleReferencePhotoId(attachmentId: String) {
        _uiState.update { state ->
            val next = if (attachmentId in state.draftReferencePhotoIds) {
                state.draftReferencePhotoIds - attachmentId
            } else {
                state.draftReferencePhotoIds + attachmentId
            }
            state.copy(draftReferencePhotoIds = next)
        }
    }

    fun submitInventoryRequest(
        jobCardId: String,
        assetId: String,
        accessToken: String? = null,
        deviceId: String? = null,
        autoSync: Boolean = false,
    ): InventoryPartRequest? {
        val state = _uiState.value
        if (state.viewerRole.isSingleAssetScoped) {
            _uiState.update { it.copy(statusBanner = "Operators cannot submit internal inventory requests.") }
            return null
        }
        if (state.draftRequestLines.isEmpty()) {
            _uiState.update { it.copy(statusBanner = "Select at least one part or add a custom item.") }
            return null
        }
        val created = repository.queueInventoryPartRequest(
            jobCardId = jobCardId,
            assetId = assetId,
            requestedByTechId = state.actorId,
            requestedByName = state.actorName,
            urgency = state.draftUrgency,
            fulfillmentMode = state.draftFulfillmentMode,
            notes = state.draftRequestNotes.trim(),
            referencePhotoIds = state.draftReferencePhotoIds.toList(),
            lines = state.draftRequestLines,
            createdAtDeviceIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            accessToken = accessToken,
            deviceId = deviceId,
        )
        _uiState.update {
            it.copy(
                draftRequestLines = emptyList(),
                draftRequestNotes = "",
                draftReferencePhotoIds = emptySet(),
                statusBanner = if (autoSync && !accessToken.isNullOrBlank()) {
                    "Sending ${created.requestId} to Inventory Manager…"
                } else {
                    "Saved ${created.requestId} locally — pending sync."
                },
            )
        }
        refresh()
        onChatFeedMutated()
        if (autoSync && !accessToken.isNullOrBlank()) {
            syncPendingAsync(accessToken = accessToken, deviceId = deviceId)
        }
        return created
    }

    /**
     * Automatically queues & syncs an idempotent Inventory Parts Request when a technician's
     * pre-departure baseline quantity is less than what was ordered on the Job Card.
     * Shares the exact `pre-dep-shortfall-$jobCardId` idempotency key with the backend lock endpoint
     * so offline-first creation and server-side auto-creation deduplicate cleanly.
     */
    fun submitAutoShortfallInventoryRequest(
        jobCardId: String,
        jobCardNo: String,
        assetId: String,
        shortfallItems: List<JobPartOrderItem>,
        accessToken: String? = null,
        deviceId: String? = null,
    ): InventoryPartRequest? {
        val validShortfalls = shortfallItems.filter { it.hasShortfall }
        if (validShortfalls.isEmpty()) return null
        val state = _uiState.value
        val resolvedAssetId = assetId.trim().ifBlank { "JOB-${jobCardNo.ifBlank { jobCardId }}" }
        val lines = validShortfalls.mapIndexed { idx, item ->
            InventoryRequestLine(
                lineId = "sf-${jobCardId.takeLast(6)}-${idx + 1}",
                erpnextItemCode = item.erpnextItemCode.takeIf { it.isNotBlank() },
                itemName = item.itemName,
                requestedQty = item.shortfallQty,
                uom = item.uom.ifBlank { "Nos" },
                unitRateHint = item.dashboardUnitPrice.coerceAtLeast(item.erpUnitPrice),
                isCustomUnlistedItem = item.erpnextItemCode.isBlank(),
                coverageHint = item.coverageType,
            )
        }
        val summary = validShortfalls.joinToString(", ") { item ->
            "${item.itemName} (ordered ${item.orderedQty.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }}, " +
                "baseline ${item.qty.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }}, " +
                "shortfall ${item.shortfallQty.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }} ${item.uom})"
        }
        val created = repository.queueInventoryPartRequest(
            jobCardId = jobCardId,
            assetId = resolvedAssetId,
            requestedByTechId = state.actorId,
            requestedByName = state.actorName,
            urgency = InventoryRequestUrgency.IMMEDIATE_ON_SITE,
            fulfillmentMode = InventoryFulfillmentMode.TECH_PICKUP,
            notes = "Auto-triggered Pre-Departure Baseline Shortfall ($jobCardNo): $summary",
            referencePhotoIds = emptyList(),
            lines = lines,
            createdAtDeviceIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            idempotencyKey = "pre-dep-shortfall-$jobCardId",
            accessToken = accessToken,
            deviceId = deviceId,
        )
        _uiState.update {
            it.copy(
                statusBanner = "Auto-triggered Inventory Parts Request ${created.requestId} for ${validShortfalls.size} shortfall part(s).",
            )
        }
        refresh()
        onChatFeedMutated()
        if (!accessToken.isNullOrBlank()) {
            syncPendingAsync(accessToken = accessToken, deviceId = deviceId)
        }
        return created
    }

    // --- Inventory Manager Approval / Fulfillment Actions ---

    fun reviewInventoryRequest(
        requestId: String,
        action: InventoryDecisionAction,
        reviewNotes: String,
        warehouse: String? = null,
        lineDecisions: List<InventoryLineDecision> = emptyList(),
        reviewerRole: ChatViewerRole = ChatViewerRole.INVENTORY_MANAGER,
        reviewerId: String = "inv-mgr-01",
        reviewerName: String = "Inventory Manager",
    ): InventoryPartRequest {
        val updated = repository.applyInventoryManagerDecision(
            requestId = requestId,
            action = action,
            reviewerRole = reviewerRole,
            reviewerId = reviewerId,
            reviewerName = reviewerName,
            reviewNotes = reviewNotes,
            reviewedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            warehouse = warehouse,
            lineDecisions = lineDecisions,
            createErpNextMaterialRequest = true,
        )
        val mrSuffix = updated.erpnextMaterialRequestId?.let { " • ERPNext $it" } ?: ""
        _uiState.update {
            it.copy(statusBanner = "Request ${updated.requestId} -> ${updated.status.label}$mrSuffix")
        }
        refresh()
        onChatFeedMutated()
        return updated
    }

    fun approvedPartsForJobCard(jobCardId: String): List<PartUsedItem> =
        repository.approvedPartsForJobCard(jobCardId)

    fun attachmentsForJobCard(jobCardId: String): List<JobAttachment> {
        val state = _uiState.value
        return repository.listAttachmentsForViewer(
            viewerRole = state.viewerRole,
            scopedAssetId = state.scopedAssetId,
            jobCardId = jobCardId,
        )
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun close() {
        ioScope.cancel()
    }

    fun syncPendingAsync(
        accessToken: String? = null,
        deviceId: String? = null,
        adminApiKey: String? = null,
    ) {
        _uiState.update { it.copy(statusBanner = "Syncing photos & part requests…") }
        ioScope.launch {
            syncPendingNow(accessToken = accessToken, deviceId = deviceId, adminApiKey = adminApiKey)
        }
    }

    fun syncPendingNow(
        accessToken: String? = null,
        deviceId: String? = null,
        adminApiKey: String? = null,
    ) {
        val report = repository.flushPendingQueue(accessToken, deviceId, adminApiKey)
        _uiState.update {
            it.copy(
                pendingSyncCount = report.remainingPendingCount,
                statusBanner = when {
                    report.attachmentsFailed > 0 || report.requestsFailed > 0 ->
                        "Offline fallback: ${report.remainingPendingCount} item(s) saved locally and will retry when connected."
                    report.attachmentsSynced > 0 || report.requestsSynced > 0 ->
                        "Synced ${report.attachmentsSynced} photo(s) & ${report.requestsSynced} part request(s) with server."
                    else -> "All photos & part requests are up to date."
                },
            )
        }
        refresh()
        onChatFeedMutated()
    }

    fun syncFromBackendAsync(
        accessToken: String? = null,
        deviceId: String? = null,
        assetId: String? = null,
        adminApiKey: String? = null,
    ) {
        ioScope.launch {
            repository.syncFromBackend(
                accessToken = accessToken,
                deviceId = deviceId,
                assetId = assetId ?: _uiState.value.scopedAssetId,
                adminApiKey = adminApiKey,
            )
            refresh()
        }
    }
}
