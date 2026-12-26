package com.purveyor.ops.jobcard.data

import com.purveyor.ops.jobcard.domain.AssetDataSheet
import com.purveyor.ops.jobcard.domain.AssetDataSheetDocument
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.ChecklistItem
import com.purveyor.ops.jobcard.domain.ClientSignoff
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.FilterMediaUnit
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardJsonMapper
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.PersistedJobTimerState
import com.purveyor.ops.jobcard.domain.SystemChecklistTemplates
import com.purveyor.ops.jobcard.domain.TechnicianSignoff
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.TimerPersistenceBridge
import com.purveyor.ops.jobcard.domain.TimerSessionRecord
import com.purveyor.ops.jobcard.domain.TransportBillingMode
import com.purveyor.ops.jobcard.domain.TravelMilestone
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.persistence.RoomIoBridge
import com.purveyor.ops.time.JobTimerPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

interface JobCardLocalStore : TimerPersistenceBridge {
    fun getAllJobCards(): List<JobCard>
    fun getJobCard(id: String): JobCard?
    fun saveJobCard(jobCard: JobCard)
    fun saveAllJobCards(jobCards: List<JobCard>)
    fun deleteJobCard(id: String) {}
    fun enqueueMutation(mutation: PendingJobCardMutationEntity)
    fun getPendingMutations(): List<PendingJobCardMutationEntity>
    fun pendingMutationCount(): Int
    fun deleteMutation(idempotencyKey: String)
    fun recordMutationFailure(idempotencyKey: String, error: String)
}

/**
 * In-memory implementation used for deterministic JVM unit tests and Compose previews.
 */
class InMemoryJobCardLocalStore : JobCardLocalStore {
    private val cards = LinkedHashMap<String, JobCard>()
    private val mutations = LinkedHashMap<String, PendingJobCardMutationEntity>()
    private val timerStates = LinkedHashMap<String, PersistedJobTimerState>()

    override fun getAllJobCards(): List<JobCard> = cards.values.toList()

    override fun getJobCard(id: String): JobCard? = cards[id]

    override fun saveJobCard(jobCard: JobCard) {
        cards[jobCard.id] = jobCard
    }

    override fun saveAllJobCards(jobCards: List<JobCard>) {
        jobCards.forEach { cards[it.id] = it }
    }

    override fun deleteJobCard(id: String) {
        cards.remove(id)
    }

    override fun enqueueMutation(mutation: PendingJobCardMutationEntity) {
        mutations[mutation.idempotencyKey] = mutation
    }

    override fun getPendingMutations(): List<PendingJobCardMutationEntity> = mutations.values.toList()

    override fun pendingMutationCount(): Int = mutations.size

    override fun deleteMutation(idempotencyKey: String) {
        mutations.remove(idempotencyKey)
    }

    override fun recordMutationFailure(idempotencyKey: String, error: String) {
        val current = mutations[idempotencyKey] ?: return
        mutations[idempotencyKey] = current.copy(
            attemptCount = current.attemptCount + 1,
            lastError = error,
            status = "RETRY",
        )
    }

    override fun saveTimerState(state: PersistedJobTimerState) {
        timerStates[state.jobCardId] = state
    }

    override fun loadTimerState(jobCardId: String): PersistedJobTimerState? = timerStates[jobCardId]

    override fun clearTimerState(jobCardId: String) {
        timerStates.remove(jobCardId)
    }
}

/**
 * Production Android Room-backed local store persisting full Job Card state,
 * offline idempotent mutations, and crash-safe timer checkpoints.
 *
 * Uses a thread-safe write-through in-memory mirror hydrated on [Dispatchers.IO] via
 * [preloadOnIo] and serializes all Room writes onto [RoomIoBridge] so SQLite never blocks
 * or runs on the Android main thread.
 */
