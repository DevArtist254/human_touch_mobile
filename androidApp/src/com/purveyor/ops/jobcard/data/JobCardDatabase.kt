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

@Database(
    entities = [
        JobCardEntity::class,
        PendingJobCardMutationEntity::class,
        TimerCheckpointEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PurveyorJobCardDatabase : RoomDatabase() {
    abstract fun jobCardDao(): JobCardDao
    abstract fun pendingMutationDao(): PendingMutationDao
    abstract fun timerCheckpointDao(): TimerCheckpointDao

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
