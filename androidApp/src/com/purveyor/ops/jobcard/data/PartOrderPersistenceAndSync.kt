package com.purveyor.ops.jobcard.data

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.domain.LocalEngineChatCardFactory
import com.purveyor.ops.jobcard.domain.AdditionalPartDeliveryTimer
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.DeliveryPricingMode
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.PartApprovalStatus
import com.purveyor.ops.jobcard.domain.PartOrderEvaluator
import com.purveyor.ops.jobcard.domain.PartOrderJsonMapper
import com.purveyor.ops.jobcard.domain.PartOrderLockState
import com.purveyor.ops.jobcard.domain.PartOrderOriginType
import com.purveyor.ops.jobcard.domain.PartOrderSummarySnapshot
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.persistence.RoomIoBridge
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.time.AndroidClockSource
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.IsoUtcTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class PendingPartOrderAction(
    val idempotencyKey: String,
    val jobCardId: String,
    val actionType: String,
    val targetId: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

interface PartOrderLocalStore {
    fun listItems(jobCardId: String): List<JobPartOrderItem>
    fun getItem(lineId: String): JobPartOrderItem?
    fun saveItem(item: JobPartOrderItem)
    fun deleteItem(lineId: String)
    fun listTimers(jobCardId: String): List<AdditionalPartDeliveryTimer>
    fun getTimer(timerId: String): AdditionalPartDeliveryTimer?
    fun saveTimer(timer: AdditionalPartDeliveryTimer)
    fun isBaselineLocked(jobCardId: String): Boolean
    fun setBaselineLocked(jobCardId: String, locked: Boolean)
    fun enqueuePendingAction(action: PendingPartOrderAction)
    fun listPendingActions(): List<PendingPartOrderAction>
    fun removePendingAction(idempotencyKey: String)
    fun recordPendingFailure(idempotencyKey: String, error: String)
    fun pendingCount(): Int
}

class InMemoryPartOrderLocalStore : PartOrderLocalStore {
    private val items = linkedMapOf<String, JobPartOrderItem>()
    private val timers = linkedMapOf<String, AdditionalPartDeliveryTimer>()
    private val lockedJobs = mutableSetOf<String>()
    private val pending = linkedMapOf<String, PendingPartOrderAction>()

    override fun listItems(jobCardId: String): List<JobPartOrderItem> =
        items.values.filter { it.jobCardId == jobCardId }

    override fun getItem(lineId: String): JobPartOrderItem? = items[lineId]

    override fun saveItem(item: JobPartOrderItem) {
        items[item.partOrderLineId] = item
    }

    override fun deleteItem(lineId: String) {
        items.remove(lineId)
    }

    override fun listTimers(jobCardId: String): List<AdditionalPartDeliveryTimer> =
        timers.values.filter { it.jobCardId == jobCardId }

    override fun getTimer(timerId: String): AdditionalPartDeliveryTimer? = timers[timerId]

    override fun saveTimer(timer: AdditionalPartDeliveryTimer) {
        timers[timer.deliveryTimerId] = timer
    }

    override fun isBaselineLocked(jobCardId: String): Boolean =
        lockedJobs.contains(jobCardId) || listItems(jobCardId).any {
            it.originType == PartOrderOriginType.PRE_DEPARTURE_BASELINE &&
                it.lockState == PartOrderLockState.LOCKED_READ_ONLY
        }

    override fun setBaselineLocked(jobCardId: String, locked: Boolean) {
        if (locked) lockedJobs.add(jobCardId) else lockedJobs.remove(jobCardId)
    }

    override fun enqueuePendingAction(action: PendingPartOrderAction) {
        pending[action.idempotencyKey] = action
    }

    override fun listPendingActions(): List<PendingPartOrderAction> =
        pending.values.sortedBy { it.createdAtEpochMs }

    override fun removePendingAction(idempotencyKey: String) {
        pending.remove(idempotencyKey)
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        val curr = pending[idempotencyKey] ?: return
        pending[idempotencyKey] = curr.copy(attemptCount = curr.attemptCount + 1, lastError = error)
    }

    override fun pendingCount(): Int = pending.size
}

/**
 * Room-backed [PartOrderLocalStore] that hydrates an in-memory cache via [preloadOnIo] on [Dispatchers.IO]
 * and dispatches all SQLite writes asynchronously through [RoomIoBridge], so no Room DAO call
 * ever runs on the Android main thread.
 */
class RoomPartOrderLocalStore(
    private val db: PurveyorJobCardDatabase,
) : PartOrderLocalStore {

    private val lock = Any()
    private var cache = InMemoryPartOrderLocalStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedItems = db.jobPartOrderItemDao().listAll().mapNotNull { entity ->
            runCatching {
                PartOrderJsonMapper.itemFromJson(JSONObject(entity.snapshotJson), isSyncedDefault = entity.isSynced)
            }.getOrNull()
        }
        val loadedTimers = db.additionalPartDeliveryTimerDao().listAll().mapNotNull { entity ->
            runCatching {
                PartOrderJsonMapper.timerFromJson(JSONObject(entity.snapshotJson), isSyncedDefault = entity.isSynced)
            }.getOrNull()
        }
        val loadedPending = db.pendingPartOrderActionDao().getPending().map {
            PendingPartOrderAction(
                idempotencyKey = it.idempotencyKey,
                jobCardId = it.jobCardId,
                actionType = it.actionType,
                targetId = it.targetId,
                payloadJson = it.payloadJson,
                attemptCount = it.attemptCount,
                lastError = it.lastError,
                createdAtEpochMs = it.createdAtEpochMs,
            )
        }
        synchronized(lock) {
            val fresh = InMemoryPartOrderLocalStore()
            loadedItems.forEach { fresh.saveItem(it) }
            loadedTimers.forEach { fresh.saveTimer(it) }
            loadedPending.forEach { fresh.enqueuePendingAction(it) }
            cache = fresh
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun listItems(jobCardId: String): List<JobPartOrderItem> =
        synchronized(lock) { cache.listItems(jobCardId) }

    override fun getItem(lineId: String): JobPartOrderItem? =
        synchronized(lock) { cache.getItem(lineId) }

    override fun saveItem(item: JobPartOrderItem) {
        synchronized(lock) { cache.saveItem(item) }
        val entity = JobPartOrderItemEntity(
            partOrderLineId = item.partOrderLineId,
            idempotencyKey = item.idempotencyKey,
            jobCardId = item.jobCardId,
            originType = item.originType.wireName,
            lockState = item.lockState.wireName,
            approvalStatus = item.approvalStatus.wireName,
            snapshotJson = PartOrderJsonMapper.itemToJson(item).toString(),
            isSynced = item.isSynced,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        RoomIoBridge.enqueueWrite { db.jobPartOrderItemDao().upsert(entity) }
    }

    override fun deleteItem(lineId: String) {
        synchronized(lock) { cache.deleteItem(lineId) }
        RoomIoBridge.enqueueWrite { db.jobPartOrderItemDao().deleteById(lineId) }
    }

    override fun listTimers(jobCardId: String): List<AdditionalPartDeliveryTimer> =
        synchronized(lock) { cache.listTimers(jobCardId) }

    override fun getTimer(timerId: String): AdditionalPartDeliveryTimer? =
        synchronized(lock) { cache.getTimer(timerId) }

    override fun saveTimer(timer: AdditionalPartDeliveryTimer) {
        synchronized(lock) { cache.saveTimer(timer) }
        val entity = AdditionalPartDeliveryTimerEntity(
            deliveryTimerId = timer.deliveryTimerId,
            idempotencyKey = timer.idempotencyKey,
            jobCardId = timer.jobCardId,
            partOrderLineId = timer.partOrderLineId,
            timerStatus = timer.timerStatus.wireName,
            siteGeoMatched = timer.siteGeoMatched,
            deliveryBillableAmount = timer.deliveryBillableAmount,
            snapshotJson = PartOrderJsonMapper.timerToJson(timer).toString(),
            isSynced = timer.isSynced,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        RoomIoBridge.enqueueWrite { db.additionalPartDeliveryTimerDao().upsert(entity) }
    }

    override fun isBaselineLocked(jobCardId: String): Boolean =
        synchronized(lock) { cache.isBaselineLocked(jobCardId) }

    override fun setBaselineLocked(jobCardId: String, locked: Boolean) {
        synchronized(lock) { cache.setBaselineLocked(jobCardId, locked) }
    }

    override fun enqueuePendingAction(action: PendingPartOrderAction) {
        synchronized(lock) { cache.enqueuePendingAction(action) }
        val entity = PendingPartOrderActionEntity(
            idempotencyKey = action.idempotencyKey,
            jobCardId = action.jobCardId,
            actionType = action.actionType,
            targetId = action.targetId,
            payloadJson = action.payloadJson,
            attemptCount = action.attemptCount,
            lastError = action.lastError,
            status = "PENDING",
            createdAtEpochMs = action.createdAtEpochMs,
        )
        RoomIoBridge.enqueueWrite { db.pendingPartOrderActionDao().upsert(entity) }
    }

    override fun listPendingActions(): List<PendingPartOrderAction> =
        synchronized(lock) { cache.listPendingActions() }

    override fun removePendingAction(idempotencyKey: String) {
        synchronized(lock) { cache.removePendingAction(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.pendingPartOrderActionDao().deleteByKey(idempotencyKey) }
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordPendingFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { db.pendingPartOrderActionDao().recordFailure(idempotencyKey, error) }
    }

    override fun pendingCount(): Int =
        synchronized(lock) { cache.pendingCount() }
}

data class PartOrderApiResponse(
    val success: Boolean,
    val statusCode: Int = 0,
    val bodyJson: JSONObject? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = true,
)

interface PartOrderApiTransport {
    fun sendAction(
        action: PendingPartOrderAction,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String? = null,
        inventoryManagerApiKey: String? = null,
    ): PartOrderApiResponse
}

class OkHttpPartOrderApiTransport(
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : PartOrderApiTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun sendAction(
        action: PendingPartOrderAction,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
        inventoryManagerApiKey: String?,
    ): PartOrderApiResponse {
        val root = baseUrl.trimEnd('/')
        val (method, url) = when (action.actionType) {
            PartOrderRepository.ACTION_STAGE_BASELINE ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/baseline"
            PartOrderRepository.ACTION_UPDATE_LINE ->
                "PATCH" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/${action.targetId}"
            PartOrderRepository.ACTION_DELETE_LINE ->
                "DELETE" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/${action.targetId}"
            PartOrderRepository.ACTION_LOCK_PRE_DEPARTURE ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/lock-pre-departure"
            PartOrderRepository.ACTION_REQUEST_ADDITIONAL ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/additional"
            PartOrderRepository.ACTION_APPROVE_ADDITIONAL ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/${action.targetId}/approve"
            PartOrderRepository.ACTION_REJECT_ADDITIONAL ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/part-orders/${action.targetId}/reject"
            PartOrderRepository.ACTION_STOP_DELIVERY_ARRIVE ->
                "POST" to "$root/api/ops/job-cards/${action.jobCardId}/delivery-timers/${action.targetId}/arrive"
            else -> return PartOrderApiResponse(
                success = false,
                errorMessage = "Unsupported part order action ${action.actionType}",
                retryable = false,
            )
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("X-Idempotency-Key", action.idempotencyKey)

        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        if (!adminApiKey.isNullOrBlank()) {
            reqBuilder.header("X-Admin-Key", adminApiKey)
        }
        if (!inventoryManagerApiKey.isNullOrBlank()) {
            reqBuilder.header("X-Inventory-Manager-Key", inventoryManagerApiKey)
        }

        when (method) {
            "POST" -> reqBuilder.post(action.payloadJson.toRequestBody(JSON_MEDIA))
            "PATCH" -> reqBuilder.patch(action.payloadJson.toRequestBody(JSON_MEDIA))
            "DELETE" -> reqBuilder.delete()
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                if (resp.isSuccessful) {
                    PartOrderApiResponse(success = true, statusCode = resp.code, bodyJson = parsed)
                } else {
                    val retryable = resp.code == 401 || resp.code == 403 || resp.code == 408 ||
                        resp.code == 429 || resp.code >= 500
                    PartOrderApiResponse(
                        success = false,
                        statusCode = resp.code,
                        bodyJson = parsed,
                        errorMessage = parsed?.optString("message")?.takeIf { it.isNotBlank() }
                            ?: "HTTP ${resp.code}: $raw",
                        retryable = retryable,
                    )
                }
            }
        } catch (ex: IOException) {
            PartOrderApiResponse(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
                retryable = true,
            )
        }
    }
}

data class PartOrderActionResult(
    val success: Boolean,
    val summary: PartOrderSummarySnapshot,
    val item: JobPartOrderItem? = null,
    val deliveryTimer: AdditionalPartDeliveryTimer? = null,
    val shortfallItems: List<JobPartOrderItem> = emptyList(),
    val errorMessage: String? = null,
)

class PartOrderRepository(
    private val store: PartOrderLocalStore = InMemoryPartOrderLocalStore(),
    private val clock: ClockSource = AndroidClockSource,
    private val transport: PartOrderApiTransport? = null,
    private val chatRepository: AssetChatRepository? = null,
    private val syncScheduler: SyncWorkScheduler = NoOpSyncWorkScheduler,
    private val baseUrl: String = JobCardSyncWorker.DEFAULT_BASE_URL,
    private val nowIsoUtcProvider: () -> String = { IsoUtcTime.formatEpochMs(clock.wallClockEpochMs()) },
) {
    private fun enqueueAndSchedule(action: PendingPartOrderAction) {
        store.enqueuePendingAction(action)
        syncScheduler.scheduleImmediateSync(baseUrl, null, null)
    }

    companion object {
        const val ACTION_STAGE_BASELINE = "STAGE_BASELINE"
        const val ACTION_UPDATE_LINE = "UPDATE_LINE"
        const val ACTION_DELETE_LINE = "DELETE_LINE"
        const val ACTION_LOCK_PRE_DEPARTURE = "LOCK_PRE_DEPARTURE"
        const val ACTION_REQUEST_ADDITIONAL = "REQUEST_ADDITIONAL"
        const val ACTION_APPROVE_ADDITIONAL = "APPROVE_ADDITIONAL"
        const val ACTION_REJECT_ADDITIONAL = "REJECT_ADDITIONAL"
        const val ACTION_STOP_DELIVERY_ARRIVE = "STOP_DELIVERY_ARRIVE"
    }

    fun getSummary(jobCardId: String): PartOrderSummarySnapshot =
        PartOrderSummarySnapshot(
            preDepartureLocked = store.isBaselineLocked(jobCardId),
            items = store.listItems(jobCardId),
            deliveryTimers = store.listTimers(jobCardId),
        )

    fun pendingSyncCount(): Int = store.pendingCount()

    fun currentMonotonicMs(): Long = clock.elapsedRealtimeMs()

    fun mergeServerSummary(jobCardId: String, summary: PartOrderSummarySnapshot) {
        if (summary.preDepartureLocked) {
            store.setBaselineLocked(jobCardId, true)
        }
        summary.items.forEach { store.saveItem(it) }
        summary.deliveryTimers.forEach { store.saveTimer(it) }
    }

    /**
     * Preloads dispatched [JobCard.partsUsed] into editable `DRAFT` `PRE_DEPARTURE_BASELINE` lines
     * with `orderedQty` preserved so technicians can verify/adjust only the quantity at base.
     */
    fun ensureBaselinePreloaded(jobCard: JobCard): PartOrderSummarySnapshot {
        if (store.isBaselineLocked(jobCard.id) || jobCard.preDeparturePartsLocked) {
            return getSummary(jobCard.id)
        }
        val nowIso = nowIsoUtcProvider()
        val existingByCode = store.listItems(jobCard.id)
            .filter { it.originType == PartOrderOriginType.PRE_DEPARTURE_BASELINE }
            .associateBy { it.erpnextItemCode.trim().lowercase() }

        jobCard.partsUsed.forEachIndexed { idx, p ->
            val code = p.erpnextItemCode.trim().ifBlank { "PART-${idx + 1}" }
            val name = p.itemName.trim().ifBlank { code }
            val orderedQty = p.qty.coerceAtLeast(0.0)
            val existing = existingByCode[code.lowercase()]
            if (existing == null) {
                val dash = maxOf(p.dashboardUnitPrice, p.erpUnitPrice)
                val effBillable = p.isBillable && p.coverageReason == CoverageReason.BILLABLE
                val sub = if (effBillable) PartOrderEvaluator.roundMoney(orderedQty * dash) else 0.0
                store.saveItem(
                    JobPartOrderItem(
                        partOrderLineId = "pol-base-${jobCard.id}-$idx",
                        idempotencyKey = "base-${jobCard.id}-$code-$idx",
                        jobCardId = jobCard.id,
                        assetId = jobCard.assetId.takeIf { it.isNotBlank() },
                        originType = PartOrderOriginType.PRE_DEPARTURE_BASELINE,
                        lockState = PartOrderLockState.DRAFT,
                        approvalStatus = PartApprovalStatus.NOT_REQUIRED,
                        erpnextItemCode = code,
                        itemName = name,
                        qty = orderedQty,
                        orderedQty = orderedQty,
                        uom = p.uom.ifBlank { "Nos" },
                        erpUnitPrice = p.erpUnitPrice,
                        dashboardUnitPrice = dash,
                        isBillable = effBillable,
                        coverageType = p.coverageReason,
                        lineSubtotal = sub,
                        createdAtDeviceIsoUtc = nowIso,
                        isSynced = true,
                    ),
                )
            } else if (existing.lockState != PartOrderLockState.LOCKED_READ_ONLY &&
                kotlin.math.abs(existing.orderedQty - orderedQty) > 0.0001
            ) {
                val syncedQty = if (kotlin.math.abs(existing.qty - existing.orderedQty) <= 0.0001) {
                    orderedQty
                } else {
                    existing.qty
                }
                val effBillable = existing.isBillable && existing.coverageType == CoverageReason.BILLABLE
                val sub = if (effBillable) PartOrderEvaluator.roundMoney(syncedQty * existing.dashboardUnitPrice) else 0.0
                store.saveItem(
                    existing.copy(
                        orderedQty = orderedQty,
                        qty = syncedQty,
                        lineSubtotal = sub,
                    ),
                )
            }
        }
        return getSummary(jobCard.id)
    }

    fun stageBaselinePart(
        jobCard: JobCard,
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String = "Nos",
        erpUnitPrice: Double,
        dashboardUnitPrice: Double = erpUnitPrice,
        isBillable: Boolean = true,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        idempotencyKey: String = "stage-base-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
    ): PartOrderActionResult {
        if (store.isBaselineLocked(jobCard.id) || jobCard.preDeparturePartsLocked) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Pre-departure parts are LOCKED_READ_ONLY after Pre-Site Checklist confirmation. Submit extra items as an Additional Part Order.",
            )
        }
        if (qty <= 0.0) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Part quantity must be greater than 0.",
            )
        }
        val subtotal = runCatching {
            PartOrderEvaluator.computeLineSubtotal(
                qty = qty,
                erpUnitPrice = erpUnitPrice,
                dashboardUnitPrice = dashboardUnitPrice,
                isBillable = isBillable,
                coverageType = coverageType,
                itemCode = erpnextItemCode,
            )
        }.getOrElse { err ->
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = err.message ?: "Invalid part pricing",
            )
        }

        val nowIso = nowIsoUtcProvider()
        val effBillable = isBillable && coverageType == CoverageReason.BILLABLE
        val line = JobPartOrderItem(
            partOrderLineId = "pol-${UUID.randomUUID().toString().take(10)}",
            idempotencyKey = idempotencyKey,
            jobCardId = jobCard.id,
            assetId = jobCard.assetId.takeIf { it.isNotBlank() },
            originType = PartOrderOriginType.PRE_DEPARTURE_BASELINE,
            lockState = PartOrderLockState.DRAFT,
            approvalStatus = PartApprovalStatus.NOT_REQUIRED,
            erpnextItemCode = erpnextItemCode.trim(),
            itemName = itemName.trim(),
            qty = qty,
            uom = uom.trim().ifBlank { "Nos" },
            erpUnitPrice = PartOrderEvaluator.roundMoney(erpUnitPrice.coerceAtLeast(0.0)),
            dashboardUnitPrice = PartOrderEvaluator.roundMoney(dashboardUnitPrice),
            isBillable = effBillable,
            coverageType = coverageType,
            lineSubtotal = subtotal,
            createdAtDeviceIsoUtc = nowIso,
            isSynced = false,
        )
        store.saveItem(line)
        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("erpnext_item_code", line.erpnextItemCode)
            .put("item_name", line.itemName)
            .put("qty", line.qty)
            .put("uom", line.uom)
            .put("erp_unit_price", line.erpUnitPrice)
            .put("dashboard_unit_price", line.dashboardUnitPrice)
            .put("is_billable", line.isBillable)
            .put("coverage_type", line.coverageType.wireName)
            .put("created_at_device", nowIso)
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = ACTION_STAGE_BASELINE,
                targetId = line.partOrderLineId,
                payloadJson = payload.toString(),
            ),
        )
        return PartOrderActionResult(success = true, summary = getSummary(jobCard.id), item = line)
    }

    fun updatePartOrderItem(
        jobCard: JobCard,
        partOrderLineId: String,
        newQty: Double? = null,
        newDashboardUnitPrice: Double? = null,
        newCoverageType: CoverageReason? = null,
        newIsBillable: Boolean? = null,
    ): PartOrderActionResult {
        val existing = store.getItem(partOrderLineId)
            ?: return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Part order line $partOrderLineId not found.",
            )
        if (existing.lockState == PartOrderLockState.LOCKED_READ_ONLY) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Baseline part '${existing.itemName}' is LOCKED_READ_ONLY after Pre-Site Checklist confirmation and cannot be edited.",
            )
        }
        if (existing.approvalStatus == PartApprovalStatus.APPROVED) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Approved additional part '${existing.itemName}' cannot be edited.",
            )
        }
        val qty = (newQty ?: existing.qty).coerceAtLeast(0.0)
        if (existing.originType != PartOrderOriginType.PRE_DEPARTURE_BASELINE && qty <= 0.0) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Additional part quantity must be greater than 0.",
            )
        }
        val dash = newDashboardUnitPrice ?: existing.dashboardUnitPrice
        val cov = newCoverageType ?: existing.coverageType
        val bill = newIsBillable ?: existing.isBillable
        val subtotal = runCatching {
            PartOrderEvaluator.computeLineSubtotal(
                qty = qty,
                erpUnitPrice = existing.erpUnitPrice,
                dashboardUnitPrice = dash,
                isBillable = bill,
                coverageType = cov,
                itemCode = existing.erpnextItemCode,
            )
        }.getOrElse { err ->
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = err.message ?: "Invalid part pricing",
            )
        }

        val updated = existing.copy(
            qty = qty,
            orderedQty = existing.orderedQty,
            dashboardUnitPrice = PartOrderEvaluator.roundMoney(dash),
            coverageType = cov,
            isBillable = bill && cov == CoverageReason.BILLABLE,
            lineSubtotal = subtotal,
            isSynced = false,
        )
        store.saveItem(updated)
        if (!partOrderLineId.startsWith("pol-base-${jobCard.id}-")) {
            val idem = "upd-part-$partOrderLineId-${UUID.randomUUID().toString().take(8)}"
            val payload = JSONObject()
                .put("qty", updated.qty)
                .put("dashboard_unit_price", updated.dashboardUnitPrice)
                .put("coverage_type", updated.coverageType.wireName)
                .put("is_billable", updated.isBillable)
            enqueueAndSchedule(
                PendingPartOrderAction(
                    idempotencyKey = idem,
                    jobCardId = jobCard.id,
                    actionType = ACTION_UPDATE_LINE,
                    targetId = partOrderLineId,
                    payloadJson = payload.toString(),
                ),
            )
        }
        return PartOrderActionResult(success = true, summary = getSummary(jobCard.id), item = updated)
    }

    fun deletePartOrderItem(
        jobCard: JobCard,
        partOrderLineId: String,
    ): PartOrderActionResult {
        val existing = store.getItem(partOrderLineId)
            ?: return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Part order line $partOrderLineId not found.",
            )
        if (existing.lockState == PartOrderLockState.LOCKED_READ_ONLY) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Baseline part '${existing.itemName}' is LOCKED_READ_ONLY and cannot be removed.",
            )
        }
        if (existing.approvalStatus == PartApprovalStatus.APPROVED) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Approved additional part '${existing.itemName}' cannot be removed.",
            )
        }
        store.deleteItem(partOrderLineId)
        val idem = "del-part-$partOrderLineId-${UUID.randomUUID().toString().take(8)}"
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idem,
                jobCardId = jobCard.id,
                actionType = ACTION_DELETE_LINE,
                targetId = partOrderLineId,
                payloadJson = "{}",
            ),
        )
        return PartOrderActionResult(success = true, summary = getSummary(jobCard.id))
    }

    /**
     * `onPreSiteChecklistConfirmed`: Locks all `PRE_DEPARTURE_BASELINE` lines as `LOCKED_READ_ONLY`,
     * identifies any shortfall lines where `qty < orderedQty`, and emits a `PART_ORDER_LOCKED` summary card.
     */
    fun confirmPreSiteChecklistAndLock(
        jobCard: JobCard,
        confirmedByName: String,
        idempotencyKey: String = "lock-pre-dep-${jobCard.id}",
    ): PartOrderActionResult {
        val alreadyLocked = store.isBaselineLocked(jobCard.id)
        val nowIso = nowIsoUtcProvider()
        val monoMs = clock.elapsedRealtimeMs()

        // Ensure all dispatched `partsUsed` are preloaded as PRE_DEPARTURE_BASELINE items
        ensureBaselinePreloaded(jobCard)

        // Mark all PRE_DEPARTURE_BASELINE items as LOCKED_READ_ONLY
        val lockedBaseline = store.listItems(jobCard.id)
            .filter { it.originType == PartOrderOriginType.PRE_DEPARTURE_BASELINE }
            .map { it.copy(lockState = PartOrderLockState.LOCKED_READ_ONLY) }
        lockedBaseline.forEach { store.saveItem(it) }
        store.setBaselineLocked(jobCard.id, true)

        val shortfallItems = lockedBaseline.filter { it.hasShortfall }

        if (!alreadyLocked) {
            val baselineQtyArray = JSONArray()
            lockedBaseline.forEach { item ->
                baselineQtyArray.put(
                    JSONObject()
                        .put("part_order_line_id", item.partOrderLineId)
                        .put("erpnext_item_code", item.erpnextItemCode)
                        .put("ordered_qty", item.orderedQty)
                        .put("qty", item.qty),
                )
            }
            val payload = JSONObject()
                .put("idempotency_key", idempotencyKey)
                .put("confirmed_by_name", confirmedByName)
                .put("confirmed_at_device", nowIso)
                .put("monotonic_elapsed_ms", monoMs)
                .put("baseline_quantities", baselineQtyArray)
            enqueueAndSchedule(
                PendingPartOrderAction(
                    idempotencyKey = idempotencyKey,
                    jobCardId = jobCard.id,
                    actionType = ACTION_LOCK_PRE_DEPARTURE,
                    payloadJson = payload.toString(),
                ),
            )
            chatRepository?.saveEngineMessage(
                LocalEngineChatCardFactory.fromPartOrderLocked(
                    jobCard = jobCard,
                    baselineItems = lockedBaseline,
                    confirmedByName = confirmedByName,
                    occurredAtIsoUtc = nowIso,
                    monotonicElapsedMs = monoMs,
                    idempotencyKey = "part-order-locked:$idempotencyKey",
                ),
            )
        }
        return PartOrderActionResult(
            success = true,
            summary = getSummary(jobCard.id),
            shortfallItems = shortfallItems,
        )
    }

    fun requestAdditionalPart(
        jobCard: JobCard,
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String = "Nos",
        erpUnitPrice: Double,
        dashboardUnitPrice: Double = erpUnitPrice,
        isBillable: Boolean = true,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        photoAttachmentId: String? = null,
        allowOutOfBomOverride: Boolean = false,
        outOfBomReason: String? = null,
        idempotencyKey: String = "req-add-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
    ): PartOrderActionResult {
        if (qty <= 0.0) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Additional part quantity must be greater than 0.",
            )
        }
        val subtotal = runCatching {
            PartOrderEvaluator.computeLineSubtotal(
                qty = qty,
                erpUnitPrice = erpUnitPrice,
                dashboardUnitPrice = dashboardUnitPrice,
                isBillable = isBillable,
                coverageType = coverageType,
                itemCode = erpnextItemCode,
            )
        }.getOrElse { err ->
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = err.message ?: "Invalid additional part pricing",
            )
        }

        val nowIso = nowIsoUtcProvider()
        val effBillable = isBillable && coverageType == CoverageReason.BILLABLE
        val cleanReason = outOfBomReason?.trim()?.takeIf { it.isNotBlank() }
        val displayItemName = if (allowOutOfBomOverride && cleanReason != null && !itemName.contains("[Out-of-BOM:")) {
            "${itemName.trim()} [Out-of-BOM: $cleanReason]"
        } else {
            itemName.trim()
        }
        val line = JobPartOrderItem(
            partOrderLineId = "pol-add-${UUID.randomUUID().toString().take(10)}",
            idempotencyKey = idempotencyKey,
            jobCardId = jobCard.id,
            assetId = jobCard.assetId.takeIf { it.isNotBlank() },
            originType = PartOrderOriginType.ADDITIONAL_REQUESTED,
            lockState = PartOrderLockState.DRAFT,
            approvalStatus = PartApprovalStatus.PENDING_APPROVAL,
            erpnextItemCode = erpnextItemCode.trim(),
            itemName = displayItemName,
            qty = qty,
            uom = uom.trim().ifBlank { "Nos" },
            erpUnitPrice = PartOrderEvaluator.roundMoney(erpUnitPrice.coerceAtLeast(0.0)),
            dashboardUnitPrice = PartOrderEvaluator.roundMoney(dashboardUnitPrice),
            isBillable = effBillable,
            coverageType = coverageType,
            lineSubtotal = subtotal,
            photoAttachmentId = photoAttachmentId?.takeIf { it.isNotBlank() },
            createdAtDeviceIsoUtc = nowIso,
            isSynced = false,
        )
        store.saveItem(line)

        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("erpnext_item_code", line.erpnextItemCode)
            .put("item_name", itemName.trim())
            .put("qty", line.qty)
            .put("uom", line.uom)
            .put("erp_unit_price", line.erpUnitPrice)
            .put("dashboard_unit_price", line.dashboardUnitPrice)
            .put("is_billable", line.isBillable)
            .put("coverage_type", line.coverageType.wireName)
            .put("photo_attachment_id", line.photoAttachmentId ?: JSONObject.NULL)
            .put("allow_out_of_bom_override", allowOutOfBomOverride)
            .put("out_of_bom_reason", cleanReason ?: JSONObject.NULL)
            .put("created_at_device", nowIso)
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = ACTION_REQUEST_ADDITIONAL,
                targetId = line.partOrderLineId,
                payloadJson = payload.toString(),
            ),
        )
        return PartOrderActionResult(success = true, summary = getSummary(jobCard.id), item = line)
    }

    /**
     * `onAdditionalPartApproved`: Approves an `ADDITIONAL_REQUESTED` line, immediately starts
     * a site-geo-gated `AdditionalPartDeliveryTimer` (`RUNNING_TO_SITE`), and posts `ADDITIONAL_PART_APPROVED`.
     */
    fun approveAdditionalPart(
        jobCard: JobCard,
        partOrderLineId: String,
        approvedById: String = "inventory-manager",
        approvedByName: String = "Inventory Manager",
        deliveryPricingMode: DeliveryPricingMode = DeliveryPricingMode.PER_HOUR,
        deliveryRate: Double = 1500.0,
        deliveryBaseFee: Double = 0.0,
        idempotencyKey: String = "appr-$partOrderLineId",
    ): PartOrderActionResult {
        val existing = store.getItem(partOrderLineId)
            ?: return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Additional part line $partOrderLineId not found.",
            )
        if (existing.originType != PartOrderOriginType.ADDITIONAL_REQUESTED) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Only ADDITIONAL_REQUESTED part lines require approval.",
            )
        }
        if (existing.approvalStatus == PartApprovalStatus.REJECTED) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Cannot approve a rejected additional part order.",
            )
        }

        val existingTimer = store.listTimers(jobCard.id).firstOrNull { it.partOrderLineId == partOrderLineId }
        if (existing.approvalStatus == PartApprovalStatus.APPROVED && existingTimer != null) {
            return PartOrderActionResult(
                success = true,
                summary = getSummary(jobCard.id),
                item = existing,
                deliveryTimer = existingTimer,
            )
        }

        val nowIso = nowIsoUtcProvider()
        val startedMonoMs = clock.elapsedRealtimeMs()
        val approvedLine = existing.copy(
            lockState = PartOrderLockState.LOCKED_READ_ONLY,
            approvalStatus = PartApprovalStatus.APPROVED,
            approvedById = approvedById,
            approvedAtServerIsoUtc = nowIso,
            isSynced = false,
        )
        store.saveItem(approvedLine)

        val timer = AdditionalPartDeliveryTimer(
            deliveryTimerId = "dlv-${UUID.randomUUID().toString().take(10)}",
            idempotencyKey = "dlv-timer:$idempotencyKey",
            jobCardId = jobCard.id,
            partOrderLineId = partOrderLineId,
            assetId = jobCard.assetId.takeIf { it.isNotBlank() },
            channelId = jobCard.channelId,
            timerStatus = DeliveryTimerStatus.RUNNING_TO_SITE,
            startedAtDeviceIsoUtc = nowIso,
            startedMonotonicMs = startedMonoMs,
            startedAtServerIsoUtc = nowIso,
            siteLat = jobCard.siteLat ?: jobCard.travelSession?.siteLat,
            siteLng = jobCard.siteLng ?: jobCard.travelSession?.siteLng,
            geofenceRadiusM = jobCard.travelSession?.geofenceRadiusM ?: jobCard.geofenceRadiusM,
            deliveryPricingMode = deliveryPricingMode,
            deliveryRate = PartOrderEvaluator.roundMoney(deliveryRate.coerceAtLeast(0.0)),
            deliveryBaseFee = PartOrderEvaluator.roundMoney(deliveryBaseFee.coerceAtLeast(0.0)),
            deliveryBillableAmount = 0.0,
            isSynced = false,
        )
        store.saveTimer(timer)

        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("approved_by_id", approvedById)
            .put("approved_by_name", approvedByName)
            .put("started_at_device", nowIso)
            .put("started_monotonic_ms", startedMonoMs)
            .put("delivery_pricing_mode", deliveryPricingMode.wireName)
            .put("delivery_rate", timer.deliveryRate)
            .put("delivery_base_fee", timer.deliveryBaseFee)
            .put("site_lat", timer.siteLat ?: JSONObject.NULL)
            .put("site_lng", timer.siteLng ?: JSONObject.NULL)
            .put("geofence_radius_m", timer.geofenceRadiusM)
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = ACTION_APPROVE_ADDITIONAL,
                targetId = partOrderLineId,
                payloadJson = payload.toString(),
            ),
        )

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromAdditionalPartApproved(
                jobCard = jobCard,
                item = approvedLine,
                timer = timer,
                approvedByName = approvedByName,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "additional-part-approved:$idempotencyKey",
            ),
        )
        return PartOrderActionResult(
            success = true,
            summary = getSummary(jobCard.id),
            item = approvedLine,
            deliveryTimer = timer,
        )
    }

    fun rejectAdditionalPart(
        jobCard: JobCard,
        partOrderLineId: String,
        rejectionReason: String,
        rejectedById: String = "inventory-manager",
    ): PartOrderActionResult {
        val existing = store.getItem(partOrderLineId)
            ?: return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Additional part line $partOrderLineId not found.",
            )
        if (existing.approvalStatus == PartApprovalStatus.APPROVED) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Cannot reject an already approved additional part.",
            )
        }
        val cleanReason = rejectionReason.trim()
        if (cleanReason.length < 3) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Rejection reason must be at least 3 characters.",
            )
        }
        val rejected = existing.copy(
            approvalStatus = PartApprovalStatus.REJECTED,
            rejectionReason = cleanReason,
            approvedById = rejectedById,
            isSynced = false,
        )
        store.saveItem(rejected)
        val idem = "rej-$partOrderLineId-${UUID.randomUUID().toString().take(8)}"
        val payload = JSONObject()
            .put("rejection_reason", cleanReason)
            .put("rejected_by_id", rejectedById)
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idem,
                jobCardId = jobCard.id,
                actionType = ACTION_REJECT_ADDITIONAL,
                targetId = partOrderLineId,
                payloadJson = payload.toString(),
            ),
        )
        return PartOrderActionResult(success = true, summary = getSummary(jobCard.id), item = rejected)
    }

    /**
     * `stopDeliveryTimerOnSiteArrival`: Strictly enforces site geolocation match before stopping
     * the delivery timer. Blocks stopping when outside geofence, GPS accuracy is too poor, or
     * mock GPS is detected (unless a verified admin override with reason is provided).
     */
    fun stopDeliveryTimerOnSiteArrival(
        jobCard: JobCard,
        deliveryTimerId: String,
        fix: GeoFix,
        receivedByName: String,
        receivedByRoleOrId: String = "Technician",
        adminGeoOverride: Boolean = false,
        geoOverrideReason: String? = null,
        geoOverrideBy: String? = null,
        idempotencyKey: String = "arrive-$deliveryTimerId-${UUID.randomUUID().toString().take(8)}",
    ): PartOrderActionResult {
        val timer = store.getTimer(deliveryTimerId)
            ?: return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                errorMessage = "Delivery timer $deliveryTimerId not found.",
            )
        if (timer.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE) {
            return PartOrderActionResult(
                success = true,
                summary = getSummary(jobCard.id),
                deliveryTimer = timer,
            )
        }
        if (timer.timerStatus != DeliveryTimerStatus.RUNNING_TO_SITE) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                deliveryTimer = timer,
                errorMessage = "Delivery timer is ${timer.timerStatus.wireName} and cannot be stopped.",
            )
        }
        val cleanReceiver = receivedByName.trim()
        if (cleanReceiver.length < 2) {
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                deliveryTimer = timer,
                errorMessage = "Enter the site receiver's name before confirming part arrival.",
            )
        }

        val siteLat = timer.siteLat ?: jobCard.siteLat ?: jobCard.travelSession?.siteLat
        val siteLng = timer.siteLng ?: jobCard.siteLng ?: jobCard.travelSession?.siteLng
        val radiusM = timer.geofenceRadiusM
        val gate = PartOrderEvaluator.evaluateDeliveryArrivalGate(
            fix = fix,
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusM = radiusM,
            adminGeoOverride = adminGeoOverride,
            geoOverrideReason = geoOverrideReason,
        )

        if (!gate.canStop) {
            // Keep timer RUNNING_TO_SITE while recording latest failed attempt telemetry
            val updatedBlocked = timer.copy(
                siteLat = siteLat,
                siteLng = siteLng,
                arrivalLat = fix.lat,
                arrivalLng = fix.lng,
                arrivalAccuracyM = fix.accuracyMeters.toDouble(),
                distanceToSiteM = gate.distanceToSiteM,
                isMockLocation = fix.isFromMockProvider,
                siteGeoMatched = false,
            )
            store.saveTimer(updatedBlocked)
            return PartOrderActionResult(
                success = false,
                summary = getSummary(jobCard.id),
                deliveryTimer = updatedBlocked,
                errorMessage = gate.blockingReason ?: "Part Delivery Timer cannot stop until site geolocation matches.",
            )
        }

        val nowIso = nowIsoUtcProvider()
        val arrivedMonoMs = clock.elapsedRealtimeMs()
        val elapsedMs = PartOrderEvaluator.computeLiveDeliveryElapsedMs(timer, arrivedMonoMs)
        val deliveryFee = PartOrderEvaluator.computeDeliveryBillableAmount(
            elapsedMs = elapsedMs,
            pricingMode = timer.deliveryPricingMode,
            deliveryRate = timer.deliveryRate,
            deliveryBaseFee = timer.deliveryBaseFee,
        )

        val stopped = timer.copy(
            timerStatus = DeliveryTimerStatus.ARRIVED_AT_SITE,
            arrivedAtDeviceIsoUtc = nowIso,
            arrivedMonotonicMs = arrivedMonoMs,
            arrivedAtServerIsoUtc = nowIso,
            elapsedDeliveryMs = elapsedMs,
            siteLat = siteLat,
            siteLng = siteLng,
            arrivalLat = fix.lat,
            arrivalLng = fix.lng,
            arrivalAccuracyM = fix.accuracyMeters.toDouble(),
            distanceToSiteM = gate.distanceToSiteM,
            isMockLocation = fix.isFromMockProvider,
            siteGeoMatched = true,
            geoOverrideReason = if (gate.adminOverrideApplied) geoOverrideReason?.trim() else null,
            geoOverrideBy = if (gate.adminOverrideApplied) (geoOverrideBy ?: "Admin") else null,
            receivedByName = cleanReceiver,
            receivedByRoleOrId = receivedByRoleOrId,
            deliveryBillableAmount = deliveryFee,
            isSynced = false,
        )
        store.saveTimer(stopped)

        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("arrived_at_device", nowIso)
            .put("arrived_monotonic_ms", arrivedMonoMs)
            .put("lat", fix.lat)
            .put("lng", fix.lng)
            .put("accuracy_m", fix.accuracyMeters.toDouble())
            .put("is_mock_location", fix.isFromMockProvider)
            .put("received_by_name", cleanReceiver)
            .put("received_by_role_or_id", receivedByRoleOrId)
            .put("admin_geo_override", gate.adminOverrideApplied)
            .put("geo_override_reason", stopped.geoOverrideReason ?: JSONObject.NULL)
            .put("geo_override_by", stopped.geoOverrideBy ?: JSONObject.NULL)
        enqueueAndSchedule(
            PendingPartOrderAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = ACTION_STOP_DELIVERY_ARRIVE,
                targetId = deliveryTimerId,
                payloadJson = payload.toString(),
            ),
        )

        val linkedItem = store.getItem(timer.partOrderLineId)
        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromAdditionalPartArrived(
                jobCard = jobCard,
                item = linkedItem,
                timer = stopped,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "additional-part-arrived:$idempotencyKey",
            ),
        )
        return PartOrderActionResult(
            success = true,
            summary = getSummary(jobCard.id),
            item = linkedItem,
            deliveryTimer = stopped,
        )
    }

    fun flushPendingPartOrderActions(
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String? = null,
        inventoryManagerApiKey: String? = null,
    ): JobCardSyncOutcome {
        val activeTransport = transport ?: return JobCardSyncOutcome(
            syncedCount = 0,
            failedCount = 0,
            lastError = "Offline mode (no Part Order transport configured)",
        )
        val pending = store.listPendingActions()
        var synced = 0
        var failed = 0
        var lastErr: String? = null

        for (action in pending) {
            val resp = activeTransport.sendAction(
                action = action,
                accessToken = accessToken,
                deviceId = deviceId,
                adminApiKey = adminApiKey,
                inventoryManagerApiKey = inventoryManagerApiKey,
            )
            if (resp.success) {
                store.removePendingAction(action.idempotencyKey)
                resp.bodyJson?.let { body ->
                    body.optJSONObject("part_order_item")?.let { itemJson ->
                        store.saveItem(PartOrderJsonMapper.itemFromJson(itemJson, isSyncedDefault = true))
                    }
                    body.optJSONObject("delivery_timer")?.let { timerJson ->
                        store.saveTimer(PartOrderJsonMapper.timerFromJson(timerJson, isSyncedDefault = true))
                    }
                    body.optJSONArray("part_order_items")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let {
                                store.saveItem(PartOrderJsonMapper.itemFromJson(it, isSyncedDefault = true))
                            }
                        }
                    }
                }
                synced += 1
            } else {
                lastErr = resp.errorMessage ?: "Sync error"
                if (!resp.retryable) {
                    store.removePendingAction(action.idempotencyKey)
                } else {
                    store.recordPendingFailure(action.idempotencyKey, lastErr)
                }
                failed += 1
            }
        }
        return JobCardSyncOutcome(syncedCount = synced, failedCount = failed, lastError = lastErr)
    }
}