class RoomJobCardLocalStore(
    private val database: PurveyorJobCardDatabase,
) : JobCardLocalStore {

    private val lock = Any()
    private var cache = InMemoryJobCardLocalStore()

    @Volatile
    private var hydrated = false

    suspend fun preloadOnIo() = withContext(Dispatchers.IO) {
        RoomIoBridge.awaitPendingWrites()
        val loadedCards = database.jobCardDao().getAll().mapNotNull {
            runCatching { JobCardSnapshotCodec.decode(it.snapshotJson) }.getOrNull()
        }
        val loadedMutations = database.pendingMutationDao().getPending()
        val loadedTimers = database.timerCheckpointDao().getAll().map { row ->
            val phase = runCatching { JobTimerPhase.valueOf(row.phaseName) }.getOrDefault(JobTimerPhase.IDLE)
            PersistedJobTimerState(
                jobCardId = row.jobCardId,
                phase = phase,
                accumulatedActiveMs = row.accumulatedActiveMs,
                accumulatedBreakMs = row.accumulatedBreakMs,
                phaseStartedMonotonicMs = row.phaseStartedMonotonicMs,
                startedAtIsoUtc = row.startedAtIsoUtc,
                pausedAtIsoUtc = row.pausedAtIsoUtc,
                resumedAtIsoUtc = row.resumedAtIsoUtc,
                adjustmentReason = row.adjustmentReason,
                manualActiveAdjustmentMs = row.manualActiveAdjustmentMs,
            )
        }
        synchronized(lock) {
            val fresh = InMemoryJobCardLocalStore()
            fresh.saveAllJobCards(loadedCards)
            loadedMutations.forEach { fresh.enqueueMutation(it) }
            loadedTimers.forEach { fresh.saveTimerState(it) }
            cache = fresh
            hydrated = true
        }
    }

    suspend fun awaitPendingWrites() {
        RoomIoBridge.awaitPendingWrites()
    }

    override fun getAllJobCards(): List<JobCard> = synchronized(lock) { cache.getAllJobCards() }

    override fun getJobCard(id: String): JobCard? = synchronized(lock) { cache.getJobCard(id) }

    override fun saveJobCard(jobCard: JobCard) {
        synchronized(lock) { cache.saveJobCard(jobCard) }
        val entity = toEntity(jobCard)
        RoomIoBridge.enqueueWrite { database.jobCardDao().upsert(entity) }
    }

    override fun saveAllJobCards(jobCards: List<JobCard>) {
        synchronized(lock) { cache.saveAllJobCards(jobCards) }
        val entities = jobCards.map(::toEntity)
        RoomIoBridge.enqueueWrite { database.jobCardDao().upsertAll(entities) }
    }

    override fun deleteJobCard(id: String) {
        synchronized(lock) { cache.deleteJobCard(id) }
        RoomIoBridge.enqueueWrite { database.jobCardDao().deleteById(id) }
    }

    override fun enqueueMutation(mutation: PendingJobCardMutationEntity) {
        synchronized(lock) { cache.enqueueMutation(mutation) }
        RoomIoBridge.enqueueWrite { database.pendingMutationDao().upsert(mutation) }
    }

    override fun getPendingMutations(): List<PendingJobCardMutationEntity> =
        synchronized(lock) { cache.getPendingMutations() }

    override fun pendingMutationCount(): Int = synchronized(lock) { cache.pendingMutationCount() }

    override fun deleteMutation(idempotencyKey: String) {
        synchronized(lock) { cache.deleteMutation(idempotencyKey) }
        RoomIoBridge.enqueueWrite { database.pendingMutationDao().deleteByKey(idempotencyKey) }
    }

    override fun recordMutationFailure(idempotencyKey: String, error: String) {
        synchronized(lock) { cache.recordMutationFailure(idempotencyKey, error) }
        RoomIoBridge.enqueueWrite { database.pendingMutationDao().recordFailure(idempotencyKey, error) }
    }

    override fun saveTimerState(state: PersistedJobTimerState) {
        synchronized(lock) { cache.saveTimerState(state) }
        val entity = TimerCheckpointEntity(
            jobCardId = state.jobCardId,
            phaseName = state.phase.name,
            accumulatedActiveMs = state.accumulatedActiveMs,
            accumulatedBreakMs = state.accumulatedBreakMs,
            phaseStartedMonotonicMs = state.phaseStartedMonotonicMs,
            startedAtIsoUtc = state.startedAtIsoUtc,
            pausedAtIsoUtc = state.pausedAtIsoUtc,
            resumedAtIsoUtc = state.resumedAtIsoUtc,
            adjustmentReason = state.adjustmentReason,
            manualActiveAdjustmentMs = state.manualActiveAdjustmentMs,
        )
        RoomIoBridge.enqueueWrite { database.timerCheckpointDao().upsert(entity) }
    }

    override fun loadTimerState(jobCardId: String): PersistedJobTimerState? =
        synchronized(lock) { cache.loadTimerState(jobCardId) }

    override fun clearTimerState(jobCardId: String) {
        synchronized(lock) { cache.clearTimerState(jobCardId) }
        RoomIoBridge.enqueueWrite { database.timerCheckpointDao().deleteByJobCardId(jobCardId) }
    }

    private fun toEntity(jobCard: JobCard): JobCardEntity = JobCardEntity(
        id = jobCard.id,
        jobCardNo = jobCard.jobCardNo,
        assetId = jobCard.assetId,
        clientName = jobCard.clientName,
        siteName = jobCard.siteName,
        systemType = jobCard.systemType,
        statusWireName = jobCard.status.wireName,
        idempotencyKey = jobCard.idempotencyKey,
        snapshotJson = JobCardSnapshotCodec.encode(jobCard),
        isSynced = jobCard.isSynced,
        updatedAtEpochMs = System.currentTimeMillis(),
    )
}

/**
 * Offline-first repository orchestrating local persistence, idempotent mutation queuing,
 * and WorkManager / direct background sync to Purveyor's FastAPI + ERPNext backend.
 */
