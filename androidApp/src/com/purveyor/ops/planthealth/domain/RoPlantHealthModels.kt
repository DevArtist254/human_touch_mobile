package com.purveyor.ops.planthealth.domain

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

/**
 * API-24 safe calendar date utilities (`yyyy-MM-dd`) for Preventive Maintenance scheduling
 * without requiring `java.time` desugaring.
 */
object RoCalendarDate {
    private val utcZone: TimeZone = TimeZone.getTimeZone("UTC")
    private const val MILLIS_PER_DAY = 86_400_000L

    fun todayUtcIso(epochMs: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = utcZone
        return fmt.format(Date(epochMs))
    }

    fun parseToUtcMidnightMs(dateIso: String): Long? {
        val trimmed = dateIso.trim()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.length >= 10) trimmed.substring(0, 10) else trimmed
        return runCatching {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = utcZone
                isLenient = false
            }
            fmt.parse(normalized)?.time
        }.getOrNull()
    }

    fun addDays(dateIso: String, days: Int): String? {
        val startMs = parseToUtcMidnightMs(dateIso) ?: return null
        val cal = Calendar.getInstance(utcZone).apply {
            timeInMillis = startMs
            add(Calendar.DAY_OF_MONTH, days)
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = utcZone
        }
        return fmt.format(cal.time)
    }

    fun daysBetween(fromDateIso: String, toDateIso: String): Int? {
        val fromMs = parseToUtcMidnightMs(fromDateIso) ?: return null
        val toMs = parseToUtcMidnightMs(toDateIso) ?: return null
        return ((toMs - fromMs).toDouble() / MILLIS_PER_DAY.toDouble()).roundToLong().toInt()
    }

    fun formatDisplay(dateIso: String?): String {
        if (dateIso.isNullOrBlank()) return "—"
        val ms = parseToUtcMidnightMs(dateIso) ?: return dateIso
        val fmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply {
            timeZone = utcZone
        }
        return fmt.format(Date(ms))
    }
}

enum class RoConsumableCategory(
    val wireName: String,
    val displayTitle: String,
    val metricSubtitle: String,
    val shortName: String,
    val isReorderableStock: Boolean,
    val defaultPartCode: String,
) {
    CARTRIDGE_FILTERS(
        wireName = "CARTRIDGE_FILTERS",
        displayTitle = "Cartridge filters",
        metricSubtitle = "Differential pressure",
        shortName = "Cartridge",
        isReorderableStock = false,
        defaultPartCode = "ITEM-CARTRIDGE-5UM-20IN",
    ),
    RO_MEMBRANES(
        wireName = "RO_MEMBRANES",
        displayTitle = "RO membranes",
        metricSubtitle = "Normalized performance",
        shortName = "RO membranes",
        isReorderableStock = false,
        defaultPartCode = "ITEM-RO-4040-MEMB",
    ),
    ACTIVATED_CARBON(
        wireName = "ACTIVATED_CARBON",
        displayTitle = "Activated carbon",
        metricSubtitle = "Capacity & chlorine",
        shortName = "Carbon",
        isReorderableStock = false,
        defaultPartCode = "ITEM-GAC-MEDIA-25KG",
    ),
    SOFTENER_RESIN(
        wireName = "SOFTENER_RESIN",
        displayTitle = "Softener resin",
        metricSubtitle = "Exchange capacity",
        shortName = "Resin",
        isReorderableStock = false,
        defaultPartCode = "ITEM-SOFTENER-RESIN-25L",
    ),
    ANTISCALANT(
        wireName = "ANTISCALANT",
        displayTitle = "Antiscalant",
        metricSubtitle = "Chemical consumption",
        shortName = "Antiscalant",
        isReorderableStock = true,
        defaultPartCode = "ITEM-ANTISCALANT-25L",
    ),
    REGENERATION_SALT(
        wireName = "REGENERATION_SALT",
        displayTitle = "Regeneration salt",
        metricSubtitle = "Salt consumption",
        shortName = "Salt",
        isReorderableStock = true,
        defaultPartCode = "ITEM-REGEN-SALT-25KG",
    ),
    UV_LAMP(
        wireName = "UV_LAMP",
        displayTitle = "UV lamp",
        metricSubtitle = "Operating hours",
        shortName = "UV lamp",
        isReorderableStock = false,
        defaultPartCode = "ITEM-UV-LAMP-55W",
    ),
    MULTIMEDIA_FILTER(
        wireName = "MULTIMEDIA_FILTER",
        displayTitle = "Multimedia filter",
        metricSubtitle = "Media condition",
        shortName = "Multimedia",
        isReorderableStock = false,
        defaultPartCode = "ITEM-SILICA-SAND-MEDIA",
    ),
    ;

    companion object {
        fun fromWireName(value: String): RoConsumableCategory =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: CARTRIDGE_FILTERS
    }
}

