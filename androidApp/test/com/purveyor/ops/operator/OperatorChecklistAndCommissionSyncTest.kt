package com.purveyor.ops.operator

import com.purveyor.ops.chat.domain.ChatMessage
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatViewerRole
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OperatorChecklistAndCommissionSyncTest {

    @Test
    fun parsesSyncedCommissionedChecklistAndEvaluatesChemicalTankLowLevelAlerts() {
        val serverPayload = """
            {
              "asset_id": "RO-LIMURU-02",
              "asset_name": "Commercial RO Bottling Plant 1000 LPH",
              "system_type": "RO_Plant",
              "site_name": "Limuru Bottling Plant",
              "baseline_meter_reading_m3": 12.5,
              "operator_checklist": [
                {
                  "item_id": "chk-chem-1",
                  "check_type": "CHEMICAL_TANK_LEVEL",
                  "title": "Antiscalant Chemical Tank Level Check",
                  "instructions": "Inspect sight-gauge %",
                  "required": true,
                  "chemical_name": "RO Antiscalant (Genesys LF)",
                  "tank_capacity_liters": 100.0,
                  "low_level_alert_pct": 20.0,
                  "cadence": "DAILY",
                  "unit_label": "%"
                },
                {
                  "item_id": "chk-head-1",
                  "check_type": "AUTO_HEAD_VERIFICATION",
                  "title": "Verify Auto Sand Backwash Head",
                  "instructions": "Confirm DAILY 1x/day setting",
                  "required": true,
                  "cadence": "WEEKLY"
                }
              ],
              "filter_units": [
                {
                  "unit_id": "FU-RO-LIMURU-02-01",
                  "unit_name": "FRP 1354 Multimedia Silica Sand Vessel",
                  "technology_type": "Sand_Multimedia",
                  "head_type": "AUTOMATIC",
                  "auto_head_configured_schedule": "DAILY (1x/day)",
                  "operator_check_cadence": "WEEKLY",
                  "rated_capacity_m3": 2400.0
                }
              ]
            }
        """.trimIndent()

        val bundle = OperatorChecklistJsonParser.parse(serverPayload)
        assertEquals("RO-LIMURU-02", bundle.assetId)
        assertEquals(2, bundle.checklistItems.size)
        assertEquals(1, bundle.filterUnits.size)
        assertEquals("AUTOMATIC", bundle.filterUnits.first().headType)
        assertEquals("DAILY (1x/day)", bundle.filterUnits.first().autoHeadConfiguredSchedule)

        // Healthy tank (45% > 20%) produces no alert
        val healthyAlerts = OperatorChecklistEvaluator.evaluateLowChemicalAlerts(
            bundle.checklistItems,
            mapOf("chk-chem-1" to OperatorChecklistEntry("chk-chem-1", checked = true, tankLevelPct = 45.0)),
        )
        assertTrue(healthyAlerts.isEmpty())

        // Low tank (18% <= 20%) triggers chemical refill alert
        val lowAlerts = OperatorChecklistEvaluator.evaluateLowChemicalAlerts(
            bundle.checklistItems,
            mapOf("chk-chem-1" to OperatorChecklistEntry("chk-chem-1", checked = true, tankLevelPct = 18.0)),
        )
        assertEquals(1, lowAlerts.size)
        assertEquals("RO Antiscalant (Genesys LF)", lowAlerts.first().chemicalName)
        assertEquals(18.0, lowAlerts.first().recordedPct)
        assertEquals(20.0, lowAlerts.first().thresholdPct)
    }

    @Test
    fun assetCommissionedCardRedactsBuildValuationForOperatorButPreservesForTechnician() {
        val rawPayload = JSONObject()
            .put("card_title", "Asset Commissioned: Commercial RO 1000 LPH")
            .put("asset_id", "RO-LIMURU-02")
            .put("operator_checklist_count", 4)
            .put("currency", "KES")
            .put("components_total_value", 242500.0)
            .put("assembly_and_commissioning_cost", 63000.0)
            .put("total_asset_build_value", 305500.0)
            .put("erpnext_bom_id", "BOM-RO-LIMURU-02-001")
            .put("erpnext_asset_id", "ERP-AST-RO-LIMURU-02")

        val commissionedMsg = ChatMessage(
            messageId = "eng-comm-1",
            idempotencyKey = "eng-comm-1",
            channelId = "asset-RO-LIMURU-02",
            assetId = "RO-LIMURU-02",
            senderType = ChatSenderType.ENGINE_PROGRAM,
            senderId = "purveyor_engine",
            senderName = "Purveyor Engine",
            senderRoleBadge = "Engine",
            messageKind = ChatMessageKind.ASSET_COMMISSIONED_CARD,
            bodyText = "Asset Commissioned: Commercial RO 1000 LPH • 3 filter unit(s) • Build Value: KES 305,500.00",
            structuredPayloadJson = rawPayload.toString(),
            occurredAtDeviceIsoUtc = "2026-06-15T08:30:00Z",
        )

        val forOperator = ChatPrivacyRedactor.redactMessageForViewer(commissionedMsg, ChatViewerRole.OPERATOR)
        assertFalse(forOperator.bodyText.contains("Build Value"))
        assertFalse(forOperator.bodyText.contains("305,500"))
        val opJson = forOperator.parsedPayload()
        assertFalse(opJson.has("total_asset_build_value"))
        assertFalse(opJson.has("components_total_value"))
        assertFalse(opJson.has("erpnext_bom_id"))
        assertEquals(4, opJson.getInt("operator_checklist_count"))

        val forTech = ChatPrivacyRedactor.redactMessageForViewer(commissionedMsg, ChatViewerRole.TECHNICIAN)
        assertFalse(forTech.bodyText.contains("Build Value"))
        assertFalse(forTech.bodyText.contains("305,500"))
        assertFalse(forTech.parsedPayload().has("total_asset_build_value"))
        assertFalse(forTech.parsedPayload().has("components_total_value"))
        assertFalse(forTech.parsedPayload().has("assembly_and_commissioning_cost"))
        assertEquals(4, forTech.parsedPayload().getInt("operator_checklist_count"))

        val forAdmin = ChatPrivacyRedactor.redactMessageForViewer(commissionedMsg, ChatViewerRole.ADMIN)
        assertTrue(forAdmin.bodyText.contains("KES 305,500.00"))
        assertEquals(305500.0, forAdmin.parsedPayload().getDouble("total_asset_build_value"))
    }

    @Test
    fun evaluatesRoThresholdAlertsForChlorineHardnessAndCartridgeDeltaP() {
        val bundle = SeededOperatorChecklistProvider.defaultForAsset("RO-1000-001")
        val entries = mapOf(
            "chk-RO-1000-001-chlorine" to OperatorChecklistEntry("chk-RO-1000-001-chlorine", checked = true, numericValue = 0.20),
            "chk-RO-1000-001-hardness" to OperatorChecklistEntry("chk-RO-1000-001-hardness", checked = true, numericValue = 8.0),
            "chk-RO-1000-001-dp" to OperatorChecklistEntry("chk-RO-1000-001-dp", checked = true, numericValue = 0.90),
        )
        val alerts = OperatorChecklistEvaluator.evaluateThresholdAlerts(bundle.checklistItems, entries)
        assertEquals(3, alerts.size)
        assertTrue(alerts.any { it.title.contains("Chlorine", ignoreCase = true) })
        assertTrue(alerts.any { it.title.contains("Hardness", ignoreCase = true) })
        assertTrue(alerts.any { it.title.contains("Cartridge", ignoreCase = true) })
    }
}
