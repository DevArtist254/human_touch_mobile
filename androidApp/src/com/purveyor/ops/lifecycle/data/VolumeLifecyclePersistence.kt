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
import com.purveyor.ops.lifecycle.domain.AutoHeadSchedule
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.RecoveryStatus
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.PurveyorSyncEventBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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

    @Query("DELETE FROM filter_media_lifecycle WHERE unitId = :unitId")
    fun deleteById(unitId: String)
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

data class RemoteVolumeLifecycleResult(
    val success: Boolean,
    val filterUnits: List<FilterMediaLifecycleState> = emptyList(),
    val recentReadings: List<VolumeCaptureReading> = emptyList(),
    val errorMessage: String? = null,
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

    fun fetchAssetLifecycle(
        assetId: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteVolumeLifecycleResult = RemoteVolumeLifecycleResult(success = false, errorMessage = "Not implemented")
}

class OkHttpVolumeCaptureApiTransport(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    private val appContext: Context? = null,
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
        // Upload the real meter photo bytes to the backend Docker photos volume first
        val uploadedVolumePhotoUrl = BackendMediaClient.uploadStandalonePhoto(
            baseUrl = baseUrl,
            assetId = assetId,
            category = "meter_capture",
            photoUri = photoUri,
            accessToken = accessToken,
            deviceId = deviceId,
            context = appContext,
            client = client,
        )
        val enrichedPayload = if (!uploadedVolumePhotoUrl.isNullOrBlank()) {
            runCatching {
                JSONObject(payloadJson).put("photo_remote_url", uploadedVolumePhotoUrl).toString()
            }.getOrDefault(payloadJson)
        } else {
            payloadJson
        }

        val url = "${baseUrl.trimEnd('/')}/assets/$assetId/volume-captures"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("X-Idempotency-Key", idempotencyKey)
            .header("X-Photo-Evidence-Uri", uploadedVolumePhotoUrl ?: photoUri)
            .post(enrichedPayload.toRequestBody(JSON_MEDIA))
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
                        ?: uploadedVolumePhotoUrl
                    VolumeSyncResponse(
                        success = true,
                        serverReceivedAtIsoUtc = serverReceived,
                        uploadedPhotoUrl = BackendMediaClient.resolveBackendUrl(remotePhoto, baseUrl),
                    )
                } else {
                    VolumeSyncResponse(
                        success = false,
                        errorMessage = "HTTP ${response.code}: $body",
                        retryable = response.code == 401 || response.code == 403 ||
                            response.code >= 500 || response.code == 408 || response.code == 429,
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

    override fun fetchAssetLifecycle(
        assetId: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteVolumeLifecycleResult {
        val url = "${baseUrl.trimEnd('/')}/assets/$assetId/filter-lifecycle"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return RemoteVolumeLifecycleResult(
                        success = false,
                        errorMessage = "HTTP ${response.code}: $body",
                    )
                }
                val root = JSONObject(body)
                val unitsArr = root.optJSONArray("filter_units") ?: JSONArray()
                val units = buildList {
                    for (i in 0 until unitsArr.length()) {
                        val u = unitsArr.getJSONObject(i)
                        add(parseFilterUnit(u, assetId))
                    }
                }
                val readingsArr = root.optJSONArray("recent_volume_captures") ?: JSONArray()
                val readings = buildList {
                    for (i in 0 until readingsArr.length()) {
                        val r = readingsArr.getJSONObject(i)
                        add(parseReading(r, assetId))
                    }
                }
                RemoteVolumeLifecycleResult(
                    success = true,
                    filterUnits = units,
                    recentReadings = readings,
                )
            }
        } catch (ex: Exception) {
            RemoteVolumeLifecycleResult(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
            )
        }
    }

    private fun parseFilterUnit(u: JSONObject, fallbackAssetId: String): FilterMediaLifecycleState {
        fun optNullableDouble(key: String): Double? =
            if (u.isNull(key)) null else u.optDouble(key).takeIf { !it.isNaN() }

        fun optNullableString(key: String): String? =
            if (u.isNull(key)) null else u.optString(key).takeIf { it.isNotBlank() && it != "null" }

        return FilterMediaLifecycleState(
            unitId = u.optString("unit_id"),
            assetId = u.optString("asset_id", fallbackAssetId),
            unitName = u.optString("unit_name", u.optString("unit_id")),
            mediaType = u.optString("media_type", "Filter Media"),
            cumulativeVolumeM3 = u.optDouble("cumulative_volume_m3", 0.0),
            volumeSinceBackwashM3 = u.optDouble("volume_since_backwash_m3", 0.0),
            ratedCapacityM3 = u.optDouble("rated_capacity_m3", 1000.0),
            backwashVolumeThresholdM3 = u.optDouble("backwash_volume_threshold_m3", 120.0),
            bedVolumeM3 = u.optDouble("bed_volume_m3", 0.15),
            nominalFlowRateM3h = u.optDouble("nominal_flow_rate_m3h", 2.0),
            maxTurbidityNtu = u.optDouble("max_turbidity_ntu", 1.0),
            latestFlowRateM3h = optNullableDouble("latest_flow_rate_m3h"),
            dailyThroughputM3Day = optNullableDouble("daily_throughput_m3_day"),
            flowLossPct = u.optDouble("flow_loss_pct", 0.0),
            bedVolumesTreated = u.optDouble("bed_volumes_treated", 0.0),
            solidsLoadingKg = u.optDouble("solids_loading_kg", 0.0),
            adsorptionLoadingKg = u.optDouble("adsorption_loading_kg", 0.0),
            ironLoadingKg = u.optDouble("iron_loading_kg", 0.0),
            contaminantRemovedKg = u.optDouble("contaminant_removed_kg", 0.0),
            latestTurbidityNtu = optNullableDouble("latest_turbidity_ntu"),
            rulRemainingM3 = u.optDouble("rul_remaining_m3", u.optDouble("rated_capacity_m3", 1000.0)),
            rulEstimatedDays = optNullableDouble("rul_estimated_days"),
            backwashRequired = u.optBoolean("backwash_required", false),
            predictiveRiskScore = u.optDouble("predictive_risk_score", 0.0),
            lifecycleStatus = FilterLifecycleStatus.fromWireName(u.optString("lifecycle_status", "Healthy")),
            lastVolumeReadingId = optNullableString("last_volume_reading_id"),
            lastVolumeCapturedAtIsoUtc = optNullableString("last_volume_captured_at"),
            technologyType = FilterTechnologyType.fromWireName(u.optString("technology_type", "Sand_Multimedia")),
            headType = FilterHeadType.fromWireName(u.optString("head_type", "MANUAL")),
            autoHeadRecommendedSchedule = AutoHeadSchedule.fromWireName(optNullableString("auto_head_recommended_schedule")),
            autoHeadConfiguredSchedule = AutoHeadSchedule.fromWireName(optNullableString("auto_head_configured_schedule")),
            autoHeadLastCheckedAtIsoUtc = optNullableString("auto_head_last_checked_at"),
            autoHeadCheckIntervalDays = u.optInt("auto_head_check_interval_days", 14),
            backwashCycleCount = u.optInt("backwash_cycle_count", 0),
            lastBackwashAtIsoUtc = optNullableString("last_backwash_at"),
            latestPriScore = optNullableDouble("latest_pri_score"),
            recoveryStatus = RecoveryStatus.fromWireName(u.optString("recovery_status", "HEALTHY")),
            consecutiveLowRecoveryCycles = u.optInt("consecutive_low_recovery_cycles", 0),
            latestDeltaPBar = optNullableDouble("latest_delta_p_bar"),
            maxDeltaPBar = u.optDouble("max_delta_p_bar", 1.5),
            replacementPartItemCode = u.optString("replacement_part_item_code", "PART-FILTER-MEDIA"),
        )
    }

    private fun parseReading(r: JSONObject, fallbackAssetId: String): VolumeCaptureReading {
        fun optNullableDouble(key: String): Double? =
            if (r.isNull(key)) null else r.optDouble(key).takeIf { !it.isNaN() }

        fun optNullableString(key: String): String? =
            if (r.isNull(key)) null else r.optString(key).takeIf { it.isNotBlank() && it != "null" }

        val readingId = r.optString("reading_id", r.optString("id"))
        return VolumeCaptureReading(
            readingId = readingId,
            idempotencyKey = r.optString("idempotency_key", readingId),
            assetId = r.optString("asset_id", fallbackAssetId),
            filterUnitId = optNullableString("filter_unit_id"),
            meterType = MeterType.fromWireName(r.optString("meter_type", "Mechanical_Register_m3")),
            meterSerialOrLabel = r.optString("meter_serial_or_label", ""),
            photoUri = r.optString("photo_uri", ""),
            photoRemoteUrl = optNullableString("photo_remote_url"),
            photoSha256 = optNullableString("photo_sha256"),
            ocrSuggestedVolumeM3 = optNullableDouble("ocr_suggested_volume_m3"),
            ocrConfidence = optNullableDouble("ocr_confidence"),
            confirmedVolumeM3 = r.optDouble("confirmed_volume_m3", 0.0),
            capturedAtDeviceIsoUtc = r.optString("captured_at_device", r.optString("server_received_at", "")),
            monotonicElapsedMs = r.optLong("monotonic_elapsed_ms", 0L),
            serverReceivedAtIsoUtc = optNullableString("server_received_at"),
            previousReadingId = optNullableString("previous_reading_id"),
            previousVolumeM3 = optNullableDouble("previous_volume_m3"),
            deltaVolumeM3 = optNullableDouble("delta_volume_m3"),
            elapsedHoursSincePrev = optNullableDouble("elapsed_hours_since_prev"),
            derivedFlowRateM3h = optNullableDouble("derived_flow_rate_m3h"),
            isMeterRolloverOrReset = r.optBoolean("is_meter_rollover_or_reset", false),
            verificationFlag = VolumeVerificationFlag.fromWireName(r.optString("verification_flag", "Verified")),
            turbidityNtu = optNullableDouble("turbidity_ntu"),
            influentTssMgL = optNullableDouble("influent_tss_mg_l"),
            influentTocMgL = optNullableDouble("influent_toc_mg_l"),
            influentIronMgL = optNullableDouble("influent_iron_mg_l"),
            influentTdsPpm = optNullableDouble("influent_tds_ppm"),
            effluentTdsPpm = optNullableDouble("effluent_tds_ppm"),
            deviceId = optNullableString("device_id"),
            isSynced = true,
        )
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
        const val DEFAULT_BASE_URL = PurveyorApiConfig.DEFAULT_BASE_URL
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = PurveyorVolumeDatabase.getInstance(applicationContext)
        val pending = db.pendingVolumeSyncDao().getPending()
        if (pending.isEmpty()) return@withContext Result.success()

        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val authPair = PurveyorHttpClientFactory.createForBackgroundWorker(
            context = applicationContext,
            baseUrl = baseUrl,
        )
        val authClient = authPair.first
        val storedSession = authPair.second
        val accessToken = storedSession?.accessToken
            ?: inputData.getString(KEY_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }
        val deviceId = storedSession?.deviceId
            ?: inputData.getString(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }
        val transport = OkHttpVolumeCaptureApiTransport(
            baseUrl = baseUrl,
            client = authClient,
            appContext = applicationContext,
        )

        var shouldRetry = false
        var syncedAny = false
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
                syncedAny = true
            } else {
                db.pendingVolumeSyncDao().recordFailure(
                    key = item.idempotencyKey,
                    error = resp.errorMessage ?: "Upload failed",
                )
                if (resp.retryable) shouldRetry = true
            }
        }
        if (syncedAny) {
            PurveyorSyncEventBus.notifyWorkerSynced("volume")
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
        // Never persist bearer access tokens in unencrypted WorkManager inputData;
        // VolumeCaptureSyncWorker reads fresh rotated tokens from EncryptedTokenStore.
        val data = Data.Builder()
            .putString(VolumeCaptureSyncWorker.KEY_BASE_URL, baseUrl)
            .apply {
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
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
