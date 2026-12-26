package com.purveyor.ops.jobcard.data

import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.jobcard.domain.AssetBomComponent
import com.purveyor.ops.jobcard.domain.AssetWorkTemplate
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.ChecklistItem
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.PartOrderJsonMapper
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.TransportBillingMode
import com.purveyor.ops.jobcard.domain.TravelJsonMapper
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.jobcard.domain.WorkDoneJsonMapper
import com.purveyor.ops.network.PurveyorApiConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class RealtimeJobEventType(val wireName: String) {
    JOB_CARD_CREATED("JOB_CARD_CREATED"),
    JOB_CARD_ASSIGNED("JOB_CARD_ASSIGNED"),
    JOB_CARD_DELETED("JOB_CARD_DELETED"),
    CHECKLIST_UPDATED("CHECKLIST_UPDATED"),
    BILLING_RULES_UPDATED("BILLING_RULES_UPDATED"),
    CHANNEL_MESSAGE_CREATED("CHANNEL_MESSAGE_CREATED"),
    ;

    companion object {
        fun fromWireName(value: String): RealtimeJobEventType? =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
    }
}

data class RealtimeSyncEvent(
    val eventSeq: Long,
    val eventId: String,
    val eventType: RealtimeJobEventType,
    val jobCardId: String?,
    val assetId: String?,
    val channelId: String?,
    val payload: JSONObject,
    val createdAtIsoUtc: String,
)

data class RealtimeApplyResult(
    val event: RealtimeSyncEvent,
    val updatedJobCard: JobCard? = null,
    val resolvedChannel: AssetChatChannel? = null,
)

data class LiveTechnicianDirectoryEntry(
    val technicianId: String,
    val username: String,
    val fullName: String,
    val role: String,
    val isActive: Boolean,
    val profilePhotoUrl: String? = null,
) {
    val displayLabel: String
        get() = if (fullName.isNotBlank() && !fullName.equals(technicianId, ignoreCase = true)) {
            "$fullName ($technicianId)"
        } else {
            technicianId
        }
}

data class LiveCommissionedAsset(
    val assetId: String,
    val assetName: String,
    val systemType: String,
    val clientName: String,
    val siteName: String,
    val siteLocation: String,
    val status: String,
    val siteImageUrl: String? = null,
)

/**
 * Parses Purveyor backend realtime JSON events (`JOB_CARD_CREATED`, `JOB_CARD_ASSIGNED`,
 * `CHECKLIST_UPDATED`, `BILLING_RULES_UPDATED`, `CHANNEL_MESSAGE_CREATED`) into Kotlin domain models.
 */
object RealtimeJobEventParser {

    fun parseEvent(jsonText: String): RealtimeSyncEvent? {
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        return parseEventObject(obj)
    }

    fun parseEventObject(obj: JSONObject): RealtimeSyncEvent? {
        val type = RealtimeJobEventType.fromWireName(obj.optString("event_type")) ?: return null
        return RealtimeSyncEvent(
            eventSeq = obj.optLong("event_seq", 0L),
            eventId = obj.optString("event_id", ""),
            eventType = type,
            jobCardId = obj.optNullable("job_card_id"),
            assetId = obj.optNullable("asset_id"),
            channelId = obj.optNullable("channel_id"),
            payload = obj.optJSONObject("payload") ?: JSONObject(),
            createdAtIsoUtc = obj.optString("created_at", ""),
        )
    }

