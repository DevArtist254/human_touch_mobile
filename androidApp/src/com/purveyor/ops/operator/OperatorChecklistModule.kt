package com.purveyor.ops.operator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purveyor.ops.network.PurveyorApiConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

enum class OperatorChecklistType(val wireName: String, val label: String) {
    CHEMICAL_TANK_LEVEL("CHEMICAL_TANK_LEVEL", "Chemical Tank Level"),
    CAMERA_METER_CAPTURE("CAMERA_METER_CAPTURE", "Camera Meter (m³)"),
    AUTO_HEAD_VERIFICATION("AUTO_HEAD_VERIFICATION", "Auto-Head Verification"),
    VISUAL_PRESSURE("VISUAL_PRESSURE", "Visual / Pressure"),
    GENERAL("GENERAL", "General Check"),
    ;

    companion object {
        fun fromWireName(value: String): OperatorChecklistType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: GENERAL
    }
}

data class SyncedOperatorChecklistItem(
    val itemId: String,
    val checkType: OperatorChecklistType,
    val title: String,
    val instructions: String = "",
    val required: Boolean = true,
    val chemicalName: String? = null,
    val tankCapacityLiters: Double? = null,
    val lowLevelAlertPct: Double? = null,
    val cadence: String = "DAILY",
    val targetMin: Double? = null,
    val targetMax: Double? = null,
    val unitLabel: String? = null,
)

data class SyncedFilterUnitSummary(
    val unitId: String,
    val unitName: String,
    val technologyType: String,
    val headType: String,
    val autoHeadConfiguredSchedule: String? = null,
    val operatorCheckCadence: String? = null,
    val ratedCapacityM3: Double = 1000.0,
)

data class SyncedAssetOperatorBundle(
    val assetId: String,
    val assetName: String,
    val systemType: String,
    val siteName: String,
    val baselineMeterReadingM3: Double = 0.0,
    val checklistItems: List<SyncedOperatorChecklistItem>,
    val filterUnits: List<SyncedFilterUnitSummary>,
)

data class OperatorChecklistEntry(
    val itemId: String,
    val checked: Boolean = false,
    val tankLevelPct: Double? = null,
    val numericValue: Double? = null,
    val notes: String = "",
)

data class ChemicalLowLevelAlert(
    val itemId: String,
    val chemicalName: String,
    val tankCapacityLiters: Double?,
    val recordedPct: Double,
    val thresholdPct: Double,
)

object OperatorChecklistEvaluator {
    fun evaluateLowChemicalAlerts(
        items: List<SyncedOperatorChecklistItem>,
        entries: Map<String, OperatorChecklistEntry>,
    ): List<ChemicalLowLevelAlert> {
        val alerts = mutableListOf<ChemicalLowLevelAlert>()
        for (item in items) {
            if (item.checkType != OperatorChecklistType.CHEMICAL_TANK_LEVEL) continue
            val threshold = item.lowLevelAlertPct ?: continue
            val recorded = entries[item.itemId]?.tankLevelPct ?: continue
            if (recorded <= threshold) {
                alerts.add(
                    ChemicalLowLevelAlert(
                        itemId = item.itemId,
                        chemicalName = item.chemicalName ?: item.title,
                        tankCapacityLiters = item.tankCapacityLiters,
                        recordedPct = recorded,
                        thresholdPct = threshold,
                    ),
                )
            }
        }
        return alerts
    }
}

