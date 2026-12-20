package com.purveyor.ops.chat.data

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
import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.chat.domain.LocalEngineChatCardFactory
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.PurveyorSyncEventBus
import com.purveyor.ops.persistence.RoomIoBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@Entity(tableName = "asset_chat_channels")
data class AssetChatChannelEntity(
    @PrimaryKey val channelId: String,
    val assetId: String,
    val channelName: String,
    val siteName: String,
    val systemType: String,
    val lastMessageAtIsoUtc: String?,
    val unreadAlertCount: Int,
)

@Entity(
    tableName = "chat_messages",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["channelId", "occurredAtDeviceIsoUtc"]),
        Index(value = ["jobCardId"]),
    ],
)
data class ChatMessageEntity(
    @PrimaryKey val messageId: String,
    val idempotencyKey: String,
    val channelId: String,
    val assetId: String,
    val jobCardId: String?,
    val parentMessageId: String?,
    val senderTypeWireName: String,
    val senderId: String,
    val senderName: String,
    val senderRoleBadge: String,
    val messageKindWireName: String,
    val bodyText: String,
    val attachmentUrl: String?,
    val attachmentLocalUri: String?,
    val structuredPayloadJson: String,
    val occurredAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long,
    val serverReceivedAtIsoUtc: String?,
    val syncStatusWireName: String,
)

