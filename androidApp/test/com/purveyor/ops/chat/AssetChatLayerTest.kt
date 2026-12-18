package com.purveyor.ops.chat

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.data.OkHttpChatApiTransport
import com.purveyor.ops.chat.domain.AssetChatChannel
import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatSyncStatus
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.ui.ChatScreenDestination
import com.purveyor.ops.chat.ui.ChatViewModel
import com.purveyor.ops.chat.ui.formatChannelSubtitle
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.domain.CostBreakdown
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.TimerSessionRecord
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryAdminPromptStore
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminEvidenceSnapshot
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.AdminPromptSeverity
import com.purveyor.ops.lifecycle.domain.AdminQuickActionType
import com.purveyor.ops.lifecycle.domain.FilterDecisionAction
import com.purveyor.ops.lifecycle.domain.FilterHeadType
import com.purveyor.ops.lifecycle.domain.FilterTechnologyType
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssetChatLayerTest {

    private class FixedClock(
        var wallMs: Long = 1_796_803_200_000L, // 2026-12-09T08:00:00.000Z
        var monoMs: Long = 120_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
    }

    private fun sampleJobCard(id: String, assetId: String, grandTotal: Double): JobCard = JobCard(
        id = id,
        jobCardNo = "JC-$id",
        assetId = assetId,
        assetName = "Asset $assetId",
        systemType = "RO Plant",
        clientName = "Client $assetId",
        erpnextCustomerId = "CUST-$assetId",
        siteName = "Site $assetId",
        siteLocation = "Nairobi",
        scheduledTimeLabel = "09:00",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.NORMAL,
        status = JobCardStatus.COMPLETED,
        timerSessions = listOf(TimerSessionRecord(startedAtIsoUtc = "2026-12-09T09:00:00.000Z", activeMs = 7_200_000L)),
        costBreakdown = CostBreakdown(activeHours = 2.0, grandTotal = grandTotal),
        idempotencyKey = "idem-jc-$id",
        deviceTimestampIsoUtc = "2026-12-09T09:00:00.000Z",
        isSynced = true,
    )

    @Test
    fun qrScopedOperatorCannotAccessOtherAssetsOrViewInternalBillingFields() {
        val jobStore = InMemoryJobCardLocalStore()
        val jobRepo = JobCardRepository(localStore = jobStore)
        jobStore.saveJobCard(sampleJobCard("jc-a1", "ASSET-A", grandTotal = 640.50))
        jobStore.saveJobCard(sampleJobCard("jc-b2", "ASSET-B", grandTotal = 910.00))

        val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
        val adminRepo = AdminPromptRepository(volumeRepository = volRepo, promptStore = InMemoryAdminPromptStore())
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val clock = FixedClock().buildClock()

        val vm = ChatViewModel(
            chatRepository = chatRepo,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = adminRepo,
            clock = clock,
            initialViewerRole = ChatViewerRole.OPERATOR,
            initialScopedAssetId = "ASSET-A",
            initialSubjectId = "+254700111222",
            seedDemoCardsIfEmpty = false,
        )

        val opState = vm.uiState.value
        assertEquals(ChatScreenDestination.ASSET_CHANNEL, opState.destination)
        assertEquals(listOf("ASSET-A"), opState.channels.map { it.assetId })
        assertEquals("ASSET-A", opState.activeChannel?.assetId)

        // Attempt to open ASSET-B channel must be rejected
        vm.openChannel(ChatPrivacyRedactor.channelIdForAsset("ASSET-B"))
        assertEquals("ASSET-A", vm.uiState.value.activeChannel?.assetId)

        // Job Card event card for ASSET-A has billing completely stripped for Operator
        val jcMsgOp = vm.uiState.value.messages.firstOrNull { it.messageKind == ChatMessageKind.JOB_CARD_EVENT }
        assertNotNull(jcMsgOp)
        assertNull(jcMsgOp.billableTotalOrNull())
        assertFalse(jcMsgOp.bodyText.contains("640.50"))
        assertFalse(jcMsgOp.bodyText.contains("Total:"))
        assertFalse(jcMsgOp.bodyText.contains("KES"))

        // Switching to Technician reveals both channels, but internal Job Card billing remains strictly redacted per company policy
        vm.configureScope(ChatViewerRole.TECHNICIAN, null, "tech_001")
        assertTrue(vm.uiState.value.channels.any { it.assetId == "ASSET-B" })
        vm.openChannel(ChatPrivacyRedactor.channelIdForAsset("ASSET-A"))
        val jcMsgTech = vm.uiState.value.messages.firstOrNull { it.messageKind == ChatMessageKind.JOB_CARD_EVENT }
        assertNotNull(jcMsgTech)
        assertNull(jcMsgTech.billableTotalOrNull())
        assertFalse(jcMsgTech.bodyText.contains("640.50"))
        assertFalse(jcMsgTech.bodyText.contains("KES"))

        // Transport exemption: Technician still sees TRANSPORT_COST_UPDATE totals/range, while Operator does not
        val transportCard = ChatMessage(
            messageId = "tr-card-1",
            idempotencyKey = "tr-card-1",
            channelId = ChatPrivacyRedactor.channelIdForAsset("ASSET-A"),
            assetId = "ASSET-A",
            senderType = ChatSenderType.HUMAN_TECH,
            senderId = "tech_001",
            senderName = "Field Tech",
            senderRoleBadge = "Tech",
            messageKind = ChatMessageKind.TRANSPORT_COST_UPDATE,
            bodyText = "Transport receipts updated • 2 receipt(s) • Total: KES 1,850.00 (Approved KES 1,200 - KES 2,500)",
            structuredPayloadJson = """{"receipt_count":2,"total_receipts_amount":1850.0,"transport_min_amount":1200.0,"transport_max_amount":2500.0,"transport_range_status":"WITHIN_RANGE"}""",
            occurredAtDeviceIsoUtc = "2026-12-09T09:00:00.000Z",
        )
        val techTransport = ChatPrivacyRedactor.redactMessageForViewer(transportCard, ChatViewerRole.TECHNICIAN)
        assertTrue(techTransport.bodyText.contains("KES 1,850.00"))
        assertEquals(1850.0, techTransport.parsedPayload().optDouble("total_receipts_amount"))
        val opTransport = ChatPrivacyRedactor.redactMessageForViewer(transportCard, ChatViewerRole.OPERATOR)
        assertFalse(opTransport.bodyText.contains("1,850"))
        assertFalse(opTransport.parsedPayload().has("total_receipts_amount"))

        // Switching to Admin reveals both channels and full billable total in KES
        vm.configureScope(ChatViewerRole.ADMIN, null, "admin_001")
        assertTrue(vm.uiState.value.channels.any { it.assetId == "ASSET-B" })
        vm.openChannel(ChatPrivacyRedactor.channelIdForAsset("ASSET-A"))
        val jcMsgAdmin = vm.uiState.value.messages.firstOrNull { it.messageKind == ChatMessageKind.JOB_CARD_EVENT }
        assertNotNull(jcMsgAdmin)
        assertEquals(640.50, jcMsgAdmin.billableTotalOrNull())
        assertTrue(jcMsgAdmin.bodyText.contains("KES 640.50"))
    }

    @Test
    fun engineProgramEmitsStructuredCardsAndJobCardThreadFiltersReplies() {
        val jobStore = InMemoryJobCardLocalStore()
        val jobRepo = JobCardRepository(localStore = jobStore)
        jobStore.saveJobCard(sampleJobCard("jc-thread-1", "RO-PLANT-01", grandTotal = 320.0))

        val volStore = InMemoryVolumeLifecycleStore()
        val volRepo = VolumeLifecycleRepository(store = volStore)
        volStore.saveReading(
            VolumeCaptureReading(
                readingId = "vol-chat-1",
                idempotencyKey = "idem-vol-chat-1",
                assetId = "RO-PLANT-01",
                filterUnitId = "FU-SAND-1",
                meterType = MeterType.MECHANICAL_REGISTER_M3,
                photoUri = "content://purveyor/meter-chat.jpg",
                confirmedVolumeM3 = 188.0,
                deltaVolumeM3 = 21.0,
                derivedFlowRateM3h = 2.0,
                capturedAtDeviceIsoUtc = "2026-12-09T07:45:00.000Z",
                monotonicElapsedMs = 45_000L,
                verificationFlag = VolumeVerificationFlag.VERIFIED,
                isSynced = true,
            ),
        )

        val promptStore = InMemoryAdminPromptStore()
        promptStore.upsertPrompt(
            AdminActionPrompt(
                promptId = "prm-chat-1",
                dedupKey = "dedup-prm-chat-1",
                assetId = "RO-PLANT-01",
                filterUnitId = "FU-SAND-1",
                unitName = "Sand Vessel 1",
                technologyType = FilterTechnologyType.SAND_MULTIMEDIA,
                headType = FilterHeadType.AUTOMATIC,
                promptReason = AdminPromptReason.FILTER_CHANGE_WARNING,
                decisionAction = FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
                severity = AdminPromptSeverity.WARNING,
                title = "Filter Change Recommended — RUL ~14 days / 12.4 m³ left",
                summary = "Media nearing capacity threshold",
                recommendedNextStep = "Prepare replacement Job Card",
                quickActionType = AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                evidenceSnapshot = AdminEvidenceSnapshot(
                    confirmedVolumeM3 = 188.0,
                    cumulativeVolumeM3 = 188.0,
                    estimatedRulM3 = 12.4,
                    estimatedRulDays = 14.0,
                ),
                createdAtIsoUtc = "2026-12-09T08:05:00.000Z",
                updatedAtIsoUtc = "2026-12-09T08:05:00.000Z",
            ),
        )
        val adminRepo = AdminPromptRepository(volumeRepository = volRepo, promptStore = promptStore)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())

        val vm = ChatViewModel(
            chatRepository = chatRepo,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = adminRepo,
            clock = FixedClock().buildClock(),
            seedDemoCardsIfEmpty = false,
        )

        val channelId = ChatPrivacyRedactor.channelIdForAsset("RO-PLANT-01")
        vm.openChannel(channelId)
        vm.emitFollowUpCallReminder(
            assetId = "RO-PLANT-01",
            contactName = "Site Operator",
            reason = "Verify backwash timer setting",
            jobCardId = "jc-thread-1",
        )

        val kinds = vm.uiState.value.messages.map { it.messageKind }.toSet()
        assertTrue(ChatMessageKind.VOLUME_CAPTURE_CARD in kinds)
        assertTrue(ChatMessageKind.FILTER_CHANGE_ALERT in kinds)
        assertTrue(ChatMessageKind.JOB_CARD_EVENT in kinds)
        assertTrue(ChatMessageKind.FOLLOW_UP_CALL_CARD in kinds)
        assertTrue(vm.uiState.value.messages.all { it.senderType == ChatSenderType.ENGINE_PROGRAM })

        // Open Job Card thread and post a technician reply -> thread contains only jc-thread-1 messages
        vm.openJobCardThread(channelId, "jc-thread-1")
        vm.updateComposerText("Pressure gauges checked and flushed")
        vm.sendMessage()

        val threadMsgs = vm.uiState.value.messages
        assertEquals(ChatScreenDestination.JOB_CARD_THREAD, vm.uiState.value.destination)
        assertTrue(threadMsgs.all { it.jobCardId == "jc-thread-1" })
        assertTrue(threadMsgs.any { it.senderType == ChatSenderType.HUMAN_TECH && it.bodyText.contains("Pressure gauges") })
    }

    @Test
    fun offlineChatMessagesQueueAndSyncIdempotentlyWithoutDuplication() {
        val server = MockWebServer()
        // 1st flush attempt fails with 503 (offline/server outage)
        server.enqueue(MockResponse().setResponseCode(503).setBody("Unavailable"))
        // 2nd flush attempt succeeds and returns server-confirmed message
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "duplicate": false,
                  "message": {
                    "message_id": "srv-msg-101",
                    "idempotency_key": "idem-offline-chat-101",
                    "channel_id": "asset-RO-PLANT-01",
                    "asset_id": "RO-PLANT-01",
                    "job_card_id": null,
                    "parent_message_id": null,
                    "sender_type": "HUMAN_OPERATOR",
                    "sender_id": "+254700111222",
                    "sender_name": "Operator (+254700111222)",
                    "sender_role_badge": "Operator",
                    "message_kind": "PHOTO_NOTE",
                    "body_text": "Gauge photo taken offline",
                    "attachment_url": "https://cdn.purveyor.ops/gauge-101.jpg",
                    "attachment_local_uri": "content://purveyor/local/gauge-101.jpg",
                    "structured_payload": {},
                    "occurred_at_device": "2026-12-09T08:00:00.000Z",
                    "monotonic_elapsed_ms": 120000,
                    "server_received_at": "2026-12-09T08:15:00.000Z",
                    "sync_status": "Synced"
                  }
                }
                """.trimIndent(),
            ),
        )
        // Remote pull after sync
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"channels": []}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"messages": []}""",
            ),
        )
        server.start()

        try {
            val chatStore = InMemoryChatLocalStore()
            val chatRepo = AssetChatRepository(
                store = chatStore,
                transport = OkHttpChatApiTransport(baseUrl = server.url("/").toString()),
            )
            val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
            val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
            val adminRepo = AdminPromptRepository(volumeRepository = volRepo, promptStore = InMemoryAdminPromptStore())

            val vm = ChatViewModel(
                chatRepository = chatRepo,
                jobCardRepository = jobRepo,
                volumeRepository = volRepo,
                adminPromptRepository = adminRepo,
                clock = FixedClock().buildClock(),
                initialViewerRole = ChatViewerRole.OPERATOR,
                initialScopedAssetId = "RO-PLANT-01",
                initialSubjectId = "+254700111222",
                seedDemoCardsIfEmpty = false,
            )

            // Compose photo message offline
            vm.updateComposerText("Gauge photo taken offline")
            vm.attachPhoto("content://purveyor/local/gauge-101.jpg")
            val queued = vm.sendMessage(idempotencyKey = "idem-offline-chat-101")
            assertNotNull(queued)
            assertEquals(ChatSyncStatus.QUEUED_OFFLINE, queued.syncStatus)
            assertEquals(1, vm.uiState.value.pendingSyncCount)

            // 1st sync fails (503) -> message stays queued
            val failOutcome = chatRepo.flushPendingMessages(accessToken = "tok-op")
            assertEquals(1, failOutcome.failedCount)
            assertEquals(1, failOutcome.remainingPending)

            // 2nd sync succeeds -> message updates in place by idempotency_key without duplicating
            vm.syncNow(accessToken = "tok-op")
            assertEquals(0, vm.uiState.value.pendingSyncCount)

            val matching = vm.uiState.value.messages.filter { it.idempotencyKey == "idem-offline-chat-101" }
            assertEquals(1, matching.size)
            assertEquals(ChatSyncStatus.SYNCED, matching.first().syncStatus)
            assertEquals("srv-msg-101", matching.first().messageId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun channelSubtitleFormattingStripsBlankAndLiteralNullFields() {
        val withNullAsset = AssetChatChannel(
            channelId = "job-jc-20261212-110",
            assetId = "null",
            channelName = "job-jc-20261212-110",
            siteName = "Limuru Bottling Plant",
            systemType = "RO Plant",
            channelScope = "JOB_CARD",
            jobCardNo = "jc-20261212-110",
        )
        assertEquals("Limuru Bottling Plant · RO Plant", formatChannelSubtitle(withNullAsset))

        val withValidAsset = AssetChatChannel(
            channelId = "asset-RO-PLANT-04",
            assetId = "RO-PLANT-04",
            channelName = "asset-RO-PLANT-04",
            siteName = "Limuru Bottling Plant",
            systemType = "RO Plant",
        )
        assertEquals("RO-PLANT-04 · Limuru Bottling Plant · RO Plant", formatChannelSubtitle(withValidAsset))

        val withOnlyJobFallback = AssetChatChannel(
            channelId = "job-jc-20261212-119",
            assetId = "  ",
            channelName = "job-jc-20261212-119",
            siteName = "NULL",
            systemType = "",
            jobCardNo = "JC-20261212-119",
        )
        assertEquals("Job JC-20261212-119", formatChannelSubtitle(withOnlyJobFallback))
    }
}
