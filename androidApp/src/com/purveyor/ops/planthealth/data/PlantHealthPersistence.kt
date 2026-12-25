package com.purveyor.ops.planthealth.data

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
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.operator.OperatorChecklistEntry
import com.purveyor.ops.operator.OperatorChecklistType
import com.purveyor.ops.operator.SyncedOperatorChecklistItem
import com.purveyor.ops.persistence.RoomIoBridge
import com.purveyor.ops.planthealth.domain.MajorServiceRecord
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.MajorServiceType
import com.purveyor.ops.planthealth.domain.PlantConsumableStockState
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.PmFrequency
import com.purveyor.ops.planthealth.domain.PmResponsibleRole
import com.purveyor.ops.planthealth.domain.PmTaskRecord
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.RoCalendarDate
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.planthealth.domain.RoPlantConfig
import com.purveyor.ops.planthealth.domain.RoPlantDemoSeed
import com.purveyor.ops.planthealth.domain.RoPlantHealthEngine
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.domain.ShiftReadingInput
import com.purveyor.ops.planthealth.domain.ShiftReadingRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

@Entity(tableName = "plant_consumable_state")
data class PlantConsumableStateEntity(
    @PrimaryKey val assetId: String,
    val siteName: String,
    val ratedCapacityLph: Double,
    val latestProductLph: Double,
    val cartridgeDeltaPBar: Double,
    val multimediaDeltaPBar: Double,
    val membraneRejectionPct: Double,
    val normalizedFlowDeclinePct: Double,
    val carbonRemainingDays: Int,
    val chlorineMgL: Double?,
    val resinRemainingDays: Int,
    val hardnessMgL: Double,
    val antiscalantLiters: Double,
    val antiscalantTankCapacityLiters: Double,
    val antiscalantDailyUsageLiters: Double,
    val regenerationSaltKg: Double,
    val regenerationSaltCapacityKg: Double,
    val regenerationSaltDailyUsageKg: Double,
    val uvLampHoursUsed: Double,
    val uvLampRatedHours: Double,
    val isSimulatedBaseline: Boolean,
    val updatedAtIsoUtc: String,
)

@Entity(
    tableName = "ro_shift_readings",
    indices = [Index(value = ["assetId", "dateIso", "shiftWireName"])],
)
data class ShiftReadingEntity(
    @PrimaryKey val readingId: String,
    val assetId: String,
    val dateIso: String,
    val shiftWireName: String,
    val filterInletBar: Double,
    val filterOutletBar: Double,
    val roInletBar: Double,
    val roRejectBar: Double,
    val productLph: Double,
    val rejectLph: Double,
    val feedConductivityUsCm: Double,
    val productConductivityUsCm: Double,
    val tempC: Double,
    val chemicalPct: Double,
    val hardnessMgL: Double,
    val chlorineMgL: Double?,
    val leaksDetected: Boolean,
    val operatorName: String,
    val filterDeltaPBar: Double,
    val roDeltaPBar: Double,
    val recoveryPct: Double,
    val rejectionPct: Double,
    val normalizedFlowDeclinePct: Double,
    val validationWarningsJoined: String,
    val recordedAtIsoUtc: String,
)

@Entity(
    tableName = "ro_pm_tasks",
    indices = [Index(value = ["assetId", "code"])],
)
data class PmTaskEntity(
    @PrimaryKey val taskKey: String,
    val assetId: String,
    val code: String,
    val activity: String,
    val frequencyWireName: String,
    val intervalDays: Int?,
    val responsibleWireName: String,
    val lastCompletedDateIso: String?,
    val nextDueDateIso: String?,
    val observation: String,
    val actionBasis: String,
    val conditionReviewRequired: Boolean,
)

@Entity(
    tableName = "ro_major_service_history",
    indices = [Index(value = ["assetId", "dateIso"])],
)
data class MajorServiceHistoryEntity(
    @PrimaryKey val serviceId: String,
    val assetId: String,
    val dateIso: String,
    val serviceTypeWireName: String,
    val statusWireName: String,
    val triggerReason: String,
    val beforeMetric: String,
    val afterMetric: String,
    val partsMaterials: String,
    val technicianName: String,
    val verificationNotes: String,
)

@Dao
interface PlantHealthDao {
    @Query("SELECT * FROM plant_consumable_state")
    fun listAllStockStates(): List<PlantConsumableStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertStockState(entity: PlantConsumableStateEntity)

