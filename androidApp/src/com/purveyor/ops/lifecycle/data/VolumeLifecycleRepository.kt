package com.purveyor.ops.lifecycle.data

import com.purveyor.ops.lifecycle.domain.AutoHeadSchedule
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterLifecycleEngine
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterLifecycleUpdateResult
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.RecoveryStatus
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.persistence.RoomIoBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface VolumeLifecycleStore {
    fun listFilterUnits(assetId: String): List<FilterMediaLifecycleState>
    fun getFilterUnit(unitId: String): FilterMediaLifecycleState?
    fun saveFilterUnit(unit: FilterMediaLifecycleState)
    fun saveFilterUnits(units: List<FilterMediaLifecycleState>)
    fun deleteFilterUnit(unitId: String) {}
    fun listReadings(assetId: String, filterUnitId: String? = null): List<VolumeCaptureReading>
    fun getLatestVerifiedReading(assetId: String, filterUnitId: String? = null): VolumeCaptureReading?
    fun saveReading(reading: VolumeCaptureReading)
    fun markReadingSynced(readingId: String, serverReceivedAtIsoUtc: String?, photoRemoteUrl: String?)
    fun enqueuePendingSync(item: PendingVolumeSyncEntity)
    fun getPendingSyncItems(): List<PendingVolumeSyncEntity>
    fun pendingSyncCount(): Int
    fun deletePendingSync(idempotencyKey: String)
    fun recordSyncFailure(idempotencyKey: String, error: String)
}

class InMemoryVolumeLifecycleStore : VolumeLifecycleStore {
    private val units = LinkedHashMap<String, FilterMediaLifecycleState>()
    private val readings = LinkedHashMap<String, VolumeCaptureReading>()
    private val pending = LinkedHashMap<String, PendingVolumeSyncEntity>()

    override fun listFilterUnits(assetId: String): List<FilterMediaLifecycleState> =
        units.values.filter { it.assetId == assetId }.sortedBy { it.unitId }

    override fun getFilterUnit(unitId: String): FilterMediaLifecycleState? = units[unitId]

    override fun saveFilterUnit(unit: FilterMediaLifecycleState) {
        units[unit.unitId] = unit
    }

    override fun saveFilterUnits(units: List<FilterMediaLifecycleState>) {
        units.forEach { this.units[it.unitId] = it }
    }

    override fun deleteFilterUnit(unitId: String) {
        units.remove(unitId)
    }

    override fun listReadings(assetId: String, filterUnitId: String?): List<VolumeCaptureReading> =
        readings.values
            .filter { it.assetId == assetId && (filterUnitId == null || it.filterUnitId == filterUnitId) }
            .sortedByDescending { it.capturedAtDeviceIsoUtc }

    override fun getLatestVerifiedReading(assetId: String, filterUnitId: String?): VolumeCaptureReading? =
        listReadings(assetId, filterUnitId)
            .firstOrNull { it.verificationFlag == VolumeVerificationFlag.VERIFIED }

    override fun saveReading(reading: VolumeCaptureReading) {
        readings[reading.readingId] = reading
    }

    override fun markReadingSynced(readingId: String, serverReceivedAtIsoUtc: String?, photoRemoteUrl: String?) {
        val current = readings[readingId] ?: return
        readings[readingId] = current.copy(
            isSynced = true,
            serverReceivedAtIsoUtc = serverReceivedAtIsoUtc ?: current.serverReceivedAtIsoUtc,
            photoRemoteUrl = photoRemoteUrl ?: current.photoRemoteUrl,
        )
    }

    override fun enqueuePendingSync(item: PendingVolumeSyncEntity) {
        pending[item.idempotencyKey] = item
    }

    override fun getPendingSyncItems(): List<PendingVolumeSyncEntity> = pending.values.toList()

    override fun pendingSyncCount(): Int = pending.size

    override fun deletePendingSync(idempotencyKey: String) {
        pending.remove(idempotencyKey)
    }

    override fun recordSyncFailure(idempotencyKey: String, error: String) {
        val cur = pending[idempotencyKey] ?: return
        pending[idempotencyKey] = cur.copy(attemptCount = cur.attemptCount + 1, lastError = error)
    }
}

