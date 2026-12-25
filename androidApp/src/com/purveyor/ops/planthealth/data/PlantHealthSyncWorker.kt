package com.purveyor.ops.planthealth.data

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
import com.purveyor.ops.planthealth.domain.MajorServiceRecord
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.MajorServiceType
import com.purveyor.ops.planthealth.domain.PlantConsumableStockState
import com.purveyor.ops.planthealth.domain.PmFrequency
import com.purveyor.ops.planthealth.domain.PmResponsibleRole
import com.purveyor.ops.planthealth.domain.PmTaskRecord
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.domain.ShiftReadingRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class PlantHealthRemoteSyncResponse(
    val success: Boolean,
    val serverTimeUtc: String? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = true,
)

data class PlantHealthRemotePayload(
    val stockState: PlantConsumableStockState,
    val pmTasks: List<PmTaskRecord>,
    val shiftReadings: List<ShiftReadingRecord>,
    val serviceHistory: List<MajorServiceRecord>,
    val serverTimeUtc: String,
)

interface PlantHealthApiTransport {
    fun fetchPlantHealth(
        assetId: String,
        accessToken: String?,
        deviceId: String?,
    ): PlantHealthRemotePayload?

    fun pushMutation(
        endpointPath: String,
        payloadJson: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): PlantHealthRemoteSyncResponse
}

