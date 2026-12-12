package com.purveyor.ops.inventory.domain

import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.PartUsedItem
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

enum class PhotoTag(val wireName: String, val label: String) {
    BEFORE_WORK("Before_Work", "Before Work"),
    FAULT_EVIDENCE("Fault_Evidence", "Fault Evidence"),
    PART_NEEDED("Part_Needed", "Part Needed"),
    WORK_IN_PROGRESS("Work_In_Progress", "Work In Progress"),
    AFTER_WORK("After_Work", "After Work"),
    METER_READING("Meter_Reading", "Meter Reading"),
    RECEIPT("Receipt", "Receipt"),
    GENERAL("General", "General"),
    ;

    companion object {
        fun fromWireName(value: String): PhotoTag =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: GENERAL
    }
}

enum class AttachmentVisibility(val wireName: String, val label: String) {
    SHARED_ASSET_THREAD("Shared_Asset_Thread", "Shared Asset Thread"),
    INTERNAL_OPS_ONLY("Internal_Ops_Only", "Internal Ops Only"),
    ;

    companion object {
        fun fromWireName(value: String): AttachmentVisibility =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: SHARED_ASSET_THREAD
    }
}

enum class AttachmentUploadStatus(val wireName: String, val label: String) {
    QUEUED("Queued", "Pending Sync"),
    UPLOADING("Uploading", "Uploading"),
    SYNCED("Synced", "Synced"),
    FAILED("Failed", "Upload Failed"),
    ;

    companion object {
        fun fromWireName(value: String): AttachmentUploadStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: QUEUED
    }
}

data class JobAttachment(
    val attachmentId: String,
    val idempotencyKey: String,
    val assetId: String,
    val jobCardId: String? = null,
    val chatMessageId: String? = null,
    val uploadedById: String,
    val uploadedByRole: String,
    val photoTag: PhotoTag = PhotoTag.GENERAL,
    val caption: String = "",
    val localFileUri: String? = null,
    val compressedFileUri: String? = null,
    val remoteUrl: String? = null,
    val thumbnailUrl: String? = null,
    val fileSizeBytes: Int = 0,
    val sha256Hash: String? = null,
    val visibility: AttachmentVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
    val capturedAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long = 0L,
    val serverReceivedAtIsoUtc: String? = null,
    val uploadStatus: AttachmentUploadStatus = AttachmentUploadStatus.QUEUED,
)

enum class InventoryRequestUrgency(val wireName: String, val label: String) {
    IMMEDIATE_ON_SITE("Immediate_On_Site", "Immediate On-Site"),
    NEXT_VISIT("Next_Visit", "Next Visit"),
    SCHEDULED_REPLACEMENT("Scheduled_Replacement", "Scheduled"),
    ;

    companion object {
        fun fromWireName(value: String): InventoryRequestUrgency =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: IMMEDIATE_ON_SITE
    }
}

enum class InventoryFulfillmentMode(val wireName: String, val label: String) {
    TECH_PICKUP("Tech_Pickup", "Tech Pickup"),
    SITE_DISPATCH("Site_Dispatch", "Site Dispatch"),
    ;

    companion object {
        fun fromWireName(value: String): InventoryFulfillmentMode =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: TECH_PICKUP
    }
}

enum class InventoryRequestStatus(val wireName: String, val label: String) {
    QUEUED_OFFLINE("Queued_Offline", "Pending Sync"),
    PENDING_INVENTORY_APPROVAL("Pending_Inventory_Approval", "Pending Inventory Approval"),
    APPROVED("Approved", "Approved"),
    PARTIALLY_APPROVED("Partially_Approved", "Partially Approved"),
    READY_FOR_PICKUP("Ready_For_Pickup", "Ready For Pickup"),
    DISPATCHED("Dispatched", "Dispatched"),
    FULFILLED_ON_JOB("Fulfilled_On_Job", "Fulfilled On Job"),
    REJECTED("Rejected", "Rejected"),
    ;

