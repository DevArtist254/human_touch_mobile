package com.purveyor.ops.inventory.data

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
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.PurveyorSyncEventBus
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.inventory.domain.AttachmentUploadStatus
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.DefaultErpNextCatalog
import com.purveyor.ops.inventory.domain.ErpNextCatalogItem
import com.purveyor.ops.inventory.domain.ImageCompressionHelper
import com.purveyor.ops.inventory.domain.InventoryChatCardFactory
import com.purveyor.ops.inventory.domain.InventoryDecisionAction
import com.purveyor.ops.inventory.domain.InventoryFulfillmentMode
import com.purveyor.ops.inventory.domain.InventoryLineDecision
import com.purveyor.ops.inventory.domain.InventoryPartRequest
import com.purveyor.ops.inventory.domain.InventoryRequestLine
import com.purveyor.ops.inventory.domain.InventoryRequestStatus
import com.purveyor.ops.inventory.domain.InventoryRequestUrgency
import com.purveyor.ops.inventory.domain.InventoryToJobCardMapper
import com.purveyor.ops.inventory.domain.InventoryVisibilityFilter
import com.purveyor.ops.persistence.RoomIoBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.purveyor.ops.inventory.domain.JobAttachment
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.network.BackendMediaClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

@Entity(
    tableName = "job_attachments",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["assetId", "capturedAtDeviceIsoUtc"]),
        Index(value = ["jobCardId"]),
    ],
)
data class JobAttachmentEntity(
    @PrimaryKey val attachmentId: String,
    val idempotencyKey: String,
    val assetId: String,
    val jobCardId: String?,
    val chatMessageId: String?,
    val uploadedById: String,
    val uploadedByRole: String,
    val photoTagWireName: String,
    val caption: String,
    val localFileUri: String?,
    val compressedFileUri: String?,
    val remoteUrl: String?,
    val thumbnailUrl: String?,
    val fileSizeBytes: Int,
    val sha256Hash: String?,
    val visibilityWireName: String,
    val capturedAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long,
    val serverReceivedAtIsoUtc: String?,
    val uploadStatusWireName: String,
)

@Entity(tableName = "pending_attachment_uploads")
data class PendingAttachmentUploadEntity(
    @PrimaryKey val idempotencyKey: String,
    val attachmentId: String,
    val assetId: String,
    val jobCardId: String?,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "inventory_part_requests",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["jobCardId"]),
        Index(value = ["statusWireName"]),
    ],
)
data class InventoryPartRequestEntity(
    @PrimaryKey val requestId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val assetId: String,
    val chatMessageId: String?,
    val requestedByTechId: String,
    val requestedByName: String,
    val urgencyWireName: String,
    val fulfillmentModeWireName: String,
    val notes: String,
    val referencePhotoIdsJson: String,
    val linesJson: String,
    val statusWireName: String,
    val reviewedByInventoryManagerId: String?,
    val reviewedAtIsoUtc: String?,
    val reviewNotes: String,
    val erpnextMaterialRequestId: String?,
    val erpnextStockEntryId: String?,
    val createdAtDeviceIsoUtc: String,
    val serverReceivedAtIsoUtc: String?,
)

