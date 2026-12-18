package com.purveyor.ops.jobcard.data

import android.content.Context
import android.net.Uri
import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.domain.LocalEngineChatCardFactory
import com.purveyor.ops.jobcard.domain.GeoSyncStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.ReceiptCategory
import com.purveyor.ops.jobcard.domain.ReceiptUploadStatus
import com.purveyor.ops.jobcard.domain.TransportReceiptItem
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import com.purveyor.ops.jobcard.domain.TravelJsonMapper
import com.purveyor.ops.jobcard.domain.TravelSession
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.persistence.RoomIoBridge
import com.purveyor.ops.security.GeoFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

object TravelActionType {
    const val DEPART = "DEPART"
    const val ARRIVE = "ARRIVE"
    const val GEO_OVERRIDE = "GEO_OVERRIDE"
    const val ADD_RECEIPT = "ADD_RECEIPT"
    const val DELETE_RECEIPT = "DELETE_RECEIPT"
    const val START_WORK = "START_WORK"
}

data class TravelSyncOutcome(
    val syncedCount: Int,
    val failedCount: Int,
    val lastError: String? = null,
)

data class TravelApiResponse(
    val success: Boolean,
    val travelSession: TravelSession? = null,
    val receipt: TransportReceiptItem? = null,
    val deduplicated: Boolean = false,
    val serverTimeUtc: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = true,
)

interface TravelLocalStore {
    fun getSession(jobCardId: String): TravelSession?
    fun saveSession(session: TravelSession)
    fun listReceipts(jobCardId: String): List<TransportReceiptItem>
    fun getReceiptByIdempotencyKey(key: String): TransportReceiptItem?
    fun saveReceipt(receipt: TransportReceiptItem)
    fun deleteReceipt(receiptId: String)
    fun enqueuePendingAction(action: PendingTravelActionEntity)
    fun listPendingActions(): List<PendingTravelActionEntity>
    fun deletePendingAction(idempotencyKey: String)
    fun recordPendingFailure(idempotencyKey: String, error: String)
    fun pendingActionCount(): Int
}

class InMemoryTravelLocalStore : TravelLocalStore {
    private val sessions = linkedMapOf<String, TravelSession>()
    private val receipts = linkedMapOf<String, TransportReceiptItem>()
    private val pending = linkedMapOf<String, PendingTravelActionEntity>()

    @Synchronized
    override fun getSession(jobCardId: String): TravelSession? {
        val base = sessions[jobCardId] ?: return null
        val jobReceipts = receipts.values.filter { it.jobCardId == jobCardId }
        val total = TravelExpenseEvaluator.sumReceipts(jobReceipts)
        val range = TravelExpenseEvaluator.evaluateTransportRange(
            totalAmount = total,
            minAmount = base.transportMinAmount,
            maxAmount = base.transportMaxAmount,
        )
        return base.copy(
            receipts = jobReceipts,
            totalReceiptsAmount = total,
            transportRangeStatus = range,
        )
    }

    @Synchronized
    override fun saveSession(session: TravelSession) {
        sessions[session.jobCardId] = session
        session.receipts.forEach { receipts[it.receiptId] = it }
    }

    @Synchronized
    override fun listReceipts(jobCardId: String): List<TransportReceiptItem> =
        receipts.values.filter { it.jobCardId == jobCardId }

    @Synchronized
    override fun getReceiptByIdempotencyKey(key: String): TransportReceiptItem? =
        receipts.values.firstOrNull { it.idempotencyKey == key }

    @Synchronized
    override fun saveReceipt(receipt: TransportReceiptItem) {
        receipts[receipt.receiptId] = receipt
    }

    @Synchronized
    override fun deleteReceipt(receiptId: String) {
        receipts.remove(receiptId)
    }

    @Synchronized
    override fun enqueuePendingAction(action: PendingTravelActionEntity) {
        pending[action.idempotencyKey] = action
    }

    @Synchronized
    override fun listPendingActions(): List<PendingTravelActionEntity> =
        pending.values.sortedBy { it.createdAtEpochMs }

    @Synchronized
    override fun deletePendingAction(idempotencyKey: String) {
        pending.remove(idempotencyKey)
    }

    @Synchronized
    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        val existing = pending[idempotencyKey] ?: return
        pending[idempotencyKey] = existing.copy(
            attemptCount = existing.attemptCount + 1,
            lastError = error,
            status = "RETRY",
        )
    }

    @Synchronized
    override fun pendingActionCount(): Int = pending.size
}

/**
 * Room-backed [TravelLocalStore] that hydrates an in-memory cache via [preloadOnIo] on [Dispatchers.IO]
 * and dispatches all SQLite writes asynchronously through [RoomIoBridge], so no Room DAO call
 * ever runs on the Android main thread.
 */
