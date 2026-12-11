package com.purveyor.ops.lifecycle.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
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

@Entity(
    tableName = "volume_capture_readings",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["assetId", "filterUnitId", "capturedAtDeviceIsoUtc"]),
    ],
)
data class VolumeCaptureReadingEntity(
    @PrimaryKey val readingId: String,
    val idempotencyKey: String,
    val assetId: String,
    val filterUnitId: String?,
    val meterTypeWireName: String,
    val meterSerialOrLabel: String,
    val photoUri: String,
    val photoRemoteUrl: String?,
    val photoSha256: String?,
    val ocrSuggestedVolumeM3: Double?,
    val ocrConfidence: Double?,
    val confirmedVolumeM3: Double,
    val capturedAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long,
    val serverReceivedAtIsoUtc: String?,
    val previousReadingId: String?,
    val previousVolumeM3: Double?,
    val deltaVolumeM3: Double?,
    val elapsedHoursSincePrev: Double?,
    val derivedFlowRateM3h: Double?,
    val isMeterRolloverOrReset: Boolean,
    val verificationFlagWireName: String,
    val anomalyFlagsCsv: String,
    val turbidityNtu: Double?,
    val influentTssMgL: Double?,
    val influentTocMgL: Double?,
    val influentIronMgL: Double?,
    val influentTdsPpm: Double?,
    val effluentTdsPpm: Double?,
    val deviceId: String?,
    val isSynced: Boolean,
)

@Entity(tableName = "filter_media_lifecycle")
data class FilterMediaLifecycleEntity(
    @PrimaryKey val unitId: String,
    val assetId: String,
    val unitName: String,
    val mediaType: String,
    val cumulativeVolumeM3: Double,
    val volumeSinceBackwashM3: Double,
    val ratedCapacityM3: Double,
    val backwashVolumeThresholdM3: Double,
    val bedVolumeM3: Double,
    val nominalFlowRateM3h: Double,
    val maxTurbidityNtu: Double,
    val latestFlowRateM3h: Double?,
    val dailyThroughputM3Day: Double?,
    val flowLossPct: Double,
    val bedVolumesTreated: Double,
    val solidsLoadingKg: Double,
    val adsorptionLoadingKg: Double,
    val ironLoadingKg: Double,
    val contaminantRemovedKg: Double,
    val latestTurbidityNtu: Double?,
    val rulRemainingM3: Double,
    val rulEstimatedDays: Double?,
    val backwashRequired: Boolean,
    val predictiveRiskScore: Double,
    val lifecycleStatusWireName: String,
    val lastVolumeReadingId: String?,
    val lastVolumeCapturedAtIsoUtc: String?,
    val technologyTypeWireName: String = "Sand_Multimedia",
    val headTypeWireName: String = "MANUAL",
    val autoHeadRecommendedScheduleWireName: String? = null,
    val autoHeadConfiguredScheduleWireName: String? = null,
    val autoHeadLastCheckedAtIsoUtc: String? = null,
    val autoHeadCheckIntervalDays: Int = 14,
    val backwashCycleCount: Int = 0,
    val lastBackwashAtIsoUtc: String? = null,
    val latestPriScore: Double? = null,
    val recoveryStatusWireName: String = "HEALTHY",
    val consecutiveLowRecoveryCycles: Int = 0,
    val latestDeltaPBar: Double? = null,
    val maxDeltaPBar: Double = 1.5,
    val replacementPartItemCode: String = "PART-FILTER-MEDIA",
)

@Entity(
    tableName = "pending_volume_sync",
    indices = [Index(value = ["idempotencyKey"], unique = true)],
)
data class PendingVolumeSyncEntity(
    @PrimaryKey val idempotencyKey: String,
    val readingId: String,
    val assetId: String,
    val photoUri: String,
    val photoUploadedUrl: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long,
)

@Dao
interface VolumeCaptureReadingDao {
    @Query("SELECT * FROM volume_capture_readings ORDER BY capturedAtDeviceIsoUtc DESC")
    fun listAll(): List<VolumeCaptureReadingEntity>