    fun parseJobCard(obj: JSONObject): JobCard {
        val jobCardNo = obj.optString("job_card_no", "JC-SYNC")
        val assetId = obj.optNullable("asset_id").orEmpty()
        val channelScope = obj.optString(
            "channel_scope",
            if (assetId.isNotBlank()) "ASSET" else "JOB_CARD",
        )
        val channelId = obj.optNullable("channel_id")
            ?: if (assetId.isNotBlank()) "asset-$assetId" else "job-$jobCardNo"
        val billingConfig = parseBillingConfig(obj.optJSONObject("billing_config"))
        val workDone = parseWorkDoneItems(obj.optJSONArray("work_done_items"))
        val parts = parsePartsUsed(obj.optJSONArray("parts_used"))
        val preChecklist = parseChecklist(obj.optJSONArray("pre_checklist"))
        val postChecklist = parseChecklist(obj.optJSONArray("post_checklist"))
        val assigned = parseStringList(obj.optJSONArray("assigned_technicians")).ifEmpty {
            listOfNotNull(obj.optNullable("assigned_technician"))
        }

        val assetName = obj.optNullable("asset_name")
            ?: if (assetId.isNotBlank()) assetId else "Standalone Job ($jobCardNo)"

        val partOrderSummary = PartOrderJsonMapper.summaryFromJson(obj.optJSONObject("part_order_summary"))
        val workDoneSummary = obj.optJSONObject("work_done_summary")?.let { WorkDoneJsonMapper.summaryFromJson(it) }
        val workDoneOrders = workDoneSummary?.items.orEmpty()

        return JobCard(
            id = obj.getString("id"),
            jobCardNo = jobCardNo,
            assetId = assetId,
            assetName = assetName,
            systemType = obj.optString("system_type", "RO Plant"),
            clientName = obj.optString("client_name", "Client"),
            erpnextCustomerId = obj.optString("erpnext_customer_id", "CUST-GENERAL"),
            siteName = obj.optString("site_name", obj.optString("site_location", "")),
            siteLocation = obj.optString("site_location", ""),
            siteImageUrl = obj.optNullable("site_image_url"),
            scheduledTimeLabel = obj.optNullable("scheduled_at") ?: "Dispatched Live",
            jobType = JobType.fromWireName(obj.optString("job_type")),
            urgency = JobUrgency.fromWireName(obj.optString("urgency")),
            status = JobCardStatus.fromWireName(obj.optString("status")),
            preChecklist = preChecklist,
            preChecklistRecommendation = obj.optString("pre_checklist_recommendation", ""),
            postChecklist = postChecklist,
            postChecklistRecommendation = obj.optString("post_checklist_recommendation", ""),
            workDoneItems = workDone,
            partsUsed = parts,
            billingConfig = billingConfig,
            costBreakdown = BillingCalculator.calculate(
                timerSessions = emptyList(),
                workDoneItems = workDone,
                partsUsed = parts,
                config = billingConfig,
                partOrderItems = partOrderSummary.items,
                deliveryTimers = partOrderSummary.deliveryTimers,
                workDoneOrders = workDoneOrders,
            ),
            idempotencyKey = obj.optString("idempotency_key", "jc-rt-${obj.getString("id")}"),
            serverReceivedAtIsoUtc = obj.optNullable("server_received_at"),
            isSynced = true,
            channelId = channelId,
            channelScope = channelScope,
            assignedTechnicians = assigned,
            siteLat = obj.optDouble("site_lat", Double.NaN).takeIf { !it.isNaN() },
            siteLng = obj.optDouble("site_lng", Double.NaN).takeIf { !it.isNaN() },
            geofenceRadiusM = obj.optDouble("geofence_radius_m", 200.0).takeIf { !it.isNaN() && it > 0.0 } ?: 200.0,
            travelSession = obj.optJSONObject("travel_session")?.let { TravelJsonMapper.sessionFromJson(it) },
            preDeparturePartsLocked = obj.optJSONObject("part_order_summary")?.optBoolean("pre_departure_locked", false) ?: false,
            partOrderItems = partOrderSummary.items,
            deliveryTimers = partOrderSummary.deliveryTimers,
            preDepartureWorkDoneLocked = workDoneSummary?.preDepartureWorkDoneLocked ?: false,
            workDoneOrders = workDoneOrders,
            assetBomComponents = parseAssetBomComponents(obj.optJSONObject("asset_bom_guardrail")?.optJSONArray("components")),
            assetWorkTemplates = parseAssetWorkTemplates(obj.optJSONObject("asset_bom_guardrail")?.optJSONArray("work_done_templates")),
        )
    }