@Entity(tableName = "pending_chat_messages")
data class PendingChatMessageEntity(
    @PrimaryKey val idempotencyKey: String,
    val messageId: String,
    val channelId: String,
    val assetId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

@Dao
interface AssetChatDao {
    @Query("SELECT * FROM asset_chat_channels ORDER BY COALESCE(lastMessageAtIsoUtc, '') DESC, assetId ASC")
    fun listChannels(): List<AssetChatChannelEntity>

    @Query("SELECT * FROM asset_chat_channels WHERE channelId = :channelId LIMIT 1")
    fun getChannel(channelId: String): AssetChatChannelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertChannels(channels: List<AssetChatChannelEntity>)

    @Query("SELECT * FROM chat_messages ORDER BY occurredAtDeviceIsoUtc ASC")
    fun listAllMessages(): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE channelId = :channelId ORDER BY occurredAtDeviceIsoUtc ASC")
    fun listMessagesForChannel(channelId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE channelId = :channelId AND jobCardId = :jobCardId ORDER BY occurredAtDeviceIsoUtc ASC")
    fun listMessagesForJobThread(channelId: String, jobCardId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE idempotencyKey = :idempotencyKey LIMIT 1")
    fun getMessageByIdempotencyKey(idempotencyKey: String): ChatMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertMessages(messages: List<ChatMessageEntity>)

    @Query("SELECT * FROM pending_chat_messages ORDER BY createdAtEpochMs ASC")
    fun listPendingMessages(): List<PendingChatMessageEntity>

    @Query("SELECT COUNT(*) FROM pending_chat_messages")
    fun pendingCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun enqueuePending(item: PendingChatMessageEntity)

    @Query("DELETE FROM pending_chat_messages WHERE idempotencyKey = :idempotencyKey")
    fun deletePending(idempotencyKey: String)

    @Query("UPDATE pending_chat_messages SET attemptCount = attemptCount + 1, lastError = :error WHERE idempotencyKey = :idempotencyKey")
    fun recordPendingFailure(idempotencyKey: String, error: String)

    @Query("DELETE FROM chat_messages WHERE idempotencyKey = :idempotencyKey")
    fun deleteMessageByIdempotencyKey(idempotencyKey: String)

    @Query("DELETE FROM asset_chat_channels WHERE channelId = :channelId")
    fun deleteChannel(channelId: String)

    @Query("DELETE FROM chat_messages WHERE channelId = :channelId")
    fun deleteMessagesForChannel(channelId: String)

    @Query("DELETE FROM pending_chat_messages WHERE channelId = :channelId")
    fun deletePendingForChannel(channelId: String)

    @Query("DELETE FROM chat_messages WHERE jobCardId = :jobCardId AND senderTypeWireName = 'ENGINE_PROGRAM'")
    fun deleteEngineMessagesForJobCard(jobCardId: String)

    @Query("UPDATE chat_messages SET jobCardId = NULL WHERE jobCardId = :jobCardId")
    fun unlinkJobCardFromMessages(jobCardId: String)
}

@Database(
    entities = [
        AssetChatChannelEntity::class,
        ChatMessageEntity::class,
        PendingChatMessageEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PurveyorChatDatabase : RoomDatabase() {
    abstract fun chatDao(): AssetChatDao

    companion object {
        @Volatile
        private var instance: PurveyorChatDatabase? = null

        fun getInstance(context: Context): PurveyorChatDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PurveyorChatDatabase::class.java,
                    "purveyor_asset_chat.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

interface ChatLocalStore {
    fun listChannels(): List<AssetChatChannel>
    fun getChannel(channelId: String): AssetChatChannel?
    fun upsertChannel(channel: AssetChatChannel)
    fun deleteChannel(channelId: String) {}
    fun listMessages(channelId: String, jobCardId: String? = null): List<ChatMessage>
    fun getMessageByIdempotencyKey(idempotencyKey: String): ChatMessage?
    fun upsertMessage(message: ChatMessage)
    fun deleteMessageByIdempotencyKey(idempotencyKey: String) {}
    fun purgeJobCardEngineMessages(jobCardId: String) {}
    fun enqueuePending(item: PendingChatMessageEntity)
    fun listPending(): List<PendingChatMessageEntity>
    fun pendingCount(): Int
    fun deletePending(idempotencyKey: String)
    fun recordPendingFailure(idempotencyKey: String, error: String)
}

class InMemoryChatLocalStore : ChatLocalStore {
    private val channels = LinkedHashMap<String, AssetChatChannel>()
    private val messagesByIdem = LinkedHashMap<String, ChatMessage>()
    private val pending = LinkedHashMap<String, PendingChatMessageEntity>()

    override fun listChannels(): List<AssetChatChannel> =
        channels.values.sortedWith(
            compareByDescending<AssetChatChannel> { it.lastMessageAtIsoUtc ?: "" }.thenBy { it.assetId },
        )

    override fun getChannel(channelId: String): AssetChatChannel? = channels[channelId]

    override fun upsertChannel(channel: AssetChatChannel) {
        channels[channel.channelId] = channel
    }

    override fun deleteChannel(channelId: String) {
        channels.remove(channelId)
        messagesByIdem.entries.removeAll { it.value.channelId == channelId }
        pending.entries.removeAll { it.value.channelId == channelId }
    }

    override fun listMessages(channelId: String, jobCardId: String?): List<ChatMessage> =
        messagesByIdem.values
            .filter { it.channelId == channelId && (jobCardId == null || it.jobCardId == jobCardId) }
            .sortedBy { it.occurredAtDeviceIsoUtc }

    override fun getMessageByIdempotencyKey(idempotencyKey: String): ChatMessage? =
        messagesByIdem[idempotencyKey]

    override fun upsertMessage(message: ChatMessage) {
        messagesByIdem[message.idempotencyKey] = message
    }

    override fun deleteMessageByIdempotencyKey(idempotencyKey: String) {
        messagesByIdem.remove(idempotencyKey)
    }

    override fun purgeJobCardEngineMessages(jobCardId: String) {
        messagesByIdem.entries.removeAll {
            it.value.jobCardId == jobCardId && it.value.senderType == ChatSenderType.ENGINE_PROGRAM
        }
        val toUnlink = messagesByIdem.values.filter { it.jobCardId == jobCardId }
        toUnlink.forEach { msg ->
            messagesByIdem[msg.idempotencyKey] = msg.copy(jobCardId = null)
        }
    }

    override fun enqueuePending(item: PendingChatMessageEntity) {
        pending[item.idempotencyKey] = item
    }

    override fun listPending(): List<PendingChatMessageEntity> =
        pending.values.sortedBy { it.createdAtEpochMs }

    override fun pendingCount(): Int = pending.size

    override fun deletePending(idempotencyKey: String) {
        pending.remove(idempotencyKey)
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        val current = pending[idempotencyKey] ?: return
        pending[idempotencyKey] = current.copy(attemptCount = current.attemptCount + 1, lastError = error)
    }
}

class RoomChatLocalStore(
    private val db: PurveyorChatDatabase,
) : ChatLocalStore {
    private val lock = Any()
    private var cache = InMemoryChatLocalStore()

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedChannels = db.chatDao().listChannels().map(::toDomainChannel)
        val loadedMessages = db.chatDao().listAllMessages().map(::toDomainMessage)
        val loadedPending = db.chatDao().listPendingMessages()
        synchronized(lock) {
            val fresh = InMemoryChatLocalStore()
            loadedChannels.forEach { fresh.upsertChannel(it) }
            loadedMessages.forEach { fresh.upsertMessage(it) }
            loadedPending.forEach { fresh.enqueuePending(it) }
            cache = fresh
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun listChannels(): List<AssetChatChannel> =
        synchronized(lock) { cache.listChannels() }

    override fun getChannel(channelId: String): AssetChatChannel? =
        synchronized(lock) { cache.getChannel(channelId) }

    override fun upsertChannel(channel: AssetChatChannel) {
        synchronized(lock) { cache.upsertChannel(channel) }
        val entity = toEntityChannel(channel)
        RoomIoBridge.enqueueWrite { db.chatDao().upsertChannels(listOf(entity)) }
    }

    override fun deleteChannel(channelId: String) {
        synchronized(lock) { cache.deleteChannel(channelId) }
        RoomIoBridge.enqueueWrite {
            db.chatDao().deletePendingForChannel(channelId)
            db.chatDao().deleteMessagesForChannel(channelId)
            db.chatDao().deleteChannel(channelId)
        }
    }

    override fun listMessages(channelId: String, jobCardId: String?): List<ChatMessage> =
        synchronized(lock) { cache.listMessages(channelId, jobCardId) }

    override fun getMessageByIdempotencyKey(idempotencyKey: String): ChatMessage? =
        synchronized(lock) { cache.getMessageByIdempotencyKey(idempotencyKey) }

    override fun upsertMessage(message: ChatMessage) {
        synchronized(lock) { cache.upsertMessage(message) }
        val entity = toEntityMessage(message)
        RoomIoBridge.enqueueWrite { db.chatDao().upsertMessages(listOf(entity)) }
    }

    override fun deleteMessageByIdempotencyKey(idempotencyKey: String) {
        synchronized(lock) { cache.deleteMessageByIdempotencyKey(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.chatDao().deleteMessageByIdempotencyKey(idempotencyKey) }
    }

    override fun purgeJobCardEngineMessages(jobCardId: String) {
        synchronized(lock) { cache.purgeJobCardEngineMessages(jobCardId) }
        RoomIoBridge.enqueueWrite {
            db.chatDao().deleteEngineMessagesForJobCard(jobCardId)
            db.chatDao().unlinkJobCardFromMessages(jobCardId)
        }
    }

    override fun enqueuePending(item: PendingChatMessageEntity) {
        synchronized(lock) { cache.enqueuePending(item) }
        RoomIoBridge.enqueueWrite { db.chatDao().enqueuePending(item) }
    }

    override fun listPending(): List<PendingChatMessageEntity> =
        synchronized(lock) { cache.listPending() }

    override fun pendingCount(): Int = synchronized(lock) { cache.pendingCount() }

    override fun deletePending(idempotencyKey: String) {
        synchronized(lock) { cache.deletePending(idempotencyKey) }
        RoomIoBridge.enqueueWrite { db.chatDao().deletePending(idempotencyKey) }
    }

    override fun recordPendingFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordPendingFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { db.chatDao().recordPendingFailure(idempotencyKey, error) }
    }

    private fun toEntityChannel(c: AssetChatChannel) = AssetChatChannelEntity(
        channelId = c.channelId,
        assetId = c.assetId,
        channelName = c.channelName,
        siteName = c.siteName,
        systemType = c.systemType,
        lastMessageAtIsoUtc = c.lastMessageAtIsoUtc,
        unreadAlertCount = c.unreadAlertCount,
    )

    private fun toDomainChannel(e: AssetChatChannelEntity) = AssetChatChannel(
        channelId = e.channelId,
        assetId = e.assetId,
        channelName = e.channelName,
        siteName = e.siteName,
        systemType = e.systemType,
        lastMessageAtIsoUtc = e.lastMessageAtIsoUtc,
        unreadAlertCount = e.unreadAlertCount,
        channelScope = if (e.assetId.isBlank() && e.channelId.startsWith("job-")) "JOB_CARD" else "ASSET",
    )

    private fun toEntityMessage(m: ChatMessage) = ChatMessageEntity(
        messageId = m.messageId,
        idempotencyKey = m.idempotencyKey,
        channelId = m.channelId,
        assetId = m.assetId,
        jobCardId = m.jobCardId,
        parentMessageId = m.parentMessageId,
        senderTypeWireName = m.senderType.wireName,
        senderId = m.senderId,
        senderName = m.senderName,
        senderRoleBadge = m.senderRoleBadge,
        messageKindWireName = m.messageKind.wireName,
        bodyText = m.bodyText,
        attachmentUrl = m.attachmentUrl,
        attachmentLocalUri = m.attachmentLocalUri,
        structuredPayloadJson = m.structuredPayloadJson,
        occurredAtDeviceIsoUtc = m.occurredAtDeviceIsoUtc,
        monotonicElapsedMs = m.monotonicElapsedMs,
        serverReceivedAtIsoUtc = m.serverReceivedAtIsoUtc,
        syncStatusWireName = m.syncStatus.wireName,
    )

    private fun toDomainMessage(e: ChatMessageEntity) = ChatMessage(
        messageId = e.messageId,
        idempotencyKey = e.idempotencyKey,
        channelId = e.channelId,
        assetId = e.assetId,
        jobCardId = e.jobCardId,
        parentMessageId = e.parentMessageId,
        senderType = ChatSenderType.fromWireName(e.senderTypeWireName),
        senderId = e.senderId,
        senderName = e.senderName,
        senderRoleBadge = e.senderRoleBadge,
        messageKind = ChatMessageKind.fromWireName(e.messageKindWireName),
        bodyText = e.bodyText,
        attachmentUrl = e.attachmentUrl,
        attachmentLocalUri = e.attachmentLocalUri,
        structuredPayloadJson = e.structuredPayloadJson,
        occurredAtDeviceIsoUtc = e.occurredAtDeviceIsoUtc,
        monotonicElapsedMs = e.monotonicElapsedMs,
        serverReceivedAtIsoUtc = e.serverReceivedAtIsoUtc,
        syncStatus = ChatSyncStatus.fromWireName(e.syncStatusWireName),
    )
}

data class RemoteChatChannelsResult(
    val success: Boolean,
    val channels: List<AssetChatChannel> = emptyList(),
    val errorMessage: String? = null,
)

data class RemoteChatMessagesResult(
    val success: Boolean,
    val messages: List<ChatMessage> = emptyList(),
    val errorMessage: String? = null,
)

data class RemoteChatPostResult(
    val success: Boolean,
    val serverMessage: ChatMessage? = null,
    val duplicate: Boolean = false,
    val errorMessage: String? = null,
)

interface ChatApiTransport {
    fun fetchChannels(accessToken: String? = null, deviceId: String? = null): RemoteChatChannelsResult
    fun fetchMessages(
        channelId: String,
        jobCardId: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
    ): RemoteChatMessagesResult

    fun postMessage(
        payloadJson: String,
        accessToken: String? = null,
        deviceId: String? = null,
    ): RemoteChatPostResult
}

class OkHttpChatApiTransport(
    private val baseUrl: String,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
    private val appContext: Context? = null,
) : ChatApiTransport {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override fun fetchChannels(accessToken: String?, deviceId: String?): RemoteChatChannelsResult {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/chat/channels")
            .get()
            .applyHeaders(accessToken, deviceId)
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return RemoteChatChannelsResult(false, errorMessage = "HTTP ${resp.code}: $body")
                }
                val arr = JSONObject(body).optJSONArray("channels")
                val channels = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val c = arr.getJSONObject(i)
                            val rawAssetId = if (c.isNull("asset_id")) "" else c.optString("asset_id", "").takeUnless { it == "null" }.orEmpty()
                            val rawJobCardId = if (c.isNull("job_card_id")) null else c.optString("job_card_id").takeIf { it.isNotBlank() && it != "null" }
                            val rawJobCardNo = if (c.isNull("job_card_no")) null else c.optString("job_card_no").takeIf { it.isNotBlank() && it != "null" }
                            val scope = c.optString(
                                "channel_scope",
                                if (rawAssetId.isNotBlank()) "ASSET" else "JOB_CARD",
                            )
                            add(
                                AssetChatChannel(
                                    channelId = c.getString("channel_id"),
                                    assetId = rawAssetId,
                                    channelName = c.optString("channel_name", c.getString("channel_id")),
                                    siteName = c.optString("site_name", ""),
                                    systemType = c.optString("system_type", "RO Plant"),
                                    lastMessageAtIsoUtc = c.optString("last_message_at").takeIf { it.isNotBlank() && it != "null" },
                                    unreadAlertCount = c.optInt("unread_alert_count", 0),
                                    channelScope = scope,
                                    jobCardId = rawJobCardId,
                                    jobCardNo = rawJobCardNo,
                                ),
                            )
                        }
                    }
                }
                RemoteChatChannelsResult(true, channels = channels)
            }
        } catch (ex: IOException) {
            RemoteChatChannelsResult(false, errorMessage = ex.message ?: "Offline")
        }
    }

    override fun fetchMessages(
        channelId: String,
        jobCardId: String?,
        accessToken: String?,
        deviceId: String?,
    ): RemoteChatMessagesResult {
        val q = buildString {
            append("channel_id=").append(channelId)
            if (!jobCardId.isNullOrBlank()) append("&job_card_id=").append(jobCardId)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/chat/messages?$q")
            .get()
            .applyHeaders(accessToken, deviceId)
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return RemoteChatMessagesResult(false, errorMessage = "HTTP ${resp.code}: $body")
                }
                val arr = JSONObject(body).optJSONArray("messages")
                val list = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            add(parseMessageJson(arr.getJSONObject(i)))
                        }
                    }
                }
                RemoteChatMessagesResult(true, messages = list)
            }
        } catch (ex: IOException) {
            RemoteChatMessagesResult(false, errorMessage = ex.message ?: "Offline")
        }
    }

    override fun postMessage(
        payloadJson: String,
        accessToken: String?,
        deviceId: String?,
    ): RemoteChatPostResult {
        // If this chat note carries a local photo URI, upload the photo bytes to the backend media
        // volume first so Dashboard & other technicians can render the attachment.
        val enrichedPayload = runCatching {
            val obj = JSONObject(payloadJson)
            val localUri = obj.optString("attachment_local_uri").takeIf { it.isNotBlank() && it != "null" }
            val existingRemote = obj.optString("attachment_url").takeIf { it.isNotBlank() && it != "null" }
            if (!localUri.isNullOrBlank() && existingRemote.isNullOrBlank() &&
                BackendMediaClient.hasReadableLocalPhoto(localUri, appContext)
            ) {
                val assetId = obj.optString("asset_id").ifBlank { obj.optString("channel_id", "chat") }
                val uploadedUrl = BackendMediaClient.uploadStandalonePhoto(
                    baseUrl = baseUrl,
                    assetId = assetId,
                    category = "chat_photo",
                    photoUri = localUri,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = appContext,
                    client = client,
                )
                if (!uploadedUrl.isNullOrBlank()) {
                    obj.put("attachment_url", uploadedUrl)
                }
            }
            obj.toString()
        }.getOrDefault(payloadJson)

        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/ops/chat/messages")
            .post(enrichedPayload.toRequestBody(jsonMedia))
            .applyHeaders(accessToken, deviceId)
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return RemoteChatPostResult(false, errorMessage = "HTTP ${resp.code}: $body")
                }
                val root = JSONObject(body)
                val msg = root.optJSONObject("message")?.let(::parseMessageJson)
                RemoteChatPostResult(
                    success = true,
                    serverMessage = msg,
                    duplicate = root.optBoolean("duplicate", false),
                )
            }
        } catch (ex: IOException) {
            RemoteChatPostResult(false, errorMessage = ex.message ?: "Offline")
        }
    }

    private fun Request.Builder.applyHeaders(accessToken: String?, deviceId: String?): Request.Builder {
        if (!accessToken.isNullOrBlank()) header("Authorization", "Bearer $accessToken")
        if (!deviceId.isNullOrBlank()) header("X-Device-Id", deviceId)
        return this
    }

    private fun parseMessageJson(m: JSONObject): ChatMessage {
        val payload = m.optJSONObject("structured_payload")
        val rawAttUrl = m.optString("attachment_url").takeIf { it.isNotBlank() && it != "null" }
            ?: payload?.optString("remote_url")?.takeIf { it.isNotBlank() && it != "null" }
            ?: payload?.optString("thumbnail_url")?.takeIf { it.isNotBlank() && it != "null" }
        val resolvedAttUrl = com.purveyor.ops.network.BackendMediaClient.resolveBackendUrl(
            rawUrl = rawAttUrl,
            baseUrl = baseUrl,
        )
        return ChatMessage(
            messageId = m.getString("message_id"),
            idempotencyKey = m.getString("idempotency_key"),
            channelId = m.getString("channel_id"),
            assetId = m.getString("asset_id"),
            jobCardId = m.optString("job_card_id").takeIf { it.isNotBlank() && it != "null" },
            parentMessageId = m.optString("parent_message_id").takeIf { it.isNotBlank() && it != "null" },
            senderType = ChatSenderType.fromWireName(m.getString("sender_type")),
            senderId = m.getString("sender_id"),
            senderName = m.getString("sender_name"),
            senderRoleBadge = m.optString("sender_role_badge", "Tech"),
            messageKind = ChatMessageKind.fromWireName(m.getString("message_kind")),
            bodyText = m.optString("body_text", ""),
            attachmentUrl = resolvedAttUrl,
            attachmentLocalUri = m.optString("attachment_local_uri").takeIf { it.isNotBlank() && it != "null" },
            structuredPayloadJson = payload?.toString() ?: "{}",
            occurredAtDeviceIsoUtc = m.getString("occurred_at_device"),
            monotonicElapsedMs = m.optLong("monotonic_elapsed_ms", 0L),
            serverReceivedAtIsoUtc = m.optString("server_received_at").takeIf { it.isNotBlank() && it != "null" },
            syncStatus = ChatSyncStatus.fromWireName(m.optString("sync_status", "Synced")),
        )
    }
}

