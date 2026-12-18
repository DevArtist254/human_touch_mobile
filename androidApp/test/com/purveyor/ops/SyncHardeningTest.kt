package com.purveyor.ops

import com.purveyor.ops.chat.data.OkHttpChatApiTransport
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.InMemoryPartOrderLocalStore
import com.purveyor.ops.jobcard.data.InMemoryWorkDoneLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.OkHttpPartOrderApiTransport
import com.purveyor.ops.jobcard.data.OkHttpWorkDoneApiTransport
import com.purveyor.ops.jobcard.data.PartOrderRepository
import com.purveyor.ops.jobcard.data.RealtimeJobEventApplier
import com.purveyor.ops.jobcard.data.RealtimeJobEventType
import com.purveyor.ops.jobcard.data.RealtimeSyncEvent
import com.purveyor.ops.jobcard.data.SyncWorkScheduler
import com.purveyor.ops.jobcard.data.WorkDoneRepository
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.PersistedJobTimerState
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.JobTimerPhase
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncHardeningTest {

    private class FakeClockSource(
        var wallMs: Long = 1_797_321_600_000L,
        var monoMs: Long = 100_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun clock(): TimeAuthorityClock = TimeAuthorityClock(this)
    }

    private class RecordingSyncScheduler : SyncWorkScheduler {
        var scheduledCount: Int = 0
        override fun scheduleImmediateSync(baseUrl: String, accessToken: String?, deviceId: String?) {
            scheduledCount += 1
        }
    }

    private fun sampleJob(id: String = "jc-sync-1", status: JobCardStatus = JobCardStatus.IN_PROGRESS): JobCard =
        JobCard(
            id = id,
            jobCardNo = "JC-2026-8801",
            assetId = "RO-SYNC-01",
            assetName = "Sync Test RO Plant",
            systemType = "RO Plant",
            clientName = "Sync Dairy Ltd",
            erpnextCustomerId = "CUST-SYNC",
            siteName = "Limuru Plant",
            siteLocation = "Limuru",
            scheduledTimeLabel = "09:00 EAT",
            jobType = JobType.QUARTERLY_PREVENTIVE,
            urgency = JobUrgency.NORMAL,
            status = status,
            billingConfig = BillingConfig(currency = "KES", transportBilledAmount = 1500.0),
            idempotencyKey = "jc-key-$id",
        )

    @Test
    fun partOrder401And403PreservePendingQueueAndTriggerWorkScheduler() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":"Expired JWT"}"""))
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"detail":"Forbidden"}"""))

            val baseUrl = server.url("/").toString().trimEnd('/')
            val scheduler = RecordingSyncScheduler()
            val clockSource = FakeClockSource()
            val store = InMemoryPartOrderLocalStore()
            val repo = PartOrderRepository(
                store = store,
                clock = clockSource,
                transport = OkHttpPartOrderApiTransport(baseUrl = baseUrl),
                syncScheduler = scheduler,
                baseUrl = baseUrl,
            )

            val job = sampleJob()
            repo.requestAdditionalPart(
                jobCard = job,
                erpnextItemCode = "FILT-20",
                itemName = "20in Sediment Filter",
                qty = 2.0,
                uom = "Nos",
                erpUnitPrice = 0.0,
                dashboardUnitPrice = 0.0,
                isBillable = true,
                coverageType = CoverageReason.BILLABLE,
                idempotencyKey = "po-401-keep-1",
            )

            assertEquals(1, scheduler.scheduledCount, "Requesting additional part must trigger WorkManager sync")
            assertEquals(1, store.listPendingActions().size)

            // Flush gets 401 -> MUST NOT drop offline pending action!
            val res401 = repo.flushPendingPartOrderActions(
                accessToken = "stale-jwt",
                deviceId = "DEV-SYNC-1",
            )
            assertEquals(0, res401.syncedCount)
            assertEquals(1, res401.failedCount)
            assertEquals(1, store.listPendingActions().size, "HTTP 401 must keep pending part order action in queue")

            // Flush gets 403 -> MUST NOT drop offline pending action!
            val res403 = repo.flushPendingPartOrderActions(
                accessToken = "stale-jwt",
                deviceId = "DEV-SYNC-1",
            )
            assertEquals(0, res403.syncedCount)
            assertEquals(1, res403.failedCount)
            assertEquals(1, store.listPendingActions().size, "HTTP 403 must keep pending part order action in queue")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun workDone401PreservesPendingQueueAndTriggersWorkScheduler() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":"Expired JWT"}"""))

            val baseUrl = server.url("/").toString().trimEnd('/')
            val scheduler = RecordingSyncScheduler()
            val clockSource = FakeClockSource()
            val store = InMemoryWorkDoneLocalStore()
            val repo = WorkDoneRepository(
                store = store,
                transport = OkHttpWorkDoneApiTransport(baseUrl = baseUrl),
                clock = clockSource,
                syncScheduler = scheduler,
                baseUrl = baseUrl,
            )

            repo.requestAdditionalWorkOrder(
                jobCard = sampleJob(),
                title = "Replace HP Pump Mechanical Seal",
                description = "Leaking under 12 bar load",
                category = "Mechanical",
                qty = 1.0,
                requestedByTechId = "tech-1",
                requestedByName = "Alice",
                idempotencyKey = "wd-401-keep-1",
            )

            assertEquals(1, scheduler.scheduledCount, "Requesting work done order must trigger WorkManager sync")
            assertEquals(1, store.listPendingActions().size)

            val res401 = repo.flushPendingWorkDoneActions(
                authToken = "stale-jwt",
                deviceId = "DEV-SYNC-1",
            )
            assertEquals(0, res401.syncedCount)
            assertEquals(1, res401.remainingCount, "HTTP 401 must keep pending work done action in queue")
            assertEquals(1, store.listPendingActions().size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun realtimeEventApplierHandlesResetToAssignedAndJobCardDeleted() {
        val store = InMemoryJobCardLocalStore()
        val repo = JobCardRepository(
            localStore = store,
            seedDemoJobsIfEmpty = false,
        )
        repo.saveLocal(sampleJob("jc-sync-1", status = JobCardStatus.IN_PROGRESS))
        store.saveTimerState(
            PersistedJobTimerState(
                jobCardId = "jc-sync-1",
                phase = JobTimerPhase.ACTIVE,
                accumulatedActiveMs = 120_000L,
                accumulatedBreakMs = 0L,
                phaseStartedMonotonicMs = 100_000L,
                startedAtIsoUtc = "2026-12-15T09:00:00Z",
                pausedAtIsoUtc = null,
                resumedAtIsoUtc = null,
            )
        )
        assertNotNull(store.loadTimerState("jc-sync-1"))

        val applier = RealtimeJobEventApplier(repo)

        // 1. Admin reset-to-assigned clears timer and restores ASSIGNED status
        val resetPayload = JSONObject().apply {
            put("reset_to_assigned", true)
            put(
                "job_card",
                JSONObject().apply {
                    put("id", "jc-sync-1")
                    put("job_card_no", "JC-2026-8801")
                    put("asset_id", "RO-SYNC-01")
                    put("client_name", "Sync Dairy Ltd")
                    put("site_name", "Limuru Plant")
                    put("site_location", "Limuru")
                    put("system_type", "RO Plant")
                    put("status", "Assigned")
                    put("assigned_technician", "tech-1")
                },
            )
        }
        val resetResult = applier.apply(
            RealtimeSyncEvent(
                eventSeq = 10L,
                eventId = "evt-reset-1",
                eventType = RealtimeJobEventType.JOB_CARD_ASSIGNED,
                jobCardId = "jc-sync-1",
                assetId = "RO-SYNC-01",
                channelId = "asset-RO-SYNC-01",
                payload = resetPayload,
                createdAtIsoUtc = "2026-12-15T09:05:00Z",
            )
        )
        assertNotNull(resetResult.updatedJobCard)
        assertEquals(JobCardStatus.ASSIGNED, repo.getJobCard("jc-sync-1")?.status)
        assertNull(store.loadTimerState("jc-sync-1"), "Reset to Assigned must clear local timer state")

        // 2. Admin delete removes job card from local repository
        val delPayload = JSONObject().apply {
            put("deleted", true)
            put("job_card_id", "jc-sync-1")
        }
        applier.apply(
            RealtimeSyncEvent(
                eventSeq = 11L,
                eventId = "evt-del-1",
                eventType = RealtimeJobEventType.JOB_CARD_DELETED,
                jobCardId = "jc-sync-1",
                assetId = "RO-SYNC-01",
                channelId = "asset-RO-SYNC-01",
                payload = delPayload,
                createdAtIsoUtc = "2026-12-15T09:06:00Z",
            )
        )
        assertNull(repo.getJobCard("jc-sync-1"), "JOB_CARD_DELETED must evict job card from local store")
    }

    @Test
    fun chatTransportHydratesJobScopedChannelWithNullAssetIdWithoutCrashing() {
        val server = MockWebServer()
        server.start()
        try {
            val responseJson = JSONObject().apply {
                put(
                    "channels",
                    JSONArray().put(
                        JSONObject().apply {
                            put("channel_id", "job-JC-2026-8801")
                            put("channel_scope", "JOB_CARD")
                            put("asset_id", JSONObject.NULL)
                            put("job_card_id", "jc-sync-1")
                            put("job_card_no", "JC-2026-8801")
                            put("site_name", "Limuru Plant")
                            put("system_type", "Field Service")
                            put("unread_count", 2)
                        }
                    )
                )
            }
            server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson.toString()))

            val baseUrl = server.url("/").toString().trimEnd('/')
            val transport = OkHttpChatApiTransport(baseUrl = baseUrl)
            val result = transport.fetchChannels(
                accessToken = "valid-jwt",
                deviceId = "DEV-SYNC-1",
            )
            assertTrue(result.success)
            assertEquals(1, result.channels.size)
            val ch = result.channels.first()
            assertEquals("job-JC-2026-8801", ch.channelId)
            assertEquals("JOB_CARD", ch.channelScope)
            assertEquals("jc-sync-1", ch.jobCardId)
            assertEquals("JC-2026-8801", ch.jobCardNo)
            assertFalse(ch.assetId.equals("null", ignoreCase = true), "Null asset_id must not become literal 'null'")
            assertTrue(ch.assetId.isBlank())
        } finally {
            server.shutdown()
        }
    }
}
