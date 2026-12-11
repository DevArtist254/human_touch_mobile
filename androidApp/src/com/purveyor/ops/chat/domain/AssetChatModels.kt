package com.purveyor.ops.chat.domain

import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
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
    QUEUED_OFFLINE("Queued_Offline", "Queued • Will sync"),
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
) {
    ADMIN("Admin", canViewBilling = true, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_ADMIN, roleBadge = "Admin"),
    INVENTORY_MANAGER("Inventory_Manager", canViewBilling = true, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_INVENTORY_MANAGER, roleBadge = "Inventory"),
    TECHNICIAN("Technician", canViewBilling = true, isSingleAssetScoped = false, senderType = ChatSenderType.HUMAN_TECH, roleBadge = "Tech"),
    OPERATOR("Operator", canViewBilling = false, isSingleAssetScoped = true, senderType = ChatSenderType.HUMAN_OPERATOR, roleBadge = "Operator"),
    CLIENT_SIGNER("Client_Signer", canViewBilling = false, isSingleAssetScoped = true, senderType = ChatSenderType.HUMAN_OPERATOR, roleBadge = "Operator"),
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
    private val REDACTED_KEYS = setOf(
        "billable_total",
        "grand_total",
        "hourly_labor_rate",
        "unit_rate",
        "line_total",
        "time_on_site_total",
        "transport_total",
        "work_done_billable_total",
        "parts_billable_total",
        "cost_breakdown",
        "billing_status",
        "erpnext_sales_invoice_id",
        "erpnext_stock_entry_id",
        "erpnext_material_request_id",
        "material_request_id",
        "erpnext_sales_invoice",
        "erpnext_stock_entry",
        "unit_rate_hint",
        "internal_rate",
        "internal_cost",
        "components_total_value",
        "assembly_and_commissioning_cost",
        "total_asset_build_value",
        "valuation_rate",
        "erpnext_bom_id",
        "erpnext_asset_id",
    )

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

    fun redactMessageForViewer(
        message: ChatMessage,
        viewerRole: ChatViewerRole,
    ): ChatMessage {
        if (viewerRole.canViewBilling) return message
        val cleanedJson = stripBillingKeys(message.parsedPayload()).toString()
        val cleanedBody = if (
            message.messageKind == ChatMessageKind.JOB_CARD_EVENT ||
            message.messageKind == ChatMessageKind.ASSET_COMMISSIONED_CARD
        ) {
            message.bodyText
                .replace(
                    Regex("\\s*[•|]\\s*(Total|Billable|Build Value|Invoice|ERPNext Invoice|ERPNext BOM)[^•|\\n]*", RegexOption.IGNORE_CASE),
                    "",
                )
                .trim()
        } else {
            message.bodyText
        }
        return message.copy(
            bodyText = cleanedBody,
            structuredPayloadJson = cleanedJson,
        )
    }

    private fun stripBillingKeys(obj: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val lower = key.lowercase(Locale.US)
            if (lower in REDACTED_KEYS ||
                lower.contains("billable") ||
                lower.contains("invoice") ||
                lower.contains("stock_entry") ||
                lower.contains("material_request") ||
                lower.contains("labor_rate") ||
                lower.contains("unit_rate") ||
                lower.contains("grand_total") ||
                lower.contains("cost_breakdown")
            ) {
                continue
            }
            val value = obj.get(key)
            if (value is JSONObject) {
                out.put(key, stripBillingKeys(value))
            } else {
                out.put(key, value)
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

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}