    fun parseAssetBomComponents(arr: JSONArray?): List<AssetBomComponent> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val code = o.optString("erpnext_item_code", "").trim()
                if (code.isBlank()) continue
                add(
                    AssetBomComponent(
                        erpnextItemCode = code,
                        itemName = o.optString("item_name", code).trim().ifBlank { code },
                        qty = o.optDouble("qty", 1.0).takeIf { !it.isNaN() && it > 0.0 } ?: 1.0,
                        uom = o.optString("uom", "Nos").trim().ifBlank { "Nos" },
                        valuationRate = o.optDouble("valuation_rate", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
                        erpUnitPrice = o.optDouble("erp_unit_price", o.optDouble("valuation_rate", 0.0))
                            .takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
                        isFilterConsumable = o.optBoolean("is_filter_consumable", false),
                        technologyType = o.optNullable("technology_type"),
                        spawnedFilterUnitId = o.optNullable("spawned_filter_unit_id"),
                    ),
                )
            }
        }
    }

    fun parseAssetWorkTemplates(arr: JSONArray?): List<AssetWorkTemplate> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title", "").trim()
                if (title.isBlank()) continue
                add(
                    AssetWorkTemplate(
                        templateId = o.optString("template_id", "tpl-$i"),
                        title = title,
                        category = o.optString("category", "Service").trim().ifBlank { "Service" },
                        serviceItemCode = o.optString("service_item_code", "SVC-WORK").trim().ifBlank { "SVC-WORK" },
                        linkedComponentCode = o.optNullable("linked_component_code"),
                        linkedComponentName = o.optNullable("linked_component_name"),
                        linkedFilterUnitId = o.optNullable("linked_filter_unit_id"),
                        defaultQty = o.optDouble("default_qty", 1.0).takeIf { !it.isNaN() && it > 0.0 } ?: 1.0,
                        suggestedRateKes = o.optDouble("suggested_rate_kes", 4500.0)
                            .takeIf { !it.isNaN() && it >= 0.0 } ?: 4500.0,
                        isBomMatched = o.optBoolean("is_bom_matched", true),
                    ),
                )
            }
        }
    }

    fun parseChannel(obj: JSONObject): AssetChatChannel {
        val assetId = obj.optNullable("asset_id").orEmpty()
        val jobCardNo = obj.optNullable("job_card_no")
        val scope = obj.optString("channel_scope", if (assetId.isNotBlank()) "ASSET" else "JOB_CARD")
        return AssetChatChannel(
            channelId = obj.getString("channel_id"),
            assetId = assetId,
            channelName = obj.optString("channel_name", obj.getString("channel_id")),
            siteName = obj.optString("site_name", ""),
            systemType = obj.optString("system_type", "Field Service"),
            lastMessageAtIsoUtc = obj.optNullable("last_message_at"),
            unreadAlertCount = obj.optInt("unread_alert_count", 0),
            channelScope = scope,
            jobCardId = obj.optNullable("job_card_id"),
            jobCardNo = jobCardNo,
        )
    }

    fun parseChecklist(arr: JSONArray?): List<ChecklistItem> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            ChecklistItem(
                id = o.optString("id", "chk-$i"),
                label = o.optString("label", ""),
                category = o.optString("category", "General"),
                required = o.optBoolean("required", true),
                checked = o.optBoolean("checked", false),
                note = o.optString("note", ""),
            )
        }
    }

    fun parseBillingConfig(o: JSONObject?): BillingConfig {
        if (o == null) return BillingConfig()
        return BillingConfig(
            currency = o.optString("currency", "KES").ifBlank { "KES" },
            technicianCount = o.optInt("technician_count", 1),
            hourlyLaborRate = o.optDouble("hourly_labor_rate", 0.0),
            includeBreakInBilling = o.optBoolean("include_break_in_billing", false),
            breakBillingApprovalNote = o.optNullable("break_billing_approval_note"),
            transportMode = runCatching { TransportBillingMode.valueOf(o.optString("transport_mode")) }
                .getOrDefault(TransportBillingMode.ZONE_FLAT),
            zoneFlatRate = o.optDouble("zone_flat_rate", 0.0),
            distanceKm = o.optDouble("distance_km", 0.0),
            ratePerKm = o.optDouble("rate_per_km", 0.0),
            actualReceiptCost = o.optDouble("actual_receipt_cost", 0.0),
            sharedTripNote = o.optString("shared_trip_note", ""),
            sourceWarehouse = o.optString("source_warehouse", "Main Depot - PURV"),
            technicianMultiplier = o.optDouble("technician_multiplier", 1.0),
            transportMinAmount = o.optNullableDouble("transport_min_amount"),
            transportMaxAmount = o.optNullableDouble("transport_max_amount"),
            transportBilledAmount = o.optNullableDouble("transport_billed_amount"),
            transportZoneRef = o.optString("transport_zone_ref", ""),
            transportAdminOverride = o.optBoolean("transport_admin_override", false),
            transportOverrideReason = o.optNullable("transport_override_reason"),
        )
    }

    fun parseWorkDoneItems(arr: JSONArray?): List<WorkDoneItem> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val rate = o.optNullableDouble("work_item_rate") ?: o.optDouble("unit_rate", 0.0)
            WorkDoneItem(
                id = o.optString("id", "w-$i"),
                description = o.optString("description", "Service Task"),
                category = o.optString("category", "Preventive"),
                serviceItemCode = o.optString("service_item_code", "SVC-GEN"),
                qty = o.optDouble("qty", 1.0),
                unitRate = rate,
                isBillable = o.optBoolean("is_billable", true),
                coverageReason = CoverageReason.fromWireName(o.optString("coverage_reason")),
                lineTotal = o.optDouble("line_total", 0.0),
                linkedFilterUnitId = o.optNullable("linked_filter_unit_id"),
                linkedPromptId = o.optNullable("linked_prompt_id"),
            )
        }
    }

    fun parsePartsUsed(arr: JSONArray?): List<PartUsedItem> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val rate = o.optDouble("unit_rate", 0.0)
            val erpPrice = o.optNullableDouble("erp_unit_price") ?: rate
            val dashPrice = o.optNullableDouble("dashboard_unit_price") ?: rate
            PartUsedItem(
                erpnextItemCode = o.optString("erpnext_item_code", "PART-GEN"),
                itemName = o.optString("item_name", "Consumable"),
                qty = o.optDouble("qty", 1.0),
                uom = o.optString("uom", "Nos"),
                unitRate = dashPrice,
                isBillable = o.optBoolean("is_billable", true),
                coverageReason = CoverageReason.fromWireName(o.optString("coverage_reason")),
                lineTotal = o.optDouble("line_total", 0.0),
                resetsFilterUnitId = o.optNullable("resets_filter_unit_id"),
                erpUnitPrice = erpPrice,
                dashboardUnitPrice = dashPrice,
                upwardAdjustmentAmount = o.optNullableDouble("upward_adjustment_amount")
                    ?: (dashPrice - erpPrice).coerceAtLeast(0.0),
            )
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
    }

    private fun JSONObject.optNullable(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONObject.optNullableDouble(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }
}

