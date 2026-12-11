package com.purveyor.ops.jobcard

import com.purveyor.ops.jobcard.data.InMemoryJobCardLocalStore
import com.purveyor.ops.jobcard.data.JobCardRepository
import com.purveyor.ops.jobcard.data.JobCardSnapshotCodec
import com.purveyor.ops.jobcard.data.OkHttpRealtimeJobSyncClient
import com.purveyor.ops.jobcard.data.RealtimeJobEventParser
import com.purveyor.ops.jobcard.data.RealtimeJobEventType
import com.purveyor.ops.jobcard.domain.BillingCalculator
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCardJsonMapper
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.TimerSessionRecord
import com.purveyor.ops.jobcard.domain.TransportBillingMode
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.jobcard.ui.JobCardViewModel
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JobCardDispatchBillingRealtimeTest {

    private class FakeTimeSource(
        var wallMs: Long = 1_770_000_000_000L,
        var monoMs: Long = 10_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)
    }

    @Test
    fun realtimeDispatchRoutesAssetLinkedVsStandaloneJobChannels() {
        val store = InMemoryJobCardLocalStore()
        val repo = JobCardRepository(localStore = store)
        val vm = JobCardViewModel(repository = repo, clock = FakeTimeSource().buildClock())

        val assetEventJson = """
            {
              "event_seq": 10,
              "event_id": "evt-10",
              "event_type": "JOB_CARD_CREATED",
              "job_card_id": "jc-asset-10",
              "asset_id": "RO-PLANT-01",
              "channel_id": "asset-RO-PLANT-01",
              "created_at": "2026-06-01T08:00:00Z",
              "payload": {
                "job_card": {
                  "id": "jc-asset-10",
                  "job_card_no": "JC-2026-500",
                  "asset_id": "RO-PLANT-01",
                  "system_type": "RO Plant",
                  "client_name": "Highlands Dairy Ltd",
                  "erpnext_customer_id": "CUST-HIGHLANDS",
                  "site_name": "Limuru Bottling Plant",
                  "site_location": "Limuru Road",
                  "job_type": "Preventive",
                  "urgency": "High",
                  "status": "Assigned",
                  "channel_id": "asset-RO-PLANT-01",
                  "channel_scope": "ASSET",
                  "assigned_technicians": ["tech-001"]
                },
                "channel": {
                  "channel_id": "asset-RO-PLANT-01",
                  "asset_id": "RO-PLANT-01",
                  "channel_name": "asset-RO-PLANT-01",
                  "site_name": "Limuru Bottling Plant",
                  "system_type": "RO Plant",
                  "channel_scope": "ASSET"
                }
              }
            }
        """.trimIndent()

        val standaloneEventJson = """
            {
              "event_seq": 11,
              "event_id": "evt-11",
              "event_type": "JOB_CARD_CREATED",
              "job_card_id": "jc-standalone-11",
              "asset_id": null,
              "channel_id": "job-JC-2026-501",
              "created_at": "2026-06-01T08:05:00Z",
              "payload": {
                "job_card": {
                  "id": "jc-standalone-11",
                  "job_card_no": "JC-2026-501",
                  "asset_id": null,
                  "system_type": "Site Survey",
                  "client_name": "Rift Valley Creameries",
                  "erpnext_customer_id": "CUST-RIFT",
                  "site_name": "Nakuru Depot",
                  "site_location": "Nakuru Industrial Area",
                  "job_type": "Inspection",
                  "urgency": "Normal",
                  "status": "Assigned",
                  "channel_id": "job-JC-2026-501",
                  "channel_scope": "JOB_CARD",
                  "assigned_technicians": ["tech-001", "tech-002"]
                },
                "channel": {
                  "channel_id": "job-JC-2026-501",
                  "asset_id": null,
                  "channel_name": "job-JC-2026-501",
                  "site_name": "Nakuru Depot",
                  "system_type": "Site Survey",
                  "channel_scope": "JOB_CARD",
                  "job_card_id": "jc-standalone-11",
                  "job_card_no": "JC-2026-501"
                }
              }
            }
        """.trimIndent()

        val assetRes = vm.applyRealtimeEvent(RealtimeJobEventParser.parseEvent(assetEventJson)!!)
        val standaloneRes = vm.applyRealtimeEvent(RealtimeJobEventParser.parseEvent(standaloneEventJson)!!)

        val assetJob = assertNotNull(repo.getJobCard("jc-asset-10"))
        assertTrue(assetJob.hasAsset)
        assertEquals("ASSET", assetJob.channelScope)
        assertEquals("#asset-RO-PLANT-01", assetJob.channelHandle)
        assertEquals("#asset-RO-PLANT-01", assetRes.resolvedChannel?.displayHandle)

        val standaloneJob = assertNotNull(repo.getJobCard("jc-standalone-11"))
        assertFalse(standaloneJob.hasAsset)
        assertEquals("JOB_CARD", standaloneJob.channelScope)
        assertEquals("#job-JC-2026-501", standaloneJob.channelHandle)
        assertEquals(listOf("tech-001", "tech-002"), standaloneJob.assignedTechnicians)
        assertEquals("#job-JC-2026-501", standaloneRes.resolvedChannel?.displayHandle)
        assertEquals(11L, vm.uiState.value.lastRealtimeSeq)

        // Verify JSON serialization omits/nulls asset_id for standalone Job Cards and round-trips through snapshot codec
        val payload = JobCardJsonMapper.toSubmissionJson(standaloneJob)
        assertTrue(payload.isNull("asset_id"))
        assertEquals("JOB_CARD", payload.getString("channel_scope"))
        val decoded = JobCardSnapshotCodec.decode(JobCardSnapshotCodec.encode(standaloneJob))
        assertEquals("job-JC-2026-501", decoded.channelId)
        assertEquals("JOB_CARD", decoded.channelScope)
        assertFalse(decoded.hasAsset)
    }

    @Test
    fun consumablePricingBlocksBelowErpAndComputesUpwardAdjustmentInKes() {
        val blocked = BillingCalculator.validateConsumablePrice(
            erpUnitPrice = 42_000.0,
            dashboardUnitPrice = 39_500.0,
            itemCode = "RO-MEM-8040",
        )
        assertFalse(blocked.isValid)
        assertNotNull(blocked.errorMessage)

        val validUpward = BillingCalculator.validateConsumablePrice(
            erpUnitPrice = 42_000.0,
            dashboardUnitPrice = 47_000.0,
            itemCode = "RO-MEM-8040",
        )
        assertTrue(validUpward.isValid)
        assertEquals(5_000.0, validUpward.upwardAdjustmentAmount, 0.01)

        // Verify ViewModel rejects below-ERP part addition and accepts upward-adjusted part
        val store = InMemoryJobCardLocalStore()
        val repo = JobCardRepository(localStore = store)
        val vm = JobCardViewModel(repository = repo, clock = FakeTimeSource().buildClock())
        val jobId = vm.uiState.value.allJobs.first().id
        vm.openJob(jobId)
        val beforeCount = vm.uiState.value.activeJob!!.partsUsed.size

        vm.addPartUsed(
            erpnextItemCode = "RO-MEM-8040",
            itemName = "BW30-400 RO Membrane",
            qty = 1.0,
            uom = "Nos",
            unitRate = 38_000.0,
            coverageReason = CoverageReason.BILLABLE,
            erpUnitPrice = 42_000.0,
        )
        assertEquals(beforeCount, vm.uiState.value.activeJob!!.partsUsed.size)
        assertNotNull(vm.uiState.value.errorMessage)

        vm.addPartUsed(
            erpnextItemCode = "RO-MEM-8040",
            itemName = "BW30-400 RO Membrane",
            qty = 2.0,
            uom = "Nos",
            unitRate = 45_000.0,
            coverageReason = CoverageReason.BILLABLE,
            erpUnitPrice = 42_000.0,
        )
        val added = vm.uiState.value.activeJob!!.partsUsed.last()
        assertEquals(42_000.0, added.erpUnitPrice, 0.01)
        assertEquals(45_000.0, added.dashboardUnitPrice, 0.01)
        assertEquals(3_000.0, added.upwardAdjustmentAmount, 0.01)
        assertEquals(90_000.0, added.lineTotal, 0.01)
    }

    @Test
    fun transportRangeValidationAndCombinedKesBillingCalculation() {
        val outOfRangeBlocked = BillingCalculator.validateTransportAmount(
            billedAmount = 8_500.0,
            minAmount = 2_500.0,
            maxAmount = 5_500.0,
            adminOverride = false,
        )
        assertFalse(outOfRangeBlocked.isValid)
        assertTrue(outOfRangeBlocked.outOfRange)
        assertFalse(outOfRangeBlocked.overrideApplied)

        val overrideAllowed = BillingCalculator.validateTransportAmount(
            billedAmount = 8_500.0,
            minAmount = 2_500.0,
            maxAmount = 5_500.0,
            adminOverride = true,
        )
        assertTrue(overrideAllowed.isValid)
        assertTrue(overrideAllowed.outOfRange)
        assertTrue(overrideAllowed.overrideApplied)

        // Combined KES calculation:
        // Active = 2h, Break = 0.5h (excluded) -> 2.0 * 2 techs * 1.25x * KES 3,500 = KES 17,500
        // Transport = KES 4,500 (within [2,500, 5,500])
        // Work done = KES 12,000 billable + KES 8,000 Warranty (excluded)
        // Consumable = 1 * KES 47,000 (ERP 42,000 + Upward Adj 5,000)
        // Total = 17,500 + 4,500 + 12,000 + 47,000 = KES 81,000
        val breakdown = BillingCalculator.calculate(
            timerSessions = listOf(
                TimerSessionRecord(
                    startedAtIsoUtc = "2026-06-01T08:00:00Z",
                    submittedAtIsoUtc = "2026-06-01T10:30:00Z",
                    activeMs = 7_200_000L,
                    breakMs = 1_800_000L,
                ),
            ),
            workDoneItems = listOf(
                WorkDoneItem("w-1", "CIP Chemical Clean", "Preventive", "SVC-CIP", 1.0, 12_000.0, true, CoverageReason.BILLABLE),
                WorkDoneItem("w-2", "Warranty Valve Check", "Corrective", "SVC-VALVE", 1.0, 8_000.0, true, CoverageReason.WARRANTY),
            ),
            partsUsed = listOf(
                PartUsedItem(
                    erpnextItemCode = "RO-MEM-8040",
                    itemName = "BW30-400 RO Membrane",
                    qty = 1.0,
                    uom = "Nos",
                    unitRate = 47_000.0,
                    isBillable = true,
                    coverageReason = CoverageReason.BILLABLE,
                    erpUnitPrice = 42_000.0,
                    dashboardUnitPrice = 47_000.0,
                    upwardAdjustmentAmount = 5_000.0,
                ),
            ),
            config = BillingConfig(
                currency = "KES",
                technicianCount = 2,
                technicianMultiplier = 1.25,
                hourlyLaborRate = 3_500.0,
                includeBreakInBilling = false,
                transportMode = TransportBillingMode.ZONE_FLAT,
                zoneFlatRate = 4_500.0,
                transportMinAmount = 2_500.0,
                transportMaxAmount = 5_500.0,
                transportBilledAmount = 4_500.0,
            ),
        )

        assertEquals("KES", breakdown.currency)
        assertEquals(2.0, breakdown.billableHours, 0.001)
        assertEquals(17_500.0, breakdown.timeOnSiteTotal, 0.01)
        assertEquals(4_500.0, breakdown.transportTotal, 0.01)
        assertFalse(breakdown.transportOutOfRange)
        assertEquals(12_000.0, breakdown.workDoneBillableTotal, 0.01)
        assertEquals(8_000.0, breakdown.workDoneCoveredTotal, 0.01)
        assertEquals(47_000.0, breakdown.partsBillableTotal, 0.01)
        assertEquals(42_000.0, breakdown.consumablesErpBaseTotal, 0.01)
        assertEquals(5_000.0, breakdown.consumablesUpwardAdjustmentTotal, 0.01)
        assertEquals(81_000.0, breakdown.grandTotal, 0.01)
    }

    @Test
    fun realtimeChecklistAndBillingUpdatesSyncIntoViewModelAndPullMissedEventsWorks() {
        val store = InMemoryJobCardLocalStore()
        val repo = JobCardRepository(localStore = store)
        val vm = JobCardViewModel(repository = repo, clock = FakeTimeSource().buildClock())
        val existingJob = vm.uiState.value.allJobs.first()
        vm.openJob(existingJob.id)

        // Check an existing pre-checklist item locally before dashboard pushes an updated checklist
        val firstPreId = existingJob.preChecklist.first().id
        vm.togglePreChecklistItem(firstPreId, checked = true, note = "Verified on site")

        val checklistEvent = RealtimeJobEventParser.parseEvent(
            JSONObject()
                .put("event_seq", 21)
                .put("event_id", "evt-21")
                .put("event_type", RealtimeJobEventType.CHECKLIST_UPDATED.wireName)
                .put("job_card_id", existingJob.id)
                .put("created_at", "2026-06-01T09:00:00Z")
                .put(
                    "payload",
                    JSONObject()
                        .put(
                            "pre_checklist",
                            org.json.JSONArray()
                                .put(JSONObject().put("id", firstPreId).put("label", "Updated PPE & Lockout Check").put("category", "Safety").put("required", true).put("checked", false))
                                .put(JSONObject().put("id", "pre-new-99").put("label", "Confirm KES Transport Voucher").put("category", "Admin").put("required", true).put("checked", false)),
                        )
                        .put(
                            "post_checklist",
                            org.json.JSONArray()
                                .put(JSONObject().put("id", "post-new-1").put("label", "Confirm Zero Leaks After 15 Min").put("category", "Hydraulic").put("required", true).put("checked", false)),
                        ),
                )
                .toString(),
        )!!

        vm.applyRealtimeEvent(checklistEvent)
        val afterChecklist = vm.uiState.value.activeJob!!
        assertEquals(2, afterChecklist.preChecklist.size)
        assertTrue(afterChecklist.preChecklist.first { it.id == firstPreId }.checked)
        assertEquals("Verified on site", afterChecklist.preChecklist.first { it.id == firstPreId }.note)
        assertEquals("Confirm KES Transport Voucher", afterChecklist.preChecklist.last().label)
        assertEquals(1, afterChecklist.postChecklist.size)

        // Push live BILLING_RULES_UPDATED event and verify CostBreakdown updates immediately
        val billingEvent = RealtimeJobEventParser.parseEvent(
            JSONObject()
                .put("event_seq", 22)
                .put("event_id", "evt-22")
                .put("event_type", RealtimeJobEventType.BILLING_RULES_UPDATED.wireName)
                .put("job_card_id", existingJob.id)
                .put("created_at", "2026-06-01T09:05:00Z")
                .put(
                    "payload",
                    JSONObject()
                        .put(
                            "billing_config",
                            JSONObject()
                                .put("currency", "KES")
                                .put("hourly_labor_rate", 4_000.0)
                                .put("technician_count", 1)
                                .put("technician_multiplier", 1.0)
                                .put("transport_mode", "ZONE_FLAT")
                                .put("zone_flat_rate", 3_500.0)
                                .put("transport_min_amount", 2_000.0)
                                .put("transport_max_amount", 5_000.0)
                                .put("transport_billed_amount", 3_500.0),
                        ),
                )
                .toString(),
        )!!
        vm.applyRealtimeEvent(billingEvent)
        val afterBilling = vm.uiState.value.activeJob!!
        assertEquals(4_000.0, afterBilling.billingConfig.hourlyLaborRate, 0.01)
        assertEquals(3_500.0, afterBilling.costBreakdown.transportTotal, 0.01)
        assertEquals(22L, vm.uiState.value.lastRealtimeSeq)

        // Verify pullMissedEvents catch-up over HTTP using MockWebServer
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "since_seq": 22,
                      "latest_seq": 23,
                      "events": [
                        {
                          "event_seq": 23,
                          "event_id": "evt-23",
                          "event_type": "JOB_CARD_ASSIGNED",
                          "job_card_id": "${existingJob.id}",
                          "created_at": "2026-06-01T09:10:00Z",
                          "payload": {
                            "job_card": {
                              "id": "${existingJob.id}",
                              "job_card_no": "${existingJob.jobCardNo}",
                              "asset_id": "${existingJob.assetId}",
                              "client_name": "${existingJob.clientName}",
                              "assigned_technicians": ["tech-001", "tech-003"]
                            }
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val client = OkHttpRealtimeJobSyncClient(baseUrl = server.url("/").toString())
            val pulled = client.pullMissedEvents(sinceSeq = 22L, accessToken = "tok-1", deviceId = "dev-1")
            assertEquals(1, pulled.size)
            assertEquals(RealtimeJobEventType.JOB_CARD_ASSIGNED, pulled.first().eventType)
            vm.applyRealtimeEvent(pulled.first())
            assertEquals(listOf("tech-001", "tech-003"), vm.uiState.value.activeJob!!.assignedTechnicians)
            assertEquals(23L, vm.uiState.value.lastRealtimeSeq)
        } finally {
            server.shutdown()
        }
    }
}