class RoomVolumeLifecycleStore(
    private val db: PurveyorVolumeDatabase,
) : VolumeLifecycleStore {

    private val lock = Any()
    private var cache = InMemoryVolumeLifecycleStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedUnits = db.filterLifecycleDao().listAll().map(::toDomain)
        val loadedReadings = db.volumeReadingDao().listAll().map(::toDomain)
        val loadedPending = db.pendingVolumeSyncDao().getPending()
        synchronized(lock) {
            val fresh = InMemoryVolumeLifecycleStore()
            fresh.saveFilterUnits(loadedUnits)
            loadedReadings.forEach { fresh.saveReading(it) }
            loadedPending.forEach { fresh.enqueuePendingSync(it) }
            cache = fresh
        }
    }

    override fun listFilterUnits(assetId: String): List<FilterMediaLifecycleState> =
        synchronized(lock) { cache.listFilterUnits(assetId) }

    override fun getFilterUnit(unitId: String): FilterMediaLifecycleState? =
        synchronized(lock) { cache.getFilterUnit(unitId) }

    override fun saveFilterUnit(unit: FilterMediaLifecycleState) {
        synchronized(lock) { cache.saveFilterUnit(unit) }
        val entity = toEntity(unit)
        RoomIoBridge.enqueueWrite { db.filterLifecycleDao().upsert(entity) }
    }

    override fun saveFilterUnits(units: List<FilterMediaLifecycleState>) {
        synchronized(lock) { cache.saveFilterUnits(units) }
        val entities = units.map(::toEntity)
        RoomIoBridge.enqueueWrite { db.filterLifecycleDao().upsertAll(entities) }
    }

    override fun deleteFilterUnit(unitId: String) {
        synchronized(lock) { cache.deleteFilterUnit(unitId) }
        RoomIoBridge.enqueueWrite { db.filterLifecycleDao().deleteById(unitId) }
    }

    override fun listReadings(assetId: String, filterUnitId: String?): List<VolumeCaptureReading> =
        synchronized(lock) { cache.listReadings(assetId, filterUnitId) }

    override fun getLatestVerifiedReading(assetId: String, filterUnitId: String?): VolumeCaptureReading? =
        synchronized(lock) { cache.getLatestVerifiedReading(assetId, filterUnitId) }

    override fun saveReading(reading: VolumeCaptureReading) {
        synchronized(lock) { cache.saveReading(reading) }
        val entity = toEntity(reading)
        RoomIoBridge.enqueueWrite { db.volumeReadingDao().upsert(entity) }
    }

    override fun markReadingSynced(readingId: String, serverReceivedAtIsoUtc: String?, photoRemoteUrl: String?) {
        synchronized(lock) { cache.markReadingSynced(readingId, serverReceivedAtIsoUtc, photoRemoteUrl) }
        RoomIoBridge.enqueueWrite { db.volumeReadingDao().markSynced(readingId, serverReceivedAtIsoUtc, photoRemoteUrl) }
    }

    override fun enqueuePendingSync(item: PendingVolumeSyncEntity) {
        synchronized(lock) { cache.enqueuePendingSync(item) }
        RoomIoBridge.enqueueWrite { db.pendingVolumeSyncDao().upsert(item) }
    }

    override fun getPendingSyncItems(): List<PendingVolumeSyncEntity> =
        synchronized(lock) { cache.getPendingSyncItems() }

    override fun pendingSyncCount(): Int = synchronized(lock) { cache.pendingSyncCount() }

    override fun deletePendingSync(idempotencyKey: String) {
        synchronized(lock) { cache.deletePendingSync(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.pendingVolumeSyncDao().deleteByKey(idempotencyKey) }
    }

    override fun recordSyncFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordSyncFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { db.pendingVolumeSyncDao().recordFailure(idempotencyKey, error) }
    }

    private fun toEntity(u: FilterMediaLifecycleState) = FilterMediaLifecycleEntity(
        unitId = u.unitId,
        assetId = u.assetId,
        unitName = u.unitName,
        mediaType = u.mediaType,
        cumulativeVolumeM3 = u.cumulativeVolumeM3,
        volumeSinceBackwashM3 = u.volumeSinceBackwashM3,
        ratedCapacityM3 = u.ratedCapacityM3,
        backwashVolumeThresholdM3 = u.backwashVolumeThresholdM3,
        bedVolumeM3 = u.bedVolumeM3,
        nominalFlowRateM3h = u.nominalFlowRateM3h,
        maxTurbidityNtu = u.maxTurbidityNtu,
        latestFlowRateM3h = u.latestFlowRateM3h,
        dailyThroughputM3Day = u.dailyThroughputM3Day,
        flowLossPct = u.flowLossPct,
        bedVolumesTreated = u.bedVolumesTreated,
        solidsLoadingKg = u.solidsLoadingKg,
        adsorptionLoadingKg = u.adsorptionLoadingKg,
        ironLoadingKg = u.ironLoadingKg,
        contaminantRemovedKg = u.contaminantRemovedKg,
        latestTurbidityNtu = u.latestTurbidityNtu,
        rulRemainingM3 = u.rulRemainingM3,
        rulEstimatedDays = u.rulEstimatedDays,
        backwashRequired = u.backwashRequired,
        predictiveRiskScore = u.predictiveRiskScore,
        lifecycleStatusWireName = u.lifecycleStatus.wireName,
        lastVolumeReadingId = u.lastVolumeReadingId,
        lastVolumeCapturedAtIsoUtc = u.lastVolumeCapturedAtIsoUtc,
        technologyTypeWireName = u.technologyType.wireName,
        headTypeWireName = u.headType.wireName,
        autoHeadRecommendedScheduleWireName = u.autoHeadRecommendedSchedule?.wireName,
        autoHeadConfiguredScheduleWireName = u.autoHeadConfiguredSchedule?.wireName,
        autoHeadLastCheckedAtIsoUtc = u.autoHeadLastCheckedAtIsoUtc,
        autoHeadCheckIntervalDays = u.autoHeadCheckIntervalDays,
        backwashCycleCount = u.backwashCycleCount,
        lastBackwashAtIsoUtc = u.lastBackwashAtIsoUtc,
        latestPriScore = u.latestPriScore,
        recoveryStatusWireName = u.recoveryStatus.wireName,
        consecutiveLowRecoveryCycles = u.consecutiveLowRecoveryCycles,
        latestDeltaPBar = u.latestDeltaPBar,
        maxDeltaPBar = u.maxDeltaPBar,
        replacementPartItemCode = u.replacementPartItemCode,
    )

    private fun toDomain(e: FilterMediaLifecycleEntity) = FilterMediaLifecycleState(
        unitId = e.unitId,
        assetId = e.assetId,
        unitName = e.unitName,
        mediaType = e.mediaType,
        cumulativeVolumeM3 = e.cumulativeVolumeM3,
        volumeSinceBackwashM3 = e.volumeSinceBackwashM3,
        ratedCapacityM3 = e.ratedCapacityM3,
        backwashVolumeThresholdM3 = e.backwashVolumeThresholdM3,
        bedVolumeM3 = e.bedVolumeM3,
        nominalFlowRateM3h = e.nominalFlowRateM3h,
        maxTurbidityNtu = e.maxTurbidityNtu,
        latestFlowRateM3h = e.latestFlowRateM3h,
        dailyThroughputM3Day = e.dailyThroughputM3Day,
        flowLossPct = e.flowLossPct,
        bedVolumesTreated = e.bedVolumesTreated,
        solidsLoadingKg = e.solidsLoadingKg,
        adsorptionLoadingKg = e.adsorptionLoadingKg,
        ironLoadingKg = e.ironLoadingKg,
        contaminantRemovedKg = e.contaminantRemovedKg,
        latestTurbidityNtu = e.latestTurbidityNtu,
        rulRemainingM3 = e.rulRemainingM3,
        rulEstimatedDays = e.rulEstimatedDays,
        backwashRequired = e.backwashRequired,
        predictiveRiskScore = e.predictiveRiskScore,
        lifecycleStatus = FilterLifecycleStatus.fromWireName(e.lifecycleStatusWireName),
        lastVolumeReadingId = e.lastVolumeReadingId,
        lastVolumeCapturedAtIsoUtc = e.lastVolumeCapturedAtIsoUtc,
        technologyType = FilterTechnologyType.fromWireName(e.technologyTypeWireName),
        headType = FilterHeadType.fromWireName(e.headTypeWireName),
        autoHeadRecommendedSchedule = AutoHeadSchedule.fromWireName(e.autoHeadRecommendedScheduleWireName),
        autoHeadConfiguredSchedule = AutoHeadSchedule.fromWireName(e.autoHeadConfiguredScheduleWireName),
        autoHeadLastCheckedAtIsoUtc = e.autoHeadLastCheckedAtIsoUtc,
        autoHeadCheckIntervalDays = e.autoHeadCheckIntervalDays,
        backwashCycleCount = e.backwashCycleCount,
        lastBackwashAtIsoUtc = e.lastBackwashAtIsoUtc,
        latestPriScore = e.latestPriScore,
        recoveryStatus = RecoveryStatus.fromWireName(e.recoveryStatusWireName),
        consecutiveLowRecoveryCycles = e.consecutiveLowRecoveryCycles,
        latestDeltaPBar = e.latestDeltaPBar,
        maxDeltaPBar = e.maxDeltaPBar,
        replacementPartItemCode = e.replacementPartItemCode,
    )

    private fun toEntity(r: VolumeCaptureReading) = VolumeCaptureReadingEntity(
        readingId = r.readingId,
        idempotencyKey = r.idempotencyKey,
        assetId = r.assetId,
        filterUnitId = r.filterUnitId,
        meterTypeWireName = r.meterType.wireName,
        meterSerialOrLabel = r.meterSerialOrLabel,
        photoUri = r.photoUri,
        photoRemoteUrl = r.photoRemoteUrl,
        photoSha256 = r.photoSha256,
        ocrSuggestedVolumeM3 = r.ocrSuggestedVolumeM3,
        ocrConfidence = r.ocrConfidence,
        confirmedVolumeM3 = r.confirmedVolumeM3,
        capturedAtDeviceIsoUtc = r.capturedAtDeviceIsoUtc,
        monotonicElapsedMs = r.monotonicElapsedMs,
        serverReceivedAtIsoUtc = r.serverReceivedAtIsoUtc,
        previousReadingId = r.previousReadingId,
        previousVolumeM3 = r.previousVolumeM3,
        deltaVolumeM3 = r.deltaVolumeM3,
        elapsedHoursSincePrev = r.elapsedHoursSincePrev,
        derivedFlowRateM3h = r.derivedFlowRateM3h,
        isMeterRolloverOrReset = r.isMeterRolloverOrReset,
        verificationFlagWireName = r.verificationFlag.wireName,
        anomalyFlagsCsv = r.anomalyFlags.joinToString(","),
        turbidityNtu = r.turbidityNtu,
        influentTssMgL = r.influentTssMgL,
        influentTocMgL = r.influentTocMgL,
        influentIronMgL = r.influentIronMgL,
        influentTdsPpm = r.influentTdsPpm,
        effluentTdsPpm = r.effluentTdsPpm,
        deviceId = r.deviceId,
        isSynced = r.isSynced,
    )

    private fun toDomain(e: VolumeCaptureReadingEntity) = VolumeCaptureReading(
        readingId = e.readingId,
        idempotencyKey = e.idempotencyKey,
        assetId = e.assetId,
        filterUnitId = e.filterUnitId,
        meterType = MeterType.fromWireName(e.meterTypeWireName),
        meterSerialOrLabel = e.meterSerialOrLabel,
        photoUri = e.photoUri,
        photoRemoteUrl = e.photoRemoteUrl,
        photoSha256 = e.photoSha256,
        ocrSuggestedVolumeM3 = e.ocrSuggestedVolumeM3,
        ocrConfidence = e.ocrConfidence,
        confirmedVolumeM3 = e.confirmedVolumeM3,
        capturedAtDeviceIsoUtc = e.capturedAtDeviceIsoUtc,
        monotonicElapsedMs = e.monotonicElapsedMs,
        serverReceivedAtIsoUtc = e.serverReceivedAtIsoUtc,
        previousReadingId = e.previousReadingId,
        previousVolumeM3 = e.previousVolumeM3,
        deltaVolumeM3 = e.deltaVolumeM3,
        elapsedHoursSincePrev = e.elapsedHoursSincePrev,
        derivedFlowRateM3h = e.derivedFlowRateM3h,
        isMeterRolloverOrReset = e.isMeterRolloverOrReset,
        verificationFlag = VolumeVerificationFlag.fromWireName(e.verificationFlagWireName),
        anomalyFlags = e.anomalyFlagsCsv.split(",").filter { it.isNotBlank() },
        turbidityNtu = e.turbidityNtu,
        influentTssMgL = e.influentTssMgL,
        influentTocMgL = e.influentTocMgL,
        influentIronMgL = e.influentIronMgL,
        influentTdsPpm = e.influentTdsPpm,
        effluentTdsPpm = e.effluentTdsPpm,
        deviceId = e.deviceId,
        isSynced = e.isSynced,
    )
}