class RoomTravelLocalStore(
    private val db: PurveyorJobCardDatabase,
) : TravelLocalStore {

    private val lock = Any()
    private var cache = InMemoryTravelLocalStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedSessions = db.travelSessionDao().getAll().mapNotNull { entity ->
            runCatching {
                TravelJsonMapper.sessionFromJson(JSONObject(entity.snapshotJson))
            }.getOrNull()
        }
        val loadedReceipts = db.transportReceiptDao().listAll().map { it.toDomain() }
        val loadedPending = db.pendingTravelActionDao().getPending()
        synchronized(lock) {
            val fresh = InMemoryTravelLocalStore()
            loadedSessions.forEach { fresh.saveSession(it) }
            loadedReceipts.forEach { fresh.saveReceipt(it) }
            loadedPending.forEach { fresh.enqueuePendingAction(it) }
            cache = fresh
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun getSession(jobCardId: String): TravelSession? =
        synchronized(lock) { cache.getSession(jobCardId) }

    override fun saveSession(session: TravelSession) {
        synchronized(lock) { cache.saveSession(session) }
        val sessionEntity = TravelSessionEntity(
            travelId = session.travelId,
            jobCardId = session.jobCardId,
            idempotencyKey = session.idempotencyKey,
            geoSyncStatus = session.geoSyncStatus.wireName,
            workStartUnlocked = session.workStartUnlocked,
            totalReceiptsAmount = session.totalReceiptsAmount,
            transportRangeStatus = session.transportRangeStatus.wireName,
            snapshotJson = TravelJsonMapper.sessionToJson(session).toString(),
            isSynced = session.isSynced,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        val receiptEntities = session.receipts.map { it.toEntity() }
        RoomIoBridge.enqueueWrite {
            db.travelSessionDao().upsert(sessionEntity)
            receiptEntities.forEach { db.transportReceiptDao().upsert(it) }
        }
    }

    override fun listReceipts(jobCardId: String): List<TransportReceiptItem> =
        synchronized(lock) { cache.listReceipts(jobCardId) }

    override fun getReceiptByIdempotencyKey(key: String): TransportReceiptItem? =
        synchronized(lock) { cache.getReceiptByIdempotencyKey(key) }

    override fun saveReceipt(receipt: TransportReceiptItem) {
        synchronized(lock) { cache.saveReceipt(receipt) }
        val entity = receipt.toEntity()
        RoomIoBridge.enqueueWrite { db.transportReceiptDao().upsert(entity) }
    }

    override fun deleteReceipt(receiptId: String) {
        synchronized(lock) { cache.deleteReceipt(receiptId) }
        RoomIoBridge.enqueueWrite { db.transportReceiptDao().deleteById(receiptId) }
    }

    override fun enqueuePendingAction(action: PendingTravelActionEntity) {
        synchronized(lock) { cache.enqueuePendingAction(action) }
        RoomIoBridge.enqueueWrite { db.pendingTravelActionDao().upsert(action) }
    }

    override fun listPendingActions(): List<PendingTravelActionEntity> =
        synchronized(lock) { cache.listPendingActions() }

    override fun deletePendingAction(idempotencyKey: String) {
        synchronized(lock) { cache.deletePendingAction(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.pendingTravelActionDao().deleteByKey(idempotencyKey) }
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordPendingFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { db.pendingTravelActionDao().recordFailure(idempotencyKey, error) }
    }

    override fun pendingActionCount(): Int =
        synchronized(lock) { cache.pendingActionCount() }

    private fun TransportReceiptItem.toEntity(): TransportReceiptEntity = TransportReceiptEntity(
        receiptId = receiptId,
        idempotencyKey = idempotencyKey,
        travelId = travelId,
        jobCardId = jobCardId,
        amount = amount,
        currency = currency,
        categoryLabel = categoryLabel.wireName,
        note = note,
        localPhotoUri = localPhotoUri,
        compressedPhotoUri = compressedPhotoUri,
        remotePhotoUrl = remotePhotoUrl,
        thumbnailUrl = thumbnailUrl,
        capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
        serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
        uploadStatus = uploadStatus.wireName,
        createdAtEpochMs = System.currentTimeMillis(),
    )

    private fun TransportReceiptEntity.toDomain(): TransportReceiptItem = TransportReceiptItem(
        receiptId = receiptId,
        idempotencyKey = idempotencyKey,
        travelId = travelId,
        jobCardId = jobCardId,
        amount = amount,
        currency = currency,
        categoryLabel = ReceiptCategory.fromWireName(categoryLabel),
        note = note,
        localPhotoUri = localPhotoUri,
        compressedPhotoUri = compressedPhotoUri,
        remotePhotoUrl = remotePhotoUrl,
        thumbnailUrl = thumbnailUrl,
        capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
        serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
        uploadStatus = ReceiptUploadStatus.fromWireName(uploadStatus),
    )
}

interface TravelApiTransport {
    fun executeAction(
        action: PendingTravelActionEntity,
        accessToken: String?,
        deviceId: String?,
    ): TravelApiResponse
}

class OkHttpTravelApiTransport(
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    private val appContext: Context? = null,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : TravelApiTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun executeAction(
        action: PendingTravelActionEntity,
        accessToken: String?,
        deviceId: String?,
    ): TravelApiResponse {
        val root = baseUrl.trimEnd('/')
        val requestBuilder = Request.Builder()
            .header("X-Idempotency-Key", action.idempotencyKey)

        if (!accessToken.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            requestBuilder.header("X-Device-Id", deviceId)
        }

        when (action.actionType) {
            TravelActionType.DEPART -> {
                requestBuilder
                    .url("$root/api/ops/job-cards/${action.jobCardId}/travel/depart")
                    .post(action.payloadJson.toRequestBody(JSON_MEDIA))
            }
            TravelActionType.ARRIVE -> {
                requestBuilder
                    .url("$root/api/ops/job-cards/${action.jobCardId}/travel/arrive")
                    .post(action.payloadJson.toRequestBody(JSON_MEDIA))
            }
            TravelActionType.GEO_OVERRIDE -> {
                requestBuilder
                    .url("$root/api/ops/job-cards/${action.jobCardId}/travel/geo-override")
                    .post(action.payloadJson.toRequestBody(JSON_MEDIA))
            }
            TravelActionType.START_WORK -> {
                requestBuilder
                    .url("$root/api/ops/job-cards/${action.jobCardId}/start-work")
                    .post(action.payloadJson.toRequestBody(JSON_MEDIA))
            }
            TravelActionType.DELETE_RECEIPT -> {
                val receiptId = action.receiptId ?: runCatching {
                    JSONObject(action.payloadJson).optString("receipt_id")
                }.getOrNull().orEmpty()
                requestBuilder
                    .url("$root/api/ops/job-cards/${action.jobCardId}/travel/receipts/$receiptId")
                    .delete()
            }
            TravelActionType.ADD_RECEIPT -> {
                val photoBytes = readLocalPhotoBytes(action.localPhotoUri)
                if (photoBytes != null && photoBytes.isNotEmpty()) {
                    val payload = runCatching { JSONObject(action.payloadJson) }.getOrElse { JSONObject() }
                    val mime = detectMimeType(photoBytes)
                    val ext = when (mime) {
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        else -> "jpg"
                    }
                    val multipart = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("idempotency_key", payload.optString("idempotency_key", action.idempotencyKey))
                        .addFormDataPart("amount", payload.optDouble("amount", 0.0).toString())
                        .addFormDataPart("currency", payload.optString("currency", "KES"))
                        .addFormDataPart("category_label", payload.optString("category_label", "Other"))
                        .addFormDataPart("note", payload.optString("note", ""))
                        .addFormDataPart("captured_at_device", payload.optString("captured_at_device", ""))
                        .addFormDataPart("local_photo_uri", action.localPhotoUri.orEmpty())
                        .addFormDataPart(
                            "file",
                            "receipt_${action.receiptId ?: "photo"}.$ext",
                            photoBytes.toRequestBody(mime.toMediaType()),
                        )
                        .build()
                    requestBuilder
                        .url("$root/api/ops/job-cards/${action.jobCardId}/travel/receipts")
                        .post(multipart)
                } else {
                    requestBuilder
                        .url("$root/api/ops/job-cards/${action.jobCardId}/travel/receipts")
                        .post(action.payloadJson.toRequestBody(JSON_MEDIA))
                }
            }
            else -> return TravelApiResponse(
                success = false,
                errorMessage = "Unsupported travel action type: ${action.actionType}",
                retryable = false,
            )
        }

        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = runCatching { JSONObject(body) }.getOrNull()
                    val parsedSession = json?.optJSONObject("travel_session")?.let {
                        TravelJsonMapper.sessionFromJson(it)
                    }
                    val parsedReceipt = json?.optJSONObject("receipt")?.let {
                        TravelJsonMapper.receiptFromJson(it)
                    }
                    TravelApiResponse(
                        success = true,
                        travelSession = parsedSession,
                        receipt = parsedReceipt,
                        deduplicated = json?.optBoolean("deduplicated", false) ?: false,
                        serverTimeUtc = json?.optString("server_time_utc")?.takeIf { it.isNotBlank() },
                    )
                } else {
                    val errJson = runCatching { JSONObject(body) }.getOrNull()
                    val code = errJson?.optString("error_code")?.takeIf { it.isNotBlank() }
                    val msg = errJson?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "HTTP ${response.code}: $body"
                    val retryable = response.code == 401 || response.code == 403 ||
                        response.code >= 500 || response.code == 408 || response.code == 429
                    TravelApiResponse(
                        success = false,
                        errorCode = code,
                        errorMessage = msg,
                        retryable = retryable,
                    )
                }
            }
        } catch (ex: IOException) {
            TravelApiResponse(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
                retryable = true,
            )
        }
    }

    private fun readLocalPhotoBytes(uriString: String?): ByteArray? {
        if (uriString.isNullOrBlank()) return null
        val ctx = appContext
        return runCatching {
            when {
                uriString.startsWith("content://") && ctx != null -> {
                    ctx.contentResolver.openInputStream(Uri.parse(uriString))?.use { it.readBytes() }
                }
                uriString.startsWith("file://") -> {
                    val path = Uri.parse(uriString).path ?: return null
                    File(path).takeIf { it.exists() }?.readBytes()
                }
                else -> {
                    File(uriString).takeIf { it.exists() }?.readBytes()
                }
            }
        }.getOrNull()
    }

    private fun detectMimeType(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte()) {
            return "image/png"
        }
        if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[8] == 'W'.code.toByte()) {
            return "image/webp"
        }
        return "image/jpeg"
    }
}

