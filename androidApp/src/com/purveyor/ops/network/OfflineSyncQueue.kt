package com.purveyor.ops.network

import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

enum class QueuedActionType(val wireName: String) {
    TRAVEL_MILESTONE("TRAVEL_MILESTONE"),
    TIMER_EVENT("TIMER_EVENT"),
    METER_LOG("METER_LOG"),
    JOB_CARD_SUBMIT("JOB_CARD_SUBMIT"),
    CLIENT_SIGN_OFF("CLIENT_SIGN_OFF"),
}

data class QueuedOperationalEvent(
    val idempotencyKey: String,
    val actionType: QueuedActionType,
    val assetId: String?,
    val deviceTimestampIsoUtc: String,
    val monotonicElapsedMs: Long,
    val previousMonotonicMs: Long?,
    val stateTransition: String?,
    val location: GeoFix?,
    val payload: Map<String, Any>,
    val isOfflineQueued: Boolean = true,
) {
    fun reconstructedDurationMs(): Long? {
        val prev = previousMonotonicMs ?: return null
        val delta = monotonicElapsedMs - prev
        return if (delta >= 0L) delta else null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("idempotency_key", idempotencyKey)
        put("action_type", actionType.wireName)
        if (assetId != null) put("asset_id", assetId)
        put("device_timestamp", deviceTimestampIsoUtc)
        put("monotonic_elapsed_ms", monotonicElapsedMs)
        if (previousMonotonicMs != null) put("previous_monotonic_ms", previousMonotonicMs)
        if (stateTransition != null) put("state_transition", stateTransition)
        put("is_offline_queued", isOfflineQueued)
        if (location != null) {
            put(
                "location",
                JSONObject().apply {
                    put("lat", location.lat)
                    put("lng", location.lng)
                    put("accuracy_m", location.accuracyMeters.toDouble())
                    put("is_mock_location", location.isFromMockProvider)
                },
            )
        }
        put("payload", JSONObject(payload))
    }
}

data class SyncBatchResult(
    val syncedKeys: Set<String>,
    val serverReceivedAtIsoUtc: String?,
    val totalReconstructedDurationMs: Long,
)

interface SyncTransport {
    @Throws(IOException::class)
    fun sendBatch(events: List<QueuedOperationalEvent>): SyncBatchResult
}

/**
 * Sends offline event batches to `POST /sync/events` using an authenticated [OkHttpClient].
 */
class OkHttpSyncTransport(
    private val baseUrl: String,
    private val client: OkHttpClient,
    private val timeClock: TimeAuthorityClock,
) : SyncTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun sendBatch(events: List<QueuedOperationalEvent>): SyncBatchResult {
        val body = JSONObject().apply {
            val array = JSONArray()
            events.forEach { array.put(it.toJson()) }
            put("events", array)
        }
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/sync/events")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Offline sync failed (${response.code}): $raw")
            }
            val json = JSONObject(raw)
            val serverReceived = json.optString("server_received_at", "").takeIf { it.isNotBlank() }
            if (serverReceived != null) {
                timeClock.syncFromServerIsoUtc(serverReceived)
            }
            val acceptedKeys = LinkedHashSet<String>()
            val resultEvents = json.optJSONArray("events")
            if (resultEvents != null) {
                for (i in 0 until resultEvents.length()) {
                    val item = resultEvents.getJSONObject(i)
                    val key = item.optString("idempotency_key", "")
                    if (key.isNotBlank()) acceptedKeys.add(key)
                }
            }
            return SyncBatchResult(
                syncedKeys = acceptedKeys,
                serverReceivedAtIsoUtc = serverReceived,
                totalReconstructedDurationMs = json.optLong("total_reconstructed_duration_ms", 0L),
            )
        }
    }
}

/**
 * Offline-first operational event queue that stamps every event with a unique `idempotencyKey`,
 * `deviceTimestamp`, and monotonic `elapsedRealtime()` anchor so offline timer intervals
 * reconcile accurately even if the phone clock jumps while offline.
 */
class OfflineSyncQueue(
    private val timeClock: TimeAuthorityClock,
) {
    private val pending = ArrayList<QueuedOperationalEvent>()
    private val lastMonotonicByAsset = LinkedHashMap<String, Long>()

    @Synchronized
    fun enqueue(
        actionType: QueuedActionType,
        assetId: String? = null,
        stateTransition: String? = null,
        location: GeoFix? = null,
        payload: Map<String, Any> = emptyMap(),
        idempotencyKey: String = "evt-${UUID.randomUUID()}",
    ): QueuedOperationalEvent {
        // Deduplicate if caller replays the same idempotencyKey locally
        pending.firstOrNull { it.idempotencyKey == idempotencyKey }?.let { return it }

        val envelope = timeClock.captureEnvelope()
        val assetKey = assetId ?: "__global__"
        val previousMono = lastMonotonicByAsset[assetKey]
        lastMonotonicByAsset[assetKey] = envelope.monotonicElapsedMs

        val event = QueuedOperationalEvent(
            idempotencyKey = idempotencyKey,
            actionType = actionType,
            assetId = assetId,
            deviceTimestampIsoUtc = envelope.deviceTimestampIsoUtc,
            monotonicElapsedMs = envelope.monotonicElapsedMs,
            previousMonotonicMs = previousMono,
            stateTransition = stateTransition,
            location = location,
            payload = payload,
            isOfflineQueued = true,
        )
        pending.add(event)
        return event
    }

    @Synchronized
    fun pendingEvents(): List<QueuedOperationalEvent> = pending.toList()

    @Synchronized
    fun pendingCount(): Int = pending.size

    @Synchronized
    fun totalLocalReconstructedDurationMs(): Long =
        pending.mapNotNull { it.reconstructedDurationMs() }.sum()

    /**
     * Flushes pending events via [transport] and removes only events confirmed by the server.
     * Safe to retry on transient network failure thanks to `idempotencyKey` deduplication.
     */
    @Synchronized
    fun flush(transport: SyncTransport): SyncBatchResult {
        if (pending.isEmpty()) {
            return SyncBatchResult(
                syncedKeys = emptySet(),
                serverReceivedAtIsoUtc = null,
                totalReconstructedDurationMs = 0L,
            )
        }
        val batch = pending.toList()
        val result = transport.sendBatch(batch)
        pending.removeAll { it.idempotencyKey in result.syncedKeys }
        return result
    }
}
