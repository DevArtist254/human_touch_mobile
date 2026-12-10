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
    private val client: OkHttpClient = OkHttpClient(),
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
                    val retryable = response.code >= 500 || response.code == 408 || response.code == 429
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
        const val DEFAULT_BASE_URL = "http://10.0.2.2:8000"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = PurveyorJobCardDatabase.getInstance(applicationContext)
        val pending = db.pendingMutationDao().getPending()
        if (pending.isEmpty()) return@withContext Result.success()

        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val accessToken = inputData.getString(KEY_ACCESS_TOKEN)
        val deviceId = inputData.getString(KEY_DEVICE_ID)
        val transport = OkHttpJobCardApiTransport(baseUrl = baseUrl)

        var shouldRetry = false
        for (mutation in pending) {
            val response = transport.submitJobCard(
                payloadJson = mutation.payloadJson,
                idempotencyKey = mutation.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (response.success) {
                db.pendingMutationDao().deleteByKey(mutation.idempotencyKey)
                db.jobCardDao().markSynced(
                    id = mutation.jobCardId,
                    synced = true,
                    updatedAt = System.currentTimeMillis(),
                )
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

        val inputData = Data.Builder()
            .putString(JobCardSyncWorker.KEY_BASE_URL, baseUrl)
            .apply {
                if (!accessToken.isNullOrBlank()) putString(JobCardSyncWorker.KEY_ACCESS_TOKEN, accessToken)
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
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
