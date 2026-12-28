package com.purveyor.ops.operator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.ui.PurveyorBrandColors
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

data class ChecklistThresholdAlert(
    val itemId: String,
    val title: String,
    val recordedValue: Double,
    val unitLabel: String,
    val reason: String,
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

    fun evaluateThresholdAlerts(
        items: List<SyncedOperatorChecklistItem>,
        entries: Map<String, OperatorChecklistEntry>,
    ): List<ChecklistThresholdAlert> {
        val alerts = mutableListOf<ChecklistThresholdAlert>()
        for (item in items) {
            if (item.checkType == OperatorChecklistType.CHEMICAL_TANK_LEVEL) continue
            val value = entries[item.itemId]?.numericValue ?: continue
            val unit = item.unitLabel.orEmpty()
            val maxLimit = item.targetMax
            val minLimit = item.targetMin
            when {
                maxLimit != null && value > maxLimit -> alerts.add(
                    ChecklistThresholdAlert(
                        itemId = item.itemId,
                        title = item.title,
                        recordedValue = value,
                        unitLabel = unit,
                        reason = "Above max limit ($maxLimit $unit)".trim(),
                    ),
                )
                minLimit != null && value < minLimit -> alerts.add(
                    ChecklistThresholdAlert(
                        itemId = item.itemId,
                        title = item.title,
                        recordedValue = value,
                        unitLabel = unit,
                        reason = "Below min limit ($minLimit $unit)".trim(),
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
                title = "Antiscalant Chemical Tank Level Check (PM-05)",
                instructions = "Record remaining tank level %. Low-level alert triggers automatically at or below 25%.",
                required = true,
                chemicalName = "RO Antiscalant (Genesys LF)",
                tankCapacityLiters = 50.0,
                lowLevelAlertPct = 25.0,
                cadence = "DAILY",
                unitLabel = "%",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-salt",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Regeneration Salt Available in Brine Tank (PM-06)",
                instructions = "Inspect brine tank for salt bridging and record available salt in kg. Reorder below 25 kg.",
                required = true,
                cadence = "DAILY",
                targetMin = 25.0,
                targetMax = 125.0,
                unitLabel = "kg",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-hardness",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Softener Outlet Hardness Test (PM-07)",
                instructions = "Test softened water outlet. Alert triggers above 5.0 mg/L as CaCO3.",
                required = true,
                cadence = "DAILY",
                targetMin = 0.0,
                targetMax = 5.0,
                unitLabel = "mg/L",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-chlorine",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Residual Chlorine Before RO Membranes (PM-08)",
                instructions = "Enter 0 for Not Detected (ND). Critical oxidation alert triggers above 0.05 mg/L.",
                required = true,
                cadence = "DAILY",
                targetMin = 0.0,
                targetMax = 0.05,
                unitLabel = "mg/L",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-dp",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Cartridge Filter Pressure Drop ΔP (PM-09)",
                instructions = "Record differential pressure across 5µm cartridge housing. Replace review triggers at 0.80 bar.",
                required = true,
                cadence = "DAILY",
                targetMin = 0.1,
                targetMax = 0.79,
                unitLabel = "bar",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-head",
                checkType = OperatorChecklistType.AUTO_HEAD_VERIFICATION,
                title = "Verify Auto Sand Backwash Head Schedule (PM-10)",
                instructions = "Confirm controller clock and DAILY (1x/day) backwash setting match commissioning.",
                required = true,
                cadence = "WEEKLY",
            ),
            SyncedOperatorChecklistItem(
                itemId = "chk-$assetId-pressure",
                checkType = OperatorChecklistType.VISUAL_PRESSURE,
                title = "Operating Pressure & Leak Visual Check (PM-04)",
                instructions = "Confirm RO inlet gauge stays within 10–13 bar with zero manifold or housing leaks.",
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

private fun checklistItemPmCode(item: SyncedOperatorChecklistItem): String? {
    val titleLc = item.title.lowercase()
    return when {
        item.checkType == OperatorChecklistType.CAMERA_METER_CAPTURE -> "PM-02"
        item.checkType == OperatorChecklistType.CHEMICAL_TANK_LEVEL || "pm-05" in titleLc -> "PM-05"
        "salt" in titleLc || "pm-06" in titleLc -> "PM-06"
        "hardness" in titleLc || "pm-07" in titleLc -> "PM-07"
        "chlorine" in titleLc || "pm-08" in titleLc -> "PM-08"
        "cartridge" in titleLc || "differential" in titleLc || "Δp" in titleLc || "pm-09" in titleLc -> "PM-09"
        item.checkType == OperatorChecklistType.AUTO_HEAD_VERIFICATION || "pm-10" in titleLc -> "PM-10"
        "leak" in titleLc || "pm-04" in titleLc -> "PM-04"
        else -> null
    }
}

@Composable
fun ScopedOperatorChecklistScreen(
    assetId: String,
    bundle: SyncedAssetOperatorBundle = remember(assetId) { SeededOperatorChecklistProvider.defaultForAsset(assetId) },
    accessToken: String? = null,
    httpClient: OkHttpClient? = null,
    baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    externalDraftEntries: Map<String, OperatorChecklistEntry> = emptyMap(),
    onDraftEntryChanged: ((itemId: String, entry: OperatorChecklistEntry) -> Unit)? = null,
    completedPmCodesToday: Set<String> = emptySet(),
    meterCapturedSummary: String? = null,
    leakFlagged: Boolean = false,
    onLeakFlagChanged: ((Boolean) -> Unit)? = null,
    operatorNotes: String = "",
    onOperatorNotesChanged: ((String) -> Unit)? = null,
    onOpenFullShiftLog: (() -> Unit)? = null,
    onOpenMeterCamera: () -> Unit,
    onSubmitChecklist: (entries: List<OperatorChecklistEntry>, lowChemicalAlerts: List<ChemicalLowLevelAlert>) -> Unit,
    onSubmitChecklistWithDefinitions: (
        (
            items: List<SyncedOperatorChecklistItem>,
            entries: List<OperatorChecklistEntry>,
            lowChemicalAlerts: List<ChemicalLowLevelAlert>,
            thresholdAlerts: List<ChecklistThresholdAlert>,
        ) -> Unit
    )? = null,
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

    val localEntries = remember(activeBundle.assetId, activeBundle.checklistItems.size) {
        mutableStateMapOf<String, OperatorChecklistEntry>().apply {
            activeBundle.checklistItems.forEach { item ->
                val pmCode = checklistItemPmCode(item)
                val doneToday = pmCode != null && pmCode in completedPmCodesToday
                val existing = externalDraftEntries[item.itemId]
                put(
                    item.itemId,
                    existing ?: OperatorChecklistEntry(itemId = item.itemId, checked = doneToday),
                )
            }
        }
    }
    LaunchedEffect(externalDraftEntries, completedPmCodesToday, meterCapturedSummary) {
        activeBundle.checklistItems.forEach { item ->
            val pmCode = checklistItemPmCode(item)
            val doneToday = (pmCode != null && pmCode in completedPmCodesToday) ||
                (item.checkType == OperatorChecklistType.CAMERA_METER_CAPTURE && !meterCapturedSummary.isNullOrBlank())
            val hoisted = externalDraftEntries[item.itemId]
            if (hoisted != null) {
                localEntries[item.itemId] = hoisted
            } else if (doneToday) {
                val curr = localEntries[item.itemId] ?: OperatorChecklistEntry(item.itemId)
                if (!curr.checked) {
                    localEntries[item.itemId] = curr.copy(checked = true)
                }
            }
        }
    }

    fun updateEntry(itemId: String, next: OperatorChecklistEntry) {
        localEntries[itemId] = next
        onDraftEntryChanged?.invoke(itemId, next)
    }

    var localLeakFlag by remember(activeBundle.assetId) { mutableStateOf(leakFlagged) }
    var localNotes by remember(activeBundle.assetId) { mutableStateOf(operatorNotes) }
    val effectiveLeakFlag = if (onLeakFlagChanged != null) leakFlagged else localLeakFlag
    val effectiveNotes = if (onOperatorNotesChanged != null) operatorNotes else localNotes

    var submittedBanner by remember(activeBundle.assetId) { mutableStateOf<String?>(null) }
    val lowAlerts = OperatorChecklistEvaluator.evaluateLowChemicalAlerts(activeBundle.checklistItems, localEntries)
    val thresholdAlerts = OperatorChecklistEvaluator.evaluateThresholdAlerts(activeBundle.checklistItems, localEntries)
    val completedCount = localEntries.values.count { it.checked }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Branded Teal Hero Banner matching Meter Shift Readings card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "Daily Operator Checks",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Text(
                            text = "${activeBundle.assetName} · $completedCount/${activeBundle.checklistItems.size} checked · Syncs with RO Health & PM-02..10",
                            color = PurveyorBrandColors.CyanInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (onOpenFullShiftLog != null) {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenFullShiftLog),
                        ) {
                            Text(
                                text = "Shift Log →",
                                color = PurveyorBrandColors.CyanDark,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                if (activeBundle.filterUnits.isNotEmpty()) {
                    Surface(
                        color = Color(0xFF0E141B),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            activeBundle.filterUnits.forEach { fu ->
                                Text(
                                    text = "• ${fu.unitName}: ${fu.headType}${fu.autoHeadConfiguredSchedule?.let { " ($it)" } ?: ""}",
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (thresholdAlerts.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.CrimsonSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.Crimson.copy(alpha = 0.4f)),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "RO Safety / Limit Alert (${thresholdAlerts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Crimson,
                    )
                    thresholdAlerts.forEach { alert ->
                        Text(
                            "• ${alert.title}: ${alert.recordedValue} ${alert.unitLabel} — ${alert.reason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Crimson,
                        )
                    }
                }
            }
        }

        if (lowAlerts.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.AmberSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.Amber.copy(alpha = 0.45f)),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Low Chemical Tank Alert (${lowAlerts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.AmberInk,
                    )
                    lowAlerts.forEach { alert ->
                        Text(
                            "• ${alert.chemicalName}: ${String.format(Locale.US, "%.0f", alert.recordedPct)}% (Threshold ≤ ${String.format(Locale.US, "%.0f", alert.thresholdPct)}%)",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.AmberInk,
                        )
                    }
                }
            }
        }

        activeBundle.checklistItems.forEach { item ->
            val current = localEntries[item.itemId] ?: OperatorChecklistEntry(item.itemId)
            val pmCode = checklistItemPmCode(item)
            val doneToday = (pmCode != null && pmCode in completedPmCodesToday) ||
                (item.checkType == OperatorChecklistType.CAMERA_METER_CAPTURE && !meterCapturedSummary.isNullOrBlank())
            var levelText by remember(item.itemId, current.tankLevelPct) {
                mutableStateOf(current.tankLevelPct?.toString().orEmpty())
            }
            var numericText by remember(item.itemId, current.numericValue) {
                mutableStateOf(current.numericValue?.toString().orEmpty())
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = if (current.checked) PurveyorBrandColors.SoftCardSurface else Color.White,
                border = BorderStroke(
                    1.dp,
                    if (current.checked) PurveyorBrandColors.Emerald.copy(alpha = 0.55f) else PurveyorBrandColors.NeutralBorder,
                ),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = current.checked,
                            onCheckedChange = { checked ->
                                updateEntry(item.itemId, current.copy(checked = checked))
                            },
                            colors = CheckboxDefaults.colors(
                                checkedColor = PurveyorBrandColors.Emerald,
                                uncheckedColor = PurveyorBrandColors.Muted,
                                checkmarkColor = Color.White,
                            ),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                            )
                            Text(
                                text = "${item.checkType.label} • ${item.cadence}${if (item.required) " • Required" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = PurveyorBrandColors.Muted,
                            )
                        }
                        if (doneToday) {
                            Surface(
                                color = PurveyorBrandColors.MintCard,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    text = "Done today ✓",
                                    color = PurveyorBrandColors.EmeraldDark,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    if (item.instructions.isNotBlank()) {
                        Text(
                            text = item.instructions,
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }

                    when (item.checkType) {
                        OperatorChecklistType.CHEMICAL_TANK_LEVEL -> {
                            Text(
                                text = "Chemical: ${item.chemicalName ?: "Dosing Chemical"} • Tank: ${item.tankCapacityLiters?.toInt() ?: 50}L • Alert ≤ ${item.lowLevelAlertPct?.toInt() ?: 25}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = PurveyorBrandColors.CyanDark,
                            )
                            OutlinedTextField(
                                value = levelText,
                                onValueChange = { raw ->
                                    levelText = raw
                                    val parsed = raw.toDoubleOrNull()
                                    updateEntry(
                                        item.itemId,
                                        current.copy(
                                            tankLevelPct = parsed,
                                            checked = parsed != null,
                                        ),
                                    )
                                },
                                label = { Text("Current Tank Level (%)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        OperatorChecklistType.CAMERA_METER_CAPTURE -> {
                            if (!meterCapturedSummary.isNullOrBlank()) {
                                Surface(
                                    color = PurveyorBrandColors.MintCard,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = "✓ $meterCapturedSummary (synced to PM-02 & Shift Log)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PurveyorBrandColors.EmeraldDark,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenMeterCamera,
                                border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = if (meterCapturedSummary.isNullOrBlank()) {
                                        "Open Camera Volume Meter Capture (m³)"
                                    } else {
                                        "Capture Another Meter Reading (m³)"
                                    },
                                    color = PurveyorBrandColors.CyanDark,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        OperatorChecklistType.VISUAL_PRESSURE -> {
                            OutlinedTextField(
                                value = numericText,
                                onValueChange = { raw ->
                                    numericText = raw
                                    val parsed = raw.toDoubleOrNull()
                                    updateEntry(
                                        item.itemId,
                                        current.copy(
                                            numericValue = parsed,
                                            checked = parsed != null,
                                        ),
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

        // Leak Flag & Shift Observation Notes (bridges to PM-04 & PM-10 + Critical Alert)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = if (effectiveLeakFlag) PurveyorBrandColors.CrimsonSoft else PurveyorBrandColors.SoftCardSurface,
            border = BorderStroke(
                1.dp,
                if (effectiveLeakFlag) PurveyorBrandColors.Crimson.copy(alpha = 0.5f) else PurveyorBrandColors.NeutralBorder,
            ),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Water leaks detected? (PM-04)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (effectiveLeakFlag) PurveyorBrandColors.Crimson else PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = "Flagging a leak immediately dispatches a critical alert to #asset-${activeBundle.assetId}.",
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                    Switch(
                        checked = effectiveLeakFlag,
                        onCheckedChange = { flagged ->
                            if (onLeakFlagChanged != null) onLeakFlagChanged(flagged) else localLeakFlag = flagged
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = PurveyorBrandColors.Crimson,
                        ),
                    )
                }
                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                OutlinedTextField(
                    value = effectiveNotes,
                    onValueChange = { text ->
                        if (onOperatorNotesChanged != null) onOperatorNotesChanged(text) else localNotes = text
                    },
                    label = { Text("Operator observation / leak / backwash notes (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )
            }
        }

        submittedBanner?.let { msg ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.CyanSoftContainer,
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = PurveyorBrandColors.CyanInk,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        Button(
            onClick = {
                val list = localEntries.values.toList()
                onSubmitChecklist(list, lowAlerts)
                onSubmitChecklistWithDefinitions?.invoke(
                    activeBundle.checklistItems,
                    list,
                    lowAlerts,
                    thresholdAlerts,
                )
                val totalAlerts = lowAlerts.size + thresholdAlerts.size + if (effectiveLeakFlag) 1 else 0
                submittedBanner = if (totalAlerts > 0) {
                    "Checklist synced to RO Plant Health — $totalAlerts alert(s) posted to #asset-${activeBundle.assetId}"
                } else {
                    "Operator checklist synced (${list.count { it.checked }}/${activeBundle.checklistItems.size} completed)"
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text(
                text = "Submit Operator Checklist",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }
    }
}