/**
 * Offline-first repository managing camera volume captures, filter lifecycle updates,
 * and WorkManager-scheduled photo + reading sync.
 */
class VolumeLifecycleRepository(
    val store: VolumeLifecycleStore,
    private val transport: VolumeCaptureApiTransport? = null,
    private val scheduler: VolumeSyncScheduler = NoOpVolumeSyncScheduler,
    private val baseUrl: String = VolumeCaptureSyncWorker.DEFAULT_BASE_URL,
    seedDemoDataIfEmpty: Boolean = true,
) {
    init {
        val legacyCarbon = store.getFilterUnit("FU-CARB-02")
        if (legacyCarbon != null && legacyCarbon.lastVolumeReadingId == "vol-seed-001") {
            store.deleteFilterUnit("FU-CARB-02")
        }
        if (seedDemoDataIfEmpty) {
            if (store.listFilterUnits("RO-PLANT-01").isEmpty()) {
                SeedVolumeLifecycleData.seedDefaults(store)
            }
        } else {
            val legacySediment = store.getFilterUnit("FU-SED-01")
            if (legacySediment != null && legacySediment.lastVolumeReadingId == "vol-seed-001") {
                store.deleteFilterUnit("FU-SED-01")
            }
        }
    }

    fun syncFromBackend(
        assetId: String,
        accessToken: String? = null,
        deviceId: String? = null,
    ): RemoteVolumeLifecycleResult {
        val api = transport ?: return RemoteVolumeLifecycleResult(
            success = false,
            errorMessage = "Offline mode: no API transport configured",
        )
        val result = api.fetchAssetLifecycle(assetId = assetId, accessToken = accessToken, deviceId = deviceId)
        if (result.success) {
            if (result.filterUnits.isNotEmpty()) {
                store.saveFilterUnits(result.filterUnits)
            }
            result.recentReadings.forEach { store.saveReading(it) }
        }
        return result
    }

    fun listFilterUnits(assetId: String): List<FilterMediaLifecycleState> = store.listFilterUnits(assetId)

    fun listReadings(assetId: String, filterUnitId: String? = null): List<VolumeCaptureReading> =
        store.listReadings(assetId, filterUnitId)

    fun getLatestVerifiedReading(assetId: String, filterUnitId: String? = null): VolumeCaptureReading? =
        store.getLatestVerifiedReading(assetId, filterUnitId)

    fun pendingSyncCount(): Int = store.pendingSyncCount()

    fun recordAndQueueCapture(
        reading: VolumeCaptureReading,
        accessToken: String? = null,
        deviceId: String? = null,
    ): List<FilterLifecycleUpdateResult> {
        val previousHistory = store.listReadings(reading.assetId, reading.filterUnitId)
        store.saveReading(reading)

        val targetUnits = if (reading.filterUnitId != null) {
            listOfNotNull(store.getFilterUnit(reading.filterUnitId))
        } else {
            store.listFilterUnits(reading.assetId)
        }

        val results = targetUnits.map { unit ->
            val res = FilterLifecycleEngine.applyReadingToFilterUnit(
                unit = unit,
                reading = reading,
                previousVerifiedHistory = previousHistory,
            )
            store.saveFilterUnit(res.updatedUnit)
            res
        }

        val payloadJson = FilterLifecycleEngine.toBackendPayloadJson(reading, isOfflineQueued = true).toString()
        store.enqueuePendingSync(
            PendingVolumeSyncEntity(
                idempotencyKey = reading.idempotencyKey,
                readingId = reading.readingId,
                assetId = reading.assetId,
                photoUri = reading.photoUri,
                payloadJson = payloadJson,
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        scheduler.scheduleSync(baseUrl = baseUrl, accessToken = accessToken, deviceId = deviceId)
        return results
    }

    fun flushPendingSync(
        accessToken: String? = null,
        deviceId: String? = null,
    ): VolumeSyncOutcome {
        val api = transport ?: return VolumeSyncOutcome(
            syncedCount = 0,
            failedCount = store.pendingSyncCount(),
            lastError = "Offline mode: no API transport configured",
        )
        var synced = 0
        var failed = 0
        var lastErr: String? = null
        for (item in store.getPendingSyncItems()) {
            val resp = api.uploadReadingAndPhoto(
                assetId = item.assetId,
                payloadJson = item.payloadJson,
                photoUri = item.photoUri,
                idempotencyKey = item.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (resp.success) {
                store.deletePendingSync(item.idempotencyKey)
                store.markReadingSynced(item.readingId, resp.serverReceivedAtIsoUtc, resp.uploadedPhotoUrl)
                synced++
            } else {
                val err = resp.errorMessage ?: "Upload failed"
                store.recordSyncFailure(item.idempotencyKey, err)
                lastErr = err
                failed++
            }
        }
        return VolumeSyncOutcome(syncedCount = synced, failedCount = failed, lastError = lastErr)
    }
}

object SeedVolumeLifecycleData {
    fun seedDefaults(store: VolumeLifecycleStore) {
        val units = listOf(
            FilterMediaLifecycleState(
                unitId = "FU-SED-01",
                assetId = "RO-PLANT-01",
                unitName = "5-Micron Sediment Pre-Filter",
                mediaType = "PP Cartridge",
                cumulativeVolumeM3 = 312.5,
                volumeSinceBackwashM3 = 98.0,
                ratedCapacityM3 = 450.0,
                backwashVolumeThresholdM3 = 120.0,
                bedVolumeM3 = 0.15,
                nominalFlowRateM3h = 2.0,
                maxTurbidityNtu = 1.0,
                latestFlowRateM3h = 1.82,
                dailyThroughputM3Day = 21.8,
                flowLossPct = 9.0,
                bedVolumesTreated = 2083.33,
                rulRemainingM3 = 137.5,
                rulEstimatedDays = 6.31,
                backwashRequired = false,
                predictiveRiskScore = 44.5,
                lifecycleStatus = FilterLifecycleStatus.HEALTHY,
                lastVolumeReadingId = "vol-seed-001",
                lastVolumeCapturedAtIsoUtc = "2026-12-08T08:00:00.000Z",
                technologyType = FilterTechnologyType.SEDIMENT_CARTRIDGE,
                headType = FilterHeadType.MANUAL,
                latestDeltaPBar = 1.35,
                maxDeltaPBar = 1.5,
                replacementPartItemCode = "PART-SED-5M",
            ),
        )
        store.saveFilterUnits(units)
        store.saveReading(
            VolumeCaptureReading(
                readingId = "vol-seed-001",
                idempotencyKey = "seed-vol-001",
                assetId = "RO-PLANT-01",
                filterUnitId = "FU-SED-01",
                meterType = MeterType.MECHANICAL_REGISTER_M3,
                meterSerialOrLabel = "MTR-RO-01-MAIN",
                photoUri = "content://purveyor/meters/seed_baseline.jpg",
                photoSha256 = "seed-sha256-baseline",
                confirmedVolumeM3 = 1245.5000,
                capturedAtDeviceIsoUtc = "2026-12-08T08:00:00.000Z",
                monotonicElapsedMs = 1_000L,
                verificationFlag = VolumeVerificationFlag.VERIFIED,
                isSynced = true,
            ),
        )
    }
}