    val isCarryOverEligible: Boolean
        get() = this == APPROVED ||
            this == PARTIALLY_APPROVED ||
            this == READY_FOR_PICKUP ||
            this == DISPATCHED ||
            this == FULFILLED_ON_JOB

    companion object {
        fun fromWireName(value: String): InventoryRequestStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
                ?: PENDING_INVENTORY_APPROVAL
    }
}

enum class InventoryDecisionAction(val wireName: String, val label: String) {
    APPROVE("Approve", "Approve All"),
    PARTIALLY_APPROVE("Partially_Approve", "Partial / Substitute"),
    READY_FOR_PICKUP("Ready_For_Pickup", "Ready For Pickup"),
    DISPATCHED("Dispatched", "Mark Dispatched"),
    FULFILLED_ON_JOB("Fulfilled_On_Job", "Mark Fulfilled"),
    REJECT("Reject", "Reject"),
}

data class ErpNextCatalogItem(
    val itemCode: String,
    val itemName: String,
    val uom: String = "Nos",
    val defaultWarehouse: String = "Main Depot - PURV",
    val unitRate: Double = 0.0,
    val stockQtyHint: Double = 0.0,
    val category: String = "Spare Parts",
)

data class InventoryRequestLine(
    val lineId: String,
    val erpnextItemCode: String? = null,
    val itemName: String,
    val requestedQty: Double,
    val approvedQty: Double? = null,
    val uom: String = "Nos",
    val warehouse: String = "Main Depot - PURV",
    val unitRateHint: Double = 0.0,
    val isCustomUnlistedItem: Boolean = false,
    val coverageHint: CoverageReason = CoverageReason.BILLABLE,
    val substitutedItemCode: String? = null,
    val substitutionNote: String = "",
) {
    val effectiveItemCode: String
        get() = substitutedItemCode?.takeIf { it.isNotBlank() }
            ?: erpnextItemCode?.takeIf { it.isNotBlank() }
            ?: "CUSTOM-$lineId"

    val effectiveApprovedQty: Double
        get() = approvedQty ?: 0.0
}

data class InventoryPartRequest(
    val requestId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val assetId: String,
    val chatMessageId: String? = null,
    val requestedByTechId: String,
    val requestedByName: String,
    val urgency: InventoryRequestUrgency = InventoryRequestUrgency.IMMEDIATE_ON_SITE,
    val fulfillmentMode: InventoryFulfillmentMode = InventoryFulfillmentMode.TECH_PICKUP,
    val notes: String = "",
    val referencePhotoIds: List<String> = emptyList(),
    val lines: List<InventoryRequestLine> = emptyList(),
    val status: InventoryRequestStatus = InventoryRequestStatus.QUEUED_OFFLINE,
    val reviewedByInventoryManagerId: String? = null,
    val reviewedAtIsoUtc: String? = null,
    val reviewNotes: String = "",
    val erpnextMaterialRequestId: String? = null,
    val erpnextStockEntryId: String? = null,
    val createdAtDeviceIsoUtc: String,
    val serverReceivedAtIsoUtc: String? = null,
)

data class InventoryLineDecision(
    val lineId: String,
    val approvedQty: Double? = null,
    val warehouse: String? = null,
    val substitutedItemCode: String? = null,
    val substitutionNote: String? = null,
)