interface ChatSyncScheduler {
    fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?)
}

object NoOpChatSyncScheduler : ChatSyncScheduler {
    override fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?) = Unit
}

class WorkManagerChatSyncScheduler(private val context: Context) : ChatSyncScheduler {
    override fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        // Never persist bearer access tokens in unencrypted WorkManager inputData;
        // ChatSyncWorker reads fresh rotated credentials from EncryptedTokenStore.
        val request = OneTimeWorkRequestBuilder<ChatSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    ChatSyncWorker.KEY_BASE_URL to baseUrl,
                    ChatSyncWorker.KEY_DEVICE_ID to (deviceId ?: ""),
                ),
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            ChatSyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}

class ChatSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val baseUrl = inputData.getString(KEY_BASE_URL) ?: DEFAULT_BASE_URL
        val authPair = PurveyorHttpClientFactory.createForBackgroundWorker(
            context = applicationContext,
            baseUrl = baseUrl,
        )
        val authClient = authPair.first
        val storedSession = authPair.second
        val token = storedSession?.accessToken
            ?: inputData.getString(KEY_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }
        val deviceId = storedSession?.deviceId
            ?: inputData.getString(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }

        val db = PurveyorChatDatabase.getInstance(applicationContext)
        val store = RoomChatLocalStore(db)
        store.preloadOnIo()
        val repo = AssetChatRepository(
            store = store,
            transport = OkHttpChatApiTransport(
                baseUrl = baseUrl,
                client = authClient,
                appContext = applicationContext,
            ),
        )
        val outcome = repo.flushPendingMessages(accessToken = token, deviceId = deviceId)
        store.awaitPendingWrites()
        if (outcome.syncedCount > 0) {
            PurveyorSyncEventBus.notifyWorkerSynced("chat")
        }
        if (outcome.failedCount == 0) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "purveyor_chat_offline_sync"
        const val DEFAULT_BASE_URL = PurveyorApiConfig.DEFAULT_BASE_URL
        const val KEY_BASE_URL = "base_url"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_DEVICE_ID = "device_id"
    }
}

