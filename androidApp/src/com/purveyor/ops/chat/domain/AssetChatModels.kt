package com.purveyor.ops.chat.domain

import com.purveyor.ops.jobcard.domain.AdditionalPartDeliveryTimer
import com.purveyor.ops.jobcard.domain.GeoSyncStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.JobWorkDoneItem
import com.purveyor.ops.jobcard.domain.PartOrderEvaluator
import com.purveyor.ops.jobcard.domain.TransportRangeStatus
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import com.purveyor.ops.jobcard.domain.TravelSession
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class ChatSenderType(val wireName: String, val defaultBadge: String) {
    HUMAN_TECH("HUMAN_TECH", "Tech"),
    HUMAN_OPERATOR("HUMAN_OPERATOR", "Operator"),
    HUMAN_ADMIN("HUMAN_ADMIN", "Admin"),
    HUMAN_INVENTORY_MANAGER("HUMAN_INVENTORY_MANAGER", "Inventory"),
    ENGINE_PROGRAM("ENGINE_PROGRAM", "Engine"),
    ;

    companion object {
        fun fromWireName(value: String): ChatSenderType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: HUMAN_TECH
    }
}

enum class ChatMessageKind(val wireName: String, val label: String) {
    TEXT("TEXT", "Message"),
    PHOTO_NOTE("PHOTO_NOTE", "Photo Note"),
    JOB_CARD_EVENT("JOB_CARD_EVENT", "Job Card"),
    VOLUME_CAPTURE_CARD("VOLUME_CAPTURE_CARD", "Volume m³"),
    BACKWASH_OR_HEAD_CARD("BACKWASH_OR_HEAD_CARD", "Backwash / Head"),
    FILTER_CHANGE_ALERT("FILTER_CHANGE_ALERT", "Filter Alert"),
    FOLLOW_UP_CALL_CARD("FOLLOW_UP_CALL_CARD", "Follow-Up Call"),
    ANOMALY_ALERT("ANOMALY_ALERT", "Anomaly Alert"),
    INVENTORY_REQUEST_CARD("INVENTORY_REQUEST_CARD", "Inventory Request"),
    ASSET_COMMISSIONED_CARD("ASSET_COMMISSIONED_CARD", "Asset Commissioned"),
    TRAVEL_DEPARTED("TRAVEL_DEPARTED", "Departed for Site"),
    TRAVEL_ARRIVED("TRAVEL_ARRIVED", "Arrived at Site"),
    TRANSPORT_COST_UPDATE("TRANSPORT_COST_UPDATE", "Transport Receipts"),
    PART_ORDER_LOCKED("PART_ORDER_LOCKED", "Parts Locked"),
    ADDITIONAL_PART_APPROVED("ADDITIONAL_PART_APPROVED", "Part Approved"),
    ADDITIONAL_PART_ARRIVED("ADDITIONAL_PART_ARRIVED", "Part Arrived"),
    WORK_DONE_LOCKED("WORK_DONE_LOCKED", "Work Scope Locked"),
    WORK_DONE_ORDER_REQUESTED("WORK_DONE_ORDER_REQUESTED", "New Work Order"),
    WORK_DONE_ORDER_APPROVED("WORK_DONE_ORDER_APPROVED", "Work Approved"),
    WORK_DONE_PHOTO_COMPLETED("WORK_DONE_PHOTO_COMPLETED", "Work Completed"),
    ;

    val isAlertKind: Boolean
        get() = this == FILTER_CHANGE_ALERT || this == FOLLOW_UP_CALL_CARD || this == ANOMALY_ALERT

    companion object {
        fun fromWireName(value: String): ChatMessageKind =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: TEXT
    }
}

enum class ChatSyncStatus(val wireName: String, val label: String) {
    SYNCED("Synced", "Synced"),
    QUEUED_OFFLINE("Queued_Offline", "Pending Sync"),
    CLOCK_SKEW_FLAGGED("Clock_Skew_Flagged", "Clock Skew"),
    GEO_MISMATCH_FLAGGED("Geo_Mismatch_Flagged", "Geo Mismatch"),
    ;

    companion object {
        fun fromWireName(value: String): ChatSyncStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: SYNCED
    }
}

enum class ChatViewerRole(
    val wireName: String,
    val canViewBilling: Boolean,
    val isSingleAssetScoped: Boolean,
    val senderType: ChatSenderType,
    val roleBadge: String,
    val canViewTransportCosts: Boolean = canViewBilling,
) {
    ADMIN("Admin", canViewBilling = true, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_ADMIN, roleBadge = "Admin", canViewTransportCosts = true),
    INVENTORY_MANAGER("Inventory_Manager", canViewBilling = true, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_INVENTORY_MANAGER, roleBadge = "Inventory", canViewTransportCosts = true),
    TECHNICIAN("Technician", canViewBilling = false, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_TECH, roleBadge = "Tech", canViewTransportCosts = true),
    OPERATOR("Operator", canViewBilling = false, isSingleAssetScoped = true, senderType = ChatSenderType.HUMAN_OPERATOR, roleBadge = "Operator", canViewTransportCosts = false),
    CLIENT_SIGNER("Client_Signer", canViewBilling = false, isSingleAssetScoped = true, senderType = ChatSenderType.HUMAN_OPERATOR, roleBadge = "Operator", canViewTransportCosts = false),
}