/** Seeded local Room catalog of ERPNext water-treatment spare parts & media for offline search. */
object DefaultErpNextCatalog {
    val items: List<ErpNextCatalogItem> = listOf(
        ErpNextCatalogItem(
            itemCode = "MEMB-RO-4040",
            itemName = "RO Membrane 4040 Brackish",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 28500.0,
            stockQtyHint = 14.0,
            category = "Membranes",
        ),
        ErpNextCatalogItem(
            itemCode = "CART-SED-5M-20BB",
            itemName = "5-Micron 20\" Big Blue Sediment Cartridge",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 1450.0,
            stockQtyHint = 65.0,
            category = "Cartridges",
        ),
        ErpNextCatalogItem(
            itemCode = "MEDIA-SAND-25KG",
            itemName = "Graded Quartz Filter Sand (25kg Bag)",
            uom = "Bag",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 1800.0,
            stockQtyHint = 40.0,
            category = "Filter Media",
        ),
        ErpNextCatalogItem(
            itemCode = "MEDIA-GAC-25KG",
            itemName = "Granular Activated Carbon (25kg Bag)",
            uom = "Bag",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 12500.0,
            stockQtyHint = 18.0,
            category = "Filter Media",
        ),
        ErpNextCatalogItem(
            itemCode = "VALVE-CLACK-PCB",
            itemName = "Clack WS1 Auto Backwash Valve Timer PCB",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 16200.0,
            stockQtyHint = 5.0,
            category = "Control Heads",
        ),
        ErpNextCatalogItem(
            itemCode = "PUMP-SEAL-KIT-HP",
            itemName = "High-Pressure Booster Pump Mechanical Seal Kit",
            uom = "Kit",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 4800.0,
            stockQtyHint = 9.0,
            category = "Pumps & Seals",
        ),
        ErpNextCatalogItem(
            itemCode = "FIT-BRASS-34",
            itemName = "Heavy-Duty 3/4\" Brass Elbow Fitting",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 650.0,
            stockQtyHint = 32.0,
            category = "Plumbing & Fittings",
        ),
        ErpNextCatalogItem(
            itemCode = "ORING-20BB-SIL",
            itemName = "20\" Big Blue Housing Silicone O-Ring",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 350.0,
            stockQtyHint = 48.0,
            category = "Plumbing & Fittings",
        ),
        ErpNextCatalogItem(
            itemCode = "CHEM-CITRIC-5KG",
            itemName = "RO Membrane CIP Citric Acid Cleaner (5kg)",
            uom = "Tub",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 3200.0,
            stockQtyHint = 12.0,
            category = "Chemicals",
        ),
        ErpNextCatalogItem(
            itemCode = "GAUGE-GLY-10BAR",
            itemName = "Glycerine Filled Pressure Gauge 0-10 Bar",
            uom = "Nos",
            defaultWarehouse = "Main Depot - PURV",
            unitRate = 2400.0,
            stockQtyHint = 11.0,
            category = "Instrumentation",
        ),
    )
}

/**
 * Pure Kotlin helper for deriving compressed cache URIs & deterministic SHA-256 digests
 * so offline image queueing stays fast and testable on JVM and Android devices alike.
 */
object ImageCompressionHelper {
    data class CompressedPhotoResult(
        val compressedUri: String,
        val fileSizeBytes: Int,
        val sha256Hash: String,
    )

    fun prepareForOfflineQueue(
        localFileUri: String,
        rawBytes: ByteArray = localFileUri.toByteArray(Charsets.UTF_8),
        maxBytesBudget: Int = 350_000,
    ): CompressedPhotoResult {
        val compressedUri = if (localFileUri.contains("_cmp")) {
            localFileUri
        } else {
            val dot = localFileUri.lastIndexOf('.')
            if (dot > 0) {
                "${localFileUri.substring(0, dot)}_cmp${localFileUri.substring(dot)}"
            } else {
                "${localFileUri}_cmp.jpg"
            }
        }
        val effectiveSize = rawBytes.size.coerceAtMost(maxBytesBudget)
        val digest = MessageDigest.getInstance("SHA-256").digest(rawBytes)
        val hex = digest.joinToString(separator = "") { b -> String.format(Locale.US, "%02x", b) }
        return CompressedPhotoResult(
            compressedUri = compressedUri,
            fileSizeBytes = effectiveSize,
            sha256Hash = hex,
        )
    }
}

/** Role-based attachment gallery visibility & single-asset scoping filter. */
object InventoryVisibilityFilter {
    fun filterAttachmentsForViewer(
        attachments: List<JobAttachment>,
        viewerRole: ChatViewerRole,
        scopedAssetId: String?,
    ): List<JobAttachment> {
        if (!viewerRole.isSingleAssetScoped) return attachments
        if (scopedAssetId.isNullOrBlank()) return emptyList()
        return attachments.filter {
            it.assetId == scopedAssetId && it.visibility == AttachmentVisibility.SHARED_ASSET_THREAD
        }
    }
}