@Entity(tableName = "pending_inventory_requests")
data class PendingInventoryRequestEntity(
    @PrimaryKey val idempotencyKey: String,
    val requestId: String,
    val jobCardId: String,
    val assetId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(tableName = "erpnext_catalog_items")
data class ErpNextCatalogItemEntity(
    @PrimaryKey val itemCode: String,
    val itemName: String,
    val uom: String,
    val defaultWarehouse: String,
    val unitRate: Double,
    val stockQtyHint: Double,
    val category: String,
)

@Dao
interface PurveyorInventoryDao {
    @Query("SELECT * FROM job_attachments ORDER BY capturedAtDeviceIsoUtc ASC")
    fun listAllAttachments(): List<JobAttachmentEntity>

    @Query("SELECT * FROM job_attachments WHERE idempotencyKey = :key LIMIT 1")
    fun getAttachmentByIdempotency(key: String): JobAttachmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAttachment(entity: JobAttachmentEntity)

    @Query("SELECT * FROM pending_attachment_uploads ORDER BY createdAtEpochMs ASC")
    fun listPendingAttachmentUploads(): List<PendingAttachmentUploadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun enqueuePendingAttachment(entity: PendingAttachmentUploadEntity)

    @Query("DELETE FROM pending_attachment_uploads WHERE idempotencyKey = :key")
    fun deletePendingAttachment(key: String)

    @Query("SELECT * FROM inventory_part_requests ORDER BY createdAtDeviceIsoUtc DESC")
    fun listAllInventoryRequests(): List<InventoryPartRequestEntity>

    @Query("SELECT * FROM inventory_part_requests WHERE requestId = :requestId LIMIT 1")
    fun getInventoryRequest(requestId: String): InventoryPartRequestEntity?

    @Query("SELECT * FROM inventory_part_requests WHERE idempotencyKey = :key LIMIT 1")
    fun getInventoryRequestByIdempotency(key: String): InventoryPartRequestEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertInventoryRequest(entity: InventoryPartRequestEntity)

    @Query("SELECT * FROM pending_inventory_requests ORDER BY createdAtEpochMs ASC")
    fun listPendingInventoryRequests(): List<PendingInventoryRequestEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun enqueuePendingInventoryRequest(entity: PendingInventoryRequestEntity)

    @Query("DELETE FROM pending_inventory_requests WHERE idempotencyKey = :key")
    fun deletePendingInventoryRequest(key: String)

    @Query("SELECT * FROM erpnext_catalog_items ORDER BY itemName ASC")
    fun listCatalogItems(): List<ErpNextCatalogItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertCatalogItems(items: List<ErpNextCatalogItemEntity>)
}

@Database(
    entities = [
        JobAttachmentEntity::class,
        PendingAttachmentUploadEntity::class,
        InventoryPartRequestEntity::class,
        PendingInventoryRequestEntity::class,
        ErpNextCatalogItemEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PurveyorInventoryDatabase : RoomDatabase() {
    abstract fun inventoryDao(): PurveyorInventoryDao

    companion object {
        @Volatile
        private var instance: PurveyorInventoryDatabase? = null

        fun getInstance(context: Context): PurveyorInventoryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorInventoryDatabase::class.java,
                    "purveyor_inventory_attachments.db",
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also { instance = it }
            }
    }
}

data class PendingAttachmentUpload(
    val idempotencyKey: String,
    val attachmentId: String,
    val assetId: String,
    val jobCardId: String?,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
)

data class PendingInventoryRequestUpload(
    val idempotencyKey: String,
    val requestId: String,
    val jobCardId: String,
    val assetId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
)

interface InventoryAndAttachmentStore {
    fun listAttachments(assetId: String? = null, jobCardId: String? = null): List<JobAttachment>
    fun getAttachmentByIdempotency(idempotencyKey: String): JobAttachment?
    fun upsertAttachment(attachment: JobAttachment)
    fun listPendingAttachments(): List<PendingAttachmentUpload>
    fun enqueuePendingAttachment(item: PendingAttachmentUpload)
    fun markAttachmentSynced(idempotencyKey: String, remoteUrl: String, thumbnailUrl: String, serverReceivedAtIsoUtc: String)
    fun markAttachmentAttemptFailed(idempotencyKey: String, error: String)

    fun listInventoryRequests(assetId: String? = null, jobCardId: String? = null): List<InventoryPartRequest>
    fun getInventoryRequest(requestId: String): InventoryPartRequest?
    fun getInventoryRequestByIdempotency(idempotencyKey: String): InventoryPartRequest?
    fun upsertInventoryRequest(request: InventoryPartRequest)
    fun listPendingInventoryRequests(): List<PendingInventoryRequestUpload>
    fun enqueuePendingInventoryRequest(item: PendingInventoryRequestUpload)
    fun markInventoryRequestSynced(
        idempotencyKey: String,
        serverRequestId: String,
        status: InventoryRequestStatus,
        serverReceivedAtIsoUtc: String,
    )
    fun markInventoryRequestAttemptFailed(idempotencyKey: String, error: String)

    fun listCatalogItems(): List<ErpNextCatalogItem>
    fun upsertCatalogItems(items: List<ErpNextCatalogItem>)
}

class InMemoryInventoryAndAttachmentStore(
    seedCatalog: List<ErpNextCatalogItem> = DefaultErpNextCatalog.items,
) : InventoryAndAttachmentStore {
    private val attachments = linkedMapOf<String, JobAttachment>()
    private val pendingAttachments = linkedMapOf<String, PendingAttachmentUpload>()
    private val requests = linkedMapOf<String, InventoryPartRequest>()
    private val pendingRequests = linkedMapOf<String, PendingInventoryRequestUpload>()
    private val catalog = linkedMapOf<String, ErpNextCatalogItem>()

    init {
        seedCatalog.forEach { catalog[it.itemCode] = it }
    }

    override fun listAttachments(assetId: String?, jobCardId: String?): List<JobAttachment> =
        attachments.values
            .filter { (assetId == null || it.assetId == assetId) && (jobCardId == null || it.jobCardId == jobCardId) }
            .sortedBy { it.capturedAtDeviceIsoUtc }

    override fun getAttachmentByIdempotency(idempotencyKey: String): JobAttachment? =
        attachments.values.firstOrNull { it.idempotencyKey == idempotencyKey }

    override fun upsertAttachment(attachment: JobAttachment) {
        attachments[attachment.attachmentId] = attachment
    }

    override fun listPendingAttachments(): List<PendingAttachmentUpload> = pendingAttachments.values.toList()

    override fun enqueuePendingAttachment(item: PendingAttachmentUpload) {
        pendingAttachments[item.idempotencyKey] = item
    }

    override fun markAttachmentSynced(
        idempotencyKey: String,
        remoteUrl: String,
        thumbnailUrl: String,
        serverReceivedAtIsoUtc: String,
    ) {
        pendingAttachments.remove(idempotencyKey)
        val existing = getAttachmentByIdempotency(idempotencyKey) ?: return
        attachments[existing.attachmentId] = existing.copy(
            remoteUrl = remoteUrl,
            thumbnailUrl = thumbnailUrl,
            serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
            uploadStatus = AttachmentUploadStatus.SYNCED,
        )
    }

    override fun markAttachmentAttemptFailed(idempotencyKey: String, error: String) {
        val current = pendingAttachments[idempotencyKey] ?: return
        pendingAttachments[idempotencyKey] = current.copy(
            attemptCount = current.attemptCount + 1,
            lastError = error,
        )
        val existing = getAttachmentByIdempotency(idempotencyKey) ?: return
        attachments[existing.attachmentId] = existing.copy(uploadStatus = AttachmentUploadStatus.FAILED)
    }

    override fun listInventoryRequests(assetId: String?, jobCardId: String?): List<InventoryPartRequest> =
        requests.values
            .filter { (assetId == null || it.assetId == assetId) && (jobCardId == null || it.jobCardId == jobCardId) }
            .sortedByDescending { it.createdAtDeviceIsoUtc }

    override fun getInventoryRequest(requestId: String): InventoryPartRequest? = requests[requestId]

    override fun getInventoryRequestByIdempotency(idempotencyKey: String): InventoryPartRequest? =
        requests.values.firstOrNull { it.idempotencyKey == idempotencyKey }

    override fun upsertInventoryRequest(request: InventoryPartRequest) {
        requests[request.requestId] = request
    }

    override fun listPendingInventoryRequests(): List<PendingInventoryRequestUpload> =
        pendingRequests.values.toList()

    override fun enqueuePendingInventoryRequest(item: PendingInventoryRequestUpload) {
        pendingRequests[item.idempotencyKey] = item
    }

    override fun markInventoryRequestSynced(
        idempotencyKey: String,
        serverRequestId: String,
        status: InventoryRequestStatus,
        serverReceivedAtIsoUtc: String,
    ) {
        pendingRequests.remove(idempotencyKey)
        val existing = getInventoryRequestByIdempotency(idempotencyKey) ?: return
        if (existing.requestId != serverRequestId) {
            requests.remove(existing.requestId)
        }
        requests[serverRequestId] = existing.copy(
            requestId = serverRequestId,
            status = status,
            serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
        )
    }

    override fun markInventoryRequestAttemptFailed(idempotencyKey: String, error: String) {
        val current = pendingRequests[idempotencyKey] ?: return
        pendingRequests[idempotencyKey] = current.copy(
            attemptCount = current.attemptCount + 1,
            lastError = error,
        )
    }

    override fun listCatalogItems(): List<ErpNextCatalogItem> =
        catalog.values.sortedBy { it.itemName }

    override fun upsertCatalogItems(items: List<ErpNextCatalogItem>) {
        items.forEach { catalog[it.itemCode] = it }
    }
}

class RoomInventoryAndAttachmentStore(
    private val dao: PurveyorInventoryDao,
) : InventoryAndAttachmentStore {
    private val lock = Any()
    private var cache = InMemoryInventoryAndAttachmentStore(seedCatalog = emptyList())

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val existingCatalog = dao.listCatalogItems().map {
            ErpNextCatalogItem(
                itemCode = it.itemCode,
                itemName = it.itemName,
                uom = it.uom,
                defaultWarehouse = it.defaultWarehouse,
                unitRate = it.unitRate,
                stockQtyHint = it.stockQtyHint,
                category = it.category,
            )
        }
        val catalogToUse = if (existingCatalog.isEmpty()) {
            dao.upsertCatalogItems(DefaultErpNextCatalog.items.map(::toCatalogEntity))
            DefaultErpNextCatalog.items
        } else {
            existingCatalog
        }
        val loadedAttachments = dao.listAllAttachments().map { it.toDomain() }
        val loadedPendingAttachments = dao.listPendingAttachmentUploads().map {
            PendingAttachmentUpload(
                idempotencyKey = it.idempotencyKey,
                attachmentId = it.attachmentId,
                assetId = it.assetId,
                jobCardId = it.jobCardId,
                payloadJson = it.payloadJson,
                attemptCount = it.attemptCount,
                lastError = it.lastError,
            )
        }
        val loadedRequests = dao.listAllInventoryRequests().map { it.toDomain() }
        val loadedPendingRequests = dao.listPendingInventoryRequests().map {
            PendingInventoryRequestUpload(
                idempotencyKey = it.idempotencyKey,
                requestId = it.requestId,
                jobCardId = it.jobCardId,
                assetId = it.assetId,
                payloadJson = it.payloadJson,
                attemptCount = it.attemptCount,
                lastError = it.lastError,
            )
        }
        synchronized(lock) {
            val fresh = InMemoryInventoryAndAttachmentStore(seedCatalog = emptyList())
            fresh.upsertCatalogItems(catalogToUse)
            loadedAttachments.forEach { fresh.upsertAttachment(it) }
            loadedPendingAttachments.forEach { fresh.enqueuePendingAttachment(it) }
            loadedRequests.forEach { fresh.upsertInventoryRequest(it) }
            loadedPendingRequests.forEach { fresh.enqueuePendingInventoryRequest(it) }
            cache = fresh
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun listAttachments(assetId: String?, jobCardId: String?): List<JobAttachment> =
        synchronized(lock) { cache.listAttachments(assetId, jobCardId) }

    override fun getAttachmentByIdempotency(idempotencyKey: String): JobAttachment? =
        synchronized(lock) { cache.getAttachmentByIdempotency(idempotencyKey) }

    override fun upsertAttachment(attachment: JobAttachment) {
        synchronized(lock) { cache.upsertAttachment(attachment) }
        val entity = attachment.toEntity()
        RoomIoBridge.enqueueWrite { dao.upsertAttachment(entity) }
    }

    override fun listPendingAttachments(): List<PendingAttachmentUpload> =
        synchronized(lock) { cache.listPendingAttachments() }

    override fun enqueuePendingAttachment(item: PendingAttachmentUpload) {
        synchronized(lock) { cache.enqueuePendingAttachment(item) }
        val entity = PendingAttachmentUploadEntity(
            idempotencyKey = item.idempotencyKey,
            attachmentId = item.attachmentId,
            assetId = item.assetId,
            jobCardId = item.jobCardId,
            payloadJson = item.payloadJson,
            attemptCount = item.attemptCount,
            lastError = item.lastError,
        )
        RoomIoBridge.enqueueWrite { dao.enqueuePendingAttachment(entity) }
    }

    override fun markAttachmentSynced(
        idempotencyKey: String,
        remoteUrl: String,
        thumbnailUrl: String,
        serverReceivedAtIsoUtc: String,
    ) {
        val updatedEntity = synchronized(lock) {
            cache.markAttachmentSynced(idempotencyKey, remoteUrl, thumbnailUrl, serverReceivedAtIsoUtc)
            cache.getAttachmentByIdempotency(idempotencyKey)?.toEntity()
        }
        RoomIoBridge.enqueueWrite {
            dao.deletePendingAttachment(idempotencyKey)
            if (updatedEntity != null) dao.upsertAttachment(updatedEntity)
        }
    }

    override fun markAttachmentAttemptFailed(idempotencyKey: String, error: String) {
        val (updatedPending, updatedAttachment) = synchronized(lock) {
            cache.markAttachmentAttemptFailed(idempotencyKey, error)
            val p = cache.listPendingAttachments().firstOrNull { it.idempotencyKey == idempotencyKey }
            val a = cache.getAttachmentByIdempotency(idempotencyKey)?.toEntity()
            p to a
        }
        RoomIoBridge.enqueueWrite {
            if (updatedPending != null) {
                dao.enqueuePendingAttachment(
                    PendingAttachmentUploadEntity(
                        idempotencyKey = updatedPending.idempotencyKey,
                        attachmentId = updatedPending.attachmentId,
                        assetId = updatedPending.assetId,
                        jobCardId = updatedPending.jobCardId,
                        payloadJson = updatedPending.payloadJson,
                        attemptCount = updatedPending.attemptCount,
                        lastError = updatedPending.lastError,
                    ),
                )
            }
            if (updatedAttachment != null) dao.upsertAttachment(updatedAttachment)
        }
    }

    override fun listInventoryRequests(assetId: String?, jobCardId: String?): List<InventoryPartRequest> =
        synchronized(lock) { cache.listInventoryRequests(assetId, jobCardId) }

    override fun getInventoryRequest(requestId: String): InventoryPartRequest? =
        synchronized(lock) { cache.getInventoryRequest(requestId) }

    override fun getInventoryRequestByIdempotency(idempotencyKey: String): InventoryPartRequest? =
        synchronized(lock) { cache.getInventoryRequestByIdempotency(idempotencyKey) }

    override fun upsertInventoryRequest(request: InventoryPartRequest) {
        synchronized(lock) { cache.upsertInventoryRequest(request) }
        val entity = request.toEntity()
        RoomIoBridge.enqueueWrite { dao.upsertInventoryRequest(entity) }
    }

    override fun listPendingInventoryRequests(): List<PendingInventoryRequestUpload> =
        synchronized(lock) { cache.listPendingInventoryRequests() }

    override fun enqueuePendingInventoryRequest(item: PendingInventoryRequestUpload) {
        synchronized(lock) { cache.enqueuePendingInventoryRequest(item) }
        val entity = PendingInventoryRequestEntity(
            idempotencyKey = item.idempotencyKey,
            requestId = item.requestId,
            jobCardId = item.jobCardId,
            assetId = item.assetId,
            payloadJson = item.payloadJson,
            attemptCount = item.attemptCount,
            lastError = item.lastError,
        )
        RoomIoBridge.enqueueWrite { dao.enqueuePendingInventoryRequest(entity) }
    }

    override fun markInventoryRequestSynced(
        idempotencyKey: String,
        serverRequestId: String,
        status: InventoryRequestStatus,
        serverReceivedAtIsoUtc: String,
    ) {
        val updatedEntity = synchronized(lock) {
            cache.markInventoryRequestSynced(idempotencyKey, serverRequestId, status, serverReceivedAtIsoUtc)
            cache.getInventoryRequestByIdempotency(idempotencyKey)?.toEntity()
        }
        RoomIoBridge.enqueueWrite {
            dao.deletePendingInventoryRequest(idempotencyKey)
            if (updatedEntity != null) dao.upsertInventoryRequest(updatedEntity)
        }
    }

    override fun markInventoryRequestAttemptFailed(idempotencyKey: String, error: String) {
        val updatedPending = synchronized(lock) {
            cache.markInventoryRequestAttemptFailed(idempotencyKey, error)
            cache.listPendingInventoryRequests().firstOrNull { it.idempotencyKey == idempotencyKey }
        }
        if (updatedPending != null) {
            RoomIoBridge.enqueueWrite {
                dao.enqueuePendingInventoryRequest(
                    PendingInventoryRequestEntity(
                        idempotencyKey = updatedPending.idempotencyKey,
                        requestId = updatedPending.requestId,
                        jobCardId = updatedPending.jobCardId,
                        assetId = updatedPending.assetId,
                        payloadJson = updatedPending.payloadJson,
                        attemptCount = updatedPending.attemptCount,
                        lastError = updatedPending.lastError,
                    ),
                )
            }
        }
    }

    override fun listCatalogItems(): List<ErpNextCatalogItem> =
        synchronized(lock) { cache.listCatalogItems() }

    override fun upsertCatalogItems(items: List<ErpNextCatalogItem>) {
        synchronized(lock) { cache.upsertCatalogItems(items) }
        val entities = items.map(::toCatalogEntity)
        RoomIoBridge.enqueueWrite { dao.upsertCatalogItems(entities) }
    }

    private fun toCatalogEntity(item: ErpNextCatalogItem) = ErpNextCatalogItemEntity(
        itemCode = item.itemCode,
        itemName = item.itemName,
        uom = item.uom,
        defaultWarehouse = item.defaultWarehouse,
        unitRate = item.unitRate,
        stockQtyHint = item.stockQtyHint,
        category = item.category,
    )
}

data class AttachmentUploadSyncResponse(
    val attachmentId: String,
    val remoteUrl: String,
    val thumbnailUrl: String,
    val serverReceivedAtIsoUtc: String,
    val duplicate: Boolean,
)

data class InventoryRequestSyncResponse(
    val requestId: String,
    val status: InventoryRequestStatus,
    val serverReceivedAtIsoUtc: String,
    val duplicate: Boolean,
)

data class InventorySyncFlushReport(
    val attachmentsSynced: Int,
    val attachmentsFailed: Int,
    val requestsSynced: Int,
    val requestsFailed: Int,
    val remainingPendingCount: Int,
)

interface InventoryAndAttachmentApiTransport {
    fun uploadAttachment(
        payloadJson: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): AttachmentUploadSyncResponse

    fun postInventoryRequest(
        payloadJson: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): InventoryRequestSyncResponse

    fun fetchAttachments(
        assetId: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
        adminApiKey: String? = null,
    ): List<JobAttachment> = emptyList()

    fun fetchInventoryRequests(
        assetId: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
        adminApiKey: String? = null,
    ): List<InventoryPartRequest> = emptyList()
}

class OkHttpInventoryAndAttachmentApiTransport(
    private val baseUrl: String,
    private val httpClient: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    private val appContext: Context? = null,
) : InventoryAndAttachmentApiTransport {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun uploadAttachment(
        payloadJson: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): AttachmentUploadSyncResponse {
        val obj = JSONObject(payloadJson)
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("idempotency_key", obj.getString("idempotency_key"))
            .addFormDataPart("asset_id", obj.getString("asset_id"))
            .addFormDataPart("photo_tag", obj.optString("photo_tag", "General"))
            .addFormDataPart("caption", obj.optString("caption", ""))
            .addFormDataPart("visibility", obj.optString("visibility", "Shared_Asset_Thread"))
            .addFormDataPart("monotonic_elapsed_ms", obj.optLong("monotonic_elapsed_ms", 0L).toString())

        obj.optString("job_card_id").takeIf { it.isNotBlank() }?.let {
            multipart.addFormDataPart("job_card_id", it)
        }
        val localUri = obj.optString("local_file_uri").takeIf { it.isNotBlank() }
        val compressedUri = obj.optString("compressed_file_uri").takeIf { it.isNotBlank() }
        localUri?.let {
            multipart.addFormDataPart("local_file_uri", it)
        }
        compressedUri?.let {
            multipart.addFormDataPart("compressed_file_uri", it)
        }
        obj.optString("captured_at_device").takeIf { it.isNotBlank() }?.let {
            multipart.addFormDataPart("captured_at_device", it)
        }
        val readableUri = if (BackendMediaClient.hasReadableLocalPhoto(compressedUri, appContext)) {
            compressedUri
        } else {
            localUri
        }
        val (mediaBytes, safeExt, mimeType) = BackendMediaClient.readMediaBytes(
            uriOrPath = readableUri,
            context = appContext,
        ) ?: BackendMediaClient.readImageBytes(
            uriOrPath = readableUri,
            context = appContext,
        )
        multipart.addFormDataPart(
            "file",
            "${obj.optString("attachment_id", "media")}.$safeExt",
            mediaBytes.toRequestBody(mimeType.toMediaType()),
        )

        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/chat/attachments")
            .post(multipart.build())
        applyAuthHeaders(reqBuilder, accessToken, deviceId, adminApiKey)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} uploading attachment: $raw")
            }
            val parsed = JSONObject(raw)
            val att = parsed.getJSONObject("attachment")
            val attId = att.getString("attachment_id")
            val resolvedRemote = BackendMediaClient.resolveAttachmentContentUrl(
                attachmentId = attId,
                remoteUrl = att.optString("remote_url"),
                baseUrl = baseUrl,
            )
            val resolvedThumb = BackendMediaClient.resolveAttachmentContentUrl(
                attachmentId = attId,
                remoteUrl = att.optString("thumbnail_url"),
                baseUrl = baseUrl,
            )
            return AttachmentUploadSyncResponse(
                attachmentId = attId,
                remoteUrl = resolvedRemote,
                thumbnailUrl = resolvedThumb,
                serverReceivedAtIsoUtc = att.optString("server_received_at", parsed.optString("server_time_utc")),
                duplicate = parsed.optBoolean("duplicate", false),
            )
        }
    }

    override fun postInventoryRequest(
        payloadJson: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): InventoryRequestSyncResponse {
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/inventory-requests")
            .post(payloadJson.toRequestBody(jsonMediaType))
        applyAuthHeaders(reqBuilder, accessToken, deviceId, adminApiKey)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} posting inventory request: $raw")
            }
            val parsed = JSONObject(raw)
            val reqObj = parsed.getJSONObject("request")
            return InventoryRequestSyncResponse(
                requestId = reqObj.getString("request_id"),
                status = InventoryRequestStatus.fromWireName(reqObj.optString("status", "Pending_Inventory_Approval")),
                serverReceivedAtIsoUtc = reqObj.optString("server_received_at", parsed.optString("server_time_utc")),
                duplicate = parsed.optBoolean("duplicate", false),
            )
        }
    }

    private fun applyAuthHeaders(
        builder: Request.Builder,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ) {
        if (!accessToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        if (!deviceId.isNullOrBlank()) {
            builder.header("X-Device-Id", deviceId)
        }
        if (!adminApiKey.isNullOrBlank()) {
            builder.header("X-Admin-Key", adminApiKey)
        }
    }

    override fun fetchAttachments(
        assetId: String?,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): List<JobAttachment> {
        val qs = assetId?.takeIf { it.isNotBlank() }?.let { "?asset_id=$it" }.orEmpty()
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/chat/attachments$qs")
            .get()
        applyAuthHeaders(reqBuilder, accessToken, deviceId, adminApiKey)
        return runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("attachments") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val attId = o.optString("attachment_id", o.optString("id"))
                        if (attId.isBlank()) continue
                        add(
                            JobAttachment(
                                attachmentId = attId,
                                idempotencyKey = o.optString("idempotency_key", attId),
                                assetId = o.optString("asset_id", assetId.orEmpty()),
                                jobCardId = o.optString("job_card_id").takeIf { it.isNotBlank() && it != "null" },
                                chatMessageId = o.optString("chat_message_id").takeIf { it.isNotBlank() && it != "null" },
                                uploadedById = o.optString("uploaded_by_id", "ops"),
                                uploadedByRole = o.optString("uploaded_by_role", "Technician"),
                                photoTag = PhotoTag.fromWireName(o.optString("photo_tag", "General")),
                                caption = o.optString("caption", ""),
                                localFileUri = o.optString("local_file_uri").takeIf { it.isNotBlank() && it != "null" },
                                compressedFileUri = o.optString("compressed_file_uri").takeIf { it.isNotBlank() && it != "null" },
                                remoteUrl = BackendMediaClient.resolveAttachmentContentUrl(
                                    attachmentId = attId,
                                    remoteUrl = o.optString("remote_url").takeIf { it.isNotBlank() && it != "null" },
                                    baseUrl = baseUrl,
                                ),
                                thumbnailUrl = BackendMediaClient.resolveAttachmentContentUrl(
                                    attachmentId = attId,
                                    remoteUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" },
                                    baseUrl = baseUrl,
                                ),
                                fileSizeBytes = o.optInt("file_size_bytes", 0),
                                sha256Hash = o.optString("sha256_hash").takeIf { it.isNotBlank() && it != "null" },
                                visibility = AttachmentVisibility.fromWireName(o.optString("visibility", "Shared_Asset_Thread")),
                                capturedAtDeviceIsoUtc = o.optString("captured_at_device", o.optString("server_received_at", "")),
                                monotonicElapsedMs = o.optLong("monotonic_elapsed_ms", 0L),
                                serverReceivedAtIsoUtc = o.optString("server_received_at").takeIf { it.isNotBlank() && it != "null" },
                                uploadStatus = AttachmentUploadStatus.SYNCED,
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun fetchInventoryRequests(
        assetId: String?,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ): List<InventoryPartRequest> {
        val qs = assetId?.takeIf { it.isNotBlank() }?.let { "?asset_id=$it" }.orEmpty()
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/inventory-requests$qs")
            .get()
        applyAuthHeaders(reqBuilder, accessToken, deviceId, adminApiKey)
        return runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("requests") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val reqId = o.optString("request_id", o.optString("id"))
                        if (reqId.isBlank()) continue
                        val linesArr = o.optJSONArray("lines") ?: JSONArray()
                        val lines = buildList {
                            for (j in 0 until linesArr.length()) {
                                val lo = linesArr.getJSONObject(j)
                                add(
                                    InventoryRequestLine(
                                        lineId = lo.optString("line_id", "line-$j"),
                                        erpnextItemCode = lo.optString("erpnext_item_code").takeIf { it.isNotBlank() && it != "null" },
                                        itemName = lo.optString("item_name", ""),
                                        requestedQty = lo.optDouble("requested_qty", 1.0),
                                        approvedQty = if (lo.isNull("approved_qty")) null else lo.optDouble("approved_qty").takeIf { !it.isNaN() },
                                        uom = lo.optString("uom", "Nos"),
                                        warehouse = lo.optString("warehouse", "Main Depot - PURV"),
                                        unitRateHint = lo.optDouble("unit_rate_hint", 0.0),
                                        isCustomUnlistedItem = lo.optBoolean("is_custom_unlisted_item", false),
                                        coverageHint = CoverageReason.fromWireName(lo.optString("coverage_hint", "Billable")),
                                        substitutedItemCode = lo.optString("substituted_item_code").takeIf { it.isNotBlank() && it != "null" },
                                        substitutionNote = lo.optString("substitution_note", ""),
                                    ),
                                )
                            }
                        }
                        val photosArr = o.optJSONArray("reference_photo_ids") ?: JSONArray()
                        val photoIds = List(photosArr.length()) { idx -> photosArr.optString(idx) }.filter { it.isNotBlank() }
                        add(
                            InventoryPartRequest(
                                requestId = reqId,
                                idempotencyKey = o.optString("idempotency_key", reqId),
                                jobCardId = o.optString("job_card_id", ""),
                                assetId = o.optString("asset_id", assetId.orEmpty()),
                                chatMessageId = o.optString("chat_message_id").takeIf { it.isNotBlank() && it != "null" },
                                requestedByTechId = o.optString("requested_by_tech_id", ""),
                                requestedByName = o.optString("requested_by_name", "Technician"),
                                urgency = InventoryRequestUrgency.fromWireName(o.optString("urgency", "Immediate_On_Site")),
                                fulfillmentMode = InventoryFulfillmentMode.fromWireName(o.optString("fulfillment_mode", "Tech_Pickup")),
                                notes = o.optString("notes", ""),
                                referencePhotoIds = photoIds,
                                lines = lines,
                                status = InventoryRequestStatus.fromWireName(o.optString("status", "Pending_Inventory_Approval")),
                                reviewedByInventoryManagerId = o.optString("reviewed_by_inventory_manager_id").takeIf { it.isNotBlank() && it != "null" },
                                reviewedAtIsoUtc = o.optString("reviewed_at").takeIf { it.isNotBlank() && it != "null" },
                                reviewNotes = o.optString("review_notes", ""),
                                erpnextMaterialRequestId = o.optString("erpnext_material_request_id").takeIf { it.isNotBlank() && it != "null" },
                                erpnextStockEntryId = o.optString("erpnext_stock_entry_id").takeIf { it.isNotBlank() && it != "null" },
                                createdAtDeviceIsoUtc = o.optString("created_at_device", o.optString("server_received_at", "")),
                                serverReceivedAtIsoUtc = o.optString("server_received_at").takeIf { it.isNotBlank() && it != "null" },
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}

interface InventorySyncScheduler {
    fun scheduleSync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String? = null,
    )
}

object NoOpInventorySyncScheduler : InventorySyncScheduler {
    override fun scheduleSync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ) = Unit
}

class WorkManagerInventorySyncScheduler(
    private val context: Context,
) : InventorySyncScheduler {
    override fun scheduleSync(
        baseUrl: String,
        accessToken: String?,
        deviceId: String?,
        adminApiKey: String?,
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        // Do not store bearer tokens or API keys in unencrypted WorkManager inputData;
        // AttachmentAndInventorySyncWorker reads fresh rotated credentials from EncryptedTokenStore.
        val request = OneTimeWorkRequestBuilder<AttachmentAndInventorySyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    AttachmentAndInventorySyncWorker.KEY_BASE_URL to baseUrl,
                    AttachmentAndInventorySyncWorker.KEY_DEVICE_ID to (deviceId ?: ""),
                ),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            AttachmentAndInventorySyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}

class AttachmentAndInventorySyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val baseUrl = inputData.getString(KEY_BASE_URL)?.takeIf { it.isNotBlank() } ?: return@withContext Result.success()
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
        val adminKey = inputData.getString(KEY_ADMIN_KEY)?.takeIf { it.isNotBlank() }

        val db = PurveyorInventoryDatabase.getInstance(applicationContext)
        val store = RoomInventoryAndAttachmentStore(db.inventoryDao())
        store.preloadOnIo()
        val repo = InventoryAndAttachmentRepository(
            store = store,
            apiTransport = OkHttpInventoryAndAttachmentApiTransport(
                baseUrl = baseUrl,
                httpClient = authClient,
                appContext = applicationContext,
            ),
        )
        val report = repo.flushPendingQueue(
            accessToken = accessToken,
            deviceId = deviceId,
            adminApiKey = adminKey,
        )
        store.awaitPendingWrites()
        if (report.attachmentsSynced > 0 || report.requestsSynced > 0) {
            PurveyorSyncEventBus.notifyWorkerSynced("inventory")
        }
        if (report.attachmentsFailed > 0 || report.requestsFailed > 0) Result.retry() else Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "purveyor_attachments_and_inventory_sync"
        const val KEY_BASE_URL = "base_url"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_ADMIN_KEY = "admin_key"
    }
}

/**
 * Offline-first repository coordinating:
 * 1. Job photo compression, Room queueing, chat `PHOTO_NOTE` mirroring, and visibility redaction.
 * 2. Local ERPNext item catalog search & `InventoryPartRequest` creation + chat `INVENTORY_REQUEST_CARD` posting.
 * 3. Inventory Manager approval/partial-approval/dispatch with idempotent ERPNext `Material Request` tracking.
 * 4. One-tap carry-over of approved lines to Job Card `Parts Used`.
 */
class InventoryAndAttachmentRepository(
    private val store: InventoryAndAttachmentStore,
    private val chatRepository: AssetChatRepository? = null,
    private val apiTransport: InventoryAndAttachmentApiTransport? = null,
    private val syncScheduler: InventorySyncScheduler = NoOpInventorySyncScheduler,
    private val syncBaseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
) {
    fun searchCatalog(query: String): List<ErpNextCatalogItem> {
        val q = query.trim().lowercase(Locale.US)
        val all = store.listCatalogItems()
        if (q.isBlank()) return all
        return all.filter {
            it.itemName.lowercase(Locale.US).contains(q) ||
                it.itemCode.lowercase(Locale.US).contains(q) ||
                it.category.lowercase(Locale.US).contains(q)
        }
    }

    fun listAttachmentsForViewer(
        viewerRole: ChatViewerRole,
        scopedAssetId: String?,
        assetId: String? = null,
        jobCardId: String? = null,
    ): List<JobAttachment> {
        val raw = store.listAttachments(assetId = assetId, jobCardId = jobCardId)
        return InventoryVisibilityFilter.filterAttachmentsForViewer(raw, viewerRole, scopedAssetId)
    }

    fun queueJobPhotoAttachment(
        assetId: String,
        jobCardId: String?,
        viewerRole: ChatViewerRole,
        actorId: String,
        actorName: String,
        photoTag: PhotoTag,
        caption: String,
        localFileUri: String,
        requestedVisibility: AttachmentVisibility,
        capturedAtDeviceIsoUtc: String,
        monotonicElapsedMs: Long,
        rawBytes: ByteArray = localFileUri.toByteArray(Charsets.UTF_8),
        idempotencyKey: String = "att-${UUID.randomUUID().toString().take(12)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): JobAttachment {
        // Idempotent check
        store.getAttachmentByIdempotency(idempotencyKey)?.let { return it }

        // Operators / Client_Signers can never mark photos Internal_Ops_Only
        val effectiveVisibility = if (viewerRole.isSingleAssetScoped) {
            AttachmentVisibility.SHARED_ASSET_THREAD
        } else {
            requestedVisibility
        }
        val compressed = ImageCompressionHelper.prepareForOfflineQueue(localFileUri, rawBytes)
        val attachmentId = "att-${UUID.randomUUID().toString().take(10)}"
        val chatMessageId = "msg-att-$attachmentId"

        val attachment = JobAttachment(
            attachmentId = attachmentId,
            idempotencyKey = idempotencyKey,
            assetId = assetId,
            jobCardId = jobCardId,
            chatMessageId = chatMessageId,
            uploadedById = actorId,
            uploadedByRole = viewerRole.wireName,
            photoTag = photoTag,
            caption = caption,
            localFileUri = localFileUri,
            compressedFileUri = compressed.compressedUri,
            fileSizeBytes = compressed.fileSizeBytes,
            sha256Hash = compressed.sha256Hash,
            visibility = effectiveVisibility,
            capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
            monotonicElapsedMs = monotonicElapsedMs,
            uploadStatus = AttachmentUploadStatus.QUEUED,
        )
        store.upsertAttachment(attachment)

        val payloadJson = JSONObject()
            .put("attachment_id", attachment.attachmentId)
            .put("idempotency_key", attachment.idempotencyKey)
            .put("asset_id", attachment.assetId)
            .put("job_card_id", attachment.jobCardId)
            .put("photo_tag", attachment.photoTag.wireName)
            .put("caption", attachment.caption)
            .put("visibility", attachment.visibility.wireName)
            .put("local_file_uri", attachment.localFileUri)
            .put("compressed_file_uri", attachment.compressedFileUri)
            .put("captured_at_device", attachment.capturedAtDeviceIsoUtc)
            .put("monotonic_elapsed_ms", attachment.monotonicElapsedMs)
            .toString()

        store.enqueuePendingAttachment(
            PendingAttachmentUpload(
                idempotencyKey = attachment.idempotencyKey,
                attachmentId = attachment.attachmentId,
                assetId = attachment.assetId,
                jobCardId = attachment.jobCardId,
                payloadJson = payloadJson,
            ),
        )

        // Mirror immediately into Asset Chat thread so users see offline photo card right away
        chatRepository?.let { chat ->
            chat.ensureChannel(assetId = assetId)
            val msg = InventoryChatCardFactory.toPhotoNoteMessage(attachment, senderName = actorName)
            chat.saveEngineMessage(msg)
        }

        syncScheduler.scheduleSync(syncBaseUrl, accessToken, deviceId)
        return attachment
    }

    fun queueInventoryPartRequest(
        jobCardId: String,
        assetId: String,
        requestedByTechId: String,
        requestedByName: String,
        urgency: InventoryRequestUrgency,
        fulfillmentMode: InventoryFulfillmentMode,
        notes: String,
        referencePhotoIds: List<String>,
        lines: List<InventoryRequestLine>,
        createdAtDeviceIsoUtc: String,
        idempotencyKey: String = "invreq-${UUID.randomUUID().toString().take(12)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): InventoryPartRequest {
        require(lines.isNotEmpty()) { "At least one inventory line item is required" }
        store.getInventoryRequestByIdempotency(idempotencyKey)?.let { return it }

        val requestId = "invreq-${UUID.randomUUID().toString().take(10)}"
        val cardIdem = "invreq-card-$idempotencyKey"
        val initialRequest = InventoryPartRequest(
            requestId = requestId,
            idempotencyKey = idempotencyKey,
            jobCardId = jobCardId,
            assetId = assetId,
            chatMessageId = "msg-inv-${cardIdem.takeLast(12)}",
            requestedByTechId = requestedByTechId,
            requestedByName = requestedByName,
            urgency = urgency,
            fulfillmentMode = fulfillmentMode,
            notes = notes,
            referencePhotoIds = referencePhotoIds,
            lines = lines,
            status = InventoryRequestStatus.QUEUED_OFFLINE,
            createdAtDeviceIsoUtc = createdAtDeviceIsoUtc,
        )
        store.upsertInventoryRequest(initialRequest)

        val linesArray = JSONArray().apply {
            lines.forEach { line ->
                put(
                    JSONObject()
                        .put("line_id", line.lineId)
                        .put("erpnext_item_code", line.erpnextItemCode)
                        .put("item_name", line.itemName)
                        .put("requested_qty", line.requestedQty)
                        .put("uom", line.uom)
                        .put("warehouse", line.warehouse)
                        .put("unit_rate_hint", line.unitRateHint)
                        .put("is_custom_unlisted_item", line.isCustomUnlistedItem)
                        .put("coverage_hint", line.coverageHint.wireName),
                )
            }
        }
        val refPhotos = JSONArray().apply { referencePhotoIds.forEach { put(it) } }
        val payloadJson = JSONObject()
            .put("idempotency_key", idempotencyKey)
            .put("job_card_id", jobCardId)
            .put("asset_id", assetId)
            .put("urgency", urgency.wireName)
            .put("fulfillment_mode", fulfillmentMode.wireName)
            .put("notes", notes)
            .put("reference_photo_ids", refPhotos)
            .put("lines", linesArray)
            .put("created_at_device", createdAtDeviceIsoUtc)
            .toString()

        store.enqueuePendingInventoryRequest(
            PendingInventoryRequestUpload(
                idempotencyKey = idempotencyKey,
                requestId = requestId,
                jobCardId = jobCardId,
                assetId = assetId,
                payloadJson = payloadJson,
            ),
        )

        // Post actionable INVENTORY_REQUEST_CARD into Job Card chat thread immediately
        chatRepository?.let { chat ->
            chat.ensureChannel(assetId = assetId)
            val cardMsg = InventoryChatCardFactory.toInventoryRequestCardMessage(
                request = initialRequest,
                senderType = ChatSenderType.HUMAN_TECH,
                senderId = requestedByTechId,
                senderName = requestedByName,
                senderBadge = "Tech",
                occurredAtIsoUtc = createdAtDeviceIsoUtc,
                cardIdempotencyKey = cardIdem,
                isUpdate = false,
            )
            chat.saveEngineMessage(cardMsg)
        }

        syncScheduler.scheduleSync(syncBaseUrl, accessToken, deviceId)
        return initialRequest
    }

    /**
     * Applies an Inventory Manager or Admin decision (`Approve`, `Partially_Approve`,
     * `Ready_For_Pickup`, `Dispatched`, `Fulfilled_On_Job`, `Reject`), idempotently allocates an
     * ERPNext `Material Request` ID (`MR-PURV-...`) on approval, and posts an updated
     * `INVENTORY_REQUEST_CARD` into the Job Card's chat thread.
     */
    fun applyInventoryManagerDecision(
        requestId: String,
        action: InventoryDecisionAction,
        reviewerRole: ChatViewerRole,
        reviewerId: String,
        reviewerName: String,
        reviewNotes: String,
        reviewedAtIsoUtc: String,
        warehouse: String? = null,
        lineDecisions: List<InventoryLineDecision> = emptyList(),
        createErpNextMaterialRequest: Boolean = true,
    ): InventoryPartRequest {
        require(reviewerRole == ChatViewerRole.INVENTORY_MANAGER || reviewerRole == ChatViewerRole.ADMIN) {
            "Only Inventory Manager or Admin can review inventory requests"
        }
        val existing = store.getInventoryRequest(requestId)
            ?: throw IllegalArgumentException("Inventory request $requestId not found")
        val byLineId = lineDecisions.associateBy { it.lineId }

        val updatedLines = existing.lines.map { line ->
            val ld = byLineId[line.lineId]
            val newApproved = when {
                action == InventoryDecisionAction.REJECT -> 0.0
                ld?.approvedQty != null -> ld.approvedQty
                action == InventoryDecisionAction.APPROVE && line.approvedQty == null -> line.requestedQty
                (action == InventoryDecisionAction.READY_FOR_PICKUP ||
                    action == InventoryDecisionAction.DISPATCHED ||
                    action == InventoryDecisionAction.FULFILLED_ON_JOB) && line.approvedQty == null -> line.requestedQty
                else -> line.approvedQty
            }
            line.copy(
                approvedQty = newApproved,
                warehouse = ld?.warehouse?.takeIf { it.isNotBlank() } ?: warehouse ?: line.warehouse,
                substitutedItemCode = ld?.substitutedItemCode?.takeIf { it.isNotBlank() } ?: line.substitutedItemCode,
                substitutionNote = ld?.substitutionNote ?: line.substitutionNote,
            )
        }

        val newStatus = when (action) {
            InventoryDecisionAction.APPROVE -> InventoryRequestStatus.APPROVED
            InventoryDecisionAction.PARTIALLY_APPROVE -> InventoryRequestStatus.PARTIALLY_APPROVED
            InventoryDecisionAction.READY_FOR_PICKUP -> InventoryRequestStatus.READY_FOR_PICKUP
            InventoryDecisionAction.DISPATCHED -> InventoryRequestStatus.DISPATCHED
            InventoryDecisionAction.FULFILLED_ON_JOB -> InventoryRequestStatus.FULFILLED_ON_JOB
            InventoryDecisionAction.REJECT -> InventoryRequestStatus.REJECTED
        }

        // Idempotent ERPNext Material Request ID (created once per requestId, never duplicated)
        val hasApprovedStockCode = updatedLines.any {
            it.effectiveApprovedQty > 0.0 &&
                (!it.substitutedItemCode.isNullOrBlank() || !it.erpnextItemCode.isNullOrBlank())
        }
        val erpnextMrId = existing.erpnextMaterialRequestId ?: if (
            createErpNextMaterialRequest && newStatus.isCarryOverEligible && hasApprovedStockCode
        ) {
            "MR-PURV-${requestId.takeLast(8).uppercase(Locale.US)}"
        } else {
            null
        }

        val updated = existing.copy(
            lines = updatedLines,
            status = newStatus,
            reviewedByInventoryManagerId = reviewerId,
            reviewedAtIsoUtc = reviewedAtIsoUtc,
            reviewNotes = reviewNotes,
            erpnextMaterialRequestId = erpnextMrId,
        )
        store.upsertInventoryRequest(updated)

        chatRepository?.let { chat ->
            chat.ensureChannel(assetId = updated.assetId)
            val cardMsg = InventoryChatCardFactory.toInventoryRequestCardMessage(
                request = updated,
                senderType = if (reviewerRole == ChatViewerRole.ADMIN) {
                    ChatSenderType.HUMAN_ADMIN
                } else {
                    ChatSenderType.HUMAN_INVENTORY_MANAGER
                },
                senderId = reviewerId,
                senderName = reviewerName,
                senderBadge = if (reviewerRole == ChatViewerRole.ADMIN) "Admin" else "Inventory",
                occurredAtIsoUtc = reviewedAtIsoUtc,
                cardIdempotencyKey = "invdec-${updated.requestId}-${newStatus.wireName}-${UUID.randomUUID().toString().take(6)}",
                isUpdate = true,
            )
            chat.saveEngineMessage(cardMsg)
        }
        return updated
    }

    fun listInventoryRequests(
        assetId: String? = null,
        jobCardId: String? = null,
    ): List<InventoryPartRequest> = store.listInventoryRequests(assetId = assetId, jobCardId = jobCardId)

    fun approvedPartsForJobCard(jobCardId: String): List<PartUsedItem> =
        InventoryToJobCardMapper.toPartsUsedItems(store.listInventoryRequests(jobCardId = jobCardId))

    fun pendingSyncCount(): Int =
        store.listPendingAttachments().size + store.listPendingInventoryRequests().size

    fun flushPendingQueue(
        accessToken: String? = null,
        deviceId: String? = null,
        adminApiKey: String? = null,
    ): InventorySyncFlushReport {
        val transport = apiTransport ?: return InventorySyncFlushReport(
            attachmentsSynced = 0,
            attachmentsFailed = 0,
            requestsSynced = 0,
            requestsFailed = 0,
            remainingPendingCount = pendingSyncCount(),
        )
        var attSynced = 0
        var attFailed = 0
        for (item in store.listPendingAttachments()) {
            try {
                val resp = transport.uploadAttachment(item.payloadJson, accessToken, deviceId, adminApiKey)
                store.markAttachmentSynced(
                    idempotencyKey = item.idempotencyKey,
                    remoteUrl = resp.remoteUrl,
                    thumbnailUrl = resp.thumbnailUrl,
                    serverReceivedAtIsoUtc = resp.serverReceivedAtIsoUtc,
                )
                val syncedAtt = store.getAttachmentByIdempotency(item.idempotencyKey)
                if (syncedAtt != null && chatRepository != null) {
                    val msgKey = "att-msg-${item.idempotencyKey}"
                    val existingMsg = chatRepository.store.getMessageByIdempotencyKey(msgKey)
                    val senderName = existingMsg?.senderName ?: syncedAtt.uploadedById
                    val updatedMsg = InventoryChatCardFactory.toPhotoNoteMessage(
                        attachment = syncedAtt,
                        senderName = senderName,
                    ).copy(
                        messageId = existingMsg?.messageId
                            ?: (syncedAtt.chatMessageId ?: "msg-att-${syncedAtt.attachmentId}"),
                    )
                    chatRepository.store.upsertMessage(updatedMsg)
                }
                attSynced++
            } catch (ex: Exception) {
                store.markAttachmentAttemptFailed(item.idempotencyKey, ex.message ?: "Upload failed")
                attFailed++
            }
        }
        var reqSynced = 0
        var reqFailed = 0
        for (item in store.listPendingInventoryRequests()) {
            try {
                val resp = transport.postInventoryRequest(item.payloadJson, accessToken, deviceId, adminApiKey)
                store.markInventoryRequestSynced(
                    idempotencyKey = item.idempotencyKey,
                    serverRequestId = resp.requestId,
                    status = resp.status,
                    serverReceivedAtIsoUtc = resp.serverReceivedAtIsoUtc,
                )
                reqSynced++
            } catch (ex: Exception) {
                store.markInventoryRequestAttemptFailed(item.idempotencyKey, ex.message ?: "Request sync failed")
                reqFailed++
            }
        }
        return InventorySyncFlushReport(
            attachmentsSynced = attSynced,
            attachmentsFailed = attFailed,
            requestsSynced = reqSynced,
            requestsFailed = reqFailed,
            remainingPendingCount = pendingSyncCount(),
        )
    }

    fun syncFromBackend(
        accessToken: String? = null,
        deviceId: String? = null,
        assetId: String? = null,
        adminApiKey: String? = null,
    ): Pair<Int, Int> {
        val transport = apiTransport ?: return 0 to 0
        val attachments = transport.fetchAttachments(
            assetId = assetId,
            accessToken = accessToken,
            deviceId = deviceId,
            adminApiKey = adminApiKey,
        )
        attachments.forEach { store.upsertAttachment(it) }
        val requests = transport.fetchInventoryRequests(
            assetId = assetId,
            accessToken = accessToken,
            deviceId = deviceId,
            adminApiKey = adminApiKey,
        )
        requests.forEach { store.upsertInventoryRequest(it) }
        return attachments.size to requests.size
    }
}

// --- Entity <-> Domain Mappers ---

private fun JobAttachment.toEntity(): JobAttachmentEntity = JobAttachmentEntity(
    attachmentId = attachmentId,
    idempotencyKey = idempotencyKey,
    assetId = assetId,
    jobCardId = jobCardId,
    chatMessageId = chatMessageId,
    uploadedById = uploadedById,
    uploadedByRole = uploadedByRole,
    photoTagWireName = photoTag.wireName,
    caption = caption,
    localFileUri = localFileUri,
    compressedFileUri = compressedFileUri,
    remoteUrl = remoteUrl,
    thumbnailUrl = thumbnailUrl,
    fileSizeBytes = fileSizeBytes,
    sha256Hash = sha256Hash,
    visibilityWireName = visibility.wireName,
    capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
    monotonicElapsedMs = monotonicElapsedMs,
    serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
    uploadStatusWireName = uploadStatus.wireName,
)

private fun JobAttachmentEntity.toDomain(): JobAttachment = JobAttachment(
    attachmentId = attachmentId,
    idempotencyKey = idempotencyKey,
    assetId = assetId,
    jobCardId = jobCardId,
    chatMessageId = chatMessageId,
    uploadedById = uploadedById,
    uploadedByRole = uploadedByRole,
    photoTag = PhotoTag.fromWireName(photoTagWireName),
    caption = caption,
    localFileUri = localFileUri,
    compressedFileUri = compressedFileUri,
    remoteUrl = remoteUrl,
    thumbnailUrl = thumbnailUrl,
    fileSizeBytes = fileSizeBytes,
    sha256Hash = sha256Hash,
    visibility = AttachmentVisibility.fromWireName(visibilityWireName),
    capturedAtDeviceIsoUtc = capturedAtDeviceIsoUtc,
    monotonicElapsedMs = monotonicElapsedMs,
    serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
    uploadStatus = AttachmentUploadStatus.fromWireName(uploadStatusWireName),
)

private fun InventoryPartRequest.toEntity(): InventoryPartRequestEntity {
    val refArr = JSONArray().apply { referencePhotoIds.forEach { put(it) } }
    val linesArr = JSONArray().apply {
        lines.forEach { line ->
            put(
                JSONObject()
                    .put("lineId", line.lineId)
                    .put("erpnextItemCode", line.erpnextItemCode)
                    .put("itemName", line.itemName)
                    .put("requestedQty", line.requestedQty)
                    .put("approvedQty", line.approvedQty)
                    .put("uom", line.uom)
                    .put("warehouse", line.warehouse)
                    .put("unitRateHint", line.unitRateHint)
                    .put("isCustomUnlistedItem", line.isCustomUnlistedItem)
                    .put("coverageHint", line.coverageHint.wireName)
                    .put("substitutedItemCode", line.substitutedItemCode)
                    .put("substitutionNote", line.substitutionNote),
            )
        }
    }
    return InventoryPartRequestEntity(
        requestId = requestId,
        idempotencyKey = idempotencyKey,
        jobCardId = jobCardId,
        assetId = assetId,
        chatMessageId = chatMessageId,
        requestedByTechId = requestedByTechId,
        requestedByName = requestedByName,
        urgencyWireName = urgency.wireName,
        fulfillmentModeWireName = fulfillmentMode.wireName,
        notes = notes,
        referencePhotoIdsJson = refArr.toString(),
        linesJson = linesArr.toString(),
        statusWireName = status.wireName,
        reviewedByInventoryManagerId = reviewedByInventoryManagerId,
        reviewedAtIsoUtc = reviewedAtIsoUtc,
        reviewNotes = reviewNotes,
        erpnextMaterialRequestId = erpnextMaterialRequestId,
        erpnextStockEntryId = erpnextStockEntryId,
        createdAtDeviceIsoUtc = createdAtDeviceIsoUtc,
        serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
    )
}

private fun InventoryPartRequestEntity.toDomain(): InventoryPartRequest {
    val refIds = mutableListOf<String>()
    runCatching {
        val arr = JSONArray(referencePhotoIdsJson)
        for (i in 0 until arr.length()) refIds += arr.getString(i)
    }
    val parsedLines = mutableListOf<InventoryRequestLine>()
    runCatching {
        val arr = JSONArray(linesJson)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val approvedVal = if (o.has("approvedQty") && !o.isNull("approvedQty")) {
                o.optDouble("approvedQty").takeIf { !it.isNaN() }
            } else {
                null
            }
            val covWire = o.optString("coverageHint", "Billable")
            val cov = CoverageReason.entries.firstOrNull {
                it.wireName.equals(covWire, ignoreCase = true)
            } ?: CoverageReason.BILLABLE
            parsedLines += InventoryRequestLine(
                lineId = o.getString("lineId"),
                erpnextItemCode = o.optString("erpnextItemCode").takeIf { it.isNotBlank() && it != "null" },
                itemName = o.getString("itemName"),
                requestedQty = o.optDouble("requestedQty", 1.0),
                approvedQty = approvedVal,
                uom = o.optString("uom", "Nos"),
                warehouse = o.optString("warehouse", "Main Depot - PURV"),
                unitRateHint = o.optDouble("unitRateHint", 0.0),
                isCustomUnlistedItem = o.optBoolean("isCustomUnlistedItem", false),
                coverageHint = cov,
                substitutedItemCode = o.optString("substitutedItemCode").takeIf { it.isNotBlank() && it != "null" },
                substitutionNote = o.optString("substitutionNote", ""),
            )
        }
    }
    return InventoryPartRequest(
        requestId = requestId,
        idempotencyKey = idempotencyKey,
        jobCardId = jobCardId,
        assetId = assetId,
        chatMessageId = chatMessageId,
        requestedByTechId = requestedByTechId,
        requestedByName = requestedByName,
        urgency = InventoryRequestUrgency.fromWireName(urgencyWireName),
        fulfillmentMode = InventoryFulfillmentMode.fromWireName(fulfillmentModeWireName),
        notes = notes,
        referencePhotoIds = refIds,
        lines = parsedLines,
        status = InventoryRequestStatus.fromWireName(statusWireName),
        reviewedByInventoryManagerId = reviewedByInventoryManagerId,
        reviewedAtIsoUtc = reviewedAtIsoUtc,
        reviewNotes = reviewNotes,
        erpnextMaterialRequestId = erpnextMaterialRequestId,
        erpnextStockEntryId = erpnextStockEntryId,
        createdAtDeviceIsoUtc = createdAtDeviceIsoUtc,
        serverReceivedAtIsoUtc = serverReceivedAtIsoUtc,
    )
}
