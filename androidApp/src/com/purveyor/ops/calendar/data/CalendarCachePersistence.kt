package com.purveyor.ops.calendar.data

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
import com.purveyor.ops.calendar.domain.CalendarDaySummary
import com.purveyor.ops.calendar.domain.CalendarEventCategory
import com.purveyor.ops.calendar.domain.CalendarEventItem
import com.purveyor.ops.calendar.domain.CalendarSyncFlag
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.persistence.RoomIoBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

@Entity(tableName = "calendar_day_summaries")
data class CachedCalendarDaySummaryEntity(
    @PrimaryKey val dateIso: String,
    val techJobsCompletedCount: Int,
    val techJobsScheduledCount: Int,
    val totalTechActiveHours: Double,
    val operatorVolumeLogsCount: Int,
    val totalDeltaVolumeM3: Double,
    val backwashEventsCount: Int,
    val autoHeadChecksCompleted: Int,
    val alertsAndCallsDueCount: Int,
    val complianceGapFlag: Boolean,
    val cachedAtEpochMs: Long,
)

@Entity(
    tableName = "calendar_events_cache",
    indices = [Index(value = ["dateIso", "assetId"])],
)
data class CachedCalendarEventEntity(
    @PrimaryKey val eventId: String,
    val dateIso: String,
    val eventCategoryWireName: String,
    val assetId: String,
    val assetName: String,
    val siteName: String,
    val systemType: String,
    val actorName: String,
    val actorRole: String,
    val occurredAtIsoUtc: String,
    val serverReceivedAtIsoUtc: String?,
    val syncFlagWireName: String,
    val title: String,
    val summaryMetrics: String,
    val thumbnailUrl: String?,
    val linkedRecordId: String,
    val billableTotal: Double?,
)

@Dao
interface CalendarCacheDao {
    @Query("SELECT * FROM calendar_day_summaries ORDER BY dateIso ASC")
    fun listAllDaySummaries(): List<CachedCalendarDaySummaryEntity>

    @Query("SELECT * FROM calendar_day_summaries WHERE dateIso BETWEEN :startDate AND :endDate ORDER BY dateIso ASC")
    fun listDaySummaries(startDate: String, endDate: String): List<CachedCalendarDaySummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertDaySummaries(items: List<CachedCalendarDaySummaryEntity>)

    @Query("SELECT * FROM calendar_events_cache ORDER BY occurredAtIsoUtc ASC")
    fun listAllEvents(): List<CachedCalendarEventEntity>

    @Query("SELECT * FROM calendar_events_cache WHERE dateIso BETWEEN :startDate AND :endDate ORDER BY occurredAtIsoUtc ASC")
    fun listEvents(startDate: String, endDate: String): List<CachedCalendarEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertEvents(items: List<CachedCalendarEventEntity>)

    @Query("DELETE FROM calendar_events_cache WHERE eventId = :eventId")
    fun deleteEventById(eventId: String)
}