/** Maps approved / dispatched Inventory Manager lines cleanly into Job Card `PartUsedItem`s. */
object InventoryToJobCardMapper {
    fun toPartsUsedItems(requests: List<InventoryPartRequest>): List<PartUsedItem> {
        val results = mutableListOf<PartUsedItem>()
        requests.filter { it.status.isCarryOverEligible }.forEach { req ->
            req.lines.forEach { line ->
                val qty = line.effectiveApprovedQty
                if (qty > 0.0) {
                    val isBillable = line.coverageHint == CoverageReason.BILLABLE
                    val displayName = if (line.substitutionNote.isNotBlank()) {
                        "${line.itemName} (Sub: ${line.substitutionNote})"
                    } else {
                        line.itemName
                    }
                    results += PartUsedItem(
                        erpnextItemCode = line.effectiveItemCode,
                        itemName = displayName,
                        qty = qty,
                        uom = line.uom,
                        unitRate = line.unitRateHint,
                        isBillable = isBillable,
                        coverageReason = line.coverageHint,
                        lineTotal = if (isBillable) qty * line.unitRateHint else 0.0,
                    )
                }
            }
        }
        return results
    }
}

/** Builds structured `PHOTO_NOTE` and `INVENTORY_REQUEST_CARD` chat messages for the Asset Chat layer. */
object InventoryChatCardFactory {
    fun toPhotoNoteMessage(
        attachment: JobAttachment,
        senderName: String,
    ): ChatMessage {
        val (senderType, badge) = when (attachment.uploadedByRole) {
            "Admin" -> ChatSenderType.HUMAN_ADMIN to "Admin"
            "Inventory_Manager" -> ChatSenderType.HUMAN_INVENTORY_MANAGER to "Inventory"
            "Technician" -> ChatSenderType.HUMAN_TECH to "Tech"
            else -> ChatSenderType.HUMAN_OPERATOR to "Operator"
        }
        val payload = JSONObject()
            .put("card_title", "Photo • ${attachment.photoTag.label}")
            .put("attachment_id", attachment.attachmentId)
            .put("photo_tag", attachment.photoTag.wireName)
            .put("visibility", attachment.visibility.wireName)
            .put("thumbnail_url", attachment.thumbnailUrl ?: attachment.remoteUrl)
            .put("remote_url", attachment.remoteUrl)
            .put("local_file_uri", attachment.localFileUri)
            .put("compressed_file_uri", attachment.compressedFileUri)
            .put("file_size_bytes", attachment.fileSizeBytes)
            .put("sha256_hash", attachment.sha256Hash)
            .put("caption", attachment.caption)
        val body = attachment.caption.ifBlank { "Attached ${attachment.photoTag.label} photo" }
        return ChatMessage(
            messageId = attachment.chatMessageId ?: "msg-att-${attachment.attachmentId}",
            idempotencyKey = "att-msg-${attachment.idempotencyKey}",
            channelId = ChatPrivacyRedactor.channelIdForAsset(attachment.assetId),
            assetId = attachment.assetId,
            jobCardId = attachment.jobCardId,
            senderType = senderType,
            senderId = attachment.uploadedById,
            senderName = senderName,
            senderRoleBadge = badge,
            messageKind = ChatMessageKind.PHOTO_NOTE,
            bodyText = body,
            attachmentUrl = attachment.remoteUrl,
            attachmentLocalUri = attachment.localFileUri ?: attachment.compressedFileUri,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = attachment.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = attachment.monotonicElapsedMs,
            serverReceivedAtIsoUtc = attachment.serverReceivedAtIsoUtc,
            syncStatus = if (attachment.uploadStatus == AttachmentUploadStatus.SYNCED) {
                ChatSyncStatus.SYNCED
            } else {
                ChatSyncStatus.QUEUED_OFFLINE
            },
        )
    }

