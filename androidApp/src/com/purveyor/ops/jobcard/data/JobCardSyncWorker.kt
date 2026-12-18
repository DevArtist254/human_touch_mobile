package com.purveyor.ops.jobcard.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.PurveyorSyncEventBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class JobCardSyncOutcome(
    val syncedCount: Int,
    val failedCount: Int,
    val lastError: String? = null,
)

data class RemoteSyncResponse(
    val success: Boolean,
    val serverReceivedAtIsoUtc: String? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = true,
)

interface JobCardApiTransport {
    fun submitJobCard(
        payloadJson: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteSyncResponse
}

class OkHttpJobCardApiTransport(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : JobCardApiTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun submitJobCard(
        payloadJson: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteSyncResponse {
        val url = "${baseUrl.trimEnd('/')}/job-cards"
        val requestBuilder = Request.Builder()
            .url(url)
            .header("X-Idempotency-Key", idempotencyKey)
            .post(payloadJson.toRequestBody(JSON_MEDIA))
        if (!accessToken.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            requestBuilder.header("X-Device-Id", deviceId)
        }

        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val serverTime = runCatching {
                        JSONObject(body).optString("server_received_at").takeIf { it.isNotBlank() }
                    }.getOrNull()
                    RemoteSyncResponse(success = true, serverReceivedAtIsoUtc = serverTime)
                } else {
                    val retryable = response.code == 401 || response.code == 403 ||
                        response.code >= 500 || response.code == 408 || response.code == 429
                    RemoteSyncResponse(
                        success = false,
                        errorMessage = "HTTP ${response.code}: $body",
                        retryable = retryable,
                    )
                }
            }
        } catch (ex: IOException) {
            RemoteSyncResponse(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
                retryable = true,
            )
        }
    }
}

/**
 * Background WorkManager sync worker that flushes pending offline Job Card mutations
 * to Purveyor's FastAPI/Frappe backend with exponential backoff and idempotency keys.
 */
class JobCardSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "purveyor_job_card_offline_sync"
        const val KEY_BASE_URL = "base_url"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_DEVICE_ID = "device_id"
        const val DEFAULT_BASE_URL = PurveyorApiConfig.DEFAULT_BASE_URL
        const val REALTIME_PREFS = "purveyor_realtime_sync_prefs"
        const val PREF_LAST_EVENT_SEQ = "last_realtime_event_seq"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = PurveyorJobCardDatabase.getInstance(applicationContext)
        val pending = db.pendingMutationDao().getPending()

        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val (authClient, storedSession) = PurveyorHttpClientFactory.createForBackgroundWorker(
            context = applicationContext,
            baseUrl = baseUrl,
        )
        val accessToken = storedSession?.accessToken
            ?: inputData.getString(KEY_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }
        val deviceId = storedSession?.deviceId
            ?: inputData.getString(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }
        val transport = OkHttpJobCardApiTransport(baseUrl = baseUrl, client = authClient)

        var shouldRetry = false
        var mutatedLocalStore = false
        for (mutation in pending) {
            val response = transport.submitJobCard(
                payloadJson = mutation.payloadJson,
                idempotencyKey = mutation.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (response.success) {
                db.pendingMutationDao().deleteByKey(mutation.idempotencyKey)
                if (db.pendingMutationDao().pendingCountForJob(mutation.jobCardId) == 0) {
                    db.jobCardDao().markSynced(
                        id = mutation.jobCardId,
                        synced = true,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                mutatedLocalStore = true
            } else {
                db.pendingMutationDao().recordFailure(
                    key = mutation.idempotencyKey,
                    error = response.errorMessage ?: "Unknown sync error",
                )
                if (response.retryable) {
                    shouldRetry = true
                }
            }
        }

        // Durable pull catch-up for realtime dashboard dispatches, checklists, and billing rules
        val prefs = applicationContext.getSharedPreferences(REALTIME_PREFS, Context.MODE_PRIVATE)
        val lastSeq = prefs.getLong(PREF_LAST_EVENT_SEQ, 0L)
        val realtimeClient = OkHttpRealtimeJobSyncClient(baseUrl = baseUrl, client = authClient)
        val missedEvents = realtimeClient.pullMissedEvents(
            sinceSeq = lastSeq,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        if (missedEvents.isNotEmpty()) {
            val store = RoomJobCardLocalStore(db)
            store.preloadOnIo()
            val repo = JobCardRepository(localStore = store, transport = transport, baseUrl = baseUrl, seedDemoJobsIfEmpty = false)
            val applier = RealtimeJobEventApplier(repo)
            var maxSeq = lastSeq
            for (evt in missedEvents) {
                applier.apply(evt)
                if (evt.eventSeq > maxSeq) maxSeq = evt.eventSeq
            }
            store.awaitPendingWrites()
            prefs.edit().putLong(PREF_LAST_EVENT_SEQ, maxSeq).apply()
            mutatedLocalStore = true
        }

        // Flush pending offline Departure/Arrival, Geo-Sync, and Transport Receipt uploads
        val travelStore = RoomTravelLocalStore(db)
        travelStore.preloadOnIo()
        val travelTransport = OkHttpTravelApiTransport(
            baseUrl = baseUrl,
            client = authClient,
            appContext = applicationContext,
        )
        val travelRepo = TravelExpenseRepository(
            store = travelStore,
            transport = travelTransport,
            baseUrl = baseUrl,
        )
        val travelOutcome = travelRepo.flushPendingTravelActions(
            accessToken = accessToken,
            deviceId = deviceId,
        )
        travelStore.awaitPendingWrites()
        if (travelOutcome.syncedCount > 0) mutatedLocalStore = true
        if (travelOutcome.failedCount > 0) {
            shouldRetry = true
        }

        // Flush pending offline Part Order lock, additional requests, approvals & delivery arrivals
        val partOrderStore = RoomPartOrderLocalStore(db)
        partOrderStore.preloadOnIo()
        val partOrderTransport = OkHttpPartOrderApiTransport(baseUrl = baseUrl, client = authClient)
        val partOrderRepo = PartOrderRepository(
            store = partOrderStore,
            transport = partOrderTransport,
        )
        val partOrderOutcome = partOrderRepo.flushPendingPartOrderActions(
            accessToken = accessToken,
            deviceId = deviceId,
        )
        partOrderStore.awaitPendingWrites()
        if (partOrderOutcome.syncedCount > 0) mutatedLocalStore = true
        if (partOrderOutcome.failedCount > 0) {
            shouldRetry = true
        }

        // Flush pending offline Work Done pre-departure locks, additional work orders & photo completions
        val workDoneStore = RoomWorkDoneLocalStore(db)
        workDoneStore.preloadOnIo()
        val workDoneTransport = OkHttpWorkDoneApiTransport(
            baseUrl = baseUrl,
            client = authClient,
            appContext = applicationContext,
        )
        val workDoneRepo = WorkDoneRepository(
            store = workDoneStore,
            transport = workDoneTransport,
        )
        val workDoneOutcome = workDoneRepo.flushPendingWorkDoneActions(
            authToken = accessToken,
            deviceId = deviceId,
        )
        workDoneStore.awaitPendingWrites()
        if (workDoneOutcome.syncedCount > 0) mutatedLocalStore = true
        if (workDoneOutcome.failedCount > 0) {
            shouldRetry = true
        }

        if (mutatedLocalStore) {
            PurveyorSyncEventBus.notifyWorkerSynced("job_card")
        }

        if (shouldRetry) Result.retry() else Result.success()
    }
}

interface SyncWorkScheduler {
    fun scheduleImmediateSync(baseUrl: String, accessToken: String?, deviceId: String?)
}

object NoOpSyncWorkScheduler : SyncWorkScheduler {
    override fun scheduleImmediateSync(baseUrl: String, accessToken: String?, deviceId: String?) = Unit
}

class WorkManagerJobCardSyncScheduler(
    private val context: Context,
) : SyncWorkScheduler {

    override fun scheduleImmediateSync(baseUrl: String, accessToken: String?, deviceId: String?) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        // Do not store bearer access tokens in unencrypted WorkManager inputData;
        // JobCardSyncWorker reads fresh rotated credentials from EncryptedTokenStore.
        val inputData = Data.Builder()
            .putString(JobCardSyncWorker.KEY_BASE_URL, baseUrl)
            .apply {
                if (!deviceId.isNullOrBlank()) putString(JobCardSyncWorker.KEY_DEVICE_ID, deviceId)
            }
            .build()

        val request = OneTimeWorkRequestBuilder<JobCardSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .setInputData(inputData)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            JobCardSyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