object OperatorChecklistJsonParser {
    fun parse(jsonText: String): SyncedAssetOperatorBundle {
        val root = JSONObject(jsonText)
        val checklistArr = root.optJSONArray("operator_checklist")
        val items = buildList {
            if (checklistArr != null) {
                for (i in 0 until checklistArr.length()) {
                    val o = checklistArr.getJSONObject(i)
                    add(
                        SyncedOperatorChecklistItem(
                            itemId = o.getString("item_id"),
                            checkType = OperatorChecklistType.fromWireName(o.optString("check_type")),
                            title = o.getString("title"),
                            instructions = o.optString("instructions", ""),
                            required = o.optBoolean("required", true),
                            chemicalName = o.optString("chemical_name").takeIf { it.isNotBlank() && it != "null" },
                            tankCapacityLiters = if (o.isNull("tank_capacity_liters")) null else o.optDouble("tank_capacity_liters").takeIf { !it.isNaN() },
                            lowLevelAlertPct = if (o.isNull("low_level_alert_pct")) null else o.optDouble("low_level_alert_pct").takeIf { !it.isNaN() },
                            cadence = o.optString("cadence", "DAILY"),
                            targetMin = if (o.isNull("target_min")) null else o.optDouble("target_min").takeIf { !it.isNaN() },
                            targetMax = if (o.isNull("target_max")) null else o.optDouble("target_max").takeIf { !it.isNaN() },
                            unitLabel = o.optString("unit_label").takeIf { it.isNotBlank() && it != "null" },
                        ),
                    )
                }
            }
        }
        val unitsArr = root.optJSONArray("filter_units")
        val units = buildList {
            if (unitsArr != null) {
                for (i in 0 until unitsArr.length()) {
                    val u = unitsArr.getJSONObject(i)
                    add(
                        SyncedFilterUnitSummary(
                            unitId = u.getString("unit_id"),
                            unitName = u.getString("unit_name"),
                            technologyType = u.optString("technology_type", "Sand_Multimedia"),
                            headType = u.optString("head_type", "MANUAL"),
                            autoHeadConfiguredSchedule = u.optString("auto_head_configured_schedule")
                                .takeIf { it.isNotBlank() && it != "null" },
                            operatorCheckCadence = u.optString("operator_check_cadence")
                                .takeIf { it.isNotBlank() && it != "null" },
                            ratedCapacityM3 = u.optDouble("rated_capacity_m3", 1000.0),
                        ),
                    )
                }
            }
        }
        return SyncedAssetOperatorBundle(
            assetId = root.getString("asset_id"),
            assetName = root.optString("asset_name", root.getString("asset_id")),
            systemType = root.optString("system_type", "RO_Plant"),
            siteName = root.optString("site_name", ""),
            baselineMeterReadingM3 = root.optDouble("baseline_meter_reading_m3", 0.0),
            checklistItems = items,
            filterUnits = units,
        )
    }
}

object SeededOperatorChecklistProvider {
    fun defaultForAsset(assetId: String): SyncedAssetOperatorBundle = SyncedAssetOperatorBundle(
        assetId = assetId,
        assetName = "Commissioned Water System ($assetId)",
        systemType = "RO_Plant",
        siteName = "Commissioned Site",
        baselineMeterReadingM3 = 0.0,
        checklistItems = listOf(
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-meter",
                checkType = OperatorChecklistType.CAMERA_METER_CAPTURE,
                title = "Daily Camera Volume Meter Capture (m³)",
                instructions = "Photograph the cumulative meter register and confirm m³ digits.",
                required = true,
                cadence = "DAILY",
                unitLabel = "m³",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-chem",
                checkType = OperatorChecklistType.CHEMICAL_TANK_LEVEL,
                title = "Antiscalant Chemical Tank Level Check",
                instructions = "Record remaining tank level %. Low-level alert triggers automatically at or below 20%.",
                required = true,
                chemicalName = "RO Antiscalant (Genesys LF)",
                tankCapacityLiters = 100.0,
                lowLevelAlertPct = 20.0,
                cadence = "DAILY",
                unitLabel = "%",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-head",
                checkType = OperatorChecklistType.AUTO_HEAD_VERIFICATION,
                title = "Verify Auto Sand Backwash Head Schedule",
                instructions = "Confirm controller clock and DAILY (1x/day) backwash setting match commissioning.",
                required = true,
                cadence = "WEEKLY",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-pressure",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Operating Pressure & Leak Visual Check",
                instructions = "Confirm gauge pressure stays within 10–13 bar with zero manifold leaks.",
                required = true,
                cadence = "DAILY",
                targetMin = 10.0,
                targetMax = 13.0,
                unitLabel = "bar",
            ),
        ),
        filterUnits = listOf(
            SyncedFilterUnitSummary(
                unitId = "FU-$assetId-01",
                unitName = "FRP 1354 Multimedia Silica Sand Vessel",
                technologyType = "Sand_Multimedia",
                headType = "AUTOMATIC",
                autoHeadConfiguredSchedule = "DAILY (1x/day)",
                operatorCheckCadence = "WEEKLY",
                ratedCapacityM3 = 2400.0,
            ),
        ),
    )
}