/**
 * Applies incoming realtime sync events directly into [JobCardRepository] (Room-backed cache)
 * so checklist & billing rule changes are immediately available even if the device goes offline.
 */
class RealtimeJobEventApplier(
    private val repository: JobCardRepository,
) {
    fun apply(event: RealtimeSyncEvent): RealtimeApplyResult {
        val channel = event.payload.optJSONObject("channel")?.let(RealtimeJobEventParser::parseChannel)
        val updatedJob = when (event.eventType) {
            RealtimeJobEventType.JOB_CARD_CREATED,
            RealtimeJobEventType.JOB_CARD_ASSIGNED,
            -> {
                val jcObj = event.payload.optJSONObject("job_card")
                val resetToAssigned = event.payload.optBoolean("reset_to_assigned", false)
                if (jcObj != null) {
                    repository.upsertFromRealtime(
                        incoming = RealtimeJobEventParser.parseJobCard(jcObj),
                        resetToAssigned = resetToAssigned,
                    )
                } else {
                    null
                }
            }

            RealtimeJobEventType.JOB_CARD_DELETED -> {
                val jobId = event.jobCardId ?: event.payload.optString("job_card_id").takeIf { it.isNotBlank() }
                if (jobId != null) {
                    repository.deleteFromRealtime(jobId)
                }
                null
            }

            RealtimeJobEventType.CHECKLIST_UPDATED -> {
                val jobId = event.jobCardId ?: event.payload.optJSONObject("job_card")?.optString("id")
                val pre = RealtimeJobEventParser.parseChecklist(event.payload.optJSONArray("pre_checklist"))
                val post = RealtimeJobEventParser.parseChecklist(event.payload.optJSONArray("post_checklist"))
                val preRec = if (event.payload.has("pre_checklist_recommendation") && !event.payload.isNull("pre_checklist_recommendation")) {
                    event.payload.optString("pre_checklist_recommendation", "")
                } else {
                    null
                }
                val postRec = if (event.payload.has("post_checklist_recommendation") && !event.payload.isNull("post_checklist_recommendation")) {
                    event.payload.optString("post_checklist_recommendation", "")
                } else {
                    null
                }
                if (jobId != null) {
                    repository.applyRealtimeChecklistUpdate(jobId, pre, post, preRec, postRec)
                        ?: event.payload.optJSONObject("job_card")?.let {
                            repository.upsertFromRealtime(RealtimeJobEventParser.parseJobCard(it))
                        }
                } else {
                    null
                }
            }

            RealtimeJobEventType.BILLING_RULES_UPDATED -> {
                val jobId = event.jobCardId ?: event.payload.optJSONObject("job_card")?.optString("id")
                val cfg = RealtimeJobEventParser.parseBillingConfig(event.payload.optJSONObject("billing_config"))
                val work = if (event.payload.has("work_done_items")) {
                    RealtimeJobEventParser.parseWorkDoneItems(event.payload.optJSONArray("work_done_items"))
                } else {
                    null
                }
                val parts = if (event.payload.has("parts_used")) {
                    RealtimeJobEventParser.parsePartsUsed(event.payload.optJSONArray("parts_used"))
                } else {
                    null
                }
                if (jobId != null) {
                    repository.applyRealtimeBillingRulesUpdate(jobId, cfg, work, parts)
                        ?: event.payload.optJSONObject("job_card")?.let {
                            repository.upsertFromRealtime(RealtimeJobEventParser.parseJobCard(it))
                        }
                } else {
                    null
                }
            }

            RealtimeJobEventType.CHANNEL_MESSAGE_CREATED -> null
        }

        return RealtimeApplyResult(
            event = event,
            updatedJobCard = updatedJob,
            resolvedChannel = channel,
        )
    }
}