enum class ConsumableHealthStatus(
    val wireName: String,
    val label: String,
    val needsAttention: Boolean,
    val isUrgent: Boolean,
    val requiresReorder: Boolean,
) {
    HEALTHY("HEALTHY", "Healthy", needsAttention = false, isUrgent = false, requiresReorder = false),
    MONITOR("MONITOR", "Monitor", needsAttention = true, isUrgent = false, requiresReorder = false),
    REPLACE_SOON("REPLACE_SOON", "Replace soon", needsAttention = true, isUrgent = true, requiresReorder = false),
    REORDER("REORDER", "Reorder", needsAttention = true, isUrgent = false, requiresReorder = true),
    ;

    companion object {
        fun fromWireName(value: String): ConsumableHealthStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: HEALTHY
    }
}

enum class PlantHealthFilter(val label: String) {
    ALL_ASSETS("All assets"),
    ATTENTION("Attention"),
    HEALTHY("Healthy"),
}

enum class PlantHealthSubTab(val label: String) {
    HEALTH("Health"),
    SHIFT_LOG("Shift Log"),
    PM_TASKS("PM Tasks"),
    SERVICE_HISTORY("Service"),
}

enum class ShiftCode(val label: String) {
    AM("AM"),
    PM("PM"),
    ;

    companion object {
        fun fromWireName(value: String): ShiftCode =
            if (value.equals("PM", ignoreCase = true)) PM else AM
    }
}

enum class PmFrequency(val wireName: String, val label: String) {
    EVERY_SHIFT("EVERY_SHIFT", "Every shift"),
    DAILY("DAILY", "Daily"),
    DAILY_AS_REQUIRED("DAILY_AS_REQUIRED", "Daily / as required"),
    WEEKLY("WEEKLY", "Weekly"),
    MONTHLY("MONTHLY", "Monthly"),
    CONDITION_BASED("CONDITION_BASED", "Condition based"),
    ;

    companion object {
        fun fromWireName(value: String): PmFrequency =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: DAILY
    }
}

enum class PmResponsibleRole(val wireName: String, val label: String) {
    OPERATOR("OPERATOR", "Operator"),
    TECHNICIAN("TECHNICIAN", "Technician"),
    ;

    companion object {
        fun fromWireName(value: String): PmResponsibleRole =
            if (value.equals("TECHNICIAN", ignoreCase = true)) TECHNICIAN else OPERATOR
    }
}

enum class PmTaskStatus(val wireName: String, val label: String) {
    EACH_SHIFT("EACH_SHIFT", "Each shift"),
    SCHEDULED("SCHEDULED", "Scheduled"),
    OVERDUE("OVERDUE", "Overdue"),
    REVIEW_REQUIRED("REVIEW_REQUIRED", "Review required"),
    MONITOR("MONITOR", "Monitor"),
}

enum class PmRoleFilter(val label: String) {
    ALL("All"),
    OPERATOR("Operator"),
    TECHNICIAN("Technician"),
}

enum class MajorServiceStatus(val wireName: String, val label: String) {
    COMPLETED("COMPLETED", "Completed"),
    ASSESSMENT_PENDING("ASSESSMENT_PENDING", "Assessment pending"),
    SCHEDULED("SCHEDULED", "Scheduled"),
    ;

    companion object {
        fun fromWireName(value: String): MajorServiceStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: ASSESSMENT_PENDING
    }
}