@Composable
fun ScopedOperatorChecklistScreen(
    assetId: String,
    bundle: SyncedAssetOperatorBundle = remember(assetId) { SeededOperatorChecklistProvider.defaultForAsset(assetId) },
    accessToken: String? = null,
    httpClient: OkHttpClient? = null,
    baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    onOpenMeterCamera: () -> Unit,
    onSubmitChecklist: (entries: List<OperatorChecklistEntry>, lowChemicalAlerts: List<ChemicalLowLevelAlert>) -> Unit,
) {
    var activeBundle by remember(assetId, bundle) { mutableStateOf(bundle) }
    LaunchedEffect(assetId, accessToken, baseUrl, httpClient) {
        if (accessToken.isNullOrBlank() && httpClient == null) return@LaunchedEffect
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                val client = httpClient ?: PurveyorApiConfig.createHttpClient()
                val reqBuilder = Request.Builder()
                    .url("${baseUrl.trimEnd('/')}/api/ops/assets/$assetId/operator-checklist")
                    .get()
                if (!accessToken.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $accessToken")
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else OperatorChecklistJsonParser.parse(resp.body?.string().orEmpty())
                }
            }.getOrNull()
        }
        if (fetched != null && fetched.checklistItems.isNotEmpty()) {
            activeBundle = fetched
        }
    }

    val entries = remember(activeBundle.assetId, activeBundle.checklistItems.size) {
        mutableStateMapOf<String, OperatorChecklistEntry>().apply {
            activeBundle.checklistItems.forEach { item ->
                put(item.itemId, OperatorChecklistEntry(itemId = item.itemId))
            }
        }
    }
    var submittedBanner by remember(activeBundle.assetId) { mutableStateOf<String?>(null) }
    val lowAlerts = OperatorChecklistEvaluator.evaluateLowChemicalAlerts(activeBundle.checklistItems, entries)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Commissioned Machine Checklist",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "${activeBundle.assetName} • ${activeBundle.systemType.replace("_", " ")}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (activeBundle.filterUnits.isNotEmpty()) {
                    HorizontalDivider()
                    activeBundle.filterUnits.forEach { fu ->
                        Text(
                            "• ${fu.unitName}: ${fu.headType}${fu.autoHeadConfiguredSchedule?.let { " ($it)" } ?: ""}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }

        if (lowAlerts.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Low Chemical Tank Alert (${lowAlerts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFE65100),
                    )
                    lowAlerts.forEach { alert ->
                        Text(
                            "• ${alert.chemicalName}: ${String.format(Locale.US, "%.0f", alert.recordedPct)}% (Threshold ≤ ${String.format(Locale.US, "%.0f", alert.thresholdPct)}%)",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFBF360C),
                        )
                    }
                }
            }
        }

        activeBundle.checklistItems.forEach { item ->
            val current = entries[item.itemId] ?: OperatorChecklistEntry(item.itemId)
            var levelText by remember(item.itemId) { mutableStateOf(current.tankLevelPct?.toString().orEmpty()) }
            var numericText by remember(item.itemId) { mutableStateOf(current.numericValue?.toString().orEmpty()) }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = current.checked,
                            onCheckedChange = { checked ->
                                entries[item.itemId] = current.copy(checked = checked)
                            },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${item.checkType.label} • ${item.cadence}${if (item.required) " • Required" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }

                    if (item.instructions.isNotBlank()) {
                        Text(item.instructions, style = MaterialTheme.typography.bodySmall)
                    }

                    when (item.checkType) {
                        OperatorChecklistType.CHEMICAL_TANK_LEVEL -> {
                            Text(
                                "Chemical: ${item.chemicalName ?: "Dosing Chemical"} • Tank: ${item.tankCapacityLiters?.toInt() ?: 100}L • Alert ≤ ${item.lowLevelAlertPct?.toInt() ?: 20}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            OutlinedTextField(
                                value = levelText,
                                onValueChange = { raw ->
                                    levelText = raw
                                    val parsed = raw.toDoubleOrNull()
                                    entries[item.itemId] = current.copy(
                                        tankLevelPct = parsed,
                                        checked = parsed != null,
                                    )
                                },
                                label = { Text("Current Tank Level (%)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        OperatorChecklistType.CAMERA_METER_CAPTURE -> {
                            OutlinedButton(onClick = onOpenMeterCamera, modifier = Modifier.fillMaxWidth()) {
                                Text("Open Camera Volume Meter Capture (m³)")
                            }
                        }

                        OperatorChecklistType.VISUAL_PRESSURE -> {
                            OutlinedTextField(
                                value = numericText,
                                onValueChange = { raw ->
                                    numericText = raw
                                    val parsed = raw.toDoubleOrNull()
                                    entries[item.itemId] = current.copy(
                                        numericValue = parsed,
                                        checked = parsed != null,
                                    )
                                },
                                label = {
                                    val range = if (item.targetMin != null && item.targetMax != null) {
                                        " (Target ${item.targetMin}–${item.targetMax} ${item.unitLabel.orEmpty()})"
                                    } else {
                                        ""
                                    }
                                    Text("Reading$range")
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        else -> Unit
                    }
                }
            }
        }

        submittedBanner?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }

        Button(
            onClick = {
                val list = entries.values.toList()
                onSubmitChecklist(list, lowAlerts)
                submittedBanner = if (lowAlerts.isNotEmpty()) {
                    "Checklist queued for sync — ${lowAlerts.size} low chemical tank alert(s) posted to #asset-${activeBundle.assetId}"
                } else {
                    "Operator checklist queued for sync (${list.count { it.checked }}/${activeBundle.checklistItems.size} completed)"
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Submit Operator Checklist")
        }
    }
}