    @Query(
        "SELECT * FROM volume_capture_readings " +
            "WHERE assetId = :assetId AND (:filterUnitId IS NULL OR filterUnitId = :filterUnitId) " +
            "ORDER BY capturedAtDeviceIsoUtc DESC",
    )
    fun listForAsset(assetId: String, filterUnitId: String? = null): List<VolumeCaptureReadingEntity>

    @Query(
        "SELECT * FROM volume_capture_readings " +
            "WHERE assetId = :assetId AND (:filterUnitId IS NULL OR filterUnitId = :filterUnitId) " +
            "AND verificationFlagWireName = 'Verified' " +
            "ORDER BY capturedAtDeviceIsoUtc DESC LIMIT 1",
    )
    fun getLatestVerified(assetId: String, filterUnitId: String? = null): VolumeCaptureReadingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: VolumeCaptureReadingEntity)

    @Query(
        "UPDATE volume_capture_readings " +
            "SET isSynced = 1, serverReceivedAtIsoUtc = COALESCE(:serverReceivedAt, serverReceivedAtIsoUtc), " +
            "photoRemoteUrl = COALESCE(:photoRemoteUrl, photoRemoteUrl) " +
            "WHERE readingId = :readingId",
    )
    fun markSynced(readingId: String, serverReceivedAt: String?, photoRemoteUrl: String?)
}

@Dao
interface FilterMediaLifecycleDao {
    @Query("SELECT * FROM filter_media_lifecycle ORDER BY unitId ASC")
    fun listAll(): List<FilterMediaLifecycleEntity>

    @Query("SELECT * FROM filter_media_lifecycle WHERE assetId = :assetId ORDER BY unitId ASC")
    fun listForAsset(assetId: String): List<FilterMediaLifecycleEntity>

    @Query("SELECT * FROM filter_media_lifecycle WHERE unitId = :unitId LIMIT 1")
    fun getById(unitId: String): FilterMediaLifecycleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: FilterMediaLifecycleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(entities: List<FilterMediaLifecycleEntity>)
}

@Dao
interface PendingVolumeSyncDao {
    @Query("SELECT * FROM pending_volume_sync ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingVolumeSyncEntity>

    @Query("SELECT COUNT(*) FROM pending_volume_sync")
    fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: PendingVolumeSyncEntity)

    @Query("DELETE FROM pending_volume_sync WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query(
        "UPDATE pending_volume_sync SET attemptCount = attemptCount + 1, lastError = :error " +
            "WHERE idempotencyKey = :key",
    )
    fun recordFailure(key: String, error: String)
}

@Database(
    entities = [
        VolumeCaptureReadingEntity::class,
        FilterMediaLifecycleEntity::class,
        PendingVolumeSyncEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class PurveyorVolumeDatabase : RoomDatabase() {
    abstract fun volumeReadingDao(): VolumeCaptureReadingDao
    abstract fun filterLifecycleDao(): FilterMediaLifecycleDao
    abstract fun pendingVolumeSyncDao(): PendingVolumeSyncDao

    companion object {
        @Volatile
        private var instance: PurveyorVolumeDatabase? = null

        fun getInstance(context: Context): PurveyorVolumeDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorVolumeDatabase::class.java,
                    "purveyor_volume_lifecycle.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

data class VolumeSyncResponse(
    val success: Boolean,
    val serverReceivedAtIsoUtc: String? = null,
    val uploadedPhotoUrl: String? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = true,
)

data class VolumeSyncOutcome(
    val syncedCount: Int,
    val failedCount: Int,
    val lastError: String? = null,
)

interface VolumeCaptureApiTransport {
    fun uploadReadingAndPhoto(
        assetId: String,
        payloadJson: String,
        photoUri: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): VolumeSyncResponse
}

class OkHttpVolumeCaptureApiTransport(
    private val baseUrl: String,
    private val client: OkHttpClient = OkHttpClient(),
) : VolumeCaptureApiTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun uploadReadingAndPhoto(
        assetId: String,
        payloadJson: String,
        photoUri: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): VolumeSyncResponse {
        val url = "${baseUrl.trimEnd('/')}/assets/$assetId/volume-captures"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("X-Idempotency-Key", idempotencyKey)
            .header("X-Photo-Evidence-Uri", photoUri)
            .post(payloadJson.toRequestBody(JSON_MEDIA))
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val parsed = runCatching { JSONObject(body) }.getOrNull()
                    val readingObj = parsed?.optJSONObject("reading")
                    val serverReceived = readingObj?.optString("server_received_at")?.takeIf { it.isNotBlank() }
                        ?: parsed?.optString("server_received_at")?.takeIf { it.isNotBlank() }
                    val remotePhoto = readingObj?.optString("photo_remote_url")?.takeIf { it.isNotBlank() }
                    VolumeSyncResponse(
                        success = true,
                        serverReceivedAtIsoUtc = serverReceived,
                        uploadedPhotoUrl = remotePhoto,
                    )
                } else {
                    VolumeSyncResponse(
                        success = false,
                        errorMessage = "HTTP ${response.code}: $body",
                        retryable = response.code >= 500 || response.code == 408 || response.code == 429,
                    )
                }
            }
        } catch (ex: IOException) {
            VolumeSyncResponse(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
                retryable = true,
            )
        }
    }
}