class OkHttpPlantHealthApiTransport(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : PlantHealthApiTransport {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    override fun fetchPlantHealth(
        assetId: String,
        accessToken: String?,
        deviceId: String?,
    ): PlantHealthRemotePayload? {
        val encodedId = URLEncoder.encode(assetId, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}/api/assets/$encodedId/plant-health"
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            reqBuilder.header("X-Device-Id", deviceId)
        }
        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null
                parseRemotePayload(JSONObject(body), fallbackAssetId = assetId)
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun pushMutation(
        endpointPath: String,
        payloadJson: String,
        idempotencyKey: String,
        accessToken: String?,
        deviceId: String?,
    ): PlantHealthRemoteSyncResponse {
        val normalizedPath = if (endpointPath.startsWith("/")) endpointPath else "/$endpointPath"
        val url = "${baseUrl.trimEnd('/')}$normalizedPath"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("X-Idempotency-Key", idempotencyKey)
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
                    val serverTime = runCatching {
                        val root = JSONObject(body)
                        root.optJSONObject("snapshot")?.optString("server_time_utc")
                            ?: root.optString("server_time_utc")
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    PlantHealthRemoteSyncResponse(success = true, serverTimeUtc = serverTime)
                } else {
                    val retryable = response.code == 401 || response.code == 408 ||
                        response.code == 429 || response.code >= 500
                    PlantHealthRemoteSyncResponse(
                        success = false,
                        errorMessage = "HTTP ${response.code}: $body",
                        retryable = retryable,
                    )
                }
            }
        } catch (ex: IOException) {
            PlantHealthRemoteSyncResponse(
                success = false,
                errorMessage = ex.message ?: "Network unavailable",
                retryable = true,
            )
        }
    }

    private fun parseRemotePayload(root: JSONObject, fallbackAssetId: String): PlantHealthRemotePayload? {
        val stockObj = root.optJSONObject("stock_state") ?: return null
        val assetId = root.optString("asset_id", fallbackAssetId).ifBlank { fallbackAssetId }
        val serverTime = root.optString("server_time_utc", "")

        val stock = PlantConsumableStockState(
            assetId = assetId,
            siteName = stockObj.optString("site_name", "Demo plant"),
            ratedCapacityLph = stockObj.optDouble("rated_capacity_lph", 1000.0),
            latestProductLph = stockObj.optDouble("latest_product_lph", 985.0),
            cartridgeDeltaPBar = stockObj.optDouble("cartridge_delta_p_bar", 0.85),
            multimediaDeltaPBar = stockObj.optDouble("multimedia_delta_p_bar", 0.25),
            membraneRejectionPct = stockObj.optDouble("membrane_rejection_pct", 98.0),
            normalizedFlowDeclinePct = stockObj.optDouble("normalized_flow_decline_pct", 4.0),
            carbonRemainingDays = stockObj.optInt("carbon_remaining_days", 21),
            chlorineMgL = if (stockObj.isNull("chlorine_mg_l")) null else stockObj.optDouble("chlorine_mg_l"),
            resinRemainingDays = stockObj.optInt("resin_remaining_days", 150),
            hardnessMgL = stockObj.optDouble("hardness_mg_l", 2.0),
            antiscalantLiters = stockObj.optDouble("antiscalant_liters", 12.0),
            antiscalantTankCapacityLiters = stockObj.optDouble("antiscalant_tank_capacity_liters", 50.0),
            antiscalantDailyUsageLiters = stockObj.optDouble("antiscalant_daily_usage_liters", 2.0),
            regenerationSaltKg = stockObj.optDouble("regeneration_salt_kg", 15.0),
            regenerationSaltCapacityKg = stockObj.optDouble("regeneration_salt_capacity_kg", 125.0),
            regenerationSaltDailyUsageKg = stockObj.optDouble("regeneration_salt_daily_usage_kg", 5.0),
            uvLampHoursUsed = stockObj.optDouble("uv_lamp_hours_used", 3240.0),
            uvLampRatedHours = stockObj.optDouble("uv_lamp_rated_hours", 9000.0),
            isSimulatedBaseline = stockObj.optBoolean("is_simulated_baseline", false),
            updatedAtIsoUtc = stockObj.optString("updated_at", serverTime),
        )

        val pmArray = root.optJSONArray("pm_tasks") ?: JSONArray()
        val pmTasks = buildList {
            for (i in 0 until pmArray.length()) {
                val t = pmArray.optJSONObject(i) ?: continue
                val code = t.optString("code", "")
                if (code.isBlank()) continue
                add(
                    PmTaskRecord(
                        taskKey = t.optString("task_key", "$assetId::$code"),
                        assetId = assetId,
                        code = code,
                        activity = t.optString("activity", ""),
                        frequency = PmFrequency.fromWireName(t.optString("frequency", "DAILY")),
                        intervalDays = if (t.isNull("interval_days")) null else t.optInt("interval_days"),
                        responsible = PmResponsibleRole.fromWireName(t.optString("responsible", "OPERATOR")),
                        lastCompletedDateIso = t.optNullableString("last_completed_date_iso"),
                        nextDueDateIso = t.optNullableString("next_due_date_iso"),
                        observation = t.optString("observation", ""),
                        actionBasis = t.optString("action_basis", ""),
                        conditionReviewRequired = t.optBoolean("condition_review_required", false),
                        status = PmTaskStatus.SCHEDULED,
                    ),
                )
            }
        }

        val shiftArray = root.optJSONArray("shift_readings") ?: JSONArray()
        val shifts = buildList {
            for (i in 0 until shiftArray.length()) {
                val r = shiftArray.optJSONObject(i) ?: continue
                val readingId = r.optString("reading_id", "")
                if (readingId.isBlank()) continue
                val warnArr = r.optJSONArray("validation_warnings") ?: JSONArray()
                val warnings = buildList {
                    for (w in 0 until warnArr.length()) {
                        val msg = warnArr.optString(w, "")
                        if (msg.isNotBlank()) add(msg)
                    }
                }
                add(
                    ShiftReadingRecord(
                        readingId = readingId,
                        assetId = assetId,
                        dateIso = r.optString("date_iso", ""),
                        shift = ShiftCode.fromWireName(r.optString("shift_code", "AM")),
                        filterInletBar = r.optDouble("filter_inlet_bar", 0.0),
                        filterOutletBar = r.optDouble("filter_outlet_bar", 0.0),
                        roInletBar = r.optDouble("ro_inlet_bar", 0.0),
                        roRejectBar = r.optDouble("ro_reject_bar", 0.0),
                        productLph = r.optDouble("product_lph", 0.0),
                        rejectLph = r.optDouble("reject_lph", 0.0),
                        feedConductivityUsCm = r.optDouble("feed_conductivity_us_cm", 0.0),
                        productConductivityUsCm = r.optDouble("product_conductivity_us_cm", 0.0),
                        tempC = r.optDouble("temp_c", 25.0),
                        chemicalPct = r.optDouble("chemical_pct", 0.0),
                        hardnessMgL = r.optDouble("hardness_mg_l", 0.0),
                        chlorineMgL = if (r.isNull("chlorine_mg_l")) null else r.optDouble("chlorine_mg_l"),
                        leaksDetected = r.optBoolean("leaks_detected", false),
                        operatorName = r.optString("operator_name", "Operator"),
                        filterDeltaPBar = r.optDouble("filter_delta_p_bar", 0.0),
                        roDeltaPBar = r.optDouble("ro_delta_p_bar", 0.0),
                        recoveryPct = r.optDouble("recovery_pct", 0.0),
                        rejectionPct = r.optDouble("rejection_pct", 0.0),
                        normalizedFlowDeclinePct = r.optDouble("normalized_flow_decline_pct", 0.0),
                        validationWarnings = warnings,
                        recordedAtIsoUtc = r.optString("recorded_at", serverTime),
                    ),
                )
            }
        }

        val svcArray = root.optJSONArray("service_history") ?: JSONArray()
        val services = buildList {
            for (i in 0 until svcArray.length()) {
                val s = svcArray.optJSONObject(i) ?: continue
                val svcId = s.optString("service_id", "")
                if (svcId.isBlank()) continue
                add(
                    MajorServiceRecord(
                        serviceId = svcId,
                        assetId = assetId,
                        dateIso = s.optString("date_iso", ""),
                        serviceType = MajorServiceType.fromWireName(s.optString("service_type", "CARTRIDGE_REPLACEMENT")),
                        status = MajorServiceStatus.fromWireName(s.optString("status", "ASSESSMENT_PENDING")),
                        triggerReason = s.optString("trigger_reason", ""),
                        beforeMetric = s.optString("before_metric", ""),
                        afterMetric = s.optString("after_metric", ""),
                        partsMaterials = s.optString("parts_materials", ""),
                        technicianName = s.optString("technician_name", "Technician"),
                        verificationNotes = s.optString("verification_notes", ""),
                    ),
                )
            }
        }

        return PlantHealthRemotePayload(
            stockState = stock,
            pmTasks = pmTasks,
            shiftReadings = shifts,
            serviceHistory = services,
            serverTimeUtc = serverTime,
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }
}