data class ChatSyncFlushOutcome(
    val syncedCount: Int,
    val duplicateCount: Int,
    val failedCount: Int,
    val remainingPending: Int,
)

/**
 * Offline-first repository for Asset Channels, Job Card Threads, Engine Program cards,
 * and idempotent Room + WorkManager message delivery.
 */
class AssetChatRepository(
    val store: ChatLocalStore,
    private val transport: ChatApiTransport? = null,
    private val scheduler: ChatSyncScheduler = NoOpChatSyncScheduler,
    private val baseUrl: String = ChatSyncWorker.DEFAULT_BASE_URL,
) {
    fun ensureChannel(
        assetId: String,
        channelName: String? = null,
        siteName: String = "",
        systemType: String = "RO Plant",
    ): AssetChatChannel {
        val channelId = ChatPrivacyRedactor.channelIdForAsset(assetId)
        val existing = store.getChannel(channelId)
        val channel = AssetChatChannel(
            channelId = channelId,
            assetId = assetId,
            channelName = channelName ?: existing?.channelName ?: assetId.lowercase().replace("_", "-"),
            siteName = siteName.ifBlank { existing?.siteName ?: assetId },
            systemType = systemType.ifBlank { existing?.systemType ?: "RO Plant" },
            lastMessageAtIsoUtc = existing?.lastMessageAtIsoUtc,
            unreadAlertCount = existing?.unreadAlertCount ?: 0,
        )
        store.upsertChannel(channel)
        return channel
    }

    fun listChannels(): List<AssetChatChannel> = store.listChannels()

    fun listMessages(channelId: String, jobCardId: String? = null): List<ChatMessage> =
        store.listMessages(channelId, jobCardId)

    fun pendingCount(): Int = store.pendingCount()

    fun ensureJobChannel(
        channelId: String,
        jobCardId: String?,
        jobCardNo: String?,
        siteName: String = "",
        systemType: String = "Field Service",
    ): AssetChatChannel {
        val existing = store.getChannel(channelId)
        val channel = AssetChatChannel(
            channelId = channelId,
            assetId = "",
            channelName = existing?.channelName ?: channelId.removePrefix("#"),
            siteName = siteName.ifBlank { existing?.siteName ?: (jobCardNo ?: channelId) },
            systemType = systemType.ifBlank { existing?.systemType ?: "Field Service" },
            lastMessageAtIsoUtc = existing?.lastMessageAtIsoUtc,
            unreadAlertCount = existing?.unreadAlertCount ?: 0,
            channelScope = "JOB_CARD",
            jobCardId = jobCardId ?: existing?.jobCardId,
            jobCardNo = jobCardNo ?: existing?.jobCardNo,
        )
        store.upsertChannel(channel)
        return channel
    }

    fun saveEngineMessage(message: ChatMessage) {
        val existing = store.getMessageByIdempotencyKey(message.idempotencyKey)
        if (existing != null) return
        val ch = if (message.assetId.isNotBlank()) {
            ensureChannel(assetId = message.assetId)
        } else {
            val jcNo = message.parsedPayload().optString("job_card_no").takeIf { it.isNotBlank() }
            ensureJobChannel(
                channelId = message.channelId,
                jobCardId = message.jobCardId,
                jobCardNo = jcNo,
                siteName = message.parsedPayload().optString("site_name"),
            )
        }
        store.upsertMessage(message)
        val alertBump = if (message.messageKind.isAlertKind) 1 else 0
        store.upsertChannel(
            ch.copy(
                lastMessageAtIsoUtc = maxOf(ch.lastMessageAtIsoUtc ?: "", message.occurredAtDeviceIsoUtc),
                unreadAlertCount = ch.unreadAlertCount + alertBump,
            ),
        )
    }

    fun deleteChannel(channelId: String) {
        if (channelId.isBlank()) return
        store.deleteChannel(channelId)
    }

    fun deleteStandaloneChannelsForJobCard(jobCardId: String, channelId: String? = null) {
        val targetIds = linkedSetOf<String>()
        if (!channelId.isNullOrBlank()) {
            val ch = store.getChannel(channelId)
            if (ch == null || ch.channelScope == "JOB_CARD" || ch.assetId.isBlank()) {
                targetIds.add(channelId)
            }
        }
        store.listChannels()
            .filter { (it.channelScope == "JOB_CARD" || it.assetId.isBlank()) && it.jobCardId == jobCardId }
            .forEach { targetIds.add(it.channelId) }
        targetIds.forEach { store.deleteChannel(it) }
    }

    fun purgeDeletedJobCardFromAssetChannel(jobCardId: String) {
        if (jobCardId.isBlank()) return
        store.purgeJobCardEngineMessages(jobCardId)
    }

    /**
     * Hydrates `#asset-<asset_id>` channels with local Job Cards, Camera Volume Captures,
     * and Admin Filter-Change Prompts so operators & technicians see unified Engine cards offline.
     */
    fun ingestLocalOperationalEvents(
        jobCards: List<JobCard>,
        volumeReadings: List<VolumeCaptureReading>,
        adminPrompts: List<AdminActionPrompt>,
        fallbackNowIsoUtc: String,
    ) {
        jobCards.forEach { jc ->
            if (jc.assetId.isNotBlank()) {
                ensureChannel(
                    assetId = jc.assetId,
                    siteName = jc.siteName.ifBlank { jc.siteLocation },
                    systemType = jc.systemType,
                )
                saveEngineMessage(LocalEngineChatCardFactory.fromJobCard(jc, fallbackNowIsoUtc))
            } else if (jc.channelId.isNotBlank()) {
                ensureJobChannel(
                    channelId = jc.channelId,
                    jobCardId = jc.id,
                    jobCardNo = jc.jobCardNo,
                    siteName = jc.siteName.ifBlank { jc.siteLocation },
                    systemType = jc.systemType,
                )
            }
        }
        volumeReadings.forEach { r ->
            ensureChannel(assetId = r.assetId)
            saveEngineMessage(LocalEngineChatCardFactory.fromVolumeCapture(r))
        }
        adminPrompts.forEach { p ->
            ensureChannel(assetId = p.assetId, systemType = p.technologyType.label)
            saveEngineMessage(LocalEngineChatCardFactory.fromAdminPrompt(p))
        }
    }

    /**
     * Composes a human message/photo note offline-first into Room with a stable [idempotencyKey],
     * enqueues it for WorkManager sync, and attempts immediate flush if [transport] is available.
     */
    fun sendHumanMessage(
        assetId: String,
        senderType: ChatSenderType,
        senderId: String,
        senderName: String,
        senderRoleBadge: String,
        bodyText: String,
        occurredAtDeviceIsoUtc: String,
        monotonicElapsedMs: Long,
        jobCardId: String? = null,
        parentMessageId: String? = null,
        attachmentLocalUri: String? = null,
        idempotencyKey: String = "chat-${UUID.randomUUID().toString().take(12)}",
        accessToken: String? = null,
        deviceId: String? = null,
    ): ChatMessage {
        val ch = ensureChannel(assetId = assetId)
        val kind = if (!attachmentLocalUri.isNullOrBlank()) ChatMessageKind.PHOTO_NOTE else ChatMessageKind.TEXT
        val localMsg = ChatMessage(
            messageId = "local-${UUID.randomUUID().toString().take(10)}",
            idempotencyKey = idempotencyKey,
            channelId = ch.channelId,
            assetId = assetId,
            jobCardId = jobCardId,
            parentMessageId = parentMessageId,
            senderType = senderType,
            senderId = senderId,
            senderName = senderName,
            senderRoleBadge = senderRoleBadge,
            messageKind = kind,
            bodyText = bodyText.trim(),
            attachmentLocalUri = attachmentLocalUri,
            occurredAtDeviceIsoUtc = occurredAtDeviceIsoUtc,
            monotonicElapsedMs = monotonicElapsedMs,
            serverReceivedAtIsoUtc = null,
            syncStatus = ChatSyncStatus.QUEUED_OFFLINE,
        )
        store.upsertMessage(localMsg)
        store.upsertChannel(ch.copy(lastMessageAtIsoUtc = occurredAtDeviceIsoUtc))

        val payloadJson = JSONObject()
            .put("idempotency_key", localMsg.idempotencyKey)
            .put("channel_id", localMsg.channelId)
            .put("asset_id", localMsg.assetId)
            .put("job_card_id", localMsg.jobCardId)
            .put("parent_message_id", localMsg.parentMessageId)
            .put("message_kind", localMsg.messageKind.wireName)
            .put("body_text", localMsg.bodyText)
            .put("attachment_local_uri", localMsg.attachmentLocalUri)
            .put("device_timestamp", localMsg.occurredAtDeviceIsoUtc)
            .put("monotonic_elapsed_ms", localMsg.monotonicElapsedMs)
            .put("is_offline_queued", true)
            .toString()

        store.enqueuePending(
            PendingChatMessageEntity(
                idempotencyKey = localMsg.idempotencyKey,
                messageId = localMsg.messageId,
                channelId = localMsg.channelId,
                assetId = localMsg.assetId,
                payloadJson = payloadJson,
            ),
        )
        scheduler.scheduleSync(baseUrl = baseUrl, accessToken = accessToken, deviceId = deviceId)
        return localMsg
    }

    fun flushPendingMessages(
        accessToken: String? = null,
        deviceId: String? = null,
    ): ChatSyncFlushOutcome {
        val api = transport ?: return ChatSyncFlushOutcome(0, 0, 0, store.pendingCount())
        var synced = 0
        var dupes = 0
        var failed = 0
        for (item in store.listPending()) {
            val res = api.postMessage(
                payloadJson = item.payloadJson,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (res.success) {
                res.serverMessage?.let { serverMsg ->
                    store.upsertMessage(serverMsg)
                } ?: run {
                    store.getMessageByIdempotencyKey(item.idempotencyKey)?.let { local ->
                        store.upsertMessage(local.copy(syncStatus = ChatSyncStatus.SYNCED))
                    }
                }
                store.deletePending(item.idempotencyKey)
                synced++
                if (res.duplicate) dupes++
            } else {
                store.recordPendingFailure(item.idempotencyKey, res.errorMessage ?: "Sync failed")
                failed++
            }
        }
        return ChatSyncFlushOutcome(
            syncedCount = synced,
            duplicateCount = dupes,
            failedCount = failed,
            remainingPending = store.pendingCount(),
        )
    }

    fun pullRemoteChannels(
        accessToken: String? = null,
        deviceId: String? = null,
    ): Boolean {
        val api = transport ?: return false
        val chRes = api.fetchChannels(accessToken = accessToken, deviceId = deviceId)
        if (chRes.success) {
            val remoteIds = chRes.channels.map { it.channelId }.toSet()
            // Prune deleted standalone JOB_CARD channels that no longer exist on the backend
            store.listChannels()
                .filter { (it.channelScope == "JOB_CARD" || it.channelId.startsWith("job-")) && it.channelId !in remoteIds }
                .forEach { stale -> store.deleteChannel(stale.channelId) }
            chRes.channels.forEach { store.upsertChannel(it) }
            return true
        }
        return false
    }

    fun pullRemoteChannelMessages(
        channelId: String,
        jobCardId: String? = null,
        accessToken: String? = null,
        deviceId: String? = null,
        refreshChannels: Boolean = true,
    ): Boolean {
        val api = transport ?: return false
        if (refreshChannels) {
            pullRemoteChannels(accessToken = accessToken, deviceId = deviceId)
        }
        val msgRes = api.fetchMessages(
            channelId = channelId,
            jobCardId = jobCardId,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        if (msgRes.success) {
            msgRes.messages.forEach { store.upsertMessage(it) }
            return true
        }
        return false
    }
}