/**
 * WorkManager background worker retrying offline camera volume captures + photo evidence uploads
 * with exponential backoff and unique idempotency keys.
 */
class VolumeCaptureSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "purveyor_volume_capture_offline_sync"
        const val KEY_BASE_URL = "base_url"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_DEVICE_ID = "device_id"
        const val DEFAULT_BASE_URL = com.purveyor.ops.network.PurveyorApiConfig.DEFAULT_BASE_URL
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = PurveyorVolumeDatabase.getInstance(applicationContext)
        val pending = db.pendingVolumeSyncDao().getPending()
        if (pending.isEmpty()) return@withContext Result.success()

        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val accessToken = inputData.getString(KEY_ACCESS_TOKEN)
        val deviceId = inputData.getString(KEY_DEVICE_ID)
        val transport = OkHttpVolumeCaptureApiTransport(baseUrl = baseUrl)

        var shouldRetry = false
        for (item in pending) {
            val resp = transport.uploadReadingAndPhoto(
                assetId = item.assetId,
                payloadJson = item.payloadJson,
                photoUri = item.photoUri,
                idempotencyKey = item.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (resp.success) {
                db.pendingVolumeSyncDao().deleteByKey(item.idempotencyKey)
                db.volumeReadingDao().markSynced(
                    readingId = item.readingId,
                    serverReceivedAt = resp.serverReceivedAtIsoUtc,
                    photoRemoteUrl = resp.uploadedPhotoUrl,
                )
            } else {
                db.pendingVolumeSyncDao().recordFailure(
                    key = item.idempotencyKey,
                    error = resp.errorMessage ?: "Upload failed",
                )
                if (resp.retryable) shouldRetry = true
            }
        }
        if (shouldRetry) Result.retry() else Result.success()
    }
}

interface VolumeSyncScheduler {
    fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?)
}

object NoOpVolumeSyncScheduler : VolumeSyncScheduler {
    override fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?) = Unit
}

class WorkManagerVolumeSyncScheduler(
    private val context: Context,
) : VolumeSyncScheduler {
    override fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val data = Data.Builder()
            .putString(VolumeCaptureSyncWorker.KEY_BASE_URL, baseUrl)
            .apply {
                if (!accessToken.isNullOrBlank()) putString(VolumeCaptureSyncWorker.KEY_ACCESS_TOKEN, accessToken)
                if (!deviceId.isNullOrBlank()) putString(VolumeCaptureSyncWorker.KEY_DEVICE_ID, deviceId)
            }
            .build()

        val request = OneTimeWorkRequestBuilder<VolumeCaptureSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .setInputData(data)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            VolumeCaptureSyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