/**
 * Offline-first repository managing Departure/Arrival Timer sessions, Site Geolocation Sync,
 * itemized Transport Receipts + photos, Room + WorkManager queuing, and idempotent Channel cards.
 */
class TravelExpenseRepository(
    val store: TravelLocalStore = InMemoryTravelLocalStore(),
    private val transport: TravelApiTransport? = null,
    private val syncScheduler: SyncWorkScheduler = NoOpSyncWorkScheduler,
    private val chatRepository: AssetChatRepository? = null,
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
) {
    fun getTravelSession(jobCardId: String): TravelSession? = store.getSession(jobCardId)

    fun pendingActionCount(): Int = store.pendingActionCount()

    fun cacheServerTravelSession(session: TravelSession) {
        val local = store.getSession(session.jobCardId)
        val mergedReceipts = if (local != null) {
            val byKey = linkedMapOf<String, TransportReceiptItem>()
            session.receipts.forEach { byKey[it.idempotencyKey] = it }
            local.receipts.filter { it.uploadStatus != ReceiptUploadStatus.SYNCED }.forEach { pending ->
                byKey.putIfAbsent(pending.idempotencyKey, pending)
            }
            byKey.values.toList()
        } else {
            session.receipts
        }
        val total = TravelExpenseEvaluator.sumReceipts(mergedReceipts)
        val range = TravelExpenseEvaluator.evaluateTransportRange(
            totalAmount = total,
            minAmount = session.transportMinAmount,
            maxAmount = session.transportMaxAmount,
        )
        store.saveSession(
            session.copy(
                receipts = mergedReceipts,
                totalReceiptsAmount = total,
                transportRangeStatus = range,
            ),
        )
    }

    fun departForSite(
        jobCard: JobCard,
        technicianId: String,
        technicianName: String,
        fix: GeoFix?,
        deviceTimestampIsoUtc: String,
        monotonicElapsedMs: Long,
        note: String = "",
        idempotencyKey: String = "dep-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession {
        val existing = store.getSession(jobCard.id)
        if (existing != null && existing.idempotencyKey == idempotencyKey && existing.hasDeparted) {
            return existing
        }

        val receipts = existing?.receipts ?: store.listReceipts(jobCard.id)
        val total = TravelExpenseEvaluator.sumReceipts(receipts)
        val tMin = jobCard.billingConfig.transportMinAmount
        val tMax = jobCard.billingConfig.transportMaxAmount
        val range = TravelExpenseEvaluator.evaluateTransportRange(total, tMin, tMax)

        val session = TravelSession(
            travelId = existing?.travelId ?: "trv-${UUID.randomUUID().toString().take(12)}",
            idempotencyKey = existing?.idempotencyKey ?: idempotencyKey,
            jobCardId = jobCard.id,
            assetId = jobCard.assetId.takeIf { it.isNotBlank() },
            channelId = jobCard.channelId,
            technicianId = technicianId,
            technicianName = technicianName,
            departedAtDeviceIsoUtc = deviceTimestampIsoUtc,
            departedMonotonicMs = monotonicElapsedMs,
            departedLat = fix?.lat,
            departedLng = fix?.lng,
            departedServerAtIsoUtc = null,
            arrivedAtDeviceIsoUtc = existing?.arrivedAtDeviceIsoUtc,
            arrivedMonotonicMs = existing?.arrivedMonotonicMs,
            arrivedLat = existing?.arrivedLat,
            arrivedLng = existing?.arrivedLng,
            arrivedAccuracyM = existing?.arrivedAccuracyM,
            arrivedServerAtIsoUtc = existing?.arrivedServerAtIsoUtc,
            travelDurationMs = existing?.travelDurationMs ?: 0L,
            siteLat = jobCard.siteLat ?: existing?.siteLat,
            siteLng = jobCard.siteLng ?: existing?.siteLng,
            geofenceRadiusM = jobCard.geofenceRadiusM,
            distanceToSiteM = if (fix != null && jobCard.siteLat != null && jobCard.siteLng != null) {
                TravelExpenseEvaluator.evaluateArrivalGeofence(
                    fix = fix,
                    siteLat = jobCard.siteLat,
                    siteLng = jobCard.siteLng,
                    geofenceRadiusM = jobCard.geofenceRadiusM,
                ).distanceToSiteM
            } else {
                existing?.distanceToSiteM
            },
            isMockLocation = fix?.isFromMockProvider ?: false,
            geoSyncStatus = existing?.geoSyncStatus ?: GeoSyncStatus.PENDING_SYNC,
            geoOverrideReason = existing?.geoOverrideReason,
            geoOverrideBy = existing?.geoOverrideBy,
            workStartUnlocked = existing?.workStartUnlocked ?: false,
            receipts = receipts,
            totalReceiptsAmount = total,
            transportMinAmount = tMin,
            transportMaxAmount = tMax,
            transportRangeStatus = range,
            isSynced = false,
        )
        store.saveSession(session)

        val payload = JSONObject().apply {
            put("idempotency_key", idempotencyKey)
            put("departed_at_device", deviceTimestampIsoUtc)
            put("departed_monotonic_ms", monotonicElapsedMs)
            fix?.let {
                put("departed_lat", it.lat)
                put("departed_lng", it.lng)
            }
            jobCard.siteLat?.let { put("site_lat", it) }
            jobCard.siteLng?.let { put("site_lng", it) }
            put("geofence_radius_m", jobCard.geofenceRadiusM)
            put("note", note)
            put("is_offline_queued", true)
        }
        store.enqueuePendingAction(
            PendingTravelActionEntity(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = TravelActionType.DEPART,
                payloadJson = payload.toString(),
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromTravelDeparted(
                jobCard = jobCard,
                session = session,
                note = note,
                idempotencyKey = "travel-departed:$idempotencyKey",
            ),
        )
        return session
    }

    fun markArrivedAndSyncGeo(
        jobCard: JobCard,
        technicianId: String,
        technicianName: String,
        fix: GeoFix,
        deviceTimestampIsoUtc: String,
        monotonicElapsedMs: Long,
        idempotencyKey: String = "arr-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession {
        val existing = store.getSession(jobCard.id)
            ?: departForSite(
                jobCard = jobCard,
                technicianId = technicianId,
                technicianName = technicianName,
                fix = fix,
                deviceTimestampIsoUtc = deviceTimestampIsoUtc,
                monotonicElapsedMs = monotonicElapsedMs,
                idempotencyKey = "auto-dep-$idempotencyKey",
                accessToken = accessToken,
                deviceId = deviceId,
            )

        val siteLat = jobCard.siteLat ?: existing.siteLat
        val siteLng = jobCard.siteLng ?: existing.siteLng
        val radiusM = jobCard.geofenceRadiusM.takeIf { it > 0 } ?: existing.geofenceRadiusM
        val eval = TravelExpenseEvaluator.evaluateArrivalGeofence(
            fix = fix,
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusM = radiusM,
        )

        val depMono = existing.departedMonotonicMs
        val durationMs = if (depMono != null && monotonicElapsedMs >= depMono) {
            monotonicElapsedMs - depMono
        } else {
            existing.travelDurationMs
        }

        val unlocked = eval.workStartUnlocked || existing.geoSyncStatus == GeoSyncStatus.ADMIN_OVERRIDE
        val effectiveGeoStatus = if (existing.geoSyncStatus == GeoSyncStatus.ADMIN_OVERRIDE && !eval.workStartUnlocked) {
            GeoSyncStatus.ADMIN_OVERRIDE
        } else {
            eval.geoSyncStatus
        }

        val updated = existing.copy(
            arrivedAtDeviceIsoUtc = if (eval.workStartUnlocked) deviceTimestampIsoUtc else existing.arrivedAtDeviceIsoUtc,
            arrivedMonotonicMs = if (eval.workStartUnlocked) monotonicElapsedMs else existing.arrivedMonotonicMs,
            arrivedLat = fix.lat,
            arrivedLng = fix.lng,
            arrivedAccuracyM = fix.accuracyMeters.toDouble(),
            travelDurationMs = if (eval.workStartUnlocked) durationMs else existing.travelDurationMs,
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusM = radiusM,
            distanceToSiteM = eval.distanceToSiteM,
            isMockLocation = fix.isFromMockProvider,
            geoSyncStatus = effectiveGeoStatus,
            workStartUnlocked = unlocked,
            isSynced = false,
        )
        store.saveSession(updated)

        val payload = JSONObject().apply {
            put("idempotency_key", idempotencyKey)
            put("arrived_at_device", deviceTimestampIsoUtc)
            put("arrived_monotonic_ms", monotonicElapsedMs)
            put("lat", fix.lat)
            put("lng", fix.lng)
            put("accuracy_m", fix.accuracyMeters.toDouble())
            put("is_mock_location", fix.isFromMockProvider)
            siteLat?.let { put("site_lat", it) }
            siteLng?.let { put("site_lng", it) }
            put("geofence_radius_m", radiusM)
            put("is_offline_queued", true)
        }
        store.enqueuePendingAction(
            PendingTravelActionEntity(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = TravelActionType.ARRIVE,
                payloadJson = payload.toString(),
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)

        if (eval.workStartUnlocked) {
            chatRepository?.saveEngineMessage(
                LocalEngineChatCardFactory.fromTravelArrived(
                    jobCard = jobCard,
                    session = updated,
                    idempotencyKey = "travel-arrived:$idempotencyKey",
                ),
            )
        }
        return updated
    }

    fun applySupervisorGeoOverride(
        jobCard: JobCard,
        technicianId: String,
        technicianName: String,
        reason: String,
        approvedBy: String,
        fix: GeoFix?,
        deviceTimestampIsoUtc: String,
        monotonicElapsedMs: Long,
        idempotencyKey: String = "geo-ovr-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession {
        require(reason.trim().length >= 5) {
            "Supervisor geo-override requires a documented reason (at least 5 characters)."
        }
        val existing = store.getSession(jobCard.id)
            ?: departForSite(
                jobCard = jobCard,
                technicianId = technicianId,
                technicianName = technicianName,
                fix = fix,
                deviceTimestampIsoUtc = deviceTimestampIsoUtc,
                monotonicElapsedMs = monotonicElapsedMs,
                idempotencyKey = "auto-dep-$idempotencyKey",
                accessToken = accessToken,
                deviceId = deviceId,
            )

        val depMono = existing.departedMonotonicMs
        val durationMs = if (depMono != null && monotonicElapsedMs >= depMono) {
            monotonicElapsedMs - depMono
        } else {
            existing.travelDurationMs
        }

        val updated = existing.copy(
            arrivedAtDeviceIsoUtc = existing.arrivedAtDeviceIsoUtc ?: deviceTimestampIsoUtc,
            arrivedMonotonicMs = existing.arrivedMonotonicMs ?: monotonicElapsedMs,
            arrivedLat = fix?.lat ?: existing.arrivedLat,
            arrivedLng = fix?.lng ?: existing.arrivedLng,
            arrivedAccuracyM = fix?.accuracyMeters?.toDouble() ?: existing.arrivedAccuracyM,
            travelDurationMs = durationMs,
            geoSyncStatus = GeoSyncStatus.ADMIN_OVERRIDE,
            geoOverrideReason = reason.trim(),
            geoOverrideBy = approvedBy.trim().ifBlank { "Supervisor / Admin" },
            workStartUnlocked = true,
            isSynced = false,
        )
        store.saveSession(updated)

        val payload = JSONObject().apply {
            put("idempotency_key", idempotencyKey)
            put("reason", reason.trim())
            put("approved_by", updated.geoOverrideBy)
            fix?.let {
                put("lat", it.lat)
                put("lng", it.lng)
                put("accuracy_m", it.accuracyMeters.toDouble())
            }
        }
        store.enqueuePendingAction(
            PendingTravelActionEntity(
                idempotencyKey = idempotencyKey,
                jobCardId = jobCard.id,
                actionType = TravelActionType.GEO_OVERRIDE,
                payloadJson = payload.toString(),
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromTravelArrived(
                jobCard = jobCard,
                session = updated,
                idempotencyKey = "travel-override:$idempotencyKey",
            ),
        )
        return updated
    }

    fun addOrUpdateReceipt(
        jobCard: JobCard,
        technicianId: String,
        technicianName: String,
        amount: Double,
        categoryLabel: ReceiptCategory,
        note: String = "",
        localPhotoUri: String? = null,
        compressedPhotoUri: String? = null,
        capturedAtDeviceIsoUtc: String,
        receiptIdOverride: String? = null,
        idempotencyKey: String = "rcpt-${jobCard.id}-${UUID.randomUUID().toString().take(8)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession {
        require(amount > 0.0) { "Receipt amount must be greater than 0 KES." }

        val existingDup = store.getReceiptByIdempotencyKey(idempotencyKey)
        if (existingDup != null && receiptIdOverride == null) {
            return store.getSession(jobCard.id) ?: buildDefaultSession(jobCard, technicianId, technicianName)
        }

        val base = store.getSession(jobCard.id) ?: buildDefaultSession(jobCard, technicianId, technicianName)
        val receiptId = receiptIdOverride ?: "rcpt-${UUID.randomUUID().toString().take(12)}"
        val previous = base.receipts.firstOrNull { it.receiptId == receiptId }
        val effectiveKey = if (receiptIdOverride != null && previous != null) {
            "rcpt-edit-$receiptId-${UUID.randomUUID().toString().take(6)}"
        } else {
            idempotencyKey
        }

        val item = TransportReceiptItem(
            receiptId = receiptId,
            idempotencyKey = effectiveKey,
            travelId = base.travelId,
            jobCardId = jobCard.id,
            amount = TravelExpenseEvaluator.roundMoney(amount),
            currency = jobCard.billingConfig.currency.ifBlank { "KES" },
            categoryLabel = categoryLabel,
            note = note.trim(),
            localPhotoUri = localPhotoUri ?: previous?.localPhotoUri,
            compressedPhotoUri = compressedPhotoUri ?: previous?.compressedPhotoUri,
            remotePhotoUrl = previous?.remotePhotoUrl,
            thumbnailUrl = previous?.thumbnailUrl,
            capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
            serverReceivedAtIsoUtc = null,
            uploadStatus = ReceiptUploadStatus.QUEUED,
        )
        store.saveReceipt(item)

        val updatedReceipts = store.listReceipts(jobCard.id)
        val total = TravelExpenseEvaluator.sumReceipts(updatedReceipts)
        val tMin = jobCard.billingConfig.transportMinAmount
        val tMax = jobCard.billingConfig.transportMaxAmount
        val range = TravelExpenseEvaluator.evaluateTransportRange(total, tMin, tMax)

        val updatedSession = base.copy(
            receipts = updatedReceipts,
            totalReceiptsAmount = total,
            transportMinAmount = tMin,
            transportMaxAmount = tMax,
            transportRangeStatus = range,
            isSynced = false,
        )
        store.saveSession(updatedSession)

        val payload = JSONObject().apply {
            put("idempotency_key", item.idempotencyKey)
            put("amount", item.amount)
            put("currency", item.currency)
            put("category_label", item.categoryLabel.wireName)
            put("note", item.note)
            put("local_photo_uri", item.localPhotoUri ?: JSONObject.NULL)
            put("compressed_photo_uri", item.compressedPhotoUri ?: JSONObject.NULL)
            put("captured_at_device", item.capturedAtDeviceIsoUtc)
        }
        store.enqueuePendingAction(
            PendingTravelActionEntity(
                idempotencyKey = item.idempotencyKey,
                jobCardId = jobCard.id,
                actionType = TravelActionType.ADD_RECEIPT,
                receiptId = item.receiptId,
                localPhotoUri = item.compressedPhotoUri ?: item.localPhotoUri,
                payloadJson = payload.toString(),
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromTransportCostUpdate(
                jobCard = jobCard,
                session = updatedSession,
                occurredAtIsoUtc = capturedAtDeviceIsoUtc,
                idempotencyKey = "transport-cost:${item.idempotencyKey}",
            ),
        )
        return updatedSession
    }

    fun removeReceipt(
        jobCard: JobCard,
        receiptId: String,
        occurredAtIsoUtc: String,
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSession? {
        val existing = store.getSession(jobCard.id) ?: return null
        val target = existing.receipts.firstOrNull { it.receiptId == receiptId } ?: return existing

        store.deleteReceipt(receiptId)
        store.deletePendingAction(target.idempotencyKey)

        val remaining = store.listReceipts(jobCard.id)
        val total = TravelExpenseEvaluator.sumReceipts(remaining)
        val tMin = jobCard.billingConfig.transportMinAmount
        val tMax = jobCard.billingConfig.transportMaxAmount
        val range = TravelExpenseEvaluator.evaluateTransportRange(total, tMin, tMax)

        val updated = existing.copy(
            receipts = remaining,
            totalReceiptsAmount = total,
            transportMinAmount = tMin,
            transportMaxAmount = tMax,
            transportRangeStatus = range,
            isSynced = false,
        )
        store.saveSession(updated)

        if (target.uploadStatus == ReceiptUploadStatus.SYNCED) {
            val delKey = "del-rcpt-$receiptId"
            store.enqueuePendingAction(
                PendingTravelActionEntity(
                    idempotencyKey = delKey,
                    jobCardId = jobCard.id,
                    actionType = TravelActionType.DELETE_RECEIPT,
                    receiptId = receiptId,
                    payloadJson = JSONObject().put("receipt_id", receiptId).toString(),
                    createdAtEpochMs = System.currentTimeMillis(),
                ),
            )
            syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)
        }

        chatRepository?.saveEngineMessage(
            LocalEngineChatCardFactory.fromTransportCostUpdate(
                jobCard = jobCard,
                session = updated,
                occurredAtIsoUtc = occurredAtIsoUtc,
                idempotencyKey = "transport-cost:remove:$receiptId",
            ),
        )
        return updated
    }

    fun queueStartWorkTransition(
        jobCard: JobCard,
        deviceTimestampIsoUtc: String,
        monotonicElapsedMs: Long,
        accessToken: String? = null,
        deviceId: String? = null,
    ) {
        val key = "start-work-${jobCard.id}"
        val payload = JSONObject()
            .put("idempotency_key", key)
            .put("device_timestamp", deviceTimestampIsoUtc)
            .put("monotonic_elapsed_ms", monotonicElapsedMs)
            .toString()
        store.enqueuePendingAction(
            PendingTravelActionEntity(
                idempotencyKey = key,
                jobCardId = jobCard.id,
                actionType = TravelActionType.START_WORK,
                payloadJson = payload,
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)
    }

    fun flushPendingTravelActions(
        accessToken: String? = null,
        deviceId: String? = null,
    ): TravelSyncOutcome {
        val api = transport ?: return TravelSyncOutcome(0, 0, "No travel transport configured")
        val pending = store.listPendingActions()
        var synced = 0
        var failed = 0
        var lastError: String? = null

        for (action in pending) {
            if (action.actionType == TravelActionType.ADD_RECEIPT && action.receiptId != null) {
                store.listReceipts(action.jobCardId)
                    .firstOrNull { it.receiptId == action.receiptId }
                    ?.let { store.saveReceipt(it.copy(uploadStatus = ReceiptUploadStatus.UPLOADING)) }
            }

            val resp = api.executeAction(
                action = action,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (resp.success) {
                store.deletePendingAction(action.idempotencyKey)
                resp.receipt?.let { serverReceipt ->
                    // Replace local temp receipt id if backend assigned canonical id
                    if (action.receiptId != null && action.receiptId != serverReceipt.receiptId) {
                        store.deleteReceipt(action.receiptId)
                    }
                    store.saveReceipt(serverReceipt.copy(uploadStatus = ReceiptUploadStatus.SYNCED))
                }
                resp.travelSession?.let { serverSession ->
                    cacheServerTravelSession(serverSession.copy(isSynced = true))
                }
                synced++
            } else {
                store.recordPendingFailure(action.idempotencyKey, resp.errorMessage ?: "Sync error")
                if (action.actionType == TravelActionType.ADD_RECEIPT && action.receiptId != null) {
                    store.listReceipts(action.jobCardId)
                        .firstOrNull { it.receiptId == action.receiptId }
                        ?.let { store.saveReceipt(it.copy(uploadStatus = ReceiptUploadStatus.FAILED)) }
                }
                failed++
                lastError = resp.errorMessage
            }
        }
        return TravelSyncOutcome(syncedCount = synced, failedCount = failed, lastError = lastError)
    }

    private fun buildDefaultSession(
        jobCard: JobCard,
        technicianId: String,
        technicianName: String,
    ): TravelSession = TravelSession(
        travelId = "trv-${UUID.randomUUID().toString().take(12)}",
        idempotencyKey = "trv-init-${jobCard.id}",
        jobCardId = jobCard.id,
        assetId = jobCard.assetId.takeIf { it.isNotBlank() },
        channelId = jobCard.channelId,
        technicianId = technicianId,
        technicianName = technicianName,
        siteLat = jobCard.siteLat,
        siteLng = jobCard.siteLng,
        geofenceRadiusM = jobCard.geofenceRadiusM,
        transportMinAmount = jobCard.billingConfig.transportMinAmount,
        transportMaxAmount = jobCard.billingConfig.transportMaxAmount,
        transportRangeStatus = TravelExpenseEvaluator.evaluateTransportRange(
            totalAmount = 0.0,
            minAmount = jobCard.billingConfig.transportMinAmount,
            maxAmount = jobCard.billingConfig.transportMaxAmount,
        ),
        isSynced = false,
    )
}