    @Query("SELECT * FROM ro_shift_readings ORDER BY dateIso DESC, recordedAtIsoUtc DESC")
    fun listAllShiftReadings(): List<ShiftReadingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertShiftReading(entity: ShiftReadingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertShiftReadings(entities: List<ShiftReadingEntity>)

    @Query("SELECT * FROM ro_pm_tasks ORDER BY code ASC")
    fun listAllPmTasks(): List<PmTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPmTask(entity: PmTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPmTasks(entities: List<PmTaskEntity>)

    @Query("SELECT * FROM ro_major_service_history ORDER BY dateIso DESC")
    fun listAllServiceHistory(): List<MajorServiceHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertServiceRecord(entity: MajorServiceHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertServiceRecords(entities: List<MajorServiceHistoryEntity>)
}

@Entity(
    tableName = "ro_pending_plant_health_mutations",
    indices = [Index(value = ["assetId", "createdAtEpochMs"])],
)
data class PendingPlantHealthMutationEntity(
    @PrimaryKey val idempotencyKey: String,
    val assetId: String,
    val endpointPath: String,
    val payloadJson: String,
    val createdAtEpochMs: Long,
    val attemptCount: Int = 0,
    val lastError: String? = null,
)

@Dao
interface PendingPlantHealthMutationDao {
    @Query("SELECT * FROM ro_pending_plant_health_mutations ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingPlantHealthMutationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun enqueue(entity: PendingPlantHealthMutationEntity)

    @Query("DELETE FROM ro_pending_plant_health_mutations WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query("UPDATE ro_pending_plant_health_mutations SET attemptCount = attemptCount + 1, lastError = :error WHERE idempotencyKey = :key")
    fun recordFailure(key: String, error: String)

    @Query("SELECT COUNT(*) FROM ro_pending_plant_health_mutations WHERE assetId = :assetId")
    fun countPendingForAsset(assetId: String): Int
}

@Database(
    entities = [
        PlantConsumableStateEntity::class,
        ShiftReadingEntity::class,
        PmTaskEntity::class,
        MajorServiceHistoryEntity::class,
        PendingPlantHealthMutationEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class PurveyorPlantHealthDatabase : RoomDatabase() {
    abstract fun plantHealthDao(): PlantHealthDao
    abstract fun pendingPlantHealthMutationDao(): PendingPlantHealthMutationDao

    companion object {
        @Volatile
        private var instance: PurveyorPlantHealthDatabase? = null

        fun getInstance(context: Context): PurveyorPlantHealthDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorPlantHealthDatabase::class.java,
                    "purveyor_plant_health.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

interface PlantHealthStore {
    fun getStockState(assetId: String): PlantConsumableStockState?
    fun saveStockState(state: PlantConsumableStockState)
    fun listShiftReadings(assetId: String): List<ShiftReadingRecord>
    fun saveShiftReading(record: ShiftReadingRecord)
    fun saveShiftReadings(records: List<ShiftReadingRecord>)
    fun listPmTasks(assetId: String): List<PmTaskRecord>
    fun savePmTask(task: PmTaskRecord)
    fun savePmTasks(tasks: List<PmTaskRecord>)
    fun listServiceHistory(assetId: String): List<MajorServiceRecord>
    fun saveServiceRecord(record: MajorServiceRecord)
    fun saveServiceRecords(records: List<MajorServiceRecord>)
    fun enqueuePendingMutation(mutation: PendingPlantHealthMutationEntity)
    fun listPendingMutations(assetId: String? = null): List<PendingPlantHealthMutationEntity>
    fun deletePendingMutation(idempotencyKey: String)
    fun pendingMutationCount(assetId: String): Int
}

class InMemoryPlantHealthStore : PlantHealthStore {
    private val stockStates = LinkedHashMap<String, PlantConsumableStockState>()
    private val shiftReadings = LinkedHashMap<String, ShiftReadingRecord>()
    private val pmTasks = LinkedHashMap<String, PmTaskRecord>()
    private val serviceHistory = LinkedHashMap<String, MajorServiceRecord>()
    private val pendingMutations = LinkedHashMap<String, PendingPlantHealthMutationEntity>()

    override fun getStockState(assetId: String): PlantConsumableStockState? = stockStates[assetId]

    override fun saveStockState(state: PlantConsumableStockState) {
        stockStates[state.assetId] = state
    }

    override fun listShiftReadings(assetId: String): List<ShiftReadingRecord> =
        shiftReadings.values
            .filter { it.assetId == assetId }
            .sortedWith(
                compareByDescending<ShiftReadingRecord> { it.dateIso }
                    .thenByDescending { it.shift.ordinal }
                    .thenByDescending { it.recordedAtIsoUtc },
            )

    override fun saveShiftReading(record: ShiftReadingRecord) {
        shiftReadings[record.readingId] = record
    }

    override fun saveShiftReadings(records: List<ShiftReadingRecord>) {
        records.forEach { shiftReadings[it.readingId] = it }
    }

    override fun listPmTasks(assetId: String): List<PmTaskRecord> =
        pmTasks.values
            .filter { it.assetId == assetId }
            .sortedBy { it.code }

    override fun savePmTask(task: PmTaskRecord) {
        pmTasks[task.taskKey] = task
    }

    override fun savePmTasks(tasks: List<PmTaskRecord>) {
        tasks.forEach { pmTasks[it.taskKey] = it }
    }

    override fun listServiceHistory(assetId: String): List<MajorServiceRecord> =
        serviceHistory.values
            .filter { it.assetId == assetId }
            .sortedWith(
                compareBy<MajorServiceRecord> { if (it.status == MajorServiceStatus.ASSESSMENT_PENDING) 0 else 1 }
                    .thenByDescending { it.dateIso },
            )

    override fun saveServiceRecord(record: MajorServiceRecord) {
        serviceHistory[record.serviceId] = record
    }

    override fun saveServiceRecords(records: List<MajorServiceRecord>) {
        records.forEach { serviceHistory[it.serviceId] = it }
    }

    override fun enqueuePendingMutation(mutation: PendingPlantHealthMutationEntity) {
        pendingMutations[mutation.idempotencyKey] = mutation
    }

    override fun listPendingMutations(assetId: String?): List<PendingPlantHealthMutationEntity> =
        pendingMutations.values
            .filter { assetId == null || it.assetId == assetId }
            .sortedBy { it.createdAtEpochMs }

    override fun deletePendingMutation(idempotencyKey: String) {
        pendingMutations.remove(idempotencyKey)
    }

    override fun pendingMutationCount(assetId: String): Int =
        pendingMutations.values.count { it.assetId == assetId }
}

class RoomPlantHealthStore(
    private val db: PurveyorPlantHealthDatabase,
) : PlantHealthStore {

    private val lock = Any()
    private var cache = InMemoryPlantHealthStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val dao = db.plantHealthDao()
        val loadedStocks = dao.listAllStockStates().map(::toDomain)
        val loadedShifts = dao.listAllShiftReadings().map(::toDomain)
        val loadedPm = dao.listAllPmTasks().map(::toDomain)
        val loadedSvc = dao.listAllServiceHistory().map(::toDomain)
        val loadedPending = db.pendingPlantHealthMutationDao().getPending()
        synchronized(lock) {
            val fresh = InMemoryPlantHealthStore()
            loadedStocks.forEach { fresh.saveStockState(it) }
            fresh.saveShiftReadings(loadedShifts)
            fresh.savePmTasks(loadedPm)
            fresh.saveServiceRecords(loadedSvc)
            loadedPending.forEach { fresh.enqueuePendingMutation(it) }
            cache = fresh
        }
    }

    suspend fun reloadPendingCountOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedPending = db.pendingPlantHealthMutationDao().getPending()
        synchronized(lock) {
            val existingKeys = cache.listPendingMutations().map { it.idempotencyKey }.toSet()
            val liveKeys = loadedPending.map { it.idempotencyKey }.toSet()
            (existingKeys - liveKeys).forEach { cache.deletePendingMutation(it) }
            loadedPending.forEach { cache.enqueuePendingMutation(it) }
        }
    }

    override fun getStockState(assetId: String): PlantConsumableStockState? =
        synchronized(lock) { cache.getStockState(assetId) }

    override fun saveStockState(state: PlantConsumableStockState) {
        synchronized(lock) { cache.saveStockState(state) }
        val entity = toEntity(state)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertStockState(entity) }
    }

    override fun listShiftReadings(assetId: String): List<ShiftReadingRecord> =
        synchronized(lock) { cache.listShiftReadings(assetId) }

    override fun saveShiftReading(record: ShiftReadingRecord) {
        synchronized(lock) { cache.saveShiftReading(record) }
        val entity = toEntity(record)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertShiftReading(entity) }
    }

    override fun saveShiftReadings(records: List<ShiftReadingRecord>) {
        synchronized(lock) { cache.saveShiftReadings(records) }
        val entities = records.map(::toEntity)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertShiftReadings(entities) }
    }

    override fun listPmTasks(assetId: String): List<PmTaskRecord> =
        synchronized(lock) { cache.listPmTasks(assetId) }

    override fun savePmTask(task: PmTaskRecord) {
        synchronized(lock) { cache.savePmTask(task) }
        val entity = toEntity(task)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertPmTask(entity) }
    }

    override fun savePmTasks(tasks: List<PmTaskRecord>) {
        synchronized(lock) { cache.savePmTasks(tasks) }
        val entities = tasks.map(::toEntity)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertPmTasks(entities) }
    }

    override fun listServiceHistory(assetId: String): List<MajorServiceRecord> =
        synchronized(lock) { cache.listServiceHistory(assetId) }

    override fun saveServiceRecord(record: MajorServiceRecord) {
        synchronized(lock) { cache.saveServiceRecord(record) }
        val entity = toEntity(record)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertServiceRecord(entity) }
    }

    override fun saveServiceRecords(records: List<MajorServiceRecord>) {
        synchronized(lock) { cache.saveServiceRecords(records) }
        val entities = records.map(::toEntity)
        RoomIoBridge.enqueueWrite { db.plantHealthDao().upsertServiceRecords(entities) }
    }

    override fun enqueuePendingMutation(mutation: PendingPlantHealthMutationEntity) {
        synchronized(lock) { cache.enqueuePendingMutation(mutation) }
        RoomIoBridge.enqueueWrite { db.pendingPlantHealthMutationDao().enqueue(mutation) }
    }

    override fun listPendingMutations(assetId: String?): List<PendingPlantHealthMutationEntity> =
        synchronized(lock) { cache.listPendingMutations(assetId) }

    override fun deletePendingMutation(idempotencyKey: String) {
        synchronized(lock) { cache.deletePendingMutation(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.pendingPlantHealthMutationDao().deleteByKey(idempotencyKey) }
    }

    override fun pendingMutationCount(assetId: String): Int =
        synchronized(lock) { cache.pendingMutationCount(assetId) }

    companion object {
        private const val WARNING_DELIMITER = "||"

        private fun toEntity(d: PlantConsumableStockState) = PlantConsumableStateEntity(
            assetId = d.assetId,
            siteName = d.siteName,
            ratedCapacityLph = d.ratedCapacityLph,
            latestProductLph = d.latestProductLph,
            cartridgeDeltaPBar = d.cartridgeDeltaPBar,
            multimediaDeltaPBar = d.multimediaDeltaPBar,
            membraneRejectionPct = d.membraneRejectionPct,
            normalizedFlowDeclinePct = d.normalizedFlowDeclinePct,
            carbonRemainingDays = d.carbonRemainingDays,
            chlorineMgL = d.chlorineMgL,
            resinRemainingDays = d.resinRemainingDays,
            hardnessMgL = d.hardnessMgL,
            antiscalantLiters = d.antiscalantLiters,
            antiscalantTankCapacityLiters = d.antiscalantTankCapacityLiters,
            antiscalantDailyUsageLiters = d.antiscalantDailyUsageLiters,
            regenerationSaltKg = d.regenerationSaltKg,
            regenerationSaltCapacityKg = d.regenerationSaltCapacityKg,
            regenerationSaltDailyUsageKg = d.regenerationSaltDailyUsageKg,
            uvLampHoursUsed = d.uvLampHoursUsed,
            uvLampRatedHours = d.uvLampRatedHours,
            isSimulatedBaseline = d.isSimulatedBaseline,
            updatedAtIsoUtc = d.updatedAtIsoUtc,
        )

        private fun toDomain(e: PlantConsumableStateEntity) = PlantConsumableStockState(
            assetId = e.assetId,
            siteName = e.siteName,
            ratedCapacityLph = e.ratedCapacityLph,
            latestProductLph = e.latestProductLph,
            cartridgeDeltaPBar = e.cartridgeDeltaPBar,
            multimediaDeltaPBar = e.multimediaDeltaPBar,
            membraneRejectionPct = e.membraneRejectionPct,
            normalizedFlowDeclinePct = e.normalizedFlowDeclinePct,
            carbonRemainingDays = e.carbonRemainingDays,
            chlorineMgL = e.chlorineMgL,
            resinRemainingDays = e.resinRemainingDays,
            hardnessMgL = e.hardnessMgL,
            antiscalantLiters = e.antiscalantLiters,
            antiscalantTankCapacityLiters = e.antiscalantTankCapacityLiters,
            antiscalantDailyUsageLiters = e.antiscalantDailyUsageLiters,
            regenerationSaltKg = e.regenerationSaltKg,
            regenerationSaltCapacityKg = e.regenerationSaltCapacityKg,
            regenerationSaltDailyUsageKg = e.regenerationSaltDailyUsageKg,
            uvLampHoursUsed = e.uvLampHoursUsed,
            uvLampRatedHours = e.uvLampRatedHours,
            isSimulatedBaseline = e.isSimulatedBaseline,
            updatedAtIsoUtc = e.updatedAtIsoUtc,
        )

        private fun toEntity(d: ShiftReadingRecord) = ShiftReadingEntity(
            readingId = d.readingId,
            assetId = d.assetId,
            dateIso = d.dateIso,
            shiftWireName = d.shift.label,
            filterInletBar = d.filterInletBar,
            filterOutletBar = d.filterOutletBar,
            roInletBar = d.roInletBar,
            roRejectBar = d.roRejectBar,
            productLph = d.productLph,
            rejectLph = d.rejectLph,
            feedConductivityUsCm = d.feedConductivityUsCm,
            productConductivityUsCm = d.productConductivityUsCm,
            tempC = d.tempC,
            chemicalPct = d.chemicalPct,
            hardnessMgL = d.hardnessMgL,
            chlorineMgL = d.chlorineMgL,
            leaksDetected = d.leaksDetected,
            operatorName = d.operatorName,
            filterDeltaPBar = d.filterDeltaPBar,
            roDeltaPBar = d.roDeltaPBar,
            recoveryPct = d.recoveryPct,
            rejectionPct = d.rejectionPct,
            normalizedFlowDeclinePct = d.normalizedFlowDeclinePct,
            validationWarningsJoined = d.validationWarnings.joinToString(WARNING_DELIMITER),
            recordedAtIsoUtc = d.recordedAtIsoUtc,
        )

        private fun toDomain(e: ShiftReadingEntity) = ShiftReadingRecord(
            readingId = e.readingId,
            assetId = e.assetId,
            dateIso = e.dateIso,
            shift = ShiftCode.fromWireName(e.shiftWireName),
            filterInletBar = e.filterInletBar,
            filterOutletBar = e.filterOutletBar,
            roInletBar = e.roInletBar,
            roRejectBar = e.roRejectBar,
            productLph = e.productLph,
            rejectLph = e.rejectLph,
            feedConductivityUsCm = e.feedConductivityUsCm,
            productConductivityUsCm = e.productConductivityUsCm,
            tempC = e.tempC,
            chemicalPct = e.chemicalPct,
            hardnessMgL = e.hardnessMgL,
            chlorineMgL = e.chlorineMgL,
            leaksDetected = e.leaksDetected,
            operatorName = e.operatorName,
            filterDeltaPBar = e.filterDeltaPBar,
            roDeltaPBar = e.roDeltaPBar,
            recoveryPct = e.recoveryPct,
            rejectionPct = e.rejectionPct,
            normalizedFlowDeclinePct = e.normalizedFlowDeclinePct,
            validationWarnings = e.validationWarningsJoined
                .split(WARNING_DELIMITER)
                .filter { it.isNotBlank() },
            recordedAtIsoUtc = e.recordedAtIsoUtc,
        )

        private fun toEntity(d: PmTaskRecord) = PmTaskEntity(
            taskKey = d.taskKey,
            assetId = d.assetId,
            code = d.code,
            activity = d.activity,
            frequencyWireName = d.frequency.wireName,
            intervalDays = d.intervalDays,
            responsibleWireName = d.responsible.wireName,
            lastCompletedDateIso = d.lastCompletedDateIso,
            nextDueDateIso = d.nextDueDateIso,
            observation = d.observation,
            actionBasis = d.actionBasis,
            conditionReviewRequired = d.conditionReviewRequired,
        )

        private fun toDomain(e: PmTaskEntity) = PmTaskRecord(
            taskKey = e.taskKey,
            assetId = e.assetId,
            code = e.code,
            activity = e.activity,
            frequency = PmFrequency.fromWireName(e.frequencyWireName),
            intervalDays = e.intervalDays,
            responsible = PmResponsibleRole.fromWireName(e.responsibleWireName),
            lastCompletedDateIso = e.lastCompletedDateIso,
            nextDueDateIso = e.nextDueDateIso,
            observation = e.observation,
            actionBasis = e.actionBasis,
            conditionReviewRequired = e.conditionReviewRequired,
            status = PmTaskStatus.SCHEDULED,
        )

        private fun toEntity(d: MajorServiceRecord) = MajorServiceHistoryEntity(
            serviceId = d.serviceId,
            assetId = d.assetId,
            dateIso = d.dateIso,
            serviceTypeWireName = d.serviceType.wireName,
            statusWireName = d.status.wireName,
            triggerReason = d.triggerReason,
            beforeMetric = d.beforeMetric,
            afterMetric = d.afterMetric,
            partsMaterials = d.partsMaterials,
            technicianName = d.technicianName,
            verificationNotes = d.verificationNotes,
        )

        private fun toDomain(e: MajorServiceHistoryEntity) = MajorServiceRecord(
            serviceId = e.serviceId,
            assetId = e.assetId,
            dateIso = e.dateIso,
            serviceType = MajorServiceType.fromWireName(e.serviceTypeWireName),
            status = MajorServiceStatus.fromWireName(e.statusWireName),
            triggerReason = e.triggerReason,
            beforeMetric = e.beforeMetric,
            afterMetric = e.afterMetric,
            partsMaterials = e.partsMaterials,
            technicianName = e.technicianName,
            verificationNotes = e.verificationNotes,
        )
    }
}

/**
 * Coordinates offline-first persistence, 1000 LPH RO baseline initialization,
 * shift log ingestion, PM task completion, consumable stock refills, and major service history.
 */
class PlantHealthRepository(
    private val store: PlantHealthStore,
    private val syncScheduler: PlantHealthSyncScheduler = NoOpPlantHealthSyncScheduler,
    private val apiTransport: PlantHealthApiTransport? = null,
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    private val deviceId: String? = null,
) {
    fun pendingSyncCount(assetId: String): Int =
        store.pendingMutationCount(assetId.trim().ifBlank { "RO-1000-001" })

    fun triggerBackgroundSync() {
        syncScheduler.scheduleSync(baseUrl = baseUrl, deviceId = deviceId)
    }

    suspend fun reloadPendingSyncStateOnIo() {
        val roomStore = store as? RoomPlantHealthStore ?: return
        roomStore.reloadPendingCountOnIo()
    }

    /**
     * Pulls the authoritative Plant Health snapshot from FastAPI and hydrates local Room storage.
     * Skips overwriting local state if there are unsynced local mutations waiting to upload first.
     */
    suspend fun refreshFromServer(
        assetId: String,
        accessToken: String?,
        reviewDateIso: String = RoCalendarDate.todayUtcIso(),
    ): Pair<Boolean, PlantHealthDashboardSnapshot> = withContext(Dispatchers.IO) {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        val transport = apiTransport
        if (transport == null || accessToken.isNullOrBlank()) {
            return@withContext false to getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
        }
        // Flush any queued mutations synchronously first so server reflects latest field entries
        val queued = store.listPendingMutations(cleanId)
        for (item in queued) {
            val res = transport.pushMutation(
                endpointPath = item.endpointPath,
                payloadJson = item.payloadJson,
                idempotencyKey = item.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (res.success) {
                store.deletePendingMutation(item.idempotencyKey)
            }
        }
        val remote = transport.fetchPlantHealth(
            assetId = cleanId,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        if (remote != null && store.pendingMutationCount(cleanId) == 0) {
            store.saveStockState(remote.stockState)
            if (remote.pmTasks.isNotEmpty()) store.savePmTasks(remote.pmTasks)
            if (remote.shiftReadings.isNotEmpty()) store.saveShiftReadings(remote.shiftReadings)
            if (remote.serviceHistory.isNotEmpty()) store.saveServiceRecords(remote.serviceHistory)
            return@withContext true to getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso, isOnline = true)
        }
        false to getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso, isOnline = remote != null)
    }

    private fun enqueueAndScheduleSync(
        assetId: String,
        endpointPath: String,
        payload: JSONObject,
        idempotencyKey: String = "ph-${UUID.randomUUID()}",
    ) {
        payload.put("idempotency_key", idempotencyKey)
        store.enqueuePendingMutation(
            PendingPlantHealthMutationEntity(
                idempotencyKey = idempotencyKey,
                assetId = assetId,
                endpointPath = endpointPath,
                payloadJson = payload.toString(),
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        syncScheduler.scheduleSync(baseUrl = baseUrl, deviceId = deviceId)
    }

    private fun encodedAsset(assetId: String): String = URLEncoder.encode(assetId, "UTF-8")
    fun ensureAssetInitialized(
        assetId: String,
        siteName: String? = null,
        reviewDateIso: String = RoCalendarDate.todayUtcIso(),
    ) {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        val resolvedSite = siteName?.takeIf { it.isNotBlank() } ?: "Demo plant"
        if (store.getStockState(cleanId) == null) {
            store.saveStockState(RoPlantDemoSeed.defaultStockState(cleanId, resolvedSite))
        }
        if (store.listPmTasks(cleanId).isEmpty()) {
            store.savePmTasks(RoPlantDemoSeed.defaultPmTasks(cleanId, reviewDateIso))
        }
        if (store.listShiftReadings(cleanId).isEmpty()) {
            store.saveShiftReadings(RoPlantDemoSeed.defaultShiftReadings(cleanId, reviewDateIso))
        }
        if (store.listServiceHistory(cleanId).isEmpty()) {
            store.saveServiceRecords(RoPlantDemoSeed.defaultServiceHistory(cleanId, reviewDateIso))
        }
    }

    fun getDashboardSnapshot(
        assetId: String,
        reviewDateIso: String = RoCalendarDate.todayUtcIso(),
        siteName: String? = null,
        isOnline: Boolean = true,
    ): PlantHealthDashboardSnapshot {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, siteName, reviewDateIso)
        val stock = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId, siteName ?: "Demo plant")
        val pmTasks = store.listPmTasks(cleanId)
        val shiftReadings = store.listShiftReadings(cleanId)
        val serviceHistory = store.listServiceHistory(cleanId)
        return RoPlantHealthEngine.buildDashboardSnapshot(
            assetId = cleanId,
            reviewDateIso = reviewDateIso,
            stock = stock,
            pmTasks = pmTasks,
            shiftReadings = shiftReadings,
            serviceHistory = serviceHistory,
            isOnline = isOnline,
        )
    }

    fun recordShiftReading(
        assetId: String,
        input: ShiftReadingInput,
        recordedAtIsoUtc: String,
        reviewDateIso: String = input.dateIso,
    ): Pair<ShiftReadingRecord, PlantHealthDashboardSnapshot> {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)
        val stock = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId)
        val existingHistory = store.listShiftReadings(cleanId)
        val config = RoPlantConfig(
            assetId = cleanId,
            siteName = stock.siteName,
            ratedCapacityLph = stock.ratedCapacityLph,
            antiscalantTankCapacityLiters = stock.antiscalantTankCapacityLiters,
            antiscalantDailyUsageLiters = stock.antiscalantDailyUsageLiters,
            saltCapacityKg = stock.regenerationSaltCapacityKg,
            saltDailyUsageKg = stock.regenerationSaltDailyUsageKg,
            uvLampRatedHours = stock.uvLampRatedHours,
        )
        val evaluated = RoPlantHealthEngine.evaluateShiftReading(
            assetId = cleanId,
            input = input,
            config = config,
            recordedAtIsoUtc = recordedAtIsoUtc,
        )
        store.saveShiftReading(evaluated)

        val updatedStock = RoPlantHealthEngine.applyShiftReadingToStockState(
            current = stock,
            reading = evaluated,
            explicitCartridgeDeltaPBar = input.cartridgeDeltaPBar,
            explicitSaltKg = input.saltAvailableKg,
            explicitUvHours = input.uvOperatingHours,
            recentHistory = existingHistory,
            config = config,
        )
        store.saveStockState(updatedStock)

        // Automatically stamp the operator shift/daily PM items covered by the shift reading
        val pmUpdates = mapOf(
            "PM-01" to "Feed ${evaluated.filterInletBar} bar; RO ${evaluated.roInletBar} bar",
            "PM-02" to "${evaluated.productLph.roundToInt()} / ${evaluated.rejectLph.roundToInt()} L/h (${evaluated.recoveryPct}%)",
            "PM-03" to "Feed ${evaluated.feedConductivityUsCm.roundToInt()}; product ${evaluated.productConductivityUsCm} µS/cm (${evaluated.rejectionPct}%)",
            "PM-04" to if (evaluated.leaksDetected) "Leak detected — inspect joints" else "No visible leaks",
            "PM-05" to "${evaluated.chemicalPct.roundToInt()}% full (${updatedStock.antiscalantLiters} L)",
            "PM-07" to "${evaluated.hardnessMgL} mg/L as CaCO3",
            "PM-08" to (evaluated.chlorineMgL?.let { "$it mg/L chlorine" } ?: "Not detected"),
            "PM-09" to "${updatedStock.cartridgeDeltaPBar} bar",
        )
        val updatedPm = store.listPmTasks(cleanId).map { task ->
            val obs = pmUpdates[task.code]
            if (obs != null) {
                task.copy(lastCompletedDateIso = evaluated.dateIso, observation = obs)
            } else {
                task
            }
        }
        store.savePmTasks(updatedPm)

        val payload = JSONObject().apply {
            put("reading_id", evaluated.readingId)
            put("date_iso", evaluated.dateIso)
            put("shift_code", evaluated.shift.label)
            put("filter_inlet_bar", evaluated.filterInletBar)
            put("filter_outlet_bar", evaluated.filterOutletBar)
            put("ro_inlet_bar", evaluated.roInletBar)
            put("ro_reject_bar", evaluated.roRejectBar)
            put("product_lph", evaluated.productLph)
            put("reject_lph", evaluated.rejectLph)
            put("feed_conductivity_us_cm", evaluated.feedConductivityUsCm)
            put("product_conductivity_us_cm", evaluated.productConductivityUsCm)
            put("temp_c", evaluated.tempC)
            put("chemical_pct", evaluated.chemicalPct)
            put("hardness_mg_l", evaluated.hardnessMgL)
            if (evaluated.chlorineMgL != null) put("chlorine_mg_l", evaluated.chlorineMgL)
            put("leaks_detected", evaluated.leaksDetected)
            put("operator_name", evaluated.operatorName)
            if (input.cartridgeDeltaPBar != null) put("cartridge_delta_p_bar", input.cartridgeDeltaPBar)
            if (input.saltAvailableKg != null) put("salt_available_kg", input.saltAvailableKg)
            if (input.uvOperatingHours != null) put("uv_operating_hours", input.uvOperatingHours)
            put("recorded_at", evaluated.recordedAtIsoUtc)
        }
        enqueueAndScheduleSync(
            assetId = cleanId,
            endpointPath = "/api/assets/${encodedAsset(cleanId)}/plant-health/shift-readings",
            payload = payload,
            idempotencyKey = "shift-${evaluated.readingId}",
        )

        return evaluated to getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
    }

