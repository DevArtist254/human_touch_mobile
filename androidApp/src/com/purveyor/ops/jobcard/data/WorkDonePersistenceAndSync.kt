package com.purveyor.ops.jobcard.data

import android.content.Context
import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.domain.LocalEngineChatCardFactory
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobWorkDoneItem
import com.purveyor.ops.jobcard.domain.WorkDoneApprovalStatus
import com.purveyor.ops.jobcard.domain.WorkDoneCompletionStatus
import com.purveyor.ops.jobcard.domain.WorkDoneEvaluator
import com.purveyor.ops.jobcard.domain.WorkDoneJsonMapper
import com.purveyor.ops.jobcard.domain.WorkDoneLockState
import com.purveyor.ops.jobcard.domain.WorkDoneOriginType
import com.purveyor.ops.jobcard.domain.WorkDoneSummarySnapshot
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.persistence.RoomIoBridge
import com.purveyor.ops.time.AndroidClockSource
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.IsoUtcTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class PendingWorkDoneAction(
    val idempotencyKey: String,
    val jobCardId: String,
    val actionType: String,
    val targetId: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

interface WorkDoneLocalStore {
    fun listItems(jobCardId: String): List<JobWorkDoneItem>
    fun getItem(workItemId: String): JobWorkDoneItem?
    fun saveItem(item: JobWorkDoneItem)
    fun deleteItem(workItemId: String)
    fun isBaselineLocked(jobCardId: String): Boolean
    fun setBaselineLocked(jobCardId: String, locked: Boolean)
    fun enqueuePendingAction(action: PendingWorkDoneAction)
    fun listPendingActions(): List<PendingWorkDoneAction>
    fun removePendingAction(idempotencyKey: String)
    fun recordPendingFailure(idempotencyKey: String, error: String)
    fun pendingCount(): Int
}

class InMemoryWorkDoneLocalStore : WorkDoneLocalStore {
    private val items = linkedMapOf<String, JobWorkDoneItem>()
    private val lockedJobs = mutableSetOf<String>()
    private val pending = linkedMapOf<String, PendingWorkDoneAction>()

    override fun listItems(jobCardId: String): List<JobWorkDoneItem> =
        items.values.filter { it.jobCardId == jobCardId }

    override fun getItem(workItemId: String): JobWorkDoneItem? = items[workItemId]

    override fun saveItem(item: JobWorkDoneItem) {
        items[item.workItemId] = item
    }

    override fun deleteItem(workItemId: String) {
        items.remove(workItemId)
    }

    override fun isBaselineLocked(jobCardId: String): Boolean =
        lockedJobs.contains(jobCardId) || listItems(jobCardId).any {
            it.originType == WorkDoneOriginType.PRE_DEPARTURE_BASELINE &&
                it.lockState == WorkDoneLockState.LOCKED_READ_ONLY
        }

    override fun setBaselineLocked(jobCardId: String, locked: Boolean) {
        if (locked) lockedJobs.add(jobCardId) else lockedJobs.remove(jobCardId)
    }

    override fun enqueuePendingAction(action: PendingWorkDoneAction) {
        pending[action.idempotencyKey] = action
    }

    override fun listPendingActions(): List<PendingWorkDoneAction> =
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
 * Room-backed [WorkDoneLocalStore] that hydrates an in-memory cache via [preloadOnIo] on [Dispatchers.IO]
 * and dispatches all SQLite writes asynchronously through [RoomIoBridge], so no Room DAO call
 * ever runs on the Android main thread.
 */
class RoomWorkDoneLocalStore(
    private val db: PurveyorJobCardDatabase,
) : WorkDoneLocalStore {

    private val lock = Any()
    private var cache = InMemoryWorkDoneLocalStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedItems = db.jobWorkDoneItemDao().listAll().mapNotNull { entity ->
            runCatching {
                WorkDoneJsonMapper.itemFromJson(JSONObject(entity.snapshotJson), isSynced = entity.isSynced)
            }.getOrNull()
        }
        val loadedPending = db.pendingWorkDoneActionDao().getPending().map { entity ->
            PendingWorkDoneAction(
                idempotencyKey = entity.idempotencyKey,
                jobCardId = entity.jobCardId,
                actionType = entity.actionType,
                targetId = entity.targetId,
                payloadJson = entity.payloadJson,
                attemptCount = entity.attemptCount,
                lastError = entity.lastError,
                createdAtEpochMs = entity.createdAtEpochMs,
            )
        }
        synchronized(lock) {
            val fresh = InMemoryWorkDoneLocalStore()
            loadedItems.forEach { fresh.saveItem(it) }
            loadedPending.forEach { fresh.enqueuePendingAction(it) }
            cache = fresh
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun listItems(jobCardId: String): List<JobWorkDoneItem> =
        synchronized(lock) { cache.listItems(jobCardId) }

    override fun getItem(workItemId: String): JobWorkDoneItem? =
        synchronized(lock) { cache.getItem(workItemId) }

    override fun saveItem(item: JobWorkDoneItem) {
        synchronized(lock) { cache.saveItem(item) }
        val entity = JobWorkDoneItemEntity(
            workItemId = item.workItemId,
            idempotencyKey = item.idempotencyKey,
            jobCardId = item.jobCardId,
            originType = item.originType.wireName,
            lockState = item.lockState.wireName,
            approvalStatus = item.approvalStatus.wireName,
            completionStatus = item.completionStatus.wireName,
            snapshotJson = WorkDoneJsonMapper.itemToJson(item).toString(),
            isSynced = item.isSynced,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        RoomIoBridge.enqueueWrite { db.jobWorkDoneItemDao().upsert(entity) }
    }

    override fun deleteItem(workItemId: String) {
        synchronized(lock) { cache.deleteItem(workItemId) }
        RoomIoBridge.enqueueWrite { db.jobWorkDoneItemDao().deleteById(workItemId) }
    }

    override fun isBaselineLocked(jobCardId: String): Boolean =
        synchronized(lock) { cache.isBaselineLocked(jobCardId) }

    override fun setBaselineLocked(jobCardId: String, locked: Boolean) {
        synchronized(lock) { cache.setBaselineLocked(jobCardId, locked) }
    }

    override fun enqueuePendingAction(action: PendingWorkDoneAction) {
        synchronized(lock) { cache.enqueuePendingAction(action) }
        val entity = PendingWorkDoneActionEntity(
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
        RoomIoBridge.enqueueWrite { db.pendingWorkDoneActionDao().upsert(entity) }
    }

    override fun listPendingActions(): List<PendingWorkDoneAction> =
        synchronized(lock) { cache.listPendingActions() }

    override fun removePendingAction(idempotencyKey: String) {
        synchronized(lock) { cache.removePendingAction(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.pendingWorkDoneActionDao().deleteByKey(idempotencyKey) }
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordPendingFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { db.pendingWorkDoneActionDao().recordFailure(idempotencyKey, error) }
    }

    override fun pendingCount(): Int =
        synchronized(lock) { cache.pendingCount() }
}

data class WorkDoneTransportResult(
    val succeeded: Boolean,
    val retryable: Boolean = false,
    val summary: WorkDoneSummarySnapshot? = null,
    val errorMessage: String? = null,
)

interface WorkDoneApiTransport {
    fun executeAction(
        action: PendingWorkDoneAction,
        authToken: String?,
        deviceId: String?,
    ): WorkDoneTransportResult
}

class OfflineOnlyWorkDoneApiTransport : WorkDoneApiTransport {
    override fun executeAction(
        action: PendingWorkDoneAction,
        authToken: String?,
        deviceId: String?,
    ): WorkDoneTransportResult = WorkDoneTransportResult(
        succeeded = false,
        retryable = true,
        errorMessage = "Offline mode — queued for replay",
    )
}

class OkHttpWorkDoneApiTransport(
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    private val appContext: Context? = null,
) : WorkDoneApiTransport {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun executeAction(
        action: PendingWorkDoneAction,
        authToken: String?,
        deviceId: String?,
    ): WorkDoneTransportResult {
        val trimmedBase = baseUrl.trimEnd('/')
        val path = when (action.actionType) {
            ACTION_LOCK_PRE_DEPARTURE -> "/api/ops/job-cards/${action.jobCardId}/work-done/lock-pre-departure"
            ACTION_REQUEST_ADDITIONAL -> "/api/ops/job-cards/${action.jobCardId}/work-done/additional"
            ACTION_APPROVE_ADDITIONAL -> "/api/ops/job-cards/${action.jobCardId}/work-done/${action.targetId}/approve"
            ACTION_REJECT_ADDITIONAL -> "/api/ops/job-cards/${action.jobCardId}/work-done/${action.targetId}/reject"
            ACTION_COMPLETE_WITH_PHOTO -> "/api/ops/job-cards/${action.jobCardId}/work-done/${action.targetId}/complete"
            else -> return WorkDoneTransportResult(false, retryable = false, errorMessage = "Unknown work done action: ${action.actionType}")
        }

        // Upload local Work Done completion or fault-evidence photo bytes to the backend media
        // volume before submitting metadata so Dashboard admins can view the photo evidence.
        val enrichedPayload = enrichPayloadWithUploadedPhotos(
            action = action,
            authToken = authToken,
            deviceId = deviceId,
        )

        val reqBuilder = Request.Builder()
            .url("$trimmedBase$path")
            .post(enrichedPayload.toRequestBody(jsonMediaType))
            .header("X-Idempotency-Key", action.idempotencyKey)
        if (!authToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $authToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val summary = runCatching {
                        val json = JSONObject(rawBody)
                        val summaryObj = json.optJSONObject("summary") ?: json
                        WorkDoneJsonMapper.summaryFromJson(summaryObj)
                    }.getOrNull()
                    WorkDoneTransportResult(succeeded = true, summary = summary)
                } else {
                    val retryable = response.code == 401 || response.code == 403 ||
                        response.code == 408 || response.code == 429 || response.code >= 500
                    val msg = runCatching {
                        val err = JSONObject(rawBody)
                        err.optString("message").ifBlank { err.optString("detail", "HTTP ${response.code}") }
                    }.getOrDefault("HTTP ${response.code}")
                    WorkDoneTransportResult(succeeded = false, retryable = retryable, errorMessage = msg)
                }
            }
        } catch (ioe: IOException) {
            WorkDoneTransportResult(succeeded = false, retryable = true, errorMessage = ioe.message ?: "Network error")
        }
    }

    private fun enrichPayloadWithUploadedPhotos(
        action: PendingWorkDoneAction,
        authToken: String?,
        deviceId: String?,
    ): String {
        if (action.actionType != ACTION_COMPLETE_WITH_PHOTO &&
            action.actionType != ACTION_REQUEST_ADDITIONAL
        ) {
            return action.payloadJson
        }
        return runCatching {
            val obj = JSONObject(action.payloadJson)
            if (action.actionType == ACTION_COMPLETE_WITH_PHOTO) {
                val localUri = obj.optString("completion_photo_local_uri").takeIf { it.isNotBlank() && it != "null" }
                val existingRemote = obj.optString("completion_photo_remote_url").takeIf { it.isNotBlank() && it != "null" }
                val needsUpload = !localUri.isNullOrBlank() &&
                    (existingRemote.isNullOrBlank() || existingRemote == localUri || !existingRemote.startsWith("http")) &&
                    BackendMediaClient.hasReadableLocalPhoto(localUri, appContext)
                if (needsUpload) {
                    val isVideoClip = BackendMediaClient.isVideoFileOrUrl(
                        uriOrPath = localUri,
                        mediaType = obj.optString("media_type").takeIf { it.isNotBlank() },
                        attachmentId = obj.optString("completion_photo_id").takeIf { it.isNotBlank() },
                    )
                    val uploaded = BackendMediaClient.uploadStandalonePhoto(
                        baseUrl = baseUrl,
                        assetId = action.jobCardId,
                        category = if (isVideoClip) "work_done_video" else "work_done_completion",
                        photoUri = localUri,
                        accessToken = authToken,
                        deviceId = deviceId,
                        context = appContext,
                        client = client,
                    )
                    if (!uploaded.isNullOrBlank()) {
                        obj.put("completion_photo_remote_url", uploaded)
                    }
                }
            } else if (action.actionType == ACTION_REQUEST_ADDITIONAL) {
                val localUri = obj.optString("request_evidence_photo_uri").takeIf { it.isNotBlank() && it != "null" }
                if (!localUri.isNullOrBlank() &&
                    !localUri.startsWith("http") &&
                    BackendMediaClient.hasReadableLocalPhoto(localUri, appContext)
                ) {
                    val uploaded = BackendMediaClient.uploadStandalonePhoto(
                        baseUrl = baseUrl,
                        assetId = action.jobCardId,
                        category = "work_done_evidence",
                        photoUri = localUri,
                        accessToken = authToken,
                        deviceId = deviceId,
                        context = appContext,
                        client = client,
                    )
                    if (!uploaded.isNullOrBlank()) {
                        obj.put("request_evidence_photo_uri", uploaded)
                    }
                }
            }
            obj.toString()
        }.getOrDefault(action.payloadJson)
    }

    companion object {
        const val ACTION_LOCK_PRE_DEPARTURE = "LOCK_PRE_DEPARTURE"
        const val ACTION_REQUEST_ADDITIONAL = "REQUEST_ADDITIONAL"
        const val ACTION_APPROVE_ADDITIONAL = "APPROVE_ADDITIONAL"
        const val ACTION_REJECT_ADDITIONAL = "REJECT_ADDITIONAL"
        const val ACTION_COMPLETE_WITH_PHOTO = "COMPLETE_WITH_PHOTO"
    }
}

data class WorkDoneActionOutcome(
    val success: Boolean,
    val message: String,
    val item: JobWorkDoneItem? = null,
    val summary: WorkDoneSummarySnapshot? = null,
)

data class WorkDoneFlushReport(
    val syncedCount: Int,
    val failedCount: Int,
    val remainingCount: Int,
    val lastError: String? = null,
)

class WorkDoneRepository(
    private val store: WorkDoneLocalStore = InMemoryWorkDoneLocalStore(),
    private val transport: WorkDoneApiTransport = OfflineOnlyWorkDoneApiTransport(),
    private val clock: ClockSource = AndroidClockSource,
    private val chatRepository: AssetChatRepository? = null,
    private val syncScheduler: SyncWorkScheduler = NoOpSyncWorkScheduler,
    private val baseUrl: String = JobCardSyncWorker.DEFAULT_BASE_URL,
) {
    private fun enqueueAndSchedule(action: PendingWorkDoneAction) {
        store.enqueuePendingAction(action)
        syncScheduler.scheduleImmediateSync(baseUrl, null, null)
    }
    fun getSummary(jobCardId: String): WorkDoneSummarySnapshot {
        val items = store.listItems(jobCardId)
        return WorkDoneSummarySnapshot(
            jobCardId = jobCardId,
            preDepartureWorkDoneLocked = store.isBaselineLocked(jobCardId),
            items = items,
            totals = WorkDoneEvaluator.computeAuthoritativeTotals(items),
        )
    }

    fun pendingSyncCount(): Int = store.pendingCount()

    fun mergeServerSummary(summary: WorkDoneSummarySnapshot) {
        if (summary.jobCardId.isBlank()) return
        store.setBaselineLocked(summary.jobCardId, summary.preDepartureWorkDoneLocked)
        val localItems = store.listItems(summary.jobCardId).associateBy { it.workItemId }
        for (remote in summary.items) {
            val local = localItems[remote.workItemId]
            val merged = remote.copy(
                completionPhotoLocalUri = remote.completionPhotoLocalUri ?: local?.completionPhotoLocalUri,
                requestEvidencePhotoUri = remote.requestEvidencePhotoUri ?: local?.requestEvidencePhotoUri,
                isSynced = true,
            )
            store.saveItem(merged)
        }
    }

    /**
     * Stages a Dashboard-configured Pre-Departure Baseline work done item (used during pre-departure hydration & tests).
     * Rejected once baseline scope is locked read-only.
     */
    fun stageBaselineWorkItem(
        jobCard: JobCard,
        title: String,
        description: String = "",
        category: String = "Preventive",
        serviceItemCode: String = "SVC-GEN",
        qty: Double = 1.0,
        unitRate: Double = 0.0,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        workItemId: String = "wd-base-${UUID.randomUUID().toString().take(8)}",
        idempotencyKey: String = "wd-base:${jobCard.id}:${UUID.randomUUID().toString().take(8)}",
    ): WorkDoneActionOutcome {
        if (store.isBaselineLocked(jobCard.id)) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Pre-departure baseline work done is locked read-only after Pre-Site Checklist confirmation.",
                summary = getSummary(jobCard.id),
            )
        }
        val safeQty = qty.coerceAtLeast(0.01)
        val safeRate = unitRate.coerceAtLeast(0.0)
        val item = JobWorkDoneItem(
            workItemId = workItemId,
            idempotencyKey = idempotencyKey,
            jobCardId = jobCard.id,
            assetId = jobCard.assetId.ifBlank { null },
            channelId = jobCard.channelId,
            originType = WorkDoneOriginType.PRE_DEPARTURE_BASELINE,
            lockState = WorkDoneLockState.DRAFT,
            approvalStatus = WorkDoneApprovalStatus.NOT_REQUIRED,
            title = title.trim().ifBlank { "Planned Service Task" },
            description = description.trim(),
            category = category.trim().ifBlank { "Preventive" },
            serviceItemCode = serviceItemCode.trim().ifBlank { "SVC-GEN" },
            qty = safeQty,
            unitRate = safeRate,
            lineTotal = WorkDoneEvaluator.computeLineTotal(safeQty, safeRate),
            isBillable = coverageType == CoverageReason.BILLABLE,
            coverageType = coverageType,
            requestedAtDeviceIsoUtc = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs()),
            completionStatus = WorkDoneCompletionStatus.PENDING,
            isSynced = true,
        )
        store.saveItem(item)
        return WorkDoneActionOutcome(
            success = true,
            message = "Baseline work item '${item.title}' staged.",
            item = item,
            summary = getSummary(jobCard.id),
        )
    }

    /**
     * Guarded edit/delete check: once Pre-Site Checklist locks baseline items (or Dashboard approves an order),
     * technicians are strictly blocked from editing description, quantity, or price.
     */
    fun editWorkItemGuarded(
        jobCard: JobCard,
        workItemId: String,
        newTitle: String? = null,
        newQty: Double? = null,
        newUnitRate: Double? = null,
        isTechnicianActor: Boolean = true,
    ): WorkDoneActionOutcome {
        if (isTechnicianActor && newUnitRate != null) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Technicians cannot edit Work Done prices on mobile. Pricing is Dashboard-only.",
                summary = getSummary(jobCard.id),
            )
        }
        val existing = store.getItem(workItemId)
            ?: return WorkDoneActionOutcome(false, "Work done item not found.", summary = getSummary(jobCard.id))
        if (existing.isReadOnlyLocked || store.isBaselineLocked(jobCard.id)) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Work done item '${existing.title}' is LOCKED_READ_ONLY and cannot be edited or deleted.",
                item = existing,
                summary = getSummary(jobCard.id),
            )
        }
        val updatedQty = newQty?.coerceAtLeast(0.01) ?: existing.qty
        val updatedRate = if (!isTechnicianActor && newUnitRate != null) newUnitRate.coerceAtLeast(0.0) else existing.unitRate
        val updated = existing.copy(
            title = newTitle?.trim()?.ifBlank { existing.title } ?: existing.title,
            qty = updatedQty,
            unitRate = updatedRate,
            lineTotal = WorkDoneEvaluator.computeLineTotal(updatedQty, updatedRate),
        )
        store.saveItem(updated)
        return WorkDoneActionOutcome(true, "Work done item updated.", item = updated, summary = getSummary(jobCard.id))
    }

    fun deleteWorkItemGuarded(
        jobCard: JobCard,
        workItemId: String,
    ): WorkDoneActionOutcome {
        val existing = store.getItem(workItemId)
            ?: return WorkDoneActionOutcome(false, "Work done item not found.", summary = getSummary(jobCard.id))
        if (existing.isReadOnlyLocked || store.isBaselineLocked(jobCard.id)) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Locked work done item '${existing.title}' cannot be deleted after Pre-Site Checklist confirmation.",
                item = existing,
                summary = getSummary(jobCard.id),
            )
        }
        store.deleteItem(workItemId)
        return WorkDoneActionOutcome(true, "Draft work done item removed.", summary = getSummary(jobCard.id))
    }

    /**
     * Called upon Pre-Site Checklist confirmation (`onPreSiteChecklistConfirmed`).
     * Bootstraps any legacy planned `jobCard.workDoneItems` if none are staged yet, locks all
     * `PRE_DEPARTURE_BASELINE` items as `LOCKED_READ_ONLY`, queues offline sync, and emits `WORK_DONE_LOCKED`.
     */
    fun confirmPreSiteChecklistAndLock(
        jobCard: JobCard,
        confirmedByName: String,
        idempotencyKey: String = "lock-work-done:${jobCard.id}",
    ): WorkDoneActionOutcome {
        val nowIso = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs())
        val existing = store.listItems(jobCard.id)
        if (existing.isEmpty() && jobCard.workDoneItems.isNotEmpty()) {
            jobCard.workDoneItems.forEachIndexed { idx, w ->
                val safeQty = w.qty.coerceAtLeast(0.01)
                val safeRate = w.unitRate.coerceAtLeast(0.0)
                store.saveItem(
                    JobWorkDoneItem(
                        workItemId = w.id.ifBlank { "wd-base-${jobCard.id}-${idx + 1}" },
                        idempotencyKey = "wd-bootstrap:${jobCard.id}:${w.id.ifBlank { idx.toString() }}",
                        jobCardId = jobCard.id,
                        assetId = jobCard.assetId.ifBlank { null },
                        channelId = jobCard.channelId,
                        originType = WorkDoneOriginType.PRE_DEPARTURE_BASELINE,
                        lockState = WorkDoneLockState.LOCKED_READ_ONLY,
                        approvalStatus = WorkDoneApprovalStatus.NOT_REQUIRED,
                        title = w.description.ifBlank { "Planned Work #${idx + 1}" },
                        description = w.description,
                        category = w.category,
                        serviceItemCode = w.serviceItemCode,
                        qty = safeQty,
                        unitRate = safeRate,
                        lineTotal = WorkDoneEvaluator.computeLineTotal(safeQty, safeRate),
                        isBillable = w.isBillable && w.coverageReason == CoverageReason.BILLABLE,
                        coverageType = w.coverageReason,
                        requestedAtDeviceIsoUtc = nowIso,
                        completionStatus = WorkDoneCompletionStatus.PENDING,
                        linkedPromptId = w.linkedPromptId,
                        linkedFilterUnitId = w.linkedFilterUnitId,
                        isSynced = false,
                    ),
                )
            }
        }

        val lockedItems = mutableListOf<JobWorkDoneItem>()
        for (item in store.listItems(jobCard.id)) {
            if (item.originType == WorkDoneOriginType.PRE_DEPARTURE_BASELINE) {
                val locked = item.copy(
                    lockState = WorkDoneLockState.LOCKED_READ_ONLY,
                    approvalStatus = WorkDoneApprovalStatus.NOT_REQUIRED,
                )
                store.saveItem(locked)
                lockedItems.add(locked)
            }
        }
        store.setBaselineLocked(jobCard.id, true)

        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("confirmed_by_name", confirmedByName)
            .put("device_timestamp", nowIso)
            .toString()
        enqueueAndSchedule(
            PendingWorkDoneAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = OkHttpWorkDoneApiTransport.ACTION_LOCK_PRE_DEPARTURE,
                payloadJson = payload,
                createdAtEpochMs = clock.wallClockEpochMs(),
            ),
        )

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromWorkDoneLocked(
                jobCard = jobCard,
                lockedItems = lockedItems,
                confirmedByName = confirmedByName,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "chat-$idempotencyKey",
            ),
        )

        val summary = getSummary(jobCard.id)
        return WorkDoneActionOutcome(
            success = true,
            message = "${lockedItems.size} baseline work task(s) locked read-only.",
            summary = summary,
        )
    }

    /**
     * Technician requests additional work discovered on site.
     * STRICTLY has NO price/unit_rate parameter — pricing is exclusively set on Dashboard upon approval.
     */
    fun requestAdditionalWorkOrder(
        jobCard: JobCard,
        title: String,
        description: String = "",
        category: String = "Corrective",
        qty: Double = 1.0,
        requestedByTechId: String = "tech-mobile",
        requestedByName: String = "Field Technician",
        requestEvidencePhotoId: String? = null,
        requestEvidencePhotoUri: String? = null,
        linkedComponentCode: String? = null,
        linkedFilterUnitId: String? = null,
        outOfBomReason: String? = null,
        idempotencyKey: String = "wd-add:${jobCard.id}:${UUID.randomUUID().toString().take(8)}",
    ): WorkDoneActionOutcome {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Work title is required to submit an additional work done order.",
                summary = getSummary(jobCard.id),
            )
        }
        val safeQty = qty.coerceAtLeast(0.01)
        val nowIso = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs())
        val workItemId = "wd-add-${UUID.randomUUID().toString().take(8)}"
        val cleanCompCode = linkedComponentCode?.trim()?.takeIf { it.isNotBlank() }
        val cleanUnitId = linkedFilterUnitId?.trim()?.takeIf { it.isNotBlank() }
        val cleanReason = outOfBomReason?.trim()?.takeIf { it.isNotBlank() }
        val annotatedDescription = buildString {
            append(description.trim())
            if (cleanCompCode != null && !description.contains("[BOM:")) {
                if (isNotEmpty()) append(" ")
                append("[BOM: $cleanCompCode]")
            } else if (cleanReason != null && !description.contains("[Out-of-BOM:")) {
                if (isNotEmpty()) append(" ")
                append("[Out-of-BOM: $cleanReason]")
            }
        }
        val item = JobWorkDoneItem(
            workItemId = workItemId,
            idempotencyKey = idempotencyKey,
            jobCardId = jobCard.id,
            assetId = jobCard.assetId.ifBlank { null },
            channelId = jobCard.channelId,
            originType = WorkDoneOriginType.ADDITIONAL_WORK_ORDER,
            lockState = WorkDoneLockState.DRAFT,
            approvalStatus = WorkDoneApprovalStatus.PENDING_APPROVAL,
            title = cleanTitle,
            description = annotatedDescription,
            category = category.trim().ifBlank { "Corrective" },
            serviceItemCode = "SVC-ADDITIONAL",
            qty = safeQty,
            unitRate = null, // Dashboard Admin sets price exclusively on approval
            lineTotal = 0.0,
            isBillable = true,
            coverageType = CoverageReason.BILLABLE,
            requestedByTechId = requestedByTechId,
            requestedByName = requestedByName,
            requestedAtDeviceIsoUtc = nowIso,
            requestEvidencePhotoId = requestEvidencePhotoId,
            requestEvidencePhotoUri = requestEvidencePhotoUri,
            completionStatus = WorkDoneCompletionStatus.PENDING,
            isSynced = false,
        )
        store.saveItem(item)

        val payload = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("title", item.title)
            .put("description", description.trim())
            .put("category", item.category)
            .put("qty", item.qty)
            .put("request_evidence_photo_id", item.requestEvidencePhotoId ?: JSONObject.NULL)
            .put("request_evidence_photo_uri", item.requestEvidencePhotoUri ?: JSONObject.NULL)
            .put("linked_component_code", cleanCompCode ?: JSONObject.NULL)
            .put("linked_filter_unit_id", cleanUnitId ?: JSONObject.NULL)
            .put("out_of_bom_reason", cleanReason ?: JSONObject.NULL)
            .put("requested_at_device", nowIso)
            .toString()
        enqueueAndSchedule(
            PendingWorkDoneAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = OkHttpWorkDoneApiTransport.ACTION_REQUEST_ADDITIONAL,
                targetId = workItemId,
                payloadJson = payload,
                createdAtEpochMs = clock.wallClockEpochMs(),
            ),
        )

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromWorkDoneOrderRequested(
                jobCard = jobCard,
                item = item,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "chat-$idempotencyKey",
            ),
        )

        return WorkDoneActionOutcome(
            success = true,
            message = "Submitted '${item.title}' for Dashboard approval & pricing.",
            item = item,
            summary = getSummary(jobCard.id),
        )
    }

    /**
     * Applies Dashboard Admin/Supervisor approval & pricing onto an additional work order.
     * Unlocks photo-gated completion for the technician and locks the line read-only.
     */
    fun applyDashboardApprovalAndPrice(
        jobCard: JobCard,
        workItemId: String,
        approvedUnitRate: Double,
        coverageType: CoverageReason = CoverageReason.BILLABLE,
        approvedById: String = "admin-dashboard",
    ): WorkDoneActionOutcome {
        if (approvedUnitRate < 0.0) {
            return WorkDoneActionOutcome(false, "Approved unit rate must be >= 0 KES.", summary = getSummary(jobCard.id))
        }
        val existing = store.getItem(workItemId)
            ?: return WorkDoneActionOutcome(false, "Additional work order not found.", summary = getSummary(jobCard.id))
        val nowIso = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs())
        val lineTotal = WorkDoneEvaluator.computeLineTotal(existing.qty, approvedUnitRate)
        val approved = existing.copy(
            approvalStatus = WorkDoneApprovalStatus.APPROVED,
            lockState = WorkDoneLockState.LOCKED_READ_ONLY,
            unitRate = WorkDoneEvaluator.round2(approvedUnitRate),
            lineTotal = lineTotal,
            coverageType = coverageType,
            isBillable = coverageType == CoverageReason.BILLABLE,
            approvedById = approvedById,
            approvedAtServerIsoUtc = nowIso,
            rejectionReason = null,
        )
        store.saveItem(approved)

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromWorkDoneOrderApproved(
                jobCard = jobCard,
                item = approved,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "chat-approve:${approved.workItemId}",
            ),
        )

        return WorkDoneActionOutcome(
            success = true,
            message = "Approved '${approved.title}' at KES ${approved.unitRate} (${coverageType.wireName}). Ready for photo completion.",
            item = approved,
            summary = getSummary(jobCard.id),
        )
    }

    fun rejectAdditionalWorkOrder(
        jobCard: JobCard,
        workItemId: String,
        rejectionReason: String = "Declined by Dashboard Supervisor",
        rejectedById: String = "admin-dashboard",
    ): WorkDoneActionOutcome {
        val existing = store.getItem(workItemId)
            ?: return WorkDoneActionOutcome(false, "Additional work order not found.", summary = getSummary(jobCard.id))
        val nowIso = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs())
        val rejected = existing.copy(
            approvalStatus = WorkDoneApprovalStatus.REJECTED,
            lockState = WorkDoneLockState.LOCKED_READ_ONLY,
            unitRate = null,
            lineTotal = 0.0,
            isBillable = false,
            approvedById = rejectedById,
            approvedAtServerIsoUtc = nowIso,
            rejectionReason = rejectionReason.ifBlank { "Rejected on Dashboard" },
        )
        store.saveItem(rejected)
        return WorkDoneActionOutcome(
            success = true,
            message = "Rejected '${rejected.title}'.",
            item = rejected,
            summary = getSummary(jobCard.id),
        )
    }

    /**
     * Photo-gated completion — the ONLY action allowed for technicians to complete a Work Done item.
     * Strictly enforces:
     * 1. Additional work orders MUST be `APPROVED` (blocks `PENDING_APPROVAL` and `REJECTED`).
     * 2. A non-blank `completionPhotoId` (and photo URI/URL) MUST be attached.
     * 3. Emits `WORK_DONE_PHOTO_COMPLETED` card with thumbnail to the linked chat channel & queues offline sync.
     */
    fun completeWorkDoneWithPhoto(
        jobCard: JobCard,
        workItemId: String,
        completionPhotoId: String?,
        completionPhotoLocalUri: String? = null,
        completionPhotoRemoteUrl: String? = null,
        completedByTechId: String = "tech-mobile",
        completedByName: String = "Field Technician",
        observedAutoHeadSchedule: String? = null,
        clipDurationSec: Int? = null,
        idempotencyKey: String = "wd-complete:$workItemId:${UUID.randomUUID().toString().take(8)}",
    ): WorkDoneActionOutcome {
        val existing = store.getItem(workItemId)
            ?: return WorkDoneActionOutcome(false, "Work done item not found.", summary = getSummary(jobCard.id))

        if (existing.originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER &&
            existing.approvalStatus != WorkDoneApprovalStatus.APPROVED
        ) {
            return WorkDoneActionOutcome(
                success = false,
                message = "Cannot complete '${existing.title}' until Dashboard Admin approves & prices it (status: ${existing.approvalStatus.wireName}).",
                item = existing,
                summary = getSummary(jobCard.id),
            )
        }

        val cleanPhotoId = completionPhotoId?.trim().orEmpty()
        val hasPhotoRef = cleanPhotoId.isNotBlank() &&
            (!completionPhotoLocalUri.isNullOrBlank() || !completionPhotoRemoteUrl.isNullOrBlank())
        if (!hasPhotoRef) {
            return WorkDoneActionOutcome(
                success = false,
                message = "A completion photo or 30s video clip is strictly required to mark '${existing.title}' as Completed.",
                item = existing,
                summary = getSummary(jobCard.id),
            )
        }

        val isVideoClip = BackendMediaClient.isVideoFileOrUrl(
            uriOrPath = completionPhotoLocalUri ?: completionPhotoRemoteUrl,
            attachmentId = cleanPhotoId,
        )
        val nowIso = IsoUtcTime.formatEpochMs(clock.wallClockEpochMs())
        val monotonicMs = clock.elapsedRealtimeMs()
        val completed = existing.copy(
            completionStatus = WorkDoneCompletionStatus.COMPLETED,
            completionPhotoId = cleanPhotoId,
            completionPhotoLocalUri = completionPhotoLocalUri,
            completionPhotoRemoteUrl = completionPhotoRemoteUrl ?: completionPhotoLocalUri,
            completedByTechId = completedByTechId,
            completedByName = completedByName,
            completedAtDeviceIsoUtc = nowIso,
            completedMonotonicMs = monotonicMs,
            lineTotal = WorkDoneEvaluator.computeLineTotal(existing.qty, existing.unitRate),
            isSynced = false,
        )
        store.saveItem(completed)

        val cleanSchedule = observedAutoHeadSchedule?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val payloadObj = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("completion_photo_id", cleanPhotoId)
            .put("completion_photo_local_uri", completionPhotoLocalUri ?: JSONObject.NULL)
            .put("completion_photo_remote_url", completionPhotoRemoteUrl ?: JSONObject.NULL)
            .put("completed_at_device", nowIso)
            .put("completed_monotonic_ms", monotonicMs)
            .put("photo_tag", "After_Work")
            .put("media_type", if (isVideoClip) "video/mp4" else "image/jpeg")
        if (clipDurationSec != null) {
            payloadObj.put("clip_duration_sec", clipDurationSec.coerceIn(1, 30))
        }
        if (cleanSchedule != null) {
            payloadObj.put("observed_auto_head_schedule", cleanSchedule)
        }
        val payload = payloadObj.toString()
        enqueueAndSchedule(
            PendingWorkDoneAction(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = OkHttpWorkDoneApiTransport.ACTION_COMPLETE_WITH_PHOTO,
                targetId = workItemId,
                payloadJson = payload,
                createdAtEpochMs = clock.wallClockEpochMs(),
            ),
        )

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromWorkDonePhotoCompleted(
                jobCard = jobCard,
                item = completed,
                occurredAtIsoUtc = nowIso,
                idempotencyKey = "chat-$idempotencyKey",
                clipDurationSec = clipDurationSec,
            ),
        )

        val remediationHint = if (!completed.linkedPromptId.isNullOrBlank()) {
            " Linked Filter Alert auto-cleared."
        } else {
            ""
        }
        val channelName = completed.channelId.ifBlank { jobCard.channelId }
        val proofDesc = if (isVideoClip) {
            val durText = clipDurationSec?.let { "${it}s " }.orEmpty()
            "${durText}video clip — auto-shared to #$channelName"
        } else {
            "photo verification"
        }
        return WorkDoneActionOutcome(
            success = true,
            message = "Completed '${completed.title}' with $proofDesc.$remediationHint",
            item = completed,
            summary = getSummary(jobCard.id),
        )
    }

    fun flushPendingWorkDoneActions(
        authToken: String?,
        deviceId: String?,
    ): WorkDoneFlushReport {
        val queued = store.listPendingActions()
        var synced = 0
        var failed = 0
        var lastErr: String? = null

        for (action in queued) {
            val result = transport.executeAction(action, authToken = authToken, deviceId = deviceId)
            if (result.succeeded) {
                store.removePendingAction(action.idempotencyKey)
                result.summary?.let { mergeServerSummary(it) }
                synced += 1
            } else {
                failed += 1
                lastErr = result.errorMessage
                if (result.retryable) {
                    store.recordPendingFailure(action.idempotencyKey, result.errorMessage ?: "Retryable error")
                } else {
                    store.removePendingAction(action.idempotencyKey)
                }
            }
        }
        return WorkDoneFlushReport(
            syncedCount = synced,
            failedCount = failed,
            remainingCount = store.pendingCount(),
            lastError = lastErr,
        )
    }
}