data class AssetChatChannel(
    val channelId: String,
    val assetId: String,
    val channelName: String,
    val siteName: String = "",
    val systemType: String = "RO Plant",
    val lastMessageAtIsoUtc: String? = null,
    val unreadAlertCount: Int = 0,
    val channelScope: String = if (assetId.isNotBlank()) "ASSET" else "JOB_CARD",
    val jobCardId: String? = null,
    val jobCardNo: String? = null,
) {
    val displayHandle: String
        get() = if (channelScope == "JOB_CARD" && !jobCardNo.isNullOrBlank()) {
            "#job-$jobCardNo"
        } else {
            "#$channelName"
        }
}

data class ChatMessage(
    val messageId: String,
    val idempotencyKey: String,
    val channelId: String,
    val assetId: String,
    val jobCardId: String? = null,
    val parentMessageId: String? = null,
    val senderType: ChatSenderType,
    val senderId: String,
    val senderName: String,
    val senderRoleBadge: String,
    val messageKind: ChatMessageKind,
    val bodyText: String,
    val attachmentUrl: String? = null,
    val attachmentLocalUri: String? = null,
    val structuredPayloadJson: String = "{}",
    val occurredAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long = 0L,
    val serverReceivedAtIsoUtc: String? = null,
    val syncStatus: ChatSyncStatus = ChatSyncStatus.SYNCED,
) {
    fun parsedPayload(): JSONObject =
        runCatching { JSONObject(structuredPayloadJson.ifBlank { "{}" }) }.getOrElse { JSONObject() }

    fun cardTitle(): String? = parsedPayload().optString("card_title").takeIf { it.isNotBlank() }

    fun quickActionType(): String? = parsedPayload().optString("quick_action").takeIf { it.isNotBlank() }

    fun quickActionLabel(): String? = parsedPayload().optString("quick_action_label").takeIf { it.isNotBlank() }

    fun billableTotalOrNull(): Double? {
        val json = parsedPayload()
        if (!json.has("billable_total") || json.isNull("billable_total")) return null
        return json.optDouble("billable_total").takeIf { !it.isNaN() }
    }
}

/**
 * Defense-in-depth client-side scope & billing redaction helper matching the backend rules:
 * QR-scoped Operator / Client_Signer sessions can never view cross-asset channels or
 * internal billing / rate / ERPNext invoice fields.
 */
object ChatPrivacyRedactor {
    /**
     * Internal commercial / pricing keys strictly removed for any viewer without
     * `canViewBilling` (including Technicians per Purveyor company policy, as well
     * as QR-scoped Operators & Client Signers).
     */
    private val PRICING_REDACTED_KEYS = setOf(
        "billable_total",
        "grand_total",
        "hourly_labor_rate",
        "technician_multiplier",
        "unit_rate",
        "line_total",
        "time_on_site_total",
        "work_done_billable_total",
        "parts_billable_total",
        "cost_breakdown",
        "billing_status",
        "erpnext_sales_invoice_id",
        "erpnext_sales_invoice",
        "erpnext_invoice_total",
        "unit_rate_hint",
        "internal_rate",
        "internal_cost",
        "margin",
        "components_total_value",
        "assembly_and_commissioning_cost",
        "total_asset_build_value",
        "valuation_rate",
        "additional_parts_billable_total",
        "additional_parts_covered_total",
        "delivery_billable_amount",
        "delivery_rate",
        "delivery_base_fee",
        "delivery_fee",
        "delivery_charge",
        "erp_unit_price",
        "dashboard_unit_price",
        "upward_adjustment_amount",
        "consumables_erp_base_total",
        "consumables_upward_adjustment_total",
        "line_subtotal",
        "approved_unit_rate",
        "work_item_rate",
        "work_done_covered_total",
        "suggested_rate_kes",
        "suggested_rate",
        "basic_rate",
        "total_billed_kes",
        "sales_invoice",
    )

    /**
     * Operational ERPNext document references & strict currency/amount keys hidden from external /
     * single-asset-scoped viewers (Operator & Client_Signer) — preserved for internal Technicians
     * where applicable (e.g. non-pricing fulfillment IDs or transport exemption).
     */
    private val EXTERNAL_ONLY_OPS_KEYS = setOf(
        "erpnext_stock_entry_id",
        "erpnext_material_request_id",
        "material_request_id",
        "erpnext_stock_entry",
        "erpnext_bom_id",
        "erpnext_asset_id",
        "applied_transport_rate",
        "transport_rate",
        "transport_fee",
        "transport_cost",
        "currency",
        "amount",
        "price",
        "fee",
        "cost",
    )