    fun completePmTask(
        assetId: String,
        taskCode: String,
        completedDateIso: String,
        observation: String,
        reviewDateIso: String = completedDateIso,
    ): PlantHealthDashboardSnapshot {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)
        val task = store.listPmTasks(cleanId).firstOrNull { it.code == taskCode }
        if (task != null) {
            val resolvedObs = observation.ifBlank { task.observation }
            store.savePmTask(
                task.copy(
                    lastCompletedDateIso = completedDateIso,
                    observation = resolvedObs,
                    conditionReviewRequired = false,
                ),
            )
            val payload = JSONObject().apply {
                put("completed_date_iso", completedDateIso)
                put("observation", resolvedObs)
            }
            enqueueAndScheduleSync(
                assetId = cleanId,
                endpointPath = "/api/assets/${encodedAsset(cleanId)}/plant-health/pm-tasks/${URLEncoder.encode(taskCode, "UTF-8")}/complete",
                payload = payload,
            )
        }
        return getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
    }

    fun updateConsumableReadingOrRefill(
        assetId: String,
        category: RoConsumableCategory,
        numericValue: Double,
        updatedAtIsoUtc: String,
        reviewDateIso: String = RoCalendarDate.todayUtcIso(),
    ): PlantHealthDashboardSnapshot {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)
        val current = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId)
        val updated = when (category) {
            RoConsumableCategory.CARTRIDGE_FILTERS -> current.copy(cartridgeDeltaPBar = max(0.0, numericValue))
            RoConsumableCategory.RO_MEMBRANES -> current.copy(membraneRejectionPct = numericValue.coerceIn(0.0, 100.0))
            RoConsumableCategory.ACTIVATED_CARBON -> current.copy(chlorineMgL = if (numericValue <= 0.0001) null else numericValue)
            RoConsumableCategory.SOFTENER_RESIN -> current.copy(hardnessMgL = max(0.0, numericValue))
            RoConsumableCategory.ANTISCALANT -> current.copy(antiscalantLiters = max(0.0, numericValue))
            RoConsumableCategory.REGENERATION_SALT -> current.copy(regenerationSaltKg = max(0.0, numericValue))
            RoConsumableCategory.UV_LAMP -> current.copy(uvLampHoursUsed = max(0.0, numericValue))
            RoConsumableCategory.MULTIMEDIA_FILTER -> current.copy(multimediaDeltaPBar = max(0.0, numericValue))
        }.copy(
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        store.saveStockState(updated)
        val payload = JSONObject().apply {
            put("category", category.name)
            put("numeric_value", numericValue)
        }
        enqueueAndScheduleSync(
            assetId = cleanId,
            endpointPath = "/api/assets/${encodedAsset(cleanId)}/plant-health/consumables/update",
            payload = payload,
        )
        return getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
    }

    fun recordOrVerifyMajorService(
        assetId: String,
        existingServiceId: String?,
        dateIso: String,
        serviceType: MajorServiceType,
        status: MajorServiceStatus,
        triggerReason: String,
        beforeMetric: String,
        afterMetric: String,
        afterMetricNumeric: Double?,
        partsMaterials: String,
        technicianName: String,
        verificationNotes: String,
        updatedAtIsoUtc: String,
        reviewDateIso: String = dateIso,
    ): PlantHealthDashboardSnapshot {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)
        val record = MajorServiceRecord(
            serviceId = existingServiceId?.takeIf { it.isNotBlank() } ?: "svc-${UUID.randomUUID().toString().take(12)}",
            assetId = cleanId,
            dateIso = dateIso,
            serviceType = serviceType,
            status = status,
            triggerReason = triggerReason.ifBlank { "Condition assessment" },
            beforeMetric = beforeMetric.trim(),
            afterMetric = afterMetric.trim(),
            partsMaterials = partsMaterials.trim(),
            technicianName = technicianName.ifBlank { "Technician" },
            verificationNotes = verificationNotes.trim(),
        )
        store.saveServiceRecord(record)

        if (status == MajorServiceStatus.COMPLETED) {
            val stock = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId)
            val updatedStock = RoPlantHealthEngine.applyCompletedServiceToStock(
                stock = stock,
                serviceType = serviceType,
                afterMetricNumber = afterMetricNumeric,
                updatedAtIsoUtc = updatedAtIsoUtc,
            )
            store.saveStockState(updatedStock)

            val pmCode = serviceType.relatedPmCode
            if (pmCode != null) {
                val task = store.listPmTasks(cleanId).firstOrNull { it.code == pmCode }
                if (task != null) {
                    store.savePmTask(
                        task.copy(
                            lastCompletedDateIso = dateIso,
                            observation = afterMetric.ifBlank { verificationNotes.ifBlank { "Completed & verified" } },
                            conditionReviewRequired = false,
                        ),
                    )
                }
            }
        }

        val payload = JSONObject().apply {
            put("service_id", record.serviceId)
            put("date_iso", record.dateIso)
            put("service_type", record.serviceType.wireName)
            put("status", record.status.wireName)
            put("trigger_reason", record.triggerReason)
            put("before_metric", record.beforeMetric)
            put("after_metric", record.afterMetric)
            if (afterMetricNumeric != null) put("after_metric_numeric", afterMetricNumeric)
            put("parts_materials", record.partsMaterials)
            put("technician_name", record.technicianName)
            put("verification_notes", record.verificationNotes)
        }
        enqueueAndScheduleSync(
            assetId = cleanId,
            endpointPath = "/api/assets/${encodedAsset(cleanId)}/plant-health/service-history",
            payload = payload,
            idempotencyKey = "svc-${record.serviceId}-${record.status.wireName}",
        )

        return getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
    }

    /**
     * Bridges an Operator Checklist submission directly into local RO Plant Health stock &
     * PM-04..PM-10 tasks, and queues the full `/api/ops/assets/{assetId}/operator-checklist/submit`
     * payload for idempotent background upload via `PlantHealthSyncWorker`.
     */
    fun applyOperatorChecklistSubmission(
        assetId: String,
        items: List<SyncedOperatorChecklistItem>,
        entries: List<OperatorChecklistEntry>,
        updatedAtIsoUtc: String,
        reviewDateIso: String = RoCalendarDate.todayUtcIso(),
    ): Pair<List<String>, PlantHealthDashboardSnapshot> {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)

        val itemById = items.associateBy { it.itemId }
        var stock = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId)
        var stockChanged = false
        val pmUpdates = linkedMapOf<String, Pair<String, Boolean>>() // code -> (observation, flagReviewOnly)

        for (entry in entries) {
            val def = itemById[entry.itemId] ?: continue
            val titleLc = def.title.lowercase()
            val unitLc = def.unitLabel.orEmpty().lowercase()
            val notes = entry.notes.trim()

            when {
                def.checkType == OperatorChecklistType.CHEMICAL_TANK_LEVEL && entry.tankLevelPct != null -> {
                    val pct = entry.tankLevelPct.coerceIn(0.0, 100.0)
                    val cap = def.tankCapacityLiters ?: stock.antiscalantTankCapacityLiters
                    val liters = ((cap * pct / 100.0) * 10.0).roundToInt() / 10.0
                    stock = stock.copy(
                        antiscalantTankCapacityLiters = cap,
                        antiscalantLiters = liters,
                    )
                    stockChanged = true
                    pmUpdates["PM-05"] = "${pct.roundToInt()}% full ($liters L)" to false
                }

                "salt" in titleLc && entry.numericValue != null -> {
                    val kg = max(0.0, entry.numericValue)
                    stock = stock.copy(regenerationSaltKg = kg)
                    stockChanged = true
                    pmUpdates["PM-06"] = "$kg kg available" to false
                }

                "hardness" in titleLc && entry.numericValue != null -> {
                    val hard = max(0.0, entry.numericValue)
                    stock = stock.copy(hardnessMgL = hard)
                    stockChanged = true
                    pmUpdates["PM-07"] = "$hard mg/L as CaCO3" to false
                }

                "chlorine" in titleLc && (entry.numericValue != null || entry.checked) -> {
                    val cl = max(0.0, entry.numericValue ?: 0.0)
                    stock = stock.copy(chlorineMgL = if (cl <= 0.0001) null else cl)
                    stockChanged = true
                    pmUpdates["PM-08"] = (if (cl <= 0.0001) "Not detected" else "$cl mg/L chlorine") to false
                }

                ("cartridge" in titleLc || "differential" in titleLc || "Δp" in titleLc || "dp" in titleLc) &&
                    entry.numericValue != null -> {
                    val dp = max(0.0, entry.numericValue)
                    stock = stock.copy(cartridgeDeltaPBar = dp)
                    stockChanged = true
                    pmUpdates["PM-09"] = "$dp bar" to false
                    if (dp >= 0.80) {
                        pmUpdates["PM-16"] = "$dp bar differential" to true
                    }
                }

                def.checkType == OperatorChecklistType.VISUAL_PRESSURE && (entry.numericValue != null || entry.checked) -> {
                    val obs = entry.numericValue?.let { "$it $unitLc".trim() } ?: notes.ifBlank { "Visual pressure OK" }
                    pmUpdates["PM-01"] = obs to false
                    if ("leak" in titleLc) {
                        val leakFlagged = "leak" in notes.lowercase() && "no leak" !in notes.lowercase()
                        pmUpdates["PM-04"] = (if (leakFlagged) notes else "No visible leaks") to false
                    }
                }

                "leak" in titleLc && entry.checked -> {
                    val leakFlagged = "leak" in notes.lowercase() && "no leak" !in notes.lowercase()
                    pmUpdates["PM-04"] = (if (leakFlagged) notes else "No visible leaks") to false
                }

                def.checkType == OperatorChecklistType.AUTO_HEAD_VERIFICATION && entry.checked -> {
                    pmUpdates["PM-10"] = (notes.ifBlank { "Verified: ${def.title}" }) to false
                }
            }
        }

        if (stockChanged) {
            store.saveStockState(
                stock.copy(
                    isSimulatedBaseline = false,
                    updatedAtIsoUtc = updatedAtIsoUtc,
                ),
            )
        }

        if (pmUpdates.isNotEmpty()) {
            store.listPmTasks(cleanId).forEach { task ->
                val upd = pmUpdates[task.code] ?: return@forEach
                val (obs, flagReviewOnly) = upd
                store.savePmTask(
                    if (flagReviewOnly) {
                        task.copy(observation = obs, conditionReviewRequired = true)
                    } else {
                        task.copy(
                            lastCompletedDateIso = reviewDateIso,
                            observation = obs,
                            conditionReviewRequired = false,
                        )
                    },
                )
            }
        }

        val responsesArr = JSONArray().apply {
            entries.forEach { e ->
                put(
                    JSONObject().apply {
                        put("item_id", e.itemId)
                        put("checked", e.checked)
                        if (e.tankLevelPct != null) put("tank_level_pct", e.tankLevelPct)
                        if (e.numericValue != null) put("numeric_value", e.numericValue)
                        if (e.notes.isNotBlank()) put("notes", e.notes)
                    },
                )
            }
        }
        val payload = JSONObject().apply {
            put("responses", responsesArr)
            put("device_timestamp", updatedAtIsoUtc)
        }
        enqueueAndScheduleSync(
            assetId = cleanId,
            endpointPath = "/api/ops/assets/${encodedAsset(cleanId)}/operator-checklist/submit",
            payload = payload,
            idempotencyKey = "chk-${UUID.randomUUID()}",
        )

        return pmUpdates.keys.toList() to getDashboardSnapshot(cleanId, reviewDateIso = reviewDateIso)
    }

    /**
     * Bridges a photo-verified Camera Volume (m³) capture into RO Plant Health:
     * stamps PM-02 (`Record product and reject flow`) and updates latest production LPH
     * when an implied flow rate is available.
     */
    fun recordMeterCaptureFlow(
        assetId: String,
        confirmedVolumeM3: Double,
        deltaVolumeM3: Double?,
        derivedFlowRateM3h: Double?,
        completedDateIso: String,
        updatedAtIsoUtc: String,
        reviewDateIso: String = completedDateIso,
    ): PlantHealthDashboardSnapshot {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        ensureAssetInitialized(cleanId, reviewDateIso = reviewDateIso)
        val impliedLph = derivedFlowRateM3h?.takeIf { it > 0.0 }?.let { it * 1000.0 }
        if (impliedLph != null) {
            val stock = store.getStockState(cleanId) ?: RoPlantDemoSeed.defaultStockState(cleanId)
            store.saveStockState(
                stock.copy(
                    latestProductLph = impliedLph,
                    isSimulatedBaseline = false,
                    updatedAtIsoUtc = updatedAtIsoUtc,
                ),
            )
        }
        val deltaPart = deltaVolumeM3?.let { " (ΔV ${String.format(java.util.Locale.US, "%.2f", it)} m³)" }.orEmpty()
        val lphPart = impliedLph?.let { " · ~${it.roundToInt()} L/h" }.orEmpty()
        val observation = "Meter ${String.format(java.util.Locale.US, "%.2f", confirmedVolumeM3)} m³$deltaPart$lphPart"
        return completePmTask(
            assetId = cleanId,
            taskCode = "PM-02",
            completedDateIso = completedDateIso,
            observation = observation,
            reviewDateIso = reviewDateIso,
        )
    }

    /**
     * Enqueues a real backend Service Request (`POST /api/ops/assets/{assetId}/service-requests`)
     * for consumable refills or technician assessments so it auto-posts to `#asset-<assetId>` chat
     * and notifies Admin Operations even if originally triggered offline.
     */
    fun enqueueServiceRequest(
        assetId: String,
        categoryWire: String,
        urgency: String,
        description: String,
    ) {
        val cleanId = assetId.trim().ifBlank { "RO-1000-001" }
        val payload = JSONObject().apply {
            put("category", categoryWire)
            put("urgency", urgency)
            put("description", description.trim().ifBlank { "Operator requested assistance on $cleanId" })
            put("photo_attachment_ids", JSONArray())
        }
        enqueueAndScheduleSync(
            assetId = cleanId,
            endpointPath = "/api/ops/assets/${encodedAsset(cleanId)}/service-requests",
            payload = payload,
            idempotencyKey = "sr-${UUID.randomUUID().toString().replace("-", "").take(12)}",
        )
    }
}