enum class MajorServiceType(
    val wireName: String,
    val label: String,
    val relatedCategory: RoConsumableCategory,
    val relatedPmCode: String?,
) {
    CARTRIDGE_REPLACEMENT("CARTRIDGE_REPLACEMENT", "Cartridge replacement", RoConsumableCategory.CARTRIDGE_FILTERS, "PM-16"),
    MEMBRANE_CIP("MEMBRANE_CIP", "Membrane CIP", RoConsumableCategory.RO_MEMBRANES, "PM-17"),
    RO_MEMBRANE_REPLACEMENT("RO_MEMBRANE_REPLACEMENT", "RO membrane replacement", RoConsumableCategory.RO_MEMBRANES, "PM-18"),
    MEDIA_BACKWASH("MEDIA_BACKWASH", "Media filter backwash", RoConsumableCategory.MULTIMEDIA_FILTER, "PM-10"),
    CARBON_REPLACEMENT("CARBON_REPLACEMENT", "Activated carbon replacement", RoConsumableCategory.ACTIVATED_CARBON, "PM-08"),
    SOFTENER_REGEN("SOFTENER_REGEN", "Softener resin service", RoConsumableCategory.SOFTENER_RESIN, "PM-07"),
    UV_LAMP_REPLACEMENT("UV_LAMP_REPLACEMENT", "UV lamp replacement", RoConsumableCategory.UV_LAMP, null),
    CHEMICAL_REFILL("CHEMICAL_REFILL", "Chemical / salt refill", RoConsumableCategory.ANTISCALANT, "PM-05"),
    ;

    companion object {
        fun fromWireName(value: String): MajorServiceType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: CARTRIDGE_REPLACEMENT
    }
}

data class RoPlantConfig(
    val assetId: String = "RO-1000-001",
    val plantName: String = "1000 LPH RO Plant",
    val siteName: String = "Demo plant",
    val ratedCapacityLph: Double = 1000.0,
    val designRejectLph: Double = 750.0,
    val commissioningTempC: Double = 25.0,
    val cartridgeCleanDeltaPBar: Double = 0.20,
    val cartridgeReplaceDeltaPBar: Double = 1.00,
    val cartridgeWarnDeltaPBar: Double = 0.80,
    val mediaCleanDeltaPBar: Double = 0.15,
    val mediaBackwashDeltaPBar: Double = 0.40,
    val mediaMaxDeltaPBar: Double = 0.80,
    val maxSoftenerHardnessMgL: Double = 5.0,
    val maxChlorineMgL: Double = 0.05,
    val antiscalantTankCapacityLiters: Double = 50.0,
    val antiscalantDailyUsageLiters: Double = 2.0,
    val antiscalantReorderPct: Double = 25.0,
    val saltCapacityKg: Double = 125.0,
    val saltDailyUsageKg: Double = 5.0,
    val saltReorderPct: Double = 20.0,
    val uvLampRatedHours: Double = 9000.0,
    val uvDailyRuntimeHours: Double = 18.0,
    val carbonRatedDays: Int = 62,
    val resinRatedDays: Int = 180,
    val cipFlowDeclineTriggerPct: Double = 10.0,
    val membraneMinRejectionPct: Double = 95.0,
)

/**
 * Editable operational consumable state persisted per asset alongside shift logs.
 */
data class PlantConsumableStockState(
    val assetId: String,
    val siteName: String = "Demo plant",
    val ratedCapacityLph: Double = 1000.0,
    val latestProductLph: Double = 985.0,
    val cartridgeDeltaPBar: Double = 0.85,
    val multimediaDeltaPBar: Double = 0.25,
    val membraneRejectionPct: Double = 98.0,
    val normalizedFlowDeclinePct: Double = 4.0,
    val carbonRemainingDays: Int = 21,
    val chlorineMgL: Double? = null, // null == ND (Not detected)
    val resinRemainingDays: Int = 150,
    val hardnessMgL: Double = 2.0,
    val antiscalantLiters: Double = 12.0,
    val antiscalantTankCapacityLiters: Double = 50.0,
    val antiscalantDailyUsageLiters: Double = 2.0,
    val regenerationSaltKg: Double = 15.0,
    val regenerationSaltCapacityKg: Double = 125.0,
    val regenerationSaltDailyUsageKg: Double = 5.0,
    val uvLampHoursUsed: Double = 3240.0,
    val uvLampRatedHours: Double = 9000.0,
    val isSimulatedBaseline: Boolean = true,
    val updatedAtIsoUtc: String = "",
)

