package com.purveyor.ops.jobcard.data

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

@Entity(tableName = "job_cards")
data class JobCardEntity(
    @PrimaryKey val id: String,
    val jobCardNo: String,
    val assetId: String,
    val clientName: String,
    val siteName: String,
    val systemType: String,
    val statusWireName: String,
    val idempotencyKey: String,
    val snapshotJson: String,
    val isSynced: Boolean,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "pending_job_card_mutations",
    indices = [Index(value = ["idempotencyKey"], unique = true)],
)
data class PendingJobCardMutationEntity(
    @PrimaryKey val idempotencyKey: String,
    val jobCardId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val status: String = "PENDING",
    val createdAtEpochMs: Long,
)

@Entity(tableName = "timer_checkpoints")
data class TimerCheckpointEntity(
    @PrimaryKey val jobCardId: String,
    val phaseName: String,
    val accumulatedActiveMs: Long,
    val accumulatedBreakMs: Long,
    val phaseStartedMonotonicMs: Long?,
    val startedAtIsoUtc: String?,
    val pausedAtIsoUtc: String?,
    val resumedAtIsoUtc: String?,
    val adjustmentReason: String?,
    val manualActiveAdjustmentMs: Long,
)

@Dao
interface JobCardDao {
    @Query("SELECT * FROM job_cards ORDER BY updatedAtEpochMs DESC")
    fun getAll(): List<JobCardEntity>

    @Query("SELECT * FROM job_cards WHERE id = :id LIMIT 1")
    fun getById(id: String): JobCardEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: JobCardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(entities: List<JobCardEntity>)

    @Query("UPDATE job_cards SET isSynced = :synced, updatedAtEpochMs = :updatedAt WHERE id = :id")
    fun markSynced(id: String, synced: Boolean, updatedAt: Long)

    @Query("DELETE FROM job_cards WHERE id = :id")
    fun deleteById(id: String)
}

