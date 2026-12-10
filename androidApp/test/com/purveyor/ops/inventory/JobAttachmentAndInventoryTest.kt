package com.purveyor.ops.inventory

import com.purveyor.ops.chat.data.AssetChatRepository
import com.purveyor.ops.chat.data.InMemoryChatLocalStore
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.ui.ChatViewModel
import com.purveyor.ops.inventory.data.InMemoryInventoryAndAttachmentStore
import com.purveyor.ops.inventory.data.InventoryAndAttachmentRepository
import com.purveyor.ops.inventory.data.OkHttpInventoryAndAttachmentApiTransport
import com.purveyor.ops.inventory.domain.AttachmentUploadStatus
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.InventoryDecisionAction
import com.purveyor.ops.inventory.domain.InventoryFulfillmentMode
import com.purveyor.ops.inventory.domain.InventoryLineDecision
import com.purveyor.ops.inventory.domain.InventoryRequestLine
import com.purveyor.ops.inventory.domain.InventoryRequestStatus
import com.purveyor.ops.inventory.domain.InventoryRequestUrgency
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsViewModel
import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JobAttachmentAndInventoryTest {

    private fun testClock(): TimeAuthorityClock = TimeAuthorityClock(
        clockSource = object : ClockSource {
            private var mono = 50_000L
            private var wall = 1_796_893_200_000L // 2026-12-10T09:00:00Z
            override fun wallClockEpochMs(): Long = wall.also { wall += 1_000L }
            override fun elapsedRealtimeMs(): Long = mono.also { mono += 1_000L }
        },
    )

    @Test
    fun testOfflinePhotoAndInventoryRequestQueueSyncIdempotentlyWithoutDuplicateMaterialRequests() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString()
            val store = InMemoryInventoryAndAttachmentStore()
            val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
            val repo = InventoryAndAttachmentRepository(
                store = store,
                chatRepository = chatRepo,
                apiTransport = OkHttpInventoryAndAttachmentApiTransport(baseUrl = baseUrl),
                syncBaseUrl = baseUrl,
            )

            // 1. Queue photo & inventory request offline
            val att = repo.queueJobPhotoAttachment(
                assetId = "RO-PLANT-01",
                jobCardId = "JC-2026-001",
                viewerRole = ChatViewerRole.TECHNICIAN,
                actorId = "tech_001",
                actorName = "Technician (tech_001)",
                photoTag = PhotoTag.PART_NEEDED,
                caption = "Split membrane end-cap",
                localFileUri = "content://purveyor/cam/membrane_01.jpg",
                requestedVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
                capturedAtDeviceIsoUtc = "2026-12-10T09:00:00Z",
                monotonicElapsedMs = 15_000L,
                idempotencyKey = "att-offline-001",
            )
            // Idempotent repeat does not duplicate
            val attRepeat = repo.queueJobPhotoAttachment(
                assetId = "RO-PLANT-01",
                jobCardId = "JC-2026-001",
                viewerRole = ChatViewerRole.TECHNICIAN,
                actorId = "tech_001",
                actorName = "Technician (tech_001)",
                photoTag = PhotoTag.PART_NEEDED,
                caption = "Split membrane end-cap",
                localFileUri = "content://purveyor/cam/membrane_01.jpg",
                requestedVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
                capturedAtDeviceIsoUtc = "2026-12-10T09:00:00Z",
                monotonicElapsedMs = 15_000L,
                idempotencyKey = "att-offline-001",
            )
            assertEquals(att.attachmentId, attRepeat.attachmentId)

            val invReq = repo.queueInventoryPartRequest(
                jobCardId = "JC-2026-001",
                assetId = "RO-PLANT-01",
                requestedByTechId = "tech_001",
                requestedByName = "Technician (tech_001)",
                urgency = InventoryRequestUrgency.IMMEDIATE_ON_SITE,
                fulfillmentMode = InventoryFulfillmentMode.SITE_DISPATCH,
                notes = "Need urgent drop-off",
                referencePhotoIds = listOf(att.attachmentId),
                lines = listOf(
                    InventoryRequestLine(
                        lineId = "line-1",
                        erpnextItemCode = "MEMB-RO-4040",
                        itemName = "RO Membrane 4040 Brackish",
                        requestedQty = 2.0,
                        uom = "Nos",
                        unitRateHint = 28500.0,
                    ),
                ),
                createdAtDeviceIsoUtc = "2026-12-10T09:02:00Z",
                idempotencyKey = "inv-offline-001",
            )
            assertEquals(2, repo.pendingSyncCount())

            // 2. First sync attempt fails with 503 -> items stay queued for WorkManager retry
            server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
            val failedReport = repo.flushPendingQueue(accessToken = "tok-tech", deviceId = "DEV-01")
            assertEquals(1, failedReport.attachmentsFailed)
            assertEquals(1, failedReport.requestsFailed)
            assertEquals(2, failedReport.remainingPendingCount)
            assertEquals(
                AttachmentUploadStatus.FAILED,
                store.getAttachmentByIdempotency("att-offline-001")?.uploadStatus,
            )

            // 3. Second sync succeeds -> pending queue drains cleanly
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "attachment": {
                        "attachment_id": "${att.attachmentId}",
                        "remote_url": "https://media.purveyor.ops/assets/RO-PLANT-01/${att.attachmentId}.jpg",
                        "thumbnail_url": "https://media.purveyor.ops/assets/RO-PLANT-01/${att.attachmentId}_thumb.jpg",
                        "server_received_at": "2026-12-10T09:05:00Z"
                      },
                      "duplicate": false,
                      "server_time_utc": "2026-12-10T09:05:00Z"
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "request": {
                        "request_id": "${invReq.requestId}",
                        "status": "Pending_Inventory_Approval",
                        "server_received_at": "2026-12-10T09:05:01Z"
                      },
                      "duplicate": false,
                      "server_time_utc": "2026-12-10T09:05:01Z"
                    }
                    """.trimIndent(),
                ),
            )
            val okReport = repo.flushPendingQueue(accessToken = "tok-tech", deviceId = "DEV-01")
            assertEquals(1, okReport.attachmentsSynced)
            assertEquals(1, okReport.requestsSynced)
            assertEquals(0, okReport.remainingPendingCount)
            assertEquals(
                AttachmentUploadStatus.SYNCED,
                store.getAttachmentByIdempotency("att-offline-001")?.uploadStatus,
            )

            // 4. Approve then transition to Dispatched -> single ERPNext Material Request ID (no duplicate)
            val approved = repo.applyInventoryManagerDecision(
                requestId = invReq.requestId,
                action = InventoryDecisionAction.APPROVE,
                reviewerRole = ChatViewerRole.INVENTORY_MANAGER,
                reviewerId = "inv-mgr-01",
                reviewerName = "Inventory Manager",
                reviewNotes = "Approved from Nairobi Central Store",
                reviewedAtIsoUtc = "2026-12-10T09:10:00Z",
            )
            val mrId = approved.erpnextMaterialRequestId
            assertNotNull(mrId)
            assertTrue(mrId.startsWith("MR-PURV-"))

            val dispatched = repo.applyInventoryManagerDecision(
                requestId = invReq.requestId,
                action = InventoryDecisionAction.DISPATCHED,
                reviewerRole = ChatViewerRole.INVENTORY_MANAGER,
                reviewerId = "inv-mgr-01",
                reviewerName = "Inventory Manager",
                reviewNotes = "Rider dispatched",
                reviewedAtIsoUtc = "2026-12-10T09:15:00Z",
            )
            assertEquals(InventoryRequestStatus.DISPATCHED, dispatched.status)
            assertEquals(mrId, dispatched.erpnextMaterialRequestId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testInternalOpsOnlyPhotosRedactedForOperatorAndClientSignerInGalleryAndChat() {
        val clock = testClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
        val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
        val promptRepo = AdminPromptRepository(volumeRepository = volRepo)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val invRepo = InventoryAndAttachmentRepository(
            store = InMemoryInventoryAndAttachmentStore(),
            chatRepository = chatRepo,
        )

        val chatVm = ChatViewModel(
            chatRepository = chatRepo,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = promptRepo,
            clock = clock,
            seedDemoCardsIfEmpty = false,
        )
        val invVm = InventoryAndAttachmentsViewModel(
            repository = invRepo,
            clock = clock,
            onChatFeedMutated = { chatVm.refreshLocalProjection() },
        )

        // Technician attaches 1 Shared Fault_Evidence photo + 1 Internal_Ops_Only Receipt photo on RO-PLANT-01
        invVm.configureScope(ChatViewerRole.TECHNICIAN, null, "tech_001", "Technician")
        invVm.addDraftPhotoUri("content://purveyor/fault_ro01.jpg")
        invVm.selectPhotoTag(PhotoTag.FAULT_EVIDENCE)
        invVm.selectVisibility(AttachmentVisibility.SHARED_ASSET_THREAD)
        invVm.updatePhotoCaption("Leaking brine seal")
        invVm.submitDraftPhotos(assetId = "RO-PLANT-01", jobCardId = "JC-VIS-01")

        invVm.addDraftPhotoUri("content://purveyor/receipt_ro01.jpg")
        invVm.selectPhotoTag(PhotoTag.RECEIPT) // defaults to Internal_Ops_Only for tech
        invVm.updatePhotoCaption("Internal hardware receipt KES 4,200")
        invVm.submitDraftPhotos(assetId = "RO-PLANT-01", jobCardId = "JC-VIS-01")

        // Also attach a photo on another asset RO-PLANT-02
        invVm.addDraftPhotoUri("content://purveyor/other_asset.jpg")
        invVm.selectPhotoTag(PhotoTag.GENERAL)
        invVm.selectVisibility(AttachmentVisibility.SHARED_ASSET_THREAD)
        invVm.submitDraftPhotos(assetId = "RO-PLANT-02", jobCardId = "JC-VIS-02")

        // Technician sees both photos on JC-VIS-01 in gallery and in chat
        assertEquals(2, invVm.attachmentsForJobCard("JC-VIS-01").size)
        chatVm.openChannel("asset-RO-PLANT-01")
        assertEquals(2, chatVm.uiState.value.messages.count { it.messageKind == ChatMessageKind.PHOTO_NOTE })

        // Switch to QR-scoped Operator locked to RO-PLANT-01 -> Receipt (Internal_Ops_Only) & RO-PLANT-02 hidden!
        invVm.configureScope(ChatViewerRole.OPERATOR, "RO-PLANT-01", "+254711000111", "Operator")
        chatVm.configureScope(ChatViewerRole.OPERATOR, "RO-PLANT-01", "+254711000111")
        chatVm.openChannel("asset-RO-PLANT-01")

        val opGallery = invVm.attachmentsForJobCard("JC-VIS-01")
        assertEquals(1, opGallery.size)
        assertEquals(PhotoTag.FAULT_EVIDENCE, opGallery.first().photoTag)
        assertTrue(invVm.uiState.value.attachments.none { it.assetId == "RO-PLANT-02" })

        val opChatPhotos = chatVm.uiState.value.messages.filter { it.messageKind == ChatMessageKind.PHOTO_NOTE }
        assertEquals(1, opChatPhotos.size)
        assertTrue(opChatPhotos.none { it.bodyText.contains("receipt", ignoreCase = true) })

        // Client Signer also cannot see Internal_Ops_Only photos
        invVm.configureScope(ChatViewerRole.CLIENT_SIGNER, "RO-PLANT-01", "client@site.co.ke", "Client Signer")
        assertEquals(1, invVm.attachmentsForJobCard("JC-VIS-01").size)
    }

    @Test
    fun testInventoryManagerPartialApprovalUpdatesChatCardAndCarriesOverToJobCardPartsUsed() {
        val clock = testClock()
        val jobRepo = JobCardRepository(localStore = InMemoryJobCardLocalStore())
        val volRepo = VolumeLifecycleRepository(store = InMemoryVolumeLifecycleStore())
        val promptRepo = AdminPromptRepository(volumeRepository = volRepo)
        val chatRepo = AssetChatRepository(store = InMemoryChatLocalStore())
        val invRepo = InventoryAndAttachmentRepository(
            store = InMemoryInventoryAndAttachmentStore(),
            chatRepository = chatRepo,
        )

        val jobVm = JobCardViewModel(repository = jobRepo, clock = clock)
        val seededJob = jobVm.uiState.value.allJobs.first()
        jobVm.openJob(seededJob.id)

        val chatVm = ChatViewModel(
            chatRepository = chatRepo,
            jobCardRepository = jobRepo,
            volumeRepository = volRepo,
            adminPromptRepository = promptRepo,
            clock = clock,
            seedDemoCardsIfEmpty = false,
        )
        val invVm = InventoryAndAttachmentsViewModel(
            repository = invRepo,
            clock = clock,
            onChatFeedMutated = { chatVm.refreshLocalProjection() },
        )

        // Technician searches local ERPNext catalog and adds 1 catalog item + 1 custom unlisted item
        val membrane = invVm.uiState.value.catalogResults.first { it.itemCode == "MEMB-RO-4040" }
        invVm.addCatalogItemToDraft(membrane, qty = 2.0, coverageHint = CoverageReason.BILLABLE)
        invVm.addCustomUnlistedItemToDraft(
            itemName = "3/4 Brass Elbow Fitting",
            qty = 3.0,
            uom = "Nos",
            coverageHint = CoverageReason.AMC,
        )
        invVm.selectDraftUrgency(InventoryRequestUrgency.IMMEDIATE_ON_SITE)
        invVm.selectDraftFulfillmentMode(InventoryFulfillmentMode.SITE_DISPATCH)
        invVm.updateDraftRequestNotes("Plant bypassed while waiting for parts")

        val createdReq = invVm.submitInventoryRequest(
            jobCardId = seededJob.id,
            assetId = seededJob.assetId,
        )
        assertNotNull(createdReq)
        val lineMembrane = createdReq.lines.first { it.erpnextItemCode == "MEMB-RO-4040" }
        val lineCustom = createdReq.lines.first { it.isCustomUnlistedItem }

        // Inventory Manager partially approves (1 membrane) & substitutes custom item with FIT-BRASS-34 (qty 2)
        val reviewed = invVm.reviewInventoryRequest(
            requestId = createdReq.requestId,
            action = InventoryDecisionAction.PARTIALLY_APPROVE,
            reviewNotes = "1 membrane available today; substituted brass elbow with FIT-BRASS-34",
            warehouse = "Nairobi Central Store - PURV",
            lineDecisions = listOf(
                InventoryLineDecision(lineId = lineMembrane.lineId, approvedQty = 1.0),
                InventoryLineDecision(
                    lineId = lineCustom.lineId,
                    approvedQty = 2.0,
                    substitutedItemCode = "FIT-BRASS-34",
                    substitutionNote = "Heavy-duty brass 3/4",
                ),
            ),
        )
        assertEquals(InventoryRequestStatus.PARTIALLY_APPROVED, reviewed.status)
        assertNotNull(reviewed.erpnextMaterialRequestId)

        // Verify updated INVENTORY_REQUEST_CARD appeared in the Job Card chat thread from HUMAN_INVENTORY_MANAGER
        chatVm.openJobCardThread("asset-${seededJob.assetId}", seededJob.id)
        val invCards = chatVm.uiState.value.messages.filter {
            it.messageKind == ChatMessageKind.INVENTORY_REQUEST_CARD
        }
        assertEquals(2, invCards.size)
        val managerUpdateCard = invCards.last()
        assertEquals(ChatSenderType.HUMAN_INVENTORY_MANAGER, managerUpdateCard.senderType)
        assertEquals("Partially_Approved", managerUpdateCard.parsedPayload().optString("status"))
        assertEquals(
            reviewed.erpnextMaterialRequestId,
            managerUpdateCard.parsedPayload().optString("erpnext_material_request_id"),
        )

        // One-tap carry-over into Job Card Parts Used
        val approvedParts = invVm.approvedPartsForJobCard(seededJob.id)
        assertEquals(2, approvedParts.size)

        val initialCount = jobVm.uiState.value.activeJob?.partsUsed?.size ?: 0
        val importedFirst = jobVm.importApprovedInventoryParts(approvedParts)
        assertEquals(2, importedFirst)

        val activeAfterImport = jobVm.uiState.value.activeJob
        assertNotNull(activeAfterImport)
        assertEquals(initialCount + 2, activeAfterImport.partsUsed.size)
        val importedMembrane = activeAfterImport.partsUsed.first { it.erpnextItemCode == "MEMB-RO-4040" }
        val importedElbow = activeAfterImport.partsUsed.first { it.erpnextItemCode == "FIT-BRASS-34" }
        assertEquals(1.0, importedMembrane.qty)
        assertEquals(28500.0, importedMembrane.lineTotal)
        assertEquals(2.0, importedElbow.qty)
        assertEquals(CoverageReason.AMC, importedElbow.coverageReason)
        assertEquals(0.0, importedElbow.lineTotal) // AMC covered

        // Repeating import is idempotent (no duplicate Parts Used rows)
        val importedSecond = jobVm.importApprovedInventoryParts(approvedParts)
        assertEquals(0, importedSecond)
        assertEquals(initialCount + 2, jobVm.uiState.value.activeJob?.partsUsed?.size)
    }
}