    private val BULLET_NON_TRANSPORT_PRICING_REGEX = Regex(
        "\\s*[•|]\\s*(Total|Billable|Build Value|Invoice|ERPNext Invoice|ERPNext BOM|Delivery Fee|Delivery Charge|Approved Rate|Dashboard Rate|Unit Rate|Rate|Line Total|KES)[^•|\\n]*",
        RegexOption.IGNORE_CASE,
    )
    private val BULLET_ALL_PRICING_REGEX = Regex(
        "\\s*[•|]\\s*(Total|Billable|Build Value|Invoice|ERPNext Invoice|ERPNext BOM|Delivery Fee|Delivery Charge|Approved Rate|Dashboard Rate|Unit Rate|Rate|Line Total|Range|Transport|KES|KSh|USD)[^•|\\n]*",
        RegexOption.IGNORE_CASE,
    )
    private val SENTENCE_FEE_REGEX = Regex(
        "\\s*(?:Transport|Delivery|Service|Labou?r)\\s+(?:fee|cost|charge|rate|allowance|range)\\s*(?:\\([^)]*\\)|\\[[^\\]]*]|:?\\s*(?:KES|KSh|USD)?\\s*[0-9][0-9,]*(?:\\.[0-9]+)?(?:\\s*[-–]\\s*(?:KES|KSh|USD)?\\s*[0-9][0-9,]*(?:\\.[0-9]+)?)?)?(?:\\s+attached to Job Card\\.?)?",
        RegexOption.IGNORE_CASE,
    )
    private val BRACKETED_CURRENCY_REGEX = Regex(
        "\\s*\\[\\s*(?:Approved\\s+)?(?:KES|KSh|USD)\\s*[^\\]]*]",
        RegexOption.IGNORE_CASE,
    )
    private val AT_CURRENCY_REGEX = Regex(
        "\\s*@\\s*(?:KES|KSh|USD)\\s*[0-9][0-9,]*(?:\\.[0-9]+)?(?:\\s*/\\s*\\w+)?",
        RegexOption.IGNORE_CASE,
    )
    private val PAREN_CURRENCY_REGEX = Regex(
        "\\s*\\(\\s*(?:Line Total\\s*)?(?:KES|KSh|USD)\\s*[0-9][0-9,]*(?:\\.[0-9]+)?\\s*\\)",
        RegexOption.IGNORE_CASE,
    )
    private val BARE_CURRENCY_REGEX = Regex(
        "\\b(?:KES|KSh|USD)\\s*[0-9][0-9,]*(?:\\.[0-9]+)?(?:\\s*[-–]\\s*(?:(?:KES|KSh|USD)\\s*)?[0-9][0-9,]*(?:\\.[0-9]+)?)?",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_BULLET_REGEX = Regex("\\s*[•|]\\s*$")
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")

    /**
     * Strictly removes ALL commercial, invoice, delivery, AND transport pricing strings
     * (including `Range [KES ...]` and `Transport fee (KES ...)`) for Operator & Client_Signer UIs.
     */
    fun scrubAllPricingText(text: String): String {
        if (text.isBlank()) return text
        return text
            .replace(BULLET_ALL_PRICING_REGEX, "")
            .replace(SENTENCE_FEE_REGEX, "")
            .replace(BRACKETED_CURRENCY_REGEX, "")
            .replace(AT_CURRENCY_REGEX, "")
            .replace(PAREN_CURRENCY_REGEX, "")
            .replace(BARE_CURRENCY_REGEX, "[Redacted]")
            .replace(TRAILING_BULLET_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Removes non-transport internal pricing strings for Technician viewers.
     */
    fun scrubNonTransportPricingText(text: String): String {
        if (text.isBlank()) return text
        return text
            .replace(BULLET_NON_TRANSPORT_PRICING_REGEX, "")
            .replace(AT_CURRENCY_REGEX, "")
            .replace(PAREN_CURRENCY_REGEX, "")
            .replace(BARE_CURRENCY_REGEX, "[Redacted]")
            .replace(TRAILING_BULLET_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun channelIdForAsset(assetId: String): String = "asset-$assetId"

    fun filterChannelsForViewer(
        channels: List<AssetChatChannel>,
        viewerRole: ChatViewerRole,
        scopedAssetId: String?,
    ): List<AssetChatChannel> {
        if (!viewerRole.isSingleAssetScoped) return channels
        if (scopedAssetId.isNullOrBlank()) return emptyList()
        return channels.filter { it.assetId == scopedAssetId }
    }

    fun isVisibleToViewer(
        message: ChatMessage,
        viewerRole: ChatViewerRole,
    ): Boolean {
        if (!viewerRole.isSingleAssetScoped) return true
        val visibility = message.parsedPayload().optString("visibility", "Shared_Asset_Thread")
        return !visibility.equals("Internal_Ops_Only", ignoreCase = true)
    }

    fun filterMessagesForViewer(
        messages: List<ChatMessage>,
        viewerRole: ChatViewerRole,
    ): List<ChatMessage> = messages
        .filter { isVisibleToViewer(it, viewerRole) }
        .map { redactMessageForViewer(it, viewerRole) }

    private val TRANSPORT_EXEMPT_KEYS = setOf(
        "transport_min_amount",
        "transport_max_amount",
        "transport_billed_amount",
        "transport_range_status",
        "total_receipts_amount",
        "transport_total",
        "actual_receipt_cost",
        "receipts",
    )

    fun redactMessageForViewer(
        message: ChatMessage,
        viewerRole: ChatViewerRole,
    ): ChatMessage {
        if (viewerRole.canViewBilling) return message
        val preserveTransport =
            viewerRole.canViewTransportCosts && message.messageKind == ChatMessageKind.TRANSPORT_COST_UPDATE
        val parsed = message.parsedPayload()
        val cleanedJson = stripBillingKeys(
            obj = parsed,
            preserveTransport = preserveTransport,
            stripExternalOpsKeys = viewerRole.isSingleAssetScoped,
        ).toString()

        if (message.messageKind == ChatMessageKind.TRANSPORT_COST_UPDATE) {
            if (viewerRole.canViewTransportCosts) {
                return message.copy(structuredPayloadJson = cleanedJson)
            }
            val count = parsed.optInt("receipt_count", 0)
            val safeBody = if (count > 0) {
                "Transport receipts updated ($count item(s) recorded)."
            } else {
                "Transport receipts updated."
            }
            return message.copy(
                bodyText = safeBody,
                attachmentUrl = null,
                attachmentLocalUri = null,
                structuredPayloadJson = cleanedJson,
            )
        }

        val shouldScrubBody =
            message.messageKind != ChatMessageKind.TEXT ||
                message.senderType == ChatSenderType.ENGINE_PROGRAM
        val cleanedBody = when {
            !shouldScrubBody -> message.bodyText
            viewerRole.isSingleAssetScoped -> scrubAllPricingText(message.bodyText)
            else -> scrubNonTransportPricingText(message.bodyText)
        }
        return message.copy(
            bodyText = cleanedBody,
            structuredPayloadJson = cleanedJson,
        )
    }

    private fun stripBillingKeys(
        obj: JSONObject,
        preserveTransport: Boolean = false,
        stripExternalOpsKeys: Boolean = true,
    ): JSONObject {
        val out = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val lower = key.lowercase(Locale.US)
            if (lower in TRANSPORT_EXEMPT_KEYS) {
                if (preserveTransport) {
                    out.put(key, obj.get(key))
                }
                continue
            }
            if (stripExternalOpsKeys && (
                    lower in EXTERNAL_ONLY_OPS_KEYS ||
                        lower.contains("stock_entry") ||
                        lower.contains("material_request") ||
                        lower.contains("transport_rate") ||
                        lower.contains("transport_fee") ||
                        lower.contains("transport_min") ||
                        lower.contains("transport_max") ||
                        lower.contains("transport_billed") ||
                        lower.contains("transport_total") ||
                        lower.contains("receipts_amount")
                    )
            ) {
                continue
            }
            if (lower in PRICING_REDACTED_KEYS ||
                lower.contains("billable") ||
                lower.contains("invoice") ||
                lower.contains("labor_rate") ||
                lower.contains("unit_rate") ||
                lower.contains("unit_price") ||
                lower.contains("grand_total") ||
                lower.contains("cost_breakdown") ||
                lower.contains("pricing") ||
                lower.contains("valuation") ||
                lower.contains("delivery_rate") ||
                lower.contains("delivery_fee") ||
                lower.contains("suggested_rate")
            ) {
                continue
            }
            val value = obj.get(key)
            when (value) {
                is JSONObject -> out.put(
                    key,
                    stripBillingKeys(
                        obj = value,
                        preserveTransport = preserveTransport,
                        stripExternalOpsKeys = stripExternalOpsKeys,
                    ),
                )
                is JSONArray -> out.put(
                    key,
                    stripBillingKeysFromArray(
                        arr = value,
                        preserveTransport = preserveTransport,
                        stripExternalOpsKeys = stripExternalOpsKeys,
                    ),
                )
                else -> out.put(key, value)
            }
        }
        return out
    }

    private fun stripBillingKeysFromArray(
        arr: JSONArray,
        preserveTransport: Boolean,
        stripExternalOpsKeys: Boolean,
    ): JSONArray {
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val elem = arr.opt(i)
            when (elem) {
                is JSONObject -> out.put(
                    stripBillingKeys(
                        obj = elem,
                        preserveTransport = preserveTransport,
                        stripExternalOpsKeys = stripExternalOpsKeys,
                    ),
                )
                is JSONArray -> out.put(
                    stripBillingKeysFromArray(
                        arr = elem,
                        preserveTransport = preserveTransport,
                        stripExternalOpsKeys = stripExternalOpsKeys,
                    ),
                )
                else -> out.put(elem)
            }
        }
        return out
    }
}

/**
 * Generates deterministic `ENGINE_PROGRAM` chat cards from local/offline Purveyor modules
 * (Camera Volume, Admin Filter-Change Prompts, Job Cards, and Follow-Up Call Reminders).
 */
object LocalEngineChatCardFactory {

    fun fromVolumeCapture(reading: VolumeCaptureReading): ChatMessage {
        val isAnomaly = reading.verificationFlag != VolumeVerificationFlag.VERIFIED
        val dvTxt = reading.deltaVolumeM3?.let { "+${fmt2(it)} m³" } ?: "baseline"
        val qTxt = reading.derivedFlowRateM3h?.let { " • Q_avg: ${fmt2(it)} m³/h" } ?: ""
        val payload = JSONObject()
            .put("card_title", if (isAnomaly) "Meter / Flow Anomaly Review" else "Camera Volume Capture (m³)")
            .put("reading_id", reading.readingId)
            .put("confirmed_volume_m3", reading.confirmedVolumeM3)
            .put("delta_volume_m3", reading.deltaVolumeM3)
            .put("derived_flow_rate_m3h", reading.derivedFlowRateM3h)
            .put("verification_flag", reading.verificationFlag.wireName)
            .put("quick_action", "OPEN_VOLUME_CAPTURE")
            .put("quick_action_label", "Inspect Meter Capture")

        return ChatMessage(
            messageId = "eng-vol-${reading.readingId}",
            idempotencyKey = "eng-vol-${reading.readingId}",
            channelId = ChatPrivacyRedactor.channelIdForAsset(reading.assetId),
            assetId = reading.assetId,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = if (isAnomaly) ChatMessageKind.ANOMALY_ALERT else ChatMessageKind.VOLUME_CAPTURE_CARD,
            bodyText = "Meter Capture: ${fmt2(reading.confirmedVolumeM3)} m³ ($dvTxt)$qTxt",
            attachmentUrl = reading.photoRemoteUrl,
            attachmentLocalUri = reading.photoUri,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = reading.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = reading.monotonicElapsedMs,
            serverReceivedAtIsoUtc = reading.serverReceivedAtIsoUtc,
            syncStatus = if (reading.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromAdminPrompt(prompt: AdminActionPrompt): ChatMessage {
        val kind = if (prompt.promptReason == AdminPromptReason.METER_OR_FLOW_ANOMALY) {
            ChatMessageKind.ANOMALY_ALERT
        } else {
            ChatMessageKind.FILTER_CHANGE_ALERT
        }
        val ev = prompt.evidenceSnapshot
        val payload = JSONObject()
            .put("card_title", prompt.title)
            .put("prompt_id", prompt.promptId)
            .put("filter_unit_id", prompt.filterUnitId)
            .put("unit_name", prompt.unitName)
            .put("severity", prompt.severity.wireName)
            .put("prompt_reason", prompt.promptReason.wireName)
            .put("rul_remaining_m3", ev.estimatedRulM3)
            .put("rul_estimated_days", ev.estimatedRulDays)
            .put("recommended_next_step", prompt.recommendedNextStep)
            .put("quick_action", prompt.quickActionType.wireName)
            .put("quick_action_label", prompt.quickActionType.buttonLabel)

        return ChatMessage(
            messageId = "eng-prm-${prompt.promptId}",
            idempotencyKey = "eng-prm-${prompt.promptId}",
            channelId = ChatPrivacyRedactor.channelIdForAsset(prompt.assetId),
            assetId = prompt.assetId,
            jobCardId = prompt.linkedJobCardId,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = kind,
            bodyText = "[${prompt.severity.wireName}] ${prompt.title} — ${prompt.summary}",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = prompt.updatedAtIsoUtc,
            serverReceivedAtIsoUtc = prompt.updatedAtIsoUtc,
            syncStatus = ChatSyncStatus.SYNCED,
        )
    }

    fun fromJobCard(jobCard: JobCard, fallbackTimestampIsoUtc: String): ChatMessage {
        val occurred = jobCard.deviceTimestampIsoUtc
            ?: jobCard.timerSessions.firstOrNull()?.startedAtIsoUtc
            ?: fallbackTimestampIsoUtc
        val activeHrs = if (jobCard.costBreakdown.activeHours > 0.0) {
            jobCard.costBreakdown.activeHours
        } else {
            jobCard.timerSessions.sumOf { it.activeMs }.toDouble() / 3_600_000.0
        }
        val payload = JSONObject()
            .put("card_title", "Job Card ${jobCard.jobCardNo} (${jobCard.status.displayLabel})")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("status", jobCard.status.wireName)
            .put("job_type", jobCard.jobType.wireName)
            .put("active_hours", activeHrs)
            .put("work_done_count", jobCard.workDoneItems.size)
            .put("parts_used_count", jobCard.partsUsed.size)
            .put("currency", jobCard.costBreakdown.currency)
            .put("billable_total", jobCard.costBreakdown.grandTotal)
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Open Job Card")

        return ChatMessage(
            messageId = "eng-jc-${jobCard.id}",
            idempotencyKey = "eng-jc-${jobCard.id}-${jobCard.status.wireName}",
            channelId = ChatPrivacyRedactor.channelIdForAsset(jobCard.assetId),
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.JOB_CARD_EVENT,
            bodyText = "Job Card ${jobCard.jobCardNo} [${jobCard.status.displayLabel}] — ${jobCard.jobType.wireName} • ${fmt2(activeHrs)} hrs active • ${jobCard.workDoneItems.size} work item(s) • Total: ${jobCard.costBreakdown.currency} ${fmt2(jobCard.costBreakdown.grandTotal)}",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurred,
            monotonicElapsedMs = jobCard.monotonicElapsedMs ?: 0L,
            serverReceivedAtIsoUtc = jobCard.serverReceivedAtIsoUtc,
            syncStatus = if (jobCard.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun followUpCallReminder(
        assetId: String,
        contactName: String,
        reason: String,
        occurredAtIsoUtc: String,
        jobCardId: String? = null,
        idempotencyKey: String = "eng-call-$assetId-$occurredAtIsoUtc",
    ): ChatMessage {
        val payload = JSONObject()
            .put("card_title", "Follow-Up Call Reminder: Call $contactName")
            .put("contact_name", contactName)
            .put("reason", reason)
            .put("quick_action", "OPEN_CALENDAR")
            .put("quick_action_label", "Open Calendar / Log Call")

        return ChatMessage(
            messageId = idempotencyKey,
            idempotencyKey = idempotencyKey,
            channelId = ChatPrivacyRedactor.channelIdForAsset(assetId),
            assetId = assetId,
            jobCardId = jobCardId,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.FOLLOW_UP_CALL_CARD,
            bodyText = "Follow-Up Call Reminder: Call $contactName — $reason",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            serverReceivedAtIsoUtc = occurredAtIsoUtc,
            syncStatus = ChatSyncStatus.SYNCED,
        )
    }

    fun fromTravelDeparted(
        jobCard: JobCard,
        session: TravelSession,
        note: String = "",
        idempotencyKey: String = "travel-departed:${session.idempotencyKey}",
    ): ChatMessage {
        val locTxt = if (session.departedLat != null && session.departedLng != null) {
            String.format(Locale.US, "%.4f, %.4f", session.departedLat, session.departedLng)
        } else {
            "GPS pending"
        }
        val occurred = session.departedAtDeviceIsoUtc ?: session.departedServerAtIsoUtc.orEmpty()
        val payload = JSONObject()
            .put("card_title", "Departed for Site — ${jobCard.jobCardNo}")
            .put("travel_id", session.travelId)
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("technician_id", session.technicianId)
            .put("technician_name", session.technicianName)
            .put("departed_at_device", session.departedAtDeviceIsoUtc ?: JSONObject.NULL)
            .put("departed_lat", session.departedLat ?: JSONObject.NULL)
            .put("departed_lng", session.departedLng ?: JSONObject.NULL)
            .put("site_name", jobCard.siteName)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Open Job Card")

        val notePart = if (note.isNotBlank()) " • $note" else ""
        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = session.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.TRAVEL_DEPARTED,
            bodyText = "${session.technicianName} departed for ${jobCard.siteName.ifBlank { jobCard.clientName }} (${jobCard.jobCardNo}) at $occurred • Origin: $locTxt$notePart",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurred,
            monotonicElapsedMs = session.departedMonotonicMs ?: 0L,
            serverReceivedAtIsoUtc = session.departedServerAtIsoUtc,
            syncStatus = if (session.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromTravelArrived(
        jobCard: JobCard,
        session: TravelSession,
        idempotencyKey: String = "travel-arrived:${session.travelId}:${session.geoSyncStatus.wireName}",
    ): ChatMessage {
        val durationTxt = TravelExpenseEvaluator.formatDurationHms(session.travelDurationMs)
        val distTxt = session.distanceToSiteM?.let { "${it.toInt()}m from site" } ?: "on site"
        val statusLabel = when (session.geoSyncStatus) {
            GeoSyncStatus.ADMIN_OVERRIDE -> "Admin Geo-Override (${session.geoOverrideBy ?: "Supervisor"})"
            GeoSyncStatus.MATCHED -> "Site Geo Sync: Matched ✓ ($distTxt)"
            else -> session.geoSyncStatus.displayLabel
        }
        val occurred = session.arrivedAtDeviceIsoUtc ?: session.arrivedServerAtIsoUtc.orEmpty()
        val payload = JSONObject()
            .put("card_title", "Arrived at Site — ${jobCard.jobCardNo}")
            .put("travel_id", session.travelId)
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("technician_id", session.technicianId)
            .put("technician_name", session.technicianName)
            .put("travel_duration_ms", session.travelDurationMs)
            .put("travel_duration_hms", durationTxt)
            .put("distance_to_site_m", session.distanceToSiteM ?: JSONObject.NULL)
            .put("geo_sync_status", session.geoSyncStatus.wireName)
            .put("work_start_unlocked", session.workStartUnlocked)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Open Job Card")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = session.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.TRAVEL_ARRIVED,
            bodyText = "${session.technicianName} arrived at ${jobCard.siteName.ifBlank { jobCard.clientName }} (${jobCard.jobCardNo}) • Travel: $durationTxt • $statusLabel",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurred,
            monotonicElapsedMs = session.arrivedMonotonicMs ?: 0L,
            serverReceivedAtIsoUtc = session.arrivedServerAtIsoUtc,
            syncStatus = if (session.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromTransportCostUpdate(
        jobCard: JobCard,
        session: TravelSession,
        occurredAtIsoUtc: String,
        idempotencyKey: String,
    ): ChatMessage {
        val rangeLabel = when (session.transportRangeStatus) {
            TransportRangeStatus.WITHIN_RANGE -> "Within Range"
            TransportRangeStatus.BELOW_MIN -> "Below Min"
            TransportRangeStatus.ABOVE_MAX_FLAGGED -> "Above Max (Flagged)"
        }
        val receiptsArray = JSONArray().apply {
            session.receipts.forEach { r ->
                put(
                    JSONObject()
                        .put("receipt_id", r.receiptId)
                        .put("category_label", r.categoryLabel.wireName)
                        .put("amount", r.amount)
                        .put("note", r.note)
                        .put("upload_status", r.uploadStatus.wireName)
                        .put("remote_photo_url", r.remotePhotoUrl ?: JSONObject.NULL),
                )
            }
        }
        val latestPhoto = session.receipts.lastOrNull { !it.remotePhotoUrl.isNullOrBlank() || !it.localPhotoUri.isNullOrBlank() }
        val payload = JSONObject()
            .put("card_title", "Transport Receipts Update — ${jobCard.jobCardNo}")
            .put("travel_id", session.travelId)
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("receipt_count", session.receipts.size)
            .put("currency", "KES")
            .put("total_receipts_amount", session.totalReceiptsAmount)
            .put("transport_min_amount", session.transportMinAmount ?: JSONObject.NULL)
            .put("transport_max_amount", session.transportMaxAmount ?: JSONObject.NULL)
            .put("transport_range_status", session.transportRangeStatus.wireName)
            .put("receipts", receiptsArray)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Review Receipts")

        val rangeBounds = if (session.transportMinAmount != null || session.transportMaxAmount != null) {
            " [Approved KES ${fmt2(session.transportMinAmount ?: 0.0)}–${fmt2(session.transportMaxAmount ?: 0.0)}]"
        } else {
            ""
        }
        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = session.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.TRANSPORT_COST_UPDATE,
            bodyText = "Transport Receipts (${jobCard.jobCardNo}): ${session.receipts.size} item(s) • Total KES ${fmt2(session.totalReceiptsAmount)} • $rangeLabel$rangeBounds",
            attachmentUrl = latestPhoto?.remotePhotoUrl,
            attachmentLocalUri = latestPhoto?.localPhotoUri,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = session.arrivedMonotonicMs ?: session.departedMonotonicMs ?: 0L,
            serverReceivedAtIsoUtc = if (session.isSynced) occurredAtIsoUtc else null,
            syncStatus = if (session.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromPartOrderLocked(
        jobCard: JobCard,
        baselineItems: List<JobPartOrderItem>,
        confirmedByName: String,
        occurredAtIsoUtc: String,
        monotonicElapsedMs: Long = 0L,
        idempotencyKey: String = "part-order-locked:${jobCard.id}:$occurredAtIsoUtc",
    ): ChatMessage {
        val summary = baselineItems.take(6).joinToString(", ") { "${it.itemName} × ${it.qty}" }
            .ifBlank { "No pre-staged baseline parts" }
        val shortfalls = baselineItems.filter { it.hasShortfall }
        val shortfallSuffix = if (shortfalls.isNotEmpty()) {
            val sfText = shortfalls.take(6).joinToString(", ") { "${it.itemName} × ${it.shortfallQty} ${it.uom}" }
            " • Auto-requested Inventory Shortfall: $sfText."
        } else {
            ""
        }
        val payload = JSONObject()
            .put("card_title", "Pre-Departure Parts Locked — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("lock_state", "LOCKED_READ_ONLY")
            .put("baseline_count", baselineItems.size)
            .put("shortfall_count", shortfalls.size)
            .put("confirmed_by_name", confirmedByName)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "View Locked Parts")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = jobCard.channelId,
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.PART_ORDER_LOCKED,
            bodyText = "Pre-Departure Part Order LOCKED (${jobCard.jobCardNo}) by $confirmedByName • ${baselineItems.size} read-only baseline item(s): $summary.$shortfallSuffix Additional parts require approval.",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = monotonicElapsedMs,
            serverReceivedAtIsoUtc = null,
            syncStatus = ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromAdditionalPartApproved(
        jobCard: JobCard,
        item: JobPartOrderItem,
        timer: AdditionalPartDeliveryTimer,
        approvedByName: String,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "additional-part-approved:${timer.idempotencyKey}",
    ): ChatMessage {
        val payload = JSONObject()
            .put("card_title", "Additional Part Approved & In Transit — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("part_order_line_id", item.partOrderLineId)
            .put("delivery_timer_id", timer.deliveryTimerId)
            .put("erpnext_item_code", item.erpnextItemCode)
            .put("item_name", item.itemName)
            .put("qty", item.qty)
            .put("uom", item.uom)
            .put("erp_unit_price", item.erpUnitPrice)
            .put("dashboard_unit_price", item.dashboardUnitPrice)
            .put("line_subtotal", item.lineSubtotal)
            .put("delivery_pricing_mode", timer.deliveryPricingMode.wireName)
            .put("delivery_rate", timer.deliveryRate)
            .put("timer_status", timer.timerStatus.wireName)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Track Part Delivery")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = timer.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.ADDITIONAL_PART_APPROVED,
            bodyText = "Additional Part APPROVED (${jobCard.jobCardNo}): ${item.itemName} × ${item.qty} ${item.uom} by $approvedByName • Delivery Timer RUNNING_TO_SITE (site geo-gated).",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = timer.startedMonotonicMs,
            serverReceivedAtIsoUtc = timer.startedAtServerIsoUtc,
            syncStatus = if (timer.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromAdditionalPartArrived(
        jobCard: JobCard,
        item: JobPartOrderItem?,
        timer: AdditionalPartDeliveryTimer,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "additional-part-arrived:${timer.deliveryTimerId}",
    ): ChatMessage {
        val partLabel = item?.let { "${it.itemName} × ${it.qty}" } ?: timer.partOrderLineId
        val hms = PartOrderEvaluator.formatDurationHms(timer.elapsedDeliveryMs)
        val geoTxt = if (!timer.geoOverrideReason.isNullOrBlank()) "Admin Override ✓" else "Matched ✓"
        val payload = JSONObject()
            .put("card_title", "Additional Part Arrived at Site — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("part_order_line_id", timer.partOrderLineId)
            .put("delivery_timer_id", timer.deliveryTimerId)
            .put("part_label", partLabel)
            .put("timer_status", timer.timerStatus.wireName)
            .put("elapsed_delivery_ms", timer.elapsedDeliveryMs)
            .put("elapsed_delivery_hms", hms)
            .put("distance_to_site_m", timer.distanceToSiteM ?: JSONObject.NULL)
            .put("site_geo_matched", timer.siteGeoMatched)
            .put("received_by_name", timer.receivedByName ?: "Technician")
            .put("delivery_pricing_mode", timer.deliveryPricingMode.wireName)
            .put("delivery_billable_amount", timer.deliveryBillableAmount)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Review Job Card Billing")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = timer.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.ADDITIONAL_PART_ARRIVED,
            bodyText = "Additional Part ARRIVED at Site (${jobCard.jobCardNo}): $partLabel • Received by ${timer.receivedByName ?: "Technician"} • Delivery: $hms • Site Geo Sync: $geoTxt • Delivery Fee: KES ${fmt2(timer.deliveryBillableAmount)}",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = timer.arrivedMonotonicMs ?: 0L,
            serverReceivedAtIsoUtc = timer.arrivedAtServerIsoUtc,
            syncStatus = if (timer.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromWorkDoneLocked(
        jobCard: JobCard,
        lockedItems: List<JobWorkDoneItem>,
        confirmedByName: String,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "work-done-locked:${jobCard.id}",
    ): ChatMessage {
        val titles = lockedItems.joinToString(", ") { "${it.title} × ${it.qty}" }.ifBlank { "No baseline tasks" }
        val payload = JSONObject()
            .put("card_title", "Pre-Departure Work Scope Locked — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("locked_count", lockedItems.size)
            .put("confirmed_by_name", confirmedByName)
            .put("lock_state", "LOCKED_READ_ONLY")
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Open Job Card")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = jobCard.channelId,
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.WORK_DONE_LOCKED,
            bodyText = "Pre-Departure Work Done LOCKED (${jobCard.jobCardNo}): ${lockedItems.size} baseline task(s) locked read-only by $confirmedByName ($titles). Additional work requires Dashboard approval & pricing.",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = 0L,
            syncStatus = ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromWorkDoneOrderRequested(
        jobCard: JobCard,
        item: JobWorkDoneItem,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "work-done-req:${item.workItemId}",
    ): ChatMessage {
        val payload = JSONObject()
            .put("card_title", "Additional Work Order Requested — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("work_item_id", item.workItemId)
            .put("title", item.title)
            .put("description", item.description)
            .put("qty", item.qty)
            .put("approval_status", item.approvalStatus.wireName)
            .put("requested_by_name", item.requestedByName ?: "Technician")
            .put("request_evidence_photo_id", item.requestEvidencePhotoId ?: JSONObject.NULL)
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Review & Price on Dashboard")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = item.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.WORK_DONE_ORDER_REQUESTED,
            bodyText = "New Work Done Order requested (${jobCard.jobCardNo}): ${item.title} × ${item.qty} by ${item.requestedByName ?: "Technician"} • Awaiting Dashboard approval & pricing.",
            attachmentLocalUri = item.requestEvidencePhotoUri,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = 0L,
            syncStatus = if (item.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromWorkDoneOrderApproved(
        jobCard: JobCard,
        item: JobWorkDoneItem,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "work-done-approved:${item.workItemId}",
    ): ChatMessage {
        val rateText = item.unitRate?.let { "KES ${fmt2(it)}" } ?: "KES 0.00"
        val payload = JSONObject()
            .put("card_title", "Additional Work Order Approved — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("work_item_id", item.workItemId)
            .put("title", item.title)
            .put("qty", item.qty)
            .put("approval_status", item.approvalStatus.wireName)
            .put("coverage_type", item.coverageType.wireName)
            .put("approved_unit_rate", item.unitRate ?: 0.0)
            .put("line_total", item.lineTotal)
            .put("approved_by_id", item.approvedById ?: "admin")
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", "Complete with Photo")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = item.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.WORK_DONE_ORDER_APPROVED,
            bodyText = "Additional Work Order APPROVED (${jobCard.jobCardNo}): ${item.title} × ${item.qty} • Coverage: ${item.coverageType.wireName} • Approved Rate: $rateText • Total: KES ${fmt2(item.lineTotal)}",
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = 0L,
            serverReceivedAtIsoUtc = item.approvedAtServerIsoUtc,
            syncStatus = if (item.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    fun fromWorkDonePhotoCompleted(
        jobCard: JobCard,
        item: JobWorkDoneItem,
        occurredAtIsoUtc: String,
        idempotencyKey: String = "work-done-photo-done:${item.workItemId}",
        clipDurationSec: Int? = null,
    ): ChatMessage {
        val techName = item.completedByName ?: "Technician"
        val photoRef = item.completionPhotoRemoteUrl ?: item.completionPhotoLocalUri
        val isVideo = (item.completionPhotoId?.startsWith("wd-video-", ignoreCase = true) == true) ||
            listOfNotNull(item.completionPhotoRemoteUrl, item.completionPhotoLocalUri).any { raw ->
                val clean = raw.substringBefore('?').lowercase(Locale.US)
                clean.endsWith(".mp4") || clean.endsWith(".mov") || clean.endsWith(".webm") || clean.endsWith(".3gp")
            }
        val proofLabel = when {
            isVideo && clipDurationSec != null -> "Video Clip (${clipDurationSec}s)"
            isVideo -> "Video Clip"
            else -> "Photo"
        }
        val payload = JSONObject()
            .put("card_title", "Work Done Completed with $proofLabel — ${jobCard.jobCardNo}")
            .put("job_card_id", jobCard.id)
            .put("job_card_no", jobCard.jobCardNo)
            .put("work_item_id", item.workItemId)
            .put("title", item.title)
            .put("qty", item.qty)
            .put("completion_status", item.completionStatus.wireName)
            .put("completion_photo_id", item.completionPhotoId ?: JSONObject.NULL)
            .put("media_type", if (isVideo) "video/mp4" else "image/jpeg")
            .put("clip_duration_sec", clipDurationSec ?: JSONObject.NULL)
            .put("thumbnail_url", photoRef ?: JSONObject.NULL)
            .put("completed_by_name", techName)
            .put("completed_at_device", item.completedAtDeviceIsoUtc ?: occurredAtIsoUtc)
            .put("coverage_type", item.coverageType.wireName)
            .put("unit_rate", item.unitRate ?: 0.0)
            .put("line_total", item.lineTotal)
            .put("photo_tag", "After_Work")
            .put("visibility", "Shared_Asset_Thread")
            .put("quick_action", "OPEN_JOB_CARD")
            .put("quick_action_label", if (isVideo) "Play Completion Video" else "Inspect Completion Photo")

        return ChatMessage(
            messageId = "eng-$idempotencyKey",
            idempotencyKey = idempotencyKey,
            channelId = item.channelId.ifBlank { jobCard.channelId },
            assetId = jobCard.assetId,
            jobCardId = jobCard.id,
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.WORK_DONE_PHOTO_COMPLETED,
            bodyText = "Work Done COMPLETED (${jobCard.jobCardNo}): ${item.title} × ${item.qty} • Verified with $proofLabel by $techName • Total: KES ${fmt2(item.lineTotal)}",
            attachmentUrl = item.completionPhotoRemoteUrl,
            attachmentLocalUri = item.completionPhotoLocalUri,
            structuredPayloadJson = payload.toString(),
            occurredAtDeviceIsoUtc = occurredAtIsoUtc,
            monotonicElapsedMs = item.completedMonotonicMs ?: 0L,
            serverReceivedAtIsoUtc = item.completedAtServerIsoUtc,
            syncStatus = if (item.isSynced) ChatSyncStatus.SYNCED else ChatSyncStatus.QUEUED_OFFLINE,
        )
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}