    fun toInventoryRequestCardMessage(
        request: InventoryPartRequest,
        senderType: ChatSenderType,
        senderId: String,
        senderName: String,
        senderBadge: String,
        occurredAtIsoUtc: String,
        cardIdempotencyKey: String,
        isUpdate: Boolean = false,
    ): ChatMessage {
        val linesArray = JSONArray()
        request.lines.forEach { line ->
            linesArray.put(
                JSONObject()
                    .put("line_id", line.lineId)
                    .put("erpnext_item_code", line.erpnextItemCode)
                    .put("substituted_item_code", line.substitutedItemCode)
                    .put("item_name", line.itemName)
                    .put("requested_qty", line.requestedQty)
                    .put("approved_qty", line.approvedQty)
                    .put("uom", line.uom)
                    .put("warehouse", line.warehouse)
                    .put("unit_rate_hint", line.unitRateHint)
                    .put("coverage_hint", line.coverageHint.wireName)
                    .put("substitution_note", line.substitutionNote),
            )
        }
        val refPhotosArray = JSONArray().apply {
            request.referencePhotoIds.forEach { put(it) }
        }
        val payload = JSONObject()
            .put(
                "card_title",
                if (isUpdate) {
                    "Inventory ${request.status.label} • ${request.requestId}"
                } else {
                    "Parts Request (${request.urgency.label})"
                },
            )
            .put("request_id", request.requestId)
            .put("job_card_id", request.jobCardId)
            .put("asset_id", request.assetId)
            .put("status", request.status.wireName)
            .put("urgency", request.urgency.wireName)
            .put("fulfillment_mode", request.fulfillmentMode.wireName)
            .put("notes", request.notes)
            .put("review_notes", request.reviewNotes)
            .put("erpnext_material_request_id", request.erpnextMaterialRequestId)
            .put("reference_photo_ids", refPhotosArray)
            .put("lines", linesArray)
            .put("quick_action", if (request.status.isCarryOverEligible) "IMPORT_APPROVED_PARTS" else "OPEN_INVENTORY_QUEUE")
            .put("quick_action_label", if (request.status.isCarryOverEligible) "Import to Parts Used" else "Review Request")

        val summary = request.lines.joinToString(", ") { line ->
            val qtyStr = if (line.approvedQty != null) {
                "${formatQty(line.approvedQty)}/${formatQty(line.requestedQty)}"
            } else {
                "×${formatQty(line.requestedQty)}"
            }
            "${line.itemName} ($qtyStr ${line.uom})"
        }
        val body = if (isUpdate) {
            val mrTxt = request.erpnextMaterialRequestId?.let { " • ERPNext $it" } ?: ""
            val noteTxt = request.reviewNotes.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
            "Inventory Update [${request.status.label}]: $summary$mrTxt$noteTxt"
        } else {
            "Requested (${request.fulfillmentMode.label}): $summary"
        }

        return ChatMessage(
            messageId = "msg-inv-${cardIdempotencyKey.takeLast(12)}",
            idempotencyKey = cardIdempotencyKey,
            channelId = ChatPrivacyRedactor.channelIdForAsset(request.assetId),
            assetId = request.assetId,
            jobCardId = request.jobCardId,
            parentMessageId = if (isUpdate) request.chatMessageId else null,
            senderType = senderType,
            senderId = senderId,
            senderName = senderName,
            senderRoleBadge = senderBadge,
            messageKind = ChatMessageKind.INVENTORY_REQUEST_CARD,
            bodyText = body,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            serverReceivedAtIsoUtc = request.serverReceivedAtIsoUtc,
            syncStatus = if (request.status == InventoryRequestStatus.QUEUED_OFFLINE) {
                ChatSyncStatus.QUEUED_OFFLINE
            } else {
                ChatSyncStatus.SYNCED
            },
        )
    }

    private fun formatQty(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.US, "%.2f", value)
}