/**
 * Live WebSocket + HTTP pull catch-up client connecting Android field devices
 * to `/ws/realtime` and `/api/realtime/events`.
 */
class OkHttpRealtimeJobSyncClient(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) {
    private var activeSocket: WebSocket? = null

    fun connectWebSocket(
        sinceSeq: Long,
        accessToken: String?,
        deviceId: String?,
        onEvent: (RealtimeSyncEvent) -> Unit,
        onConnected: () -> Unit = {},
        onDisconnected: (String) -> Unit = {},
    ) {
        disconnect()
        val wsBase = baseUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val url = "$wsBase/ws/realtime?since_seq=$sinceSeq"
        val reqBuilder = Request.Builder().url(url)
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        activeSocket = client.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    onConnected()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    RealtimeJobEventParser.parseEvent(text)?.let(onEvent)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onDisconnected(t.message ?: "Realtime WebSocket disconnected")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onDisconnected(reason.ifBlank { "Closed ($code)" })
                }
            },
        )
    }

    fun disconnect() {
        activeSocket?.close(1000, "Client disconnecting")
        activeSocket = null
    }

    fun pullMissedEvents(
        sinceSeq: Long,
        accessToken: String?,
        deviceId: String?,
    ): List<RealtimeSyncEvent> {
        val url = "${baseUrl.trimEnd('/')}/api/realtime/events?since_seq=$sinceSeq"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string().orEmpty()
                val arr = JSONObject(body).optJSONArray("events") ?: return emptyList()
                buildList {
                    for (i in 0 until arr.length()) {
                        RealtimeJobEventParser.parseEventObject(arr.getJSONObject(i))?.let(::add)
                    }
                }
            }
        } catch (_: IOException) {
            emptyList()
        }
    }

    /**
     * Pulls all live Job Cards assigned to the authenticated technician from `GET /job-cards`.
     */
    fun fetchAssignedJobCards(
        accessToken: String?,
        deviceId: String?,
    ): Result<List<JobCard>> {
        val url = "${baseUrl.trimEnd('/')}/job-cards"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} fetching /job-cards: $body")
                }
                val arr = JSONObject(body).optJSONArray("job_cards") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        runCatching { RealtimeJobEventParser.parseJobCard(arr.getJSONObject(i)) }
                            .getOrNull()
                            ?.let(::add)
                    }
                }
            }
        }
    }

    /**
     * Pulls active technicians from `GET /api/ops/technicians` so assigned technician IDs
     * resolve to real full names from the backend user directory.
     */
    fun fetchTechnicians(
        accessToken: String?,
        deviceId: String?,
    ): Result<List<LiveTechnicianDirectoryEntry>> {
        val url = "${baseUrl.trimEnd('/')}/api/ops/technicians"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} fetching /api/ops/technicians: $body")
                }
                val arr = JSONObject(body).optJSONArray("technicians") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val tid = o.optString("technician_id").trim()
                        if (tid.isNotBlank()) {
                            add(
                                LiveTechnicianDirectoryEntry(
                                    technicianId = tid,
                                    username = o.optString("username", tid),
                                    fullName = o.optString("full_name", tid),
                                    role = o.optString("role", "Technician"),
                                    isActive = o.optBoolean("is_active", true),
                                    profilePhotoUrl = o.optString("profile_photo_url", "").takeIf { it.isNotBlank() && it != "null" },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Pulls commissioned / active system assets from `GET /api/ops/assets`.
     */
    fun fetchCommissionedAssets(
        accessToken: String?,
        deviceId: String?,
    ): Result<List<LiveCommissionedAsset>> {
        val url = "${baseUrl.trimEnd('/')}/api/ops/assets"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} fetching /api/ops/assets: $body")
                }
                val arr = JSONObject(body).optJSONArray("assets") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val aid = o.optString("asset_id").trim()
                        if (aid.isNotBlank()) {
                            add(
                                LiveCommissionedAsset(
                                    assetId = aid,
                                    assetName = o.optString("asset_name", aid),
                                    systemType = o.optString("system_type", "RO Plant").replace('_', ' '),
                                    clientName = o.optString("client_name", ""),
                                    siteName = o.optString("site_name", ""),
                                    siteLocation = o.optString("site_location", ""),
                                    status = o.optString("status", "Commissioned"),
                                    siteImageUrl = o.optString("site_image_url", "").takeIf { it.isNotBlank() && it != "null" },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Updates the authenticated technician's own display name and/or profile photo URL via
     * `PATCH /api/ops/profile` so updates sync across Android and the Dashboard Users page.
     */
    fun updateOwnProfile(
        fullName: String?,
        profilePhotoUrl: String?,
        clearProfilePhoto: Boolean = false,
        accessToken: String?,
        deviceId: String?,
    ): Result<LiveTechnicianDirectoryEntry> {
        val url = "${baseUrl.trimEnd('/')}/api/ops/profile"
        val json = JSONObject().apply {
            if (!fullName.isNullOrBlank()) put("full_name", fullName.trim())
            if (clearProfilePhoto) {
                put("clear_profile_photo", true)
            } else if (!profilePhotoUrl.isNullOrBlank()) {
                put("profile_photo_url", profilePhotoUrl.trim())
            }
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .patch(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} updating /api/ops/profile: $body")
                }
                val profile = JSONObject(body).optJSONObject("profile")
                    ?: throw IOException("Missing profile object in /api/ops/profile response")
                LiveTechnicianDirectoryEntry(
                    technicianId = profile.optString("technician_id"),
                    username = profile.optString("username"),
                    fullName = profile.optString("full_name"),
                    role = profile.optString("role", "Technician"),
                    isActive = profile.optBoolean("is_active", true),
                    profilePhotoUrl = profile.optString("profile_photo_url", "").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }
    }

    /**
     * Updates the default site/project image linked to an asset/project or job card via
     * `PATCH /api/ops/sites/image`, cascading across linked builds and job cards.
     */
    fun updateSiteImage(
        siteImageUrl: String?,
        assetId: String?,
        jobCardId: String?,
        siteName: String?,
        accessToken: String?,
        deviceId: String?,
    ): Result<String?> {
        val url = "${baseUrl.trimEnd('/')}/api/ops/sites/image"
        val json = JSONObject().apply {
            put("site_image_url", siteImageUrl?.trim()?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            if (!assetId.isNullOrBlank()) put("asset_id", assetId.trim())
            if (!jobCardId.isNullOrBlank()) put("job_card_id", jobCardId.trim())
            if (!siteName.isNullOrBlank()) put("site_name", siteName.trim())
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .patch(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} updating /api/ops/sites/image: $body")
                }
                JSONObject(body)
                    .optString("site_image_url", "")
                    .takeIf { it.isNotBlank() && it != "null" }
            }
        }
    }
}