class JobCardRepository(
    val localStore: JobCardLocalStore,
    private val transport: JobCardApiTransport? = null,
    private val scheduler: SyncWorkScheduler = NoOpSyncWorkScheduler,
    private val baseUrl: String = JobCardSyncWorker.DEFAULT_BASE_URL,
    seedDemoJobsIfEmpty: Boolean = true,
) {
    init {
        // Prune legacy duplicate RO Plant seed (jc-ro-309) on existing devices.
        val legacyDuplicate = localStore.getJobCard("jc-ro-309")
        if (legacyDuplicate != null && !legacyDuplicate.isSynced && legacyDuplicate.idempotencyKey == "jc-ro-309-submit-v1") {
            localStore.deleteJobCard("jc-ro-309")
        }
        if (seedDemoJobsIfEmpty) {
            if (localStore.getAllJobCards().isEmpty()) {
                localStore.saveAllJobCards(SeedAssignedJobs.defaultJobs())
            }
        } else {
            pruneLegacySeedJobs()
        }
    }

    fun pruneLegacySeedJobs() {
        val dirtyIds = localStore.getPendingMutations().map { it.jobCardId }.toSet()
        val legacyKeys = mapOf(
            "jc-ro-101" to "jc-ro-101-submit-v1",
            "jc-milk-204" to "jc-milk-204-submit-v1",
            "jc-ro-309" to "jc-ro-309-submit-v1",
        )
        for ((id, seedKey) in legacyKeys) {
            if (id in dirtyIds) continue
            val existing = localStore.getJobCard(id)
            if (existing != null && !existing.isSynced && existing.idempotencyKey == seedKey) {
                localStore.deleteJobCard(id)
            }
        }
    }

    fun clearSyncedJobs() {
        val dirtyIds = localStore.getPendingMutations().map { it.jobCardId }.toSet()
        for (existing in localStore.getAllJobCards()) {
            if (existing.id !in dirtyIds) {
                localStore.deleteJobCard(existing.id)
            }
        }
    }

    fun replaceSyncedJobsFromBackend(remoteJobs: List<JobCard>): Int {
        val dirtyJobIds = localStore.getPendingMutations().map { it.jobCardId }.toSet()
        val remoteIds = remoteJobs.map { it.id }.toSet()
        pruneLegacySeedJobs()
        for (existing in localStore.getAllJobCards()) {
            if (existing.id !in dirtyJobIds && existing.id !in remoteIds && existing.isSynced) {
                localStore.deleteJobCard(existing.id)
            }
        }
        var applied = 0
        for (remote in remoteJobs) {
            if (remote.id in dirtyJobIds) continue
            localStore.saveJobCard(remote.copy(isSynced = true))
            applied++
        }
        return applied
    }

    fun upsertSyncedJobsFromBackend(remoteJobs: List<JobCard>): Int {
        if (remoteJobs.isEmpty()) return 0
        val dirtyJobIds = localStore.getPendingMutations().map { it.jobCardId }.toSet()
        var applied = 0
        for (remote in remoteJobs) {
            if (remote.id in dirtyJobIds) continue
            localStore.saveJobCard(remote.copy(isSynced = true))
            applied++
        }
        return applied
    }

    fun listJobCards(): List<JobCard> = localStore.getAllJobCards()

    fun getJobCard(id: String): JobCard? = localStore.getJobCard(id)

    fun saveLocal(jobCard: JobCard): JobCard {
        val recalculated = jobCard.copy(
            costBreakdown = BillingCalculator.calculate(
                timerSessions = jobCard.timerSessions,
                workDoneItems = jobCard.workDoneItems,
                partsUsed = jobCard.partsUsed,
                config = jobCard.billingConfig,
            ),
        )
        localStore.saveJobCard(recalculated)
        return recalculated
    }

    /**
     * Persists the Job Card locally, queues an idempotent offline mutation for `POST /job-cards`,
     * and schedules WorkManager background sync.
     */
    fun saveAndQueueForSync(
        jobCard: JobCard,
        accessToken: String? = null,
        deviceId: String? = null,
        isOfflineQueued: Boolean = true,
    ): JobCard {
        val saved = saveLocal(jobCard.copy(isSynced = false))
        val payload = JobCardJsonMapper.toSubmissionJson(saved, isOfflineQueued = isOfflineQueued).toString()
        localStore.enqueueMutation(
            PendingJobCardMutationEntity(
                idempotencyKey = saved.idempotencyKey,
                jobCardId = saved.id,
                payloadJson = payload,
                createdAtEpochMs = System.currentTimeMillis(),
            ),
        )
        scheduler.scheduleImmediateSync(baseUrl, accessToken, deviceId)
        return saved
    }

    fun pendingMutationCount(): Int = localStore.pendingMutationCount()

    fun flushPendingMutations(
        accessToken: String? = null,
        deviceId: String? = null,
    ): JobCardSyncOutcome {
        val api = transport ?: return JobCardSyncOutcome(
            syncedCount = 0,
            failedCount = localStore.pendingMutationCount(),
            lastError = "Offline mode: no active API transport",
        )
        var synced = 0
        var failed = 0
        var lastErr: String? = null
        for (mutation in localStore.getPendingMutations()) {
            val response = api.submitJobCard(
                payloadJson = mutation.payloadJson,
                idempotencyKey = mutation.idempotencyKey,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (response.success) {
                localStore.deleteMutation(mutation.idempotencyKey)
                localStore.getJobCard(mutation.jobCardId)?.let { existing ->
                    localStore.saveJobCard(
                        existing.copy(
                            isSynced = true,
                            serverReceivedAtIsoUtc = response.serverReceivedAtIsoUtc ?: existing.serverReceivedAtIsoUtc,
                        ),
                    )
                }
                synced++
            } else {
                val msg = response.errorMessage ?: "Sync error"
                localStore.recordMutationFailure(mutation.idempotencyKey, msg)
                lastErr = msg
                failed++
            }
        }
        return JobCardSyncOutcome(syncedCount = synced, failedCount = failed, lastError = lastErr)
    }

    /**
     * Merges a Dashboard-dispatched or realtime-updated [JobCard] into Room while preserving
     * any locally checked checklist notes or active timer state if the job is already in progress.
     * When [resetToAssigned] is true (Admin reset), replaces stale local execution state cleanly.
     */
    fun upsertFromRealtime(
        incoming: JobCard,
        resetToAssigned: Boolean = false,
    ): JobCard {
        val existing = localStore.getJobCard(incoming.id)
        val hasPendingLocal = localStore.getPendingMutations().any { it.jobCardId == incoming.id }
        val merged = if (existing == null || resetToAssigned) {
            if (resetToAssigned) {
                localStore.clearTimerState(incoming.id)
            }
            incoming.copy(
                isSynced = true,
                costBreakdown = BillingCalculator.calculate(
                    timerSessions = incoming.timerSessions,
                    workDoneItems = incoming.workDoneItems,
                    partsUsed = incoming.partsUsed,
                    config = incoming.billingConfig,
                    partOrderItems = incoming.partOrderItems,
                    deliveryTimers = incoming.deliveryTimers,
                    workDoneOrders = incoming.workDoneOrders,
                ),
            )
        } else {
            val preCheckedById = existing.preChecklist.associateBy { it.id }
            val mergedPre = incoming.preChecklist.map { item ->
                val prev = preCheckedById[item.id]
                if (prev != null) item.copy(checked = prev.checked, note = prev.note) else item
            }
            val postCheckedById = existing.postChecklist.associateBy { it.id }
            val mergedPost = incoming.postChecklist.map { item ->
                val prev = postCheckedById[item.id]
                if (prev != null) item.copy(checked = prev.checked, note = prev.note) else item
            }
            val nextPartOrders = if (incoming.partOrderItems.isNotEmpty()) incoming.partOrderItems else existing.partOrderItems
            val nextDeliveryTimers = if (incoming.deliveryTimers.isNotEmpty()) incoming.deliveryTimers else existing.deliveryTimers
            val nextWorkDoneOrders = if (incoming.workDoneOrders.isNotEmpty()) incoming.workDoneOrders else existing.workDoneOrders
            val updated = existing.copy(
                assetId = incoming.assetId,
                assetName = incoming.assetName,
                siteImageUrl = incoming.siteImageUrl ?: existing.siteImageUrl,
                channelId = incoming.channelId,
                channelScope = incoming.channelScope,
                status = if (!hasPendingLocal) incoming.status else existing.status,
                assignedTechnicians = incoming.assignedTechnicians.ifEmpty { existing.assignedTechnicians },
                preChecklist = if (mergedPre.isNotEmpty()) mergedPre else existing.preChecklist,
                preChecklistRecommendation = incoming.preChecklistRecommendation.ifBlank { existing.preChecklistRecommendation },
                postChecklist = if (mergedPost.isNotEmpty()) mergedPost else existing.postChecklist,
                postChecklistRecommendation = incoming.postChecklistRecommendation.ifBlank { existing.postChecklistRecommendation },
                billingConfig = incoming.billingConfig,
                workDoneItems = if (incoming.workDoneItems.isNotEmpty()) incoming.workDoneItems else existing.workDoneItems,
                partsUsed = if (incoming.partsUsed.isNotEmpty()) incoming.partsUsed else existing.partsUsed,
                travelSession = incoming.travelSession ?: existing.travelSession,
                preDeparturePartsLocked = incoming.preDeparturePartsLocked || existing.preDeparturePartsLocked,
                partOrderItems = nextPartOrders,
                deliveryTimers = nextDeliveryTimers,
                preDepartureWorkDoneLocked = incoming.preDepartureWorkDoneLocked || existing.preDepartureWorkDoneLocked,
                workDoneOrders = nextWorkDoneOrders,
                assetBomComponents = if (incoming.assetBomComponents.isNotEmpty()) incoming.assetBomComponents else existing.assetBomComponents,
                assetWorkTemplates = if (incoming.assetWorkTemplates.isNotEmpty()) incoming.assetWorkTemplates else existing.assetWorkTemplates,
                isSynced = !hasPendingLocal,
            )
            updated.copy(
                costBreakdown = BillingCalculator.calculate(
                    timerSessions = updated.timerSessions,
                    workDoneItems = updated.workDoneItems,
                    partsUsed = updated.partsUsed,
                    config = updated.billingConfig,
                    partOrderItems = updated.partOrderItems,
                    deliveryTimers = updated.deliveryTimers,
                    workDoneOrders = updated.workDoneOrders,
                ),
            )
        }
        localStore.saveJobCard(merged)
        return merged
    }

    /**
     * Removes a Job Card deleted by Dashboard Admin from local cache unless unsynced local mutations exist.
     */
    fun deleteFromRealtime(jobCardId: String): Boolean {
        val hasPendingLocal = localStore.getPendingMutations().any { it.jobCardId == jobCardId }
        if (hasPendingLocal) return false
        localStore.clearTimerState(jobCardId)
        localStore.deleteJobCard(jobCardId)
        return true
    }

    fun applyRealtimeChecklistUpdate(
        jobCardId: String,
        preChecklist: List<ChecklistItem>,
        postChecklist: List<ChecklistItem>,
        preChecklistRecommendation: String? = null,
        postChecklistRecommendation: String? = null,
    ): JobCard? {
        val existing = localStore.getJobCard(jobCardId) ?: return null
        val preCheckedById = existing.preChecklist.associateBy { it.id }
        val postCheckedById = existing.postChecklist.associateBy { it.id }
        val mergedPre = preChecklist.map { item ->
            val prev = preCheckedById[item.id]
            if (prev != null) item.copy(checked = prev.checked, note = prev.note) else item
        }
        val mergedPost = postChecklist.map { item ->
            val prev = postCheckedById[item.id]
            if (prev != null) item.copy(checked = prev.checked, note = prev.note) else item
        }
        val updated = existing.copy(
            preChecklist = if (mergedPre.isNotEmpty()) mergedPre else existing.preChecklist,
            preChecklistRecommendation = preChecklistRecommendation ?: existing.preChecklistRecommendation,
            postChecklist = if (mergedPost.isNotEmpty()) mergedPost else existing.postChecklist,
            postChecklistRecommendation = postChecklistRecommendation ?: existing.postChecklistRecommendation,
        )
        localStore.saveJobCard(updated)
        return updated
    }

    fun applyRealtimeBillingRulesUpdate(
        jobCardId: String,
        billingConfig: BillingConfig,
        workDoneItems: List<WorkDoneItem>? = null,
        partsUsed: List<PartUsedItem>? = null,
    ): JobCard? {
        val existing = localStore.getJobCard(jobCardId) ?: return null
        val nextWork = workDoneItems ?: existing.workDoneItems
        val nextParts = partsUsed ?: existing.partsUsed
        val updated = existing.copy(
            billingConfig = billingConfig,
            workDoneItems = nextWork,
            partsUsed = nextParts,
            costBreakdown = BillingCalculator.calculate(
                timerSessions = existing.timerSessions,
                workDoneItems = nextWork,
                partsUsed = nextParts,
                config = billingConfig,
            ),
        )
        localStore.saveJobCard(updated)
        return updated
    }
}

/**
 * Full lossless JSON codec for Room persistence of [JobCard].
 */
object JobCardSnapshotCodec {
    fun encode(card: JobCard): String = JSONObject().apply {
        put("id", card.id)
        put("jobCardNo", card.jobCardNo)
        put("assetId", card.assetId)
        put("assetName", card.assetName)
        put("channelId", card.channelId)
        put("channelScope", card.channelScope)
        put("assignedTechnicians", JSONArray(card.assignedTechnicians))
        put("systemType", card.systemType)
        put("clientName", card.clientName)
        put("erpnextCustomerId", card.erpnextCustomerId)
        put("siteName", card.siteName)
        put("siteLocation", card.siteLocation)
        put("siteImageUrl", card.siteImageUrl ?: JSONObject.NULL)
        put("scheduledTimeLabel", card.scheduledTimeLabel)
        put("etaLabel", card.etaLabel)
        put("jobType", card.jobType.wireName)
        put("urgency", card.urgency.wireName)
        put("status", card.status.wireName)
        put("previousContextNote", card.previousContextNote)
        put("assetPhotoLabel", card.assetPhotoLabel)
        put("preChecklistApproved", card.preChecklistApproved)
        put("preChecklistRecommendation", card.preChecklistRecommendation)
        put("postChecklistApproved", card.postChecklistApproved)
        put("postChecklistRecommendation", card.postChecklistRecommendation)
        put("idempotencyKey", card.idempotencyKey)
        put("deviceTimestampIsoUtc", card.deviceTimestampIsoUtc ?: JSONObject.NULL)
        put("monotonicElapsedMs", card.monotonicElapsedMs ?: JSONObject.NULL)
        put("serverReceivedAtIsoUtc", card.serverReceivedAtIsoUtc ?: JSONObject.NULL)
        put("isSynced", card.isSynced)

        card.dataSheet?.let { ds ->
            put("dataSheet", JSONObject().apply {
                put("assetId", ds.assetId)
                put("assetName", ds.assetName)
                put("systemType", ds.systemType)
                put("serialNumber", ds.serialNumber)
                put("capacitySpec", ds.capacitySpec)
                put("lastServiceSummary", ds.lastServiceSummary)
                put("previousTelemetry", encodeTelemetry(ds.previousTelemetry))
                put("filterUnits", JSONArray().apply {
                    ds.filterUnits.forEach { fu ->
                        put(JSONObject().apply {
                            put("unitId", fu.unitId)
                            put("unitName", fu.unitName)
                            put("mediaType", fu.mediaType)
                            put("serviceIntervalDays", fu.serviceIntervalDays)
                            put("cyclesSinceReset", fu.cyclesSinceReset)
                        })
                    }
                })
            })
        }

        put("travelMilestones", JSONArray().apply {
            card.travelMilestones.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.id)
                    put("type", m.type.name)
                    put("label", m.label)
                    put("lat", m.lat)
                    put("lng", m.lng)
                    put("accuracyMeters", m.accuracyMeters.toDouble())
                    put("isMockLocation", m.isMockLocation)
                    put("recordedAtIsoUtc", m.recordedAtIsoUtc)
                    put("monotonicElapsedMs", m.monotonicElapsedMs)
                    put("transportCost", m.transportCost)
                    put("receiptNote", m.receiptNote)
                    put("receiptPhotoUri", m.receiptPhotoUri ?: JSONObject.NULL)
                })
            }
        })

        put("preChecklist", encodeChecklist(card.preChecklist))
        put("postChecklist", encodeChecklist(card.postChecklist))

        put("timerSessions", JSONArray().apply {
            card.timerSessions.forEach { s ->
                put(JSONObject().apply {
                    put("startedAtIsoUtc", s.startedAtIsoUtc ?: JSONObject.NULL)
                    put("pausedAtIsoUtc", s.pausedAtIsoUtc ?: JSONObject.NULL)
                    put("resumedAtIsoUtc", s.resumedAtIsoUtc ?: JSONObject.NULL)
                    put("submittedAtIsoUtc", s.submittedAtIsoUtc ?: JSONObject.NULL)
                    put("activeMs", s.activeMs)
                    put("breakMs", s.breakMs)
                    put("monotonicElapsedMs", s.monotonicElapsedMs)
                    put("adjustmentReason", s.adjustmentReason ?: JSONObject.NULL)
                })
            }
        })

        put("beforeTelemetry", encodeTelemetry(card.beforeTelemetry))
        put("afterTelemetry", encodeTelemetry(card.afterTelemetry))

        put("workDoneItems", JSONArray().apply {
            card.workDoneItems.forEach { w ->
                put(JSONObject().apply {
                    put("id", w.id)
                    put("description", w.description)
                    put("category", w.category)
                    put("serviceItemCode", w.serviceItemCode)
                    put("qty", w.qty)
                    put("unitRate", w.unitRate)
                    put("isBillable", w.isBillable)
                    put("coverageReason", w.coverageReason.wireName)
                    put("lineTotal", w.lineTotal)
                    put("linkedFilterUnitId", w.linkedFilterUnitId ?: JSONObject.NULL)
                    put("linkedPromptId", w.linkedPromptId ?: JSONObject.NULL)
                })
            }
        })

        put("partsUsed", JSONArray().apply {
            card.partsUsed.forEach { p ->
                put(JSONObject().apply {
                    put("erpnextItemCode", p.erpnextItemCode)
                    put("itemName", p.itemName)
                    put("qty", p.qty)
                    put("uom", p.uom)
                    put("unitRate", p.unitRate)
                    put("erpUnitPrice", p.erpUnitPrice)
                    put("dashboardUnitPrice", p.dashboardUnitPrice)
                    put("upwardAdjustmentAmount", p.upwardAdjustmentAmount)
                    put("isBillable", p.isBillable)
                    put("coverageReason", p.coverageReason.wireName)
                    put("lineTotal", p.lineTotal)
                    put("resetsFilterUnitId", p.resetsFilterUnitId ?: JSONObject.NULL)
                })
            }
        })

        put("billingConfig", JSONObject().apply {
            val b = card.billingConfig
            put("currency", b.currency)
            put("technicianCount", b.technicianCount)
            put("technicianMultiplier", b.technicianMultiplier)
            put("hourlyLaborRate", b.hourlyLaborRate)
            put("includeBreakInBilling", b.includeBreakInBilling)
            put("breakBillingApprovalNote", b.breakBillingApprovalNote ?: JSONObject.NULL)
            put("transportMode", b.transportMode.name)
            put("zoneFlatRate", b.zoneFlatRate)
            put("distanceKm", b.distanceKm)
            put("ratePerKm", b.ratePerKm)
            put("actualReceiptCost", b.actualReceiptCost)
            put("transportMinAmount", b.transportMinAmount ?: JSONObject.NULL)
            put("transportMaxAmount", b.transportMaxAmount ?: JSONObject.NULL)
            put("transportBilledAmount", b.transportBilledAmount ?: JSONObject.NULL)
            put("transportZoneRef", b.transportZoneRef)
            put("transportAdminOverride", b.transportAdminOverride)
            put("transportOverrideReason", b.transportOverrideReason ?: JSONObject.NULL)
            put("sharedTripNote", b.sharedTripNote)
            put("sourceWarehouse", b.sourceWarehouse)
        })

        card.technicianSignoff?.let { t ->
            put("technicianSignoff", JSONObject().apply {
                put("technicianName", t.technicianName)
                put("signedAtIsoUtc", t.signedAtIsoUtc)
                put("signatureHash", t.signatureHash)
            })
        }
        card.clientSignoff?.let { c ->
            put("clientSignoff", JSONObject().apply {
                put("clientName", c.clientName)
                put("company", c.company)
                put("positionTitle", c.positionTitle)
                put("signedAtIsoUtc", c.signedAtIsoUtc)
                put("signatureHash", c.signatureHash)
            })
        }
    }.toString()

    fun decode(json: String): JobCard {
        val obj = JSONObject(json)
        val systemType = obj.getString("systemType")
        val timerSessions = decodeTimerSessions(obj.optJSONArray("timerSessions"))
        val workDoneItems = decodeWorkDone(obj.optJSONArray("workDoneItems"))
        val partsUsed = decodeParts(obj.optJSONArray("partsUsed"))
        val billingConfig = decodeBillingConfig(obj.optJSONObject("billingConfig"))
        return JobCard(
            id = obj.getString("id"),
            jobCardNo = obj.getString("jobCardNo"),
            assetId = obj.getString("assetId"),
            assetName = obj.getString("assetName"),
            systemType = systemType,
            clientName = obj.getString("clientName"),
            erpnextCustomerId = obj.getString("erpnextCustomerId"),
            siteName = obj.getString("siteName"),
            siteLocation = obj.getString("siteLocation"),
            siteImageUrl = obj.optString("siteImageUrl", "").takeIf { it.isNotBlank() && it != "null" },
            scheduledTimeLabel = obj.optString("scheduledTimeLabel", ""),
            etaLabel = obj.optString("etaLabel", "45 mins"),
            jobType = JobType.fromWireName(obj.optString("jobType")),
            urgency = JobUrgency.fromWireName(obj.optString("urgency")),
            status = JobCardStatus.fromWireName(obj.optString("status")),
            previousContextNote = obj.optString("previousContextNote", ""),
            assetPhotoLabel = obj.optString("assetPhotoLabel", "Asset Photo Cached"),
            dataSheet = obj.optJSONObject("dataSheet")?.let(::decodeDataSheet),
            travelMilestones = decodeMilestones(obj.optJSONArray("travelMilestones")),
            preChecklist = decodeChecklist(obj.optJSONArray("preChecklist"), SystemChecklistTemplates.preSiteChecklistFor(systemType)),
            preChecklistApproved = obj.optBoolean("preChecklistApproved", false),
            preChecklistRecommendation = obj.optString("preChecklistRecommendation", ""),
            postChecklist = decodeChecklist(obj.optJSONArray("postChecklist"), SystemChecklistTemplates.postSiteChecklistFor(systemType)),
            postChecklistApproved = obj.optBoolean("postChecklistApproved", false),
            postChecklistRecommendation = obj.optString("postChecklistRecommendation", ""),
            timerSessions = timerSessions,
            beforeTelemetry = decodeTelemetry(obj.optJSONObject("beforeTelemetry")),
            afterTelemetry = decodeTelemetry(obj.optJSONObject("afterTelemetry")),
            workDoneItems = workDoneItems,
            partsUsed = partsUsed,
            billingConfig = billingConfig,
            costBreakdown = BillingCalculator.calculate(timerSessions, workDoneItems, partsUsed, billingConfig),
            technicianSignoff = obj.optJSONObject("technicianSignoff")?.let {
                TechnicianSignoff(
                    technicianName = it.getString("technicianName"),
                    signedAtIsoUtc = it.getString("signedAtIsoUtc"),
                    signatureHash = it.getString("signatureHash"),
                )
            },
            clientSignoff = obj.optJSONObject("clientSignoff")?.let {
                ClientSignoff(
                    clientName = it.getString("clientName"),
                    company = it.getString("company"),
                    positionTitle = it.getString("positionTitle"),
                    signedAtIsoUtc = it.getString("signedAtIsoUtc"),
                    signatureHash = it.getString("signatureHash"),
                )
            },
            idempotencyKey = obj.optString("idempotencyKey", "jc-${UUID.randomUUID()}"),
            deviceTimestampIsoUtc = obj.optNullableString("deviceTimestampIsoUtc"),
            monotonicElapsedMs = if (obj.isNull("monotonicElapsedMs")) null else obj.optLong("monotonicElapsedMs"),
            serverReceivedAtIsoUtc = obj.optNullableString("serverReceivedAtIsoUtc"),
            isSynced = obj.optBoolean("isSynced", false),
            channelId = obj.optString(
                "channelId",
                if (obj.optString("assetId").isNotBlank()) "asset-${obj.optString("assetId")}" else "job-${obj.getString("jobCardNo")}",
            ),
            channelScope = obj.optString(
                "channelScope",
                if (obj.optString("assetId").isNotBlank()) "ASSET" else "JOB_CARD",
            ),
            assignedTechnicians = obj.optJSONArray("assignedTechnicians")?.let { arr ->
                List(arr.length()) { idx -> arr.optString(idx) }.filter { it.isNotBlank() }
            }.orEmpty(),
        )
    }

    private fun encodeChecklist(items: List<ChecklistItem>): JSONArray = JSONArray().apply {
        items.forEach {
            put(JSONObject().apply {
                put("id", it.id)
                put("label", it.label)
                put("category", it.category)
                put("required", it.required)
                put("checked", it.checked)
                put("note", it.note)
            })
        }
    }

    private fun decodeChecklist(arr: JSONArray?, fallback: List<ChecklistItem>): List<ChecklistItem> {
        if (arr == null || arr.length() == 0) return fallback
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            ChecklistItem(
                id = o.getString("id"),
                label = o.getString("label"),
                category = o.optString("category", "General"),
                required = o.optBoolean("required", true),
                checked = o.optBoolean("checked", false),
                note = o.optString("note", ""),
            )
        }
    }

    private fun encodeTelemetry(t: TelemetryReading): JSONObject = JSONObject().apply {
        put("pressureBar", t.pressureBar ?: JSONObject.NULL)
        put("flowLph", t.flowLph ?: JSONObject.NULL)
        put("conductivityUsCm", t.conductivityUsCm ?: JSONObject.NULL)
        put("tdsPpm", t.tdsPpm ?: JSONObject.NULL)
        put("turbidityNtu", t.turbidityNtu ?: JSONObject.NULL)
        put("photoUri", t.photoUri ?: JSONObject.NULL)
        if (t.extraParams.isNotEmpty()) {
            put("extraParams", JSONObject(t.extraParams))
        }
    }

    private fun decodeTelemetry(o: JSONObject?): TelemetryReading {
        if (o == null) return TelemetryReading()
        val extraObj = o.optJSONObject("extraParams") ?: o.optJSONObject("extra_params")
        val extraMap = buildMap {
            if (extraObj != null) {
                val keys = extraObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!extraObj.isNull(key)) {
                        put(key, extraObj.optString(key, ""))
                    }
                }
            }
        }
        return TelemetryReading(
            pressureBar = o.optNullableDouble("pressureBar"),
            flowLph = o.optNullableDouble("flowLph"),
            conductivityUsCm = o.optNullableDouble("conductivityUsCm"),
            tdsPpm = o.optNullableDouble("tdsPpm"),
            turbidityNtu = o.optNullableDouble("turbidityNtu"),
            photoUri = o.optNullableString("photoUri"),
            extraParams = extraMap,
        )
    }

    private fun decodeDataSheet(o: JSONObject): AssetDataSheet {
        val unitsArr = o.optJSONArray("filterUnits")
        val units = if (unitsArr == null) emptyList() else List(unitsArr.length()) { i ->
            val u = unitsArr.getJSONObject(i)
            FilterMediaUnit(
                unitId = u.getString("unitId"),
                unitName = u.getString("unitName"),
                mediaType = u.getString("mediaType"),
                serviceIntervalDays = u.optInt("serviceIntervalDays", 90),
                cyclesSinceReset = u.optInt("cyclesSinceReset", 0),
            )
        }
        val sheetsArr = o.optJSONArray("datasheets")
        val datasheets = if (sheetsArr == null) emptyList() else List(sheetsArr.length()) { i ->
            val d = sheetsArr.getJSONObject(i)
            AssetDataSheetDocument(
                datasheetId = d.optString("datasheet_id", d.optString("datasheetId", "ds-$i")),
                title = d.optString("title", d.optString("filename", "Technical Data Sheet")),
                filename = d.optString("filename", "datasheet.pdf"),
                contentType = d.optString("content_type", d.optString("contentType", "application/pdf")),
                fileSizeBytes = d.optInt("file_size_bytes", d.optInt("fileSizeBytes", 0)),
                contentUrl = d.optString("content_url", d.optString("contentUrl", "")),
            )
        }
        return AssetDataSheet(
            assetId = o.getString("assetId"),
            assetName = o.getString("assetName"),
            systemType = o.getString("systemType"),
            serialNumber = o.optString("serialNumber", ""),
            capacitySpec = o.optString("capacitySpec", ""),
            lastServiceSummary = o.optString("lastServiceSummary", ""),
            previousTelemetry = decodeTelemetry(o.optJSONObject("previousTelemetry")),
            filterUnits = units,
            specSheetUrl = o.optNullableString("specSheetUrl") ?: o.optNullableString("spec_sheet_url"),
            datasheets = datasheets,
        )
    }

    private fun decodeMilestones(arr: JSONArray?): List<TravelMilestone> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TravelMilestone(
                id = o.getString("id"),
                type = runCatching { TravelMilestoneType.valueOf(o.getString("type")) }.getOrDefault(TravelMilestoneType.WAYPOINT),
                label = o.optString("label", ""),
                lat = o.optDouble("lat", 0.0),
                lng = o.optDouble("lng", 0.0),
                accuracyMeters = o.optDouble("accuracyMeters", 10.0).toFloat(),
                isMockLocation = o.optBoolean("isMockLocation", false),
                recordedAtIsoUtc = o.optString("recordedAtIsoUtc", ""),
                monotonicElapsedMs = o.optLong("monotonicElapsedMs", 0L),
                transportCost = o.optDouble("transportCost", 0.0),
                receiptNote = o.optString("receiptNote", ""),
                receiptPhotoUri = o.optNullableString("receiptPhotoUri"),
            )
        }
    }

    private fun decodeTimerSessions(arr: JSONArray?): List<TimerSessionRecord> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TimerSessionRecord(
                startedAtIsoUtc = o.optNullableString("startedAtIsoUtc"),
                pausedAtIsoUtc = o.optNullableString("pausedAtIsoUtc"),
                resumedAtIsoUtc = o.optNullableString("resumedAtIsoUtc"),
                submittedAtIsoUtc = o.optNullableString("submittedAtIsoUtc"),
                activeMs = o.optLong("activeMs", 0L),
                breakMs = o.optLong("breakMs", 0L),
                monotonicElapsedMs = o.optLong("monotonicElapsedMs", 0L),
                adjustmentReason = o.optNullableString("adjustmentReason"),
            )
        }
    }

    private fun decodeWorkDone(arr: JSONArray?): List<WorkDoneItem> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            WorkDoneItem(
                id = o.getString("id"),
                description = o.getString("description"),
                category = o.optString("category", "General"),
                serviceItemCode = o.optString("serviceItemCode", "SVC-GEN"),
                qty = o.optDouble("qty", 1.0),
                unitRate = o.optDouble("unitRate", 0.0),
                isBillable = o.optBoolean("isBillable", true),
                coverageReason = CoverageReason.fromWireName(o.optString("coverageReason")),
                lineTotal = o.optDouble("lineTotal", 0.0),
                linkedFilterUnitId = o.optNullableString("linkedFilterUnitId"),
                linkedPromptId = o.optNullableString("linkedPromptId"),
            )
        }
    }

    private fun decodeParts(arr: JSONArray?): List<PartUsedItem> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val rate = o.optDouble("unitRate", 0.0)
            val erpPrice = o.optNullableDouble("erpUnitPrice") ?: rate
            val dashPrice = o.optNullableDouble("dashboardUnitPrice") ?: rate
            PartUsedItem(
                erpnextItemCode = o.getString("erpnextItemCode"),
                itemName = o.getString("itemName"),
                qty = o.optDouble("qty", 1.0),
                uom = o.optString("uom", "Nos"),
                unitRate = dashPrice,
                isBillable = o.optBoolean("isBillable", true),
                coverageReason = CoverageReason.fromWireName(o.optString("coverageReason")),
                lineTotal = o.optDouble("lineTotal", 0.0),
                resetsFilterUnitId = o.optNullableString("resetsFilterUnitId"),
                erpUnitPrice = erpPrice,
                dashboardUnitPrice = dashPrice,
                upwardAdjustmentAmount = o.optNullableDouble("upwardAdjustmentAmount")
                    ?: (dashPrice - erpPrice).coerceAtLeast(0.0),
            )
        }
    }

    private fun decodeBillingConfig(o: JSONObject?): BillingConfig {
        if (o == null) return BillingConfig()
        return BillingConfig(
            currency = o.optString("currency", "KES").ifBlank { "KES" },
            technicianCount = o.optInt("technicianCount", 1),
            hourlyLaborRate = o.optDouble("hourlyLaborRate", 3500.0),
            includeBreakInBilling = o.optBoolean("includeBreakInBilling", false),
            breakBillingApprovalNote = o.optNullableString("breakBillingApprovalNote"),
            transportMode = runCatching { TransportBillingMode.valueOf(o.optString("transportMode")) }
                .getOrDefault(TransportBillingMode.ZONE_FLAT),
            zoneFlatRate = o.optDouble("zoneFlatRate", 2500.0),
            distanceKm = o.optDouble("distanceKm", 0.0),
            ratePerKm = o.optDouble("ratePerKm", 80.0),
            actualReceiptCost = o.optDouble("actualReceiptCost", 0.0),
            sharedTripNote = o.optString("sharedTripNote", ""),
            sourceWarehouse = o.optString("sourceWarehouse", "Main Depot - PURV"),
            technicianMultiplier = o.optDouble("technicianMultiplier", 1.0),
            transportMinAmount = o.optNullableDouble("transportMinAmount"),
            transportMaxAmount = o.optNullableDouble("transportMaxAmount"),
            transportBilledAmount = o.optNullableDouble("transportBilledAmount"),
            transportZoneRef = o.optString("transportZoneRef", ""),
            transportAdminOverride = o.optBoolean("transportAdminOverride", false),
            transportOverrideReason = o.optNullableString("transportOverrideReason"),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONObject.optNullableDouble(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key)
}

/**
 * Realistic field queue distinguishing Client vs. Site vs. Asset so technicians never confuse
 * similarly named clients with a specific RO Plant or Milk ATM.
 */
object SeedAssignedJobs {
    fun defaultJobs(): List<JobCard> = listOf(
        JobCard(
            id = "jc-ro-101",
            jobCardNo = "JC-2026-0412",
            assetId = "RO-PLANT-01",
            assetName = "Industrial RO Plant 2000 LPH",
            systemType = "RO Plant",
            clientName = "Highlands Dairy Ltd",
            erpnextCustomerId = "CUST-HIGHLANDS-DAIRY",
            siteName = "Limuru Bottling Plant",
            siteLocation = "Limuru Industrial Park, Gate B",
            scheduledTimeLabel = "Today • 09:30 AM (Exit 08:45 AM)",
            etaLabel = "35 mins",
            jobType = JobType.QUARTERLY_PREVENTIVE,
            urgency = JobUrgency.HIGH,
            status = JobCardStatus.ASSIGNED,
            previousContextNote = "Last quarter permeate TDS crept to 165 ppm; pre-filter & carbon cartridges due for replacement.",
            dataSheet = AssetDataSheet(
                assetId = "RO-PLANT-01",
                assetName = "Industrial RO Plant 2000 LPH",
                systemType = "RO Plant",
                serialNumber = "PURV-RO-2000-8841",
                capacitySpec = "2,000 LPH • 4x 4040 Membranes • 12 bar",
                lastServiceSummary = "2026-01-12: CIP flush & antiscalant refill (TDS restored to 42 ppm).",
                previousTelemetry = TelemetryReading(
                    pressureBar = 10.4,
                    flowLph = 1920.0,
                    conductivityUsCm = 240.0,
                    tdsPpm = 165.0,
                    turbidityNtu = 0.8,
                ),
                filterUnits = listOf(
                    FilterMediaUnit("FU-SED-01", "5-Micron Sediment Pre-Filter", "PP Cartridge", 90, 94),
                    FilterMediaUnit("FU-CARB-02", "Activated Carbon Block", "GAC Media", 90, 91),
                    FilterMediaUnit("FU-MEM-03", "RO Membrane Bank (4040)", "Polyamide TFC", 365, 210),
                ),
            ),
            billingConfig = BillingConfig(
                currency = "KES",
                technicianCount = 1,
                hourlyLaborRate = 3500.0,
                transportMode = TransportBillingMode.ZONE_FLAT,
                zoneFlatRate = 2500.0,
            ),
            idempotencyKey = "jc-ro-101-submit-v1",
        ),
        JobCard(
            id = "jc-milk-204",
            jobCardNo = "JC-2026-0413",
            assetId = "MILK-ATM-07",
            assetName = "Chilled Milk ATM 500L (Unit #7)",
            systemType = "Milk ATM",
            clientName = "Highlands Dairy Ltd",
            erpnextCustomerId = "CUST-HIGHLANDS-DAIRY",
            siteName = "Westlands Retail Kiosk",
            siteLocation = "Westlands Commercial Centre, Stall 14",
            scheduledTimeLabel = "Today • 01:00 PM (Exit 12:20 PM)",
            etaLabel = "25 mins",
            jobType = JobType.COMPLAINS_FAULTS,
            urgency = JobUrgency.CRITICAL,
            status = JobCardStatus.ASSIGNED,
            previousContextNote = "Client reported dispensing valve drift (+/- 40ml) and chiller compressor cycling rapidly.",
            dataSheet = AssetDataSheet(
                assetId = "MILK-ATM-07",
                assetName = "Chilled Milk ATM 500L (Unit #7)",
                systemType = "Milk ATM",
                serialNumber = "PURV-MATM-500-319",
                capacitySpec = "500L SS304 Tank • 2–4°C Chiller • Digital Flow Valve",
                lastServiceSummary = "2026-02-20: Sanitization & solenoid coil check under AMC.",
                previousTelemetry = TelemetryReading(
                    pressureBar = 2.1,
                    flowLph = 320.0,
                    conductivityUsCm = null,
                    tdsPpm = null,
                    turbidityNtu = null,
                ),
                filterUnits = listOf(
                    FilterMediaUnit("FU-MILK-SEAL", "Food-Grade Dispense Valve Seal", "Silicone Seal", 180, 175),
                ),
            ),
            billingConfig = BillingConfig(
                currency = "KES",
                technicianCount = 1,
                hourlyLaborRate = 3200.0,
                transportMode = TransportBillingMode.DISTANCE,
                distanceKm = 18.0,
                ratePerKm = 80.0,
            ),
            idempotencyKey = "jc-milk-204-submit-v1",
        ),
    )
}