@Dao
interface PendingMutationDao {
    @Query("SELECT * FROM pending_job_card_mutations WHERE status != 'SYNCED' ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingJobCardMutationEntity>

    @Query("SELECT COUNT(*) FROM pending_job_card_mutations WHERE status != 'SYNCED'")
    fun pendingCount(): Int

    @Query("SELECT COUNT(*) FROM pending_job_card_mutations WHERE jobCardId = :jobCardId AND status != 'SYNCED'")
    fun pendingCountForJob(jobCardId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(mutation: PendingJobCardMutationEntity)

    @Query("DELETE FROM pending_job_card_mutations WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query(
        "UPDATE pending_job_card_mutations " +
            "SET attemptCount = attemptCount + 1, lastError = :error, status = 'RETRY' " +
            "WHERE idempotencyKey = :key",
    )
    fun recordFailure(key: String, error: String)
}

@Dao
interface TimerCheckpointDao {
    @Query("SELECT * FROM timer_checkpoints")
    fun getAll(): List<TimerCheckpointEntity>

    @Query("SELECT * FROM timer_checkpoints WHERE jobCardId = :jobCardId LIMIT 1")
    fun getByJobCardId(jobCardId: String): TimerCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: TimerCheckpointEntity)

    @Query("DELETE FROM timer_checkpoints WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Entity(
    tableName = "travel_sessions",
    indices = [Index(value = ["jobCardId"], unique = true)],
)
data class TravelSessionEntity(
    @PrimaryKey val travelId: String,
    val jobCardId: String,
    val idempotencyKey: String,
    val geoSyncStatus: String,
    val workStartUnlocked: Boolean,
    val totalReceiptsAmount: Double,
    val transportRangeStatus: String,
    val snapshotJson: String,
    val isSynced: Boolean,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "transport_receipt_items",
    indices = [
        Index(value = ["jobCardId"]),
        Index(value = ["idempotencyKey"], unique = true),
    ],
)
data class TransportReceiptEntity(
    @PrimaryKey val receiptId: String,
    val idempotencyKey: String,
    val travelId: String,
    val jobCardId: String,
    val amount: Double,
    val currency: String,
    val categoryLabel: String,
    val note: String,
    val localPhotoUri: String?,
    val compressedPhotoUri: String?,
    val remotePhotoUrl: String?,
    val thumbnailUrl: String?,
    val capturedAtDeviceIsoUtc: String,
    val serverReceivedAtIsoUtc: String?,
    val uploadStatus: String,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "pending_travel_actions",
    indices = [Index(value = ["idempotencyKey"], unique = true)],
)
data class PendingTravelActionEntity(
    @PrimaryKey val idempotencyKey: String,
    val jobCardId: String,
    val actionType: String,
    val receiptId: String? = null,
    val localPhotoUri: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val status: String = "PENDING",
    val createdAtEpochMs: Long,
)

@Dao
interface TravelSessionDao {
    @Query("SELECT * FROM travel_sessions WHERE jobCardId = :jobCardId LIMIT 1")
    fun getByJobCardId(jobCardId: String): TravelSessionEntity?

    @Query("SELECT * FROM travel_sessions ORDER BY updatedAtEpochMs DESC")
    fun getAll(): List<TravelSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: TravelSessionEntity)

    @Query("DELETE FROM travel_sessions WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Dao
interface TransportReceiptDao {
    @Query("SELECT * FROM transport_receipt_items ORDER BY createdAtEpochMs ASC")
    fun listAll(): List<TransportReceiptEntity>

    @Query("SELECT * FROM transport_receipt_items WHERE jobCardId = :jobCardId ORDER BY createdAtEpochMs ASC")
    fun listByJobCardId(jobCardId: String): List<TransportReceiptEntity>

    @Query("SELECT * FROM transport_receipt_items WHERE receiptId = :receiptId LIMIT 1")
    fun getById(receiptId: String): TransportReceiptEntity?

    @Query("SELECT * FROM transport_receipt_items WHERE idempotencyKey = :key LIMIT 1")
    fun getByIdempotencyKey(key: String): TransportReceiptEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: TransportReceiptEntity)

    @Query("DELETE FROM transport_receipt_items WHERE receiptId = :receiptId")
    fun deleteById(receiptId: String)

    @Query("DELETE FROM transport_receipt_items WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Dao
interface PendingTravelActionDao {
    @Query("SELECT * FROM pending_travel_actions WHERE status != 'SYNCED' ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingTravelActionEntity>

    @Query("SELECT COUNT(*) FROM pending_travel_actions WHERE status != 'SYNCED'")
    fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: PendingTravelActionEntity)

    @Query("DELETE FROM pending_travel_actions WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query(
        "UPDATE pending_travel_actions " +
            "SET attemptCount = attemptCount + 1, lastError = :error, status = 'RETRY' " +
            "WHERE idempotencyKey = :key",
    )
    fun recordFailure(key: String, error: String)
}

@Entity(
    tableName = "job_part_order_items",
    indices = [
        Index(value = ["jobCardId"]),
        Index(value = ["idempotencyKey"], unique = true),
    ],
)
data class JobPartOrderItemEntity(
    @PrimaryKey val partOrderLineId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val originType: String,
    val lockState: String,
    val approvalStatus: String,
    val snapshotJson: String,
    val isSynced: Boolean,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "additional_part_delivery_timers",
    indices = [
        Index(value = ["jobCardId"]),
        Index(value = ["partOrderLineId"]),
        Index(value = ["idempotencyKey"], unique = true),
    ],
)
data class AdditionalPartDeliveryTimerEntity(
    @PrimaryKey val deliveryTimerId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val partOrderLineId: String,
    val timerStatus: String,
    val siteGeoMatched: Boolean,
    val deliveryBillableAmount: Double,
    val snapshotJson: String,
    val isSynced: Boolean,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "pending_part_order_actions",
    indices = [Index(value = ["idempotencyKey"], unique = true)],
)
data class PendingPartOrderActionEntity(
    @PrimaryKey val idempotencyKey: String,
    val jobCardId: String,
    val actionType: String,
    val targetId: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val status: String = "PENDING",
    val createdAtEpochMs: Long,
)

@Dao
interface JobPartOrderItemDao {
    @Query("SELECT * FROM job_part_order_items ORDER BY updatedAtEpochMs ASC")
    fun listAll(): List<JobPartOrderItemEntity>

    @Query("SELECT * FROM job_part_order_items WHERE jobCardId = :jobCardId ORDER BY updatedAtEpochMs ASC")
    fun listByJobCardId(jobCardId: String): List<JobPartOrderItemEntity>

    @Query("SELECT * FROM job_part_order_items WHERE partOrderLineId = :lineId LIMIT 1")
    fun getById(lineId: String): JobPartOrderItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: JobPartOrderItemEntity)

    @Query("DELETE FROM job_part_order_items WHERE partOrderLineId = :lineId")
    fun deleteById(lineId: String)

    @Query("DELETE FROM job_part_order_items WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Dao
interface AdditionalPartDeliveryTimerDao {
    @Query("SELECT * FROM additional_part_delivery_timers ORDER BY updatedAtEpochMs ASC")
    fun listAll(): List<AdditionalPartDeliveryTimerEntity>

    @Query("SELECT * FROM additional_part_delivery_timers WHERE jobCardId = :jobCardId ORDER BY updatedAtEpochMs ASC")
    fun listByJobCardId(jobCardId: String): List<AdditionalPartDeliveryTimerEntity>

    @Query("SELECT * FROM additional_part_delivery_timers WHERE deliveryTimerId = :timerId LIMIT 1")
    fun getById(timerId: String): AdditionalPartDeliveryTimerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: AdditionalPartDeliveryTimerEntity)

    @Query("DELETE FROM additional_part_delivery_timers WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Dao
interface PendingPartOrderActionDao {
    @Query("SELECT * FROM pending_part_order_actions WHERE status != 'SYNCED' ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingPartOrderActionEntity>

    @Query("SELECT COUNT(*) FROM pending_part_order_actions WHERE status != 'SYNCED'")
    fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: PendingPartOrderActionEntity)

    @Query("DELETE FROM pending_part_order_actions WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query(
        "UPDATE pending_part_order_actions " +
            "SET attemptCount = attemptCount + 1, lastError = :error, status = 'RETRY' " +
            "WHERE idempotencyKey = :key",
    )
    fun recordFailure(key: String, error: String)
}

@Entity(
    tableName = "job_work_done_items",
    indices = [
        Index(value = ["jobCardId"]),
        Index(value = ["idempotencyKey"], unique = true),
    ],
)
data class JobWorkDoneItemEntity(
    @PrimaryKey val workItemId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val originType: String,
    val lockState: String,
    val approvalStatus: String,
    val completionStatus: String,
    val snapshotJson: String,
    val isSynced: Boolean,
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "pending_work_done_actions",
    indices = [Index(value = ["idempotencyKey"], unique = true)],
)
data class PendingWorkDoneActionEntity(
    @PrimaryKey val idempotencyKey: String,
    val jobCardId: String,
    val actionType: String,
    val targetId: String? = null,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val status: String = "PENDING",
    val createdAtEpochMs: Long,
)

@Dao
interface JobWorkDoneItemDao {
    @Query("SELECT * FROM job_work_done_items ORDER BY updatedAtEpochMs ASC")
    fun listAll(): List<JobWorkDoneItemEntity>

    @Query("SELECT * FROM job_work_done_items WHERE jobCardId = :jobCardId ORDER BY updatedAtEpochMs ASC")
    fun listByJobCardId(jobCardId: String): List<JobWorkDoneItemEntity>

    @Query("SELECT * FROM job_work_done_items WHERE workItemId = :workItemId LIMIT 1")
    fun getById(workItemId: String): JobWorkDoneItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: JobWorkDoneItemEntity)

    @Query("DELETE FROM job_work_done_items WHERE workItemId = :workItemId")
    fun deleteById(workItemId: String)

    @Query("DELETE FROM job_work_done_items WHERE jobCardId = :jobCardId")
    fun deleteByJobCardId(jobCardId: String)
}

@Dao
interface PendingWorkDoneActionDao {
    @Query("SELECT * FROM pending_work_done_actions WHERE status != 'SYNCED' ORDER BY createdAtEpochMs ASC")
    fun getPending(): List<PendingWorkDoneActionEntity>

    @Query("SELECT COUNT(*) FROM pending_work_done_actions WHERE status != 'SYNCED'")
    fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: PendingWorkDoneActionEntity)

    @Query("DELETE FROM pending_work_done_actions WHERE idempotencyKey = :key")
    fun deleteByKey(key: String)

    @Query(
        "UPDATE pending_work_done_actions " +
            "SET attemptCount = attemptCount + 1, lastError = :error, status = 'RETRY' " +
            "WHERE idempotencyKey = :key",
    )
    fun recordFailure(key: String, error: String)
}

@Database(
    entities = [
        JobCardEntity::class,
        PendingJobCardMutationEntity::class,
        TimerCheckpointEntity::class,
        TravelSessionEntity::class,
        TransportReceiptEntity::class,
        PendingTravelActionEntity::class,
        JobPartOrderItemEntity::class,
        AdditionalPartDeliveryTimerEntity::class,
        PendingPartOrderActionEntity::class,
        JobWorkDoneItemEntity::class,
        PendingWorkDoneActionEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class PurveyorJobCardDatabase : RoomDatabase() {
    abstract fun jobCardDao(): JobCardDao
    abstract fun pendingMutationDao(): PendingMutationDao
    abstract fun timerCheckpointDao(): TimerCheckpointDao
    abstract fun travelSessionDao(): TravelSessionDao
    abstract fun transportReceiptDao(): TransportReceiptDao
    abstract fun pendingTravelActionDao(): PendingTravelActionDao
    abstract fun jobPartOrderItemDao(): JobPartOrderItemDao
    abstract fun additionalPartDeliveryTimerDao(): AdditionalPartDeliveryTimerDao
    abstract fun pendingPartOrderActionDao(): PendingPartOrderActionDao
    abstract fun jobWorkDoneItemDao(): JobWorkDoneItemDao
    abstract fun pendingWorkDoneActionDao(): PendingWorkDoneActionDao

    companion object {
        @Volatile
        private var instance: PurveyorJobCardDatabase? = null

        fun getInstance(context: Context): PurveyorJobCardDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorJobCardDatabase::class.java,
                    "purveyor_job_cards.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