data class ShiftReadingInput(
    val dateIso: String,
    val shift: ShiftCode,
    val filterInletBar: Double,
    val filterOutletBar: Double,
    val roInletBar: Double,
    val roRejectBar: Double,
    val productLph: Double,
    val rejectLph: Double,
    val feedConductivityUsCm: Double,
    val productConductivityUsCm: Double,
    val tempC: Double,
    val chemicalPct: Double,
    val hardnessMgL: Double,
    val chlorineMgL: Double?, // null = ND
    val leaksDetected: Boolean,
    val operatorName: String,
    val cartridgeDeltaPBar: Double? = null,
    val saltAvailableKg: Double? = null,
    val uvOperatingHours: Double? = null,
)

data class ShiftReadingRecord(
    val readingId: String,
    val assetId: String,
    val dateIso: String,
    val shift: ShiftCode,
    val filterInletBar: Double,
    val filterOutletBar: Double,
    val roInletBar: Double,
    val roRejectBar: Double,
    val productLph: Double,
    val rejectLph: Double,
    val feedConductivityUsCm: Double,
    val productConductivityUsCm: Double,
    val tempC: Double,
    val chemicalPct: Double,
    val hardnessMgL: Double,
    val chlorineMgL: Double?, // null = ND
    val leaksDetected: Boolean,
    val operatorName: String,
    val filterDeltaPBar: Double,
    val roDeltaPBar: Double,
    val recoveryPct: Double,
    val rejectionPct: Double,
    val normalizedFlowDeclinePct: Double,
    val validationWarnings: List<String> = emptyList(),
    val recordedAtIsoUtc: String = "",
)

data class PmTaskRecord(
    val taskKey: String,
    val assetId: String,
    val code: String,
    val activity: String,
    val frequency: PmFrequency,
    val intervalDays: Int?,
    val responsible: PmResponsibleRole,
    val lastCompletedDateIso: String?,
    val nextDueDateIso: String?,
    val observation: String,
    val actionBasis: String,
    val conditionReviewRequired: Boolean,
    val status: PmTaskStatus,
)

data class MajorServiceRecord(
    val serviceId: String,
    val assetId: String,
    val dateIso: String,
    val serviceType: MajorServiceType,
    val status: MajorServiceStatus,
    val triggerReason: String,
    val beforeMetric: String,
    val afterMetric: String,
    val partsMaterials: String,
    val technicianName: String,
    val verificationNotes: String,
)

data class ConsumableHealthCardState(
    val category: RoConsumableCategory,
    val title: String,
    val metricSubtitle: String,
    val status: ConsumableHealthStatus,
    val healthPercent: Int,
    val remainingDays: Int?,
    val remainingLabel: String,
    val currentReadingLabel: String,
    val recommendedAction: String,
    val isUrgent: Boolean,
    val requiresReorder: Boolean,
)

data class PlantHealthDashboardSnapshot(
    val assetId: String,
    val plantSubtitle: String,
    val reviewDateIso: String,
    val isOnline: Boolean,
    val isSimulatedBaseline: Boolean,
    val currentProductionLph: Double,
    val ratedCapacityLph: Double,
    val productionPctOfRated: Double,
    val consumablesTrackedCount: Int,
    val urgentAttentionCount: Int,
    val urgentAttentionSummary: String,
    val reorderRequiredCount: Int,
    val reorderRequiredSummary: String,
    val overduePmCount: Int,
    val reviewRequiredPmCount: Int,
    val consumables: List<ConsumableHealthCardState>,
    val pmTasks: List<PmTaskRecord>,
    val shiftReadings: List<ShiftReadingRecord>,
    val serviceHistory: List<MajorServiceRecord>,
    val validationWarnings: List<String>,
)