/**
 * Background WorkManager worker flushing queued offline Plant Health mutations
 * (shift readings, PM completions, consumable updates, major services) to FastAPI
 * with exponential backoff and idempotency keys.
 */
class PlantHealthSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "purveyor_plant_health_offline_sync"
        const val KEY_BASE_URL = "base_url"
        const val KEY_DEVICE_ID = "device_id"
        const val DEFAULT_BASE_URL = PurveyorApiConfig.DEFAULT_BASE_URL
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = PurveyorPlantHealthDatabase.getInstance(applicationContext)
        val pending = db.pendingPlantHealthMutationDao().getPending()
        if (pending.isEmpty()) return@withContext Result.success()

        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val (authClient, storedSession) = PurveyorHttpClientFactory.createForBackgroundWorker(
            context = applicationContext,
            baseUrl = baseUrl,
        )
        val accessToken = storedSession?.accessToken
        val deviceId = storedSession?.deviceId
            ?: inputData.getString(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }
        val transport = OkHttpPlantHealthApiTransport(baseUrl = baseUrl, client = authClient)

        var shouldRetry = false
        var syncedAny = false
        val touchedAssets = linkedSetOf<String>()
        for (mutation in pending) {
            val response = transport.pushMutation(
                endpointPath = mutation.endpointPath,
                payloadJson = mutation.payloadJson,
                idempotencyKey = mutation.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (response.success) {
                db.pendingPlantHealthMutationDao().deleteByKey(mutation.idempotencyKey)
                syncedAny = true
                touchedAssets += mutation.assetId
            } else {
                db.pendingPlantHealthMutationDao().recordFailure(
                    key = mutation.idempotencyKey,
                    error = response.errorMessage ?: "Plant health sync failed",
                )
                if (response.retryable) shouldRetry = true
            }
        }

        if (syncedAny) {
            PurveyorSyncEventBus.notifyWorkerSynced("plant_health")
            runCatching {
                val store = RoomPlantHealthStore(db)
                store.preloadOnIo()
                val repo = PlantHealthRepository(store = store)
                touchedAssets.forEach { assetId ->
                    val snap = repo.getDashboardSnapshot(assetId)
                    RoPlantAlertNotifier.notifyIfCritical(applicationContext, snap)
                }
            }
        }
        if (shouldRetry) Result.retry() else Result.success()
    }
}

interface PlantHealthSyncScheduler {
    fun scheduleSync(baseUrl: String, deviceId: String?)
}

object NoOpPlantHealthSyncScheduler : PlantHealthSyncScheduler {
    override fun scheduleSync(baseUrl: String, deviceId: String?) = Unit
}

class WorkManagerPlantHealthSyncScheduler(
    private val context: Context,
) : PlantHealthSyncScheduler {
    override fun scheduleSync(baseUrl: String, deviceId: String?) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val data = Data.Builder()
            .putString(PlantHealthSyncWorker.KEY_BASE_URL, baseUrl)
            .apply {
                if (!deviceId.isNullOrBlank()) {
                    putString(PlantHealthSyncWorker.KEY_DEVICE_ID, deviceId)
                }
            }
            .build()

        val request = OneTimeWorkRequestBuilder<PlantHealthSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .setInputData(data)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            PlantHealthSyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