@Database(
    entities = [
        CachedCalendarDaySummaryEntity::class,
        CachedCalendarEventEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PurveyorCalendarDatabase : RoomDatabase() {
    abstract fun calendarCacheDao(): CalendarCacheDao

    companion object {
        @Volatile
        private var instance: PurveyorCalendarDatabase? = null

        fun getInstance(context: Context): PurveyorCalendarDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorCalendarDatabase::class.java,
                    "purveyor_operations_calendar.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

interface CalendarCacheStore {
    fun saveDaySummaries(items: List<CalendarDaySummary>, cachedAtEpochMs: Long = System.currentTimeMillis())
    fun listDaySummaries(startDateIso: String, endDateIso: String): List<CalendarDaySummary>
    fun saveEvents(events: List<CalendarEventItem>)
    fun listEvents(startDateIso: String, endDateIso: String): List<CalendarEventItem>
    fun deleteEventById(eventId: String) {}
}

class InMemoryCalendarCacheStore : CalendarCacheStore {
    private val days = LinkedHashMap<String, CalendarDaySummary>()
    private val events = LinkedHashMap<String, CalendarEventItem>()

    override fun saveDaySummaries(items: List<CalendarDaySummary>, cachedAtEpochMs: Long) {
        items.forEach { days[it.dateIso] = it }
    }

    override fun listDaySummaries(startDateIso: String, endDateIso: String): List<CalendarDaySummary> =
        days.values.filter { it.dateIso in startDateIso..endDateIso }.sortedBy { it.dateIso }

    override fun saveEvents(events: List<CalendarEventItem>) {
        events.forEach { this.events[it.eventId] = it }
    }

    override fun listEvents(startDateIso: String, endDateIso: String): List<CalendarEventItem> =
        events.values
            .filter { it.dateIso in startDateIso..endDateIso }
            .sortedBy { it.occurredAtIsoUtc }

    override fun deleteEventById(eventId: String) {
        events.remove(eventId)
    }
}

class RoomCalendarCacheStore(
    private val db: PurveyorCalendarDatabase,
) : CalendarCacheStore {
    private val lock = Any()
    private val cache = InMemoryCalendarCacheStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        val loadedSummaries = db.calendarCacheDao().listAllDaySummaries().map {
            CalendarDaySummary(
                dateIso = it.dateIso,
                techJobsCompletedCount = it.techJobsCompletedCount,
                techJobsScheduledCount = it.techJobsScheduledCount,
                totalTechActiveHours = it.totalTechActiveHours,
                operatorVolumeLogsCount = it.operatorVolumeLogsCount,
                totalDeltaVolumeM3 = it.totalDeltaVolumeM3,
                backwashEventsCount = it.backwashEventsCount,
                autoHeadChecksCompleted = it.autoHeadChecksCompleted,
                alertsAndCallsDueCount = it.alertsAndCallsDueCount,
                complianceGapFlag = it.complianceGapFlag,
            )
        }
        val loadedEvents = db.calendarCacheDao().listAllEvents().map {
            CalendarEventItem(
                eventId = it.eventId,
                dateIso = it.dateIso,
                eventCategory = CalendarEventCategory.fromWireName(it.eventCategoryWireName),
                assetId = it.assetId,
                assetName = it.assetName,
                siteName = it.siteName,
                systemType = it.systemType,
                actorName = it.actorName,
                actorRole = it.actorRole,
                occurredAtIsoUtc = it.occurredAtIsoUtc,
                serverReceivedAtIsoUtc = it.serverReceivedAtIsoUtc,
                syncFlag = CalendarSyncFlag.fromWireName(it.syncFlagWireName),
                title = it.title,
                summaryMetrics = it.summaryMetrics,
                thumbnailUrl = it.thumbnailUrl,
                linkedRecordId = it.linkedRecordId,
                billableTotal = it.billableTotal,
            )
        }
        synchronized(lock) {
            cache.saveDaySummaries(loadedSummaries)
            cache.saveEvents(loadedEvents)
        }
    }

    override fun saveDaySummaries(items: List<CalendarDaySummary>, cachedAtEpochMs: Long) {
        synchronized(lock) { cache.saveDaySummaries(items, cachedAtEpochMs) }
        val entities = items.map {
            CachedCalendarDaySummaryEntity(
                dateIso = it.dateIso,
                techJobsCompletedCount = it.techJobsCompletedCount,
                techJobsScheduledCount = it.techJobsScheduledCount,
                totalTechActiveHours = it.totalTechActiveHours,
                operatorVolumeLogsCount = it.operatorVolumeLogsCount,
                totalDeltaVolumeM3 = it.totalDeltaVolumeM3,
                backwashEventsCount = it.backwashEventsCount,
                autoHeadChecksCompleted = it.autoHeadChecksCompleted,
                alertsAndCallsDueCount = it.alertsAndCallsDueCount,
                complianceGapFlag = it.complianceGapFlag,
                cachedAtEpochMs = cachedAtEpochMs,
            )
        }
        RoomIoBridge.enqueueWrite { db.calendarCacheDao().upsertDaySummaries(entities) }
    }

    override fun listDaySummaries(startDateIso: String, endDateIso: String): List<CalendarDaySummary> =
        synchronized(lock) { cache.listDaySummaries(startDateIso, endDateIso) }

    override fun saveEvents(events: List<CalendarEventItem>) {
        synchronized(lock) { cache.saveEvents(events) }
        val entities = events.map {
            CachedCalendarEventEntity(
                eventId = it.eventId,
                dateIso = it.dateIso,
                eventCategoryWireName = it.eventCategory.wireName,
                assetId = it.assetId,
                assetName = it.assetName,
                siteName = it.siteName,
                systemType = it.systemType,
                actorName = it.actorName,
                actorRole = it.actorRole,
                occurredAtIsoUtc = it.occurredAtIsoUtc,
                serverReceivedAtIsoUtc = it.serverReceivedAtIsoUtc,
                syncFlagWireName = it.syncFlag.wireName,
                title = it.title,
                summaryMetrics = it.summaryMetrics,
                thumbnailUrl = it.thumbnailUrl,
                linkedRecordId = it.linkedRecordId,
                billableTotal = it.billableTotal,
            )
        }
        RoomIoBridge.enqueueWrite { db.calendarCacheDao().upsertEvents(entities) }
    }

    override fun listEvents(startDateIso: String, endDateIso: String): List<CalendarEventItem> =
        synchronized(lock) { cache.listEvents(startDateIso, endDateIso) }

    override fun deleteEventById(eventId: String) {
        synchronized(lock) { cache.deleteEventById(eventId) }
        RoomIoBridge.enqueueWrite { db.calendarCacheDao().deleteEventById(eventId) }
    }
}

data class RemoteCalendarFetchResult(
    val success: Boolean,
    val daySummaries: List<CalendarDaySummary> = emptyList(),
    val events: List<CalendarEventItem> = emptyList(),
    val errorMessage: String? = null,
)

interface CalendarApiClient {
    fun fetchCalendarSummary(
        startDateIso: String,
        endDateIso: String,
        assetId: String? = null,
        eventCategory: String = "ALL",
        accessToken: String? = null,
        deviceId: String? = null,
    ): RemoteCalendarFetchResult
}

class OkHttpCalendarApiClient(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : CalendarApiClient {
    override fun fetchCalendarSummary(
        startDateIso: String,
        endDateIso: String,
        assetId: String?,
        eventCategory: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteCalendarFetchResult {
        val query = buildString {
            append("start_date=").append(startDateIso)
            append("&end_date=").append(endDateIso)
            append("&event_category=").append(eventCategory)
            if (!assetId.isNullOrBlank()) append("&asset_id=").append(assetId)
        }
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/calendar-summary?$query")
            .get()
        if (!accessToken.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $accessToken")
        if (!deviceId.isNullOrBlank()) reqBuilder.header("X-Device-Id", deviceId)

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return RemoteCalendarFetchResult(success = false, errorMessage = "HTTP ${resp.code}: $body")
                }
                val json = JSONObject(body)
                val daysArr = json.optJSONArray("day_summaries")
                val parsedDays = buildList {
                    if (daysArr != null) {
                        for (i in 0 until daysArr.length()) {
                            val d = daysArr.getJSONObject(i)
                            add(
                                CalendarDaySummary(
                                    dateIso = d.getString("date"),
                                    techJobsCompletedCount = d.optInt("tech_jobs_completed_count", 0),
                                    techJobsScheduledCount = d.optInt("tech_jobs_scheduled_count", 0),
                                    totalTechActiveHours = d.optDouble("total_tech_active_hours", 0.0),
                                    operatorVolumeLogsCount = d.optInt("operator_volume_logs_count", 0),
                                    totalDeltaVolumeM3 = d.optDouble("total_delta_volume_m3", 0.0),
                                    backwashEventsCount = d.optInt("backwash_events_count", 0),
                                    autoHeadChecksCompleted = d.optInt("auto_head_checks_completed", 0),
                                    alertsAndCallsDueCount = d.optInt("alerts_and_calls_due_count", 0),
                                    complianceGapFlag = d.optBoolean("compliance_gap_flag", false),
                                ),
                            )
                        }
                    }
                }
                val evArr = json.optJSONArray("events")
                val parsedEvents = buildList {
                    if (evArr != null) {
                        for (i in 0 until evArr.length()) {
                            val e = evArr.getJSONObject(i)
                            val occurred = e.getString("occurred_at")
                            add(
                                CalendarEventItem(
                                    eventId = e.getString("event_id"),
                                    dateIso = occurred.substring(0, 10),
                                    eventCategory = CalendarEventCategory.fromWireName(e.getString("event_category")),
                                    assetId = e.getString("asset_id"),
                                    assetName = e.optString("asset_name", e.getString("asset_id")),
                                    siteName = e.optString("site_name", ""),
                                    systemType = e.optString("system_type", ""),
                                    actorName = e.optString("actor_name", ""),
                                    actorRole = e.optString("actor_role", ""),
                                    occurredAtIsoUtc = occurred,
                                    serverReceivedAtIsoUtc = e.optString("server_received_at").takeIf { it.isNotBlank() },
                                    syncFlag = CalendarSyncFlag.fromWireName(e.optString("sync_flag", "Verified")),
                                    title = e.getString("title"),
                                    summaryMetrics = e.optString("summary_metrics", ""),
                                    thumbnailUrl = e.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" },
                                    linkedRecordId = e.getString("linked_record_id"),
                                    billableTotal = if (e.isNull("billable_total")) null else e.optDouble("billable_total"),
                                ),
                            )
                        }
                    }
                }
                RemoteCalendarFetchResult(success = true, daySummaries = parsedDays, events = parsedEvents)
            }
        } catch (ex: IOException) {
            RemoteCalendarFetchResult(success = false, errorMessage = ex.message ?: "Offline")
        }
    }
}
