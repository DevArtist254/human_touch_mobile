package com.purveyor.ops.lifecycle.domain

enum class MeterType(val wireName: String, val label: String) {
    MECHANICAL_REGISTER_M3("Mechanical_Register_m3", "Mechanical Register (m³)"),
    DIGITAL_TOTALIZER_M3("Digital_Totalizer_m3", "Digital Totalizer (m³)"),
    FLOW_GAUGE("Flow_Gauge", "Flow Gauge"),
    ;

    companion object {
        fun fromWireName(value: String): MeterType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: MECHANICAL_REGISTER_M3
    }
}

enum class VolumeInputUnit(val wireName: String, val label: String) {
    M3("m3", "Cubic Meters (m³)"),
    LITERS("L", "Liters (L)"),
}

enum class VolumeVerificationFlag(val wireName: String) {
    VERIFIED("Verified"),
    NEEDS_REVIEW("Needs_Review"),
    ;

    companion object {
        fun fromWireName(value: String): VolumeVerificationFlag =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: VERIFIED
    }
}

enum class FilterLifecycleStatus(val wireName: String, val label: String) {
    HEALTHY("Healthy", "Healthy"),
    BACKWASH_DUE("Backwash_Due", "Backwash Due"),
    MAINTENANCE_SOON("Maintenance_Soon", "Maintenance Soon"),
    CRITICAL_REPLACE("Critical_Replace", "Critical — Replace Soon"),
    ;

    companion object {
        fun fromWireName(value: String): FilterLifecycleStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: HEALTHY
    }
}

enum class FilterTechnologyType(val wireName: String, val label: String, val isConsumableNonBackwashable: Boolean, val maintenanceVerb: String) {
    SAND_MULTIMEDIA("Sand_Multimedia", "Sand / Multimedia", false, "Backwash"),
    ACTIVATED_CARBON("Activated_Carbon", "Activated Carbon", false, "Backwash"),
    SEDIMENT_CARTRIDGE("Sediment_Cartridge", "Sediment Cartridge", true, "Cartridge Replacement"),
    RO_MEMBRANE("RO_Membrane", "RO Membrane", false, "CIP Chemical Clean"),
    IRON_MANGANESE("Iron_Manganese", "Iron / Manganese", false, "Backwash / Oxidation Rinse"),
    WATER_SOFTENER("Water_Softener", "Water Softener", false, "Brine Regeneration"),
    ;

    companion object {
        fun fromWireName(value: String): FilterTechnologyType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: SAND_MULTIMEDIA
    }
}

enum class FilterHeadType(val wireName: String, val label: String) {
    AUTOMATIC("AUTOMATIC", "Automatic Head"),
    MANUAL("MANUAL", "Manual Head"),
    ;

    companion object {
        fun fromWireName(value: String): FilterHeadType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: MANUAL
    }
}

enum class AutoHeadSchedule(val wireName: String, val label: String, val intervalDays: Int) {
    DAILY("DAILY", "Daily", 1),
    EVERY_3_DAYS("EVERY_3_DAYS", "Every 3 Days", 3),
    WEEKLY("WEEKLY", "Weekly", 7),
    BI_WEEKLY("BI_WEEKLY", "Bi-Weekly", 14),
    MONTHLY("MONTHLY", "Monthly", 30),
    ;

    companion object {
        fun fromWireName(value: String?): AutoHeadSchedule? =
            value?.let { v -> entries.firstOrNull { it.wireName.equals(v, ignoreCase = true) } }
    }
}

enum class RecoveryStatus(val wireName: String, val label: String) {
    HEALTHY("HEALTHY", "Healthy Recovery"),
    LOW_RECOVERY("LOW_RECOVERY", "Low Post-Maintenance Recovery"),
    IRREVERSIBLE_EXHAUSTION("IRREVERSIBLE_EXHAUSTION", "Irreversible Exhaustion"),
    ;

    companion object {
        fun fromWireName(value: String): RecoveryStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: HEALTHY
    }
}

enum class AdminPromptReason(val wireName: String, val label: String) {
    FILTER_CHANGE_DUE("FILTER_CHANGE_DUE", "Filter Change Due"),
    FILTER_CHANGE_WARNING("FILTER_CHANGE_WARNING", "Filter Change Warning"),
    AUTO_HEAD_SETTING_MISMATCH("AUTO_HEAD_SETTING_MISMATCH", "Auto-Head Setting Mismatch"),
    AUTO_HEAD_CHECK_OVERDUE("AUTO_HEAD_CHECK_OVERDUE", "Auto-Head Check Overdue"),
    METER_OR_FLOW_ANOMALY("METER_OR_FLOW_ANOMALY", "Meter / Flow Anomaly"),
}

enum class FilterDecisionAction(val wireName: String, val label: String) {
    REPLACE_FILTER("REPLACE_FILTER", "Replace Filter Media"),
    PLAN_FILTER_REPLACEMENT("PLAN_FILTER_REPLACEMENT", "Plan Filter Replacement"),
    PERFORM_BACKWASH_OR_MAINTENANCE("PERFORM_BACKWASH_OR_MAINTENANCE", "Perform Backwash / Maintenance"),
    VERIFY_AUTO_HEAD_SETTING("VERIFY_AUTO_HEAD_SETTING", "Verify Auto-Head Schedule"),
    INSPECT_METER_READING("INSPECT_METER_READING", "Inspect Meter Reading"),
    MONITOR("MONITOR", "Monitor Normally"),
}

enum class AdminQuickActionType(val wireName: String, val buttonLabel: String) {
    CREATE_REPLACEMENT_JOB_CARD("CREATE_REPLACEMENT_JOB_CARD", "Create Filter Replacement Job Card"),
    ASSIGN_TECHNICIAN("ASSIGN_TECHNICIAN", "Assign Technician"),
    REVIEW_AUTO_HEAD_SCHEDULE("REVIEW_AUTO_HEAD_SCHEDULE", "Review Auto-Head Schedule"),
    INSPECT_METER_READING("INSPECT_METER_READING", "Inspect Meter Reading"),
}

enum class AdminPromptStatus(val wireName: String, val label: String) {
    OPEN("OPEN", "Open"),
    ACKNOWLEDGED("ACKNOWLEDGED", "Acknowledged"),
    JOB_CARD_CREATED("JOB_CARD_CREATED", "Job Card Created"),
    RESOLVED("RESOLVED", "Resolved"),
}

enum class AdminPromptSeverity(val wireName: String, val rank: Int) {
    INFO("INFO", 1),
    WARNING("WARNING", 2),
    CRITICAL("CRITICAL", 3),
}

/**
 * Mechanical water meter register + red fractional pointers (×0.1, ×0.01, ×0.001, ×0.0001 m³).
 */
data class MechanicalMeterDials(
    val mainRegisterM3: Int = 0,
    val dialX01: Int = 0,
    val dialX001: Int = 0,
    val dialX0001: Int = 0,
    val dialX00001: Int = 0,
) {
    fun toCubicMeters(): Double = VolumeUnitConverter.fromMechanicalDials(this)
}

/**
 * Locked immediately at CameraX shutter capture time so typing/confirmation latency
 * never distorts capture timestamps or derived flow rates.
 */
data class ShutterCaptureLock(
    val photoUri: String,
    val photoSha256: String,
    val capturedAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long,
    val ocrSuggestedVolumeM3: Double? = null,
    val ocrConfidence: Double? = null,
)

data class VolumeCaptureReading(
    val readingId: String,
    val idempotencyKey: String,
    val assetId: String,
    val filterUnitId: String? = null,
    val meterType: MeterType = MeterType.MECHANICAL_REGISTER_M3,
    val meterSerialOrLabel: String = "",
    val photoUri: String,
    val photoRemoteUrl: String? = null,
    val photoSha256: String? = null,
    val ocrSuggestedVolumeM3: Double? = null,
    val ocrConfidence: Double? = null,
    val confirmedVolumeM3: Double,
    val capturedAtDeviceIsoUtc: String,
    val monotonicElapsedMs: Long,
    val serverReceivedAtIsoUtc: String? = null,
    val previousReadingId: String? = null,
    val previousVolumeM3: Double? = null,
    val deltaVolumeM3: Double? = null,
    val elapsedHoursSincePrev: Double? = null,
    val derivedFlowRateM3h: Double? = null,
    val isMeterRolloverOrReset: Boolean = false,
    val verificationFlag: VolumeVerificationFlag = VolumeVerificationFlag.VERIFIED,
    val anomalyFlags: List<String> = emptyList(),
    val turbidityNtu: Double? = null,
    val influentTssMgL: Double? = null,
    val influentTocMgL: Double? = null,
    val influentIronMgL: Double? = null,
    val influentTdsPpm: Double? = null,
    val effluentTdsPpm: Double? = null,
    val deviceId: String? = null,
    val isSynced: Boolean = false,
)

data class FilterMediaLifecycleState(
    val unitId: String,
    val assetId: String,
    val unitName: String,
    val mediaType: String,
    val cumulativeVolumeM3: Double = 0.0,
    val volumeSinceBackwashM3: Double = 0.0,
    val ratedCapacityM3: Double = 1000.0,
    val backwashVolumeThresholdM3: Double = 120.0,
    val bedVolumeM3: Double = 0.25,
    val nominalFlowRateM3h: Double = 2.0,
    val maxTurbidityNtu: Double = 1.0,
    val latestFlowRateM3h: Double? = null,
    val dailyThroughputM3Day: Double? = null,
    val flowLossPct: Double = 0.0,
    val bedVolumesTreated: Double = 0.0,
    val solidsLoadingKg: Double = 0.0,
    val adsorptionLoadingKg: Double = 0.0,
    val ironLoadingKg: Double = 0.0,
    val contaminantRemovedKg: Double = 0.0,
    val latestTurbidityNtu: Double? = null,
    val rulRemainingM3: Double = ratedCapacityM3,
    val rulEstimatedDays: Double? = null,
    val backwashRequired: Boolean = false,
    val predictiveRiskScore: Double = 0.0,
    val lifecycleStatus: FilterLifecycleStatus = FilterLifecycleStatus.HEALTHY,
    val lastVolumeReadingId: String? = null,
    val lastVolumeCapturedAtIsoUtc: String? = null,
    val technologyType: FilterTechnologyType = FilterTechnologyType.SAND_MULTIMEDIA,
    val headType: FilterHeadType = FilterHeadType.MANUAL,
    val autoHeadRecommendedSchedule: AutoHeadSchedule? = null,
    val autoHeadConfiguredSchedule: AutoHeadSchedule? = null,
    val autoHeadLastCheckedAtIsoUtc: String? = null,
    val autoHeadCheckIntervalDays: Int = 14,
    val backwashCycleCount: Int = 0,
    val lastBackwashAtIsoUtc: String? = null,
    val latestPriScore: Double? = null,
    val recoveryStatus: RecoveryStatus = RecoveryStatus.HEALTHY,
    val consecutiveLowRecoveryCycles: Int = 0,
    val latestDeltaPBar: Double? = null,
    val maxDeltaPBar: Double = 1.5,
    val replacementPartItemCode: String = "PART-FILTER-MEDIA",
)

data class MaintenanceCycleInput(
    val cycleType: String = "BACKWASH",
    val preFlowM3h: Double? = null,
    val postFlowM3h: Double? = null,
    val preDeltaPBar: Double? = null,
    val postDeltaPBar: Double? = null,
    val preTurbidityNtu: Double? = null,
    val postTurbidityNtu: Double? = null,
    val observedAutoSchedule: AutoHeadSchedule? = null,
    val notes: String = "",
)

data class AdminEvidenceSnapshot(
    val confirmedVolumeM3: Double,
    val cumulativeVolumeM3: Double,
    val deltaVolumeM3: Double? = null,
    val capturedAtIsoUtc: String? = null,
    val derivedFlowRateM3h: Double? = null,
    val dailyThroughputM3Day: Double? = null,
    val flowLossPct: Double = 0.0,
    val estimatedRulM3: Double,
    val estimatedRulDays: Double? = null,
    val capacityUsedPct: Double = 0.0,
    val backwashCycleCount: Int = 0,
    val volumeSinceBackwashM3: Double = 0.0,
    val latestPriScore: Double? = null,
    val recoveryStatus: RecoveryStatus = RecoveryStatus.HEALTHY,
    val consecutiveLowRecoveryCycles: Int = 0,
    val latestTurbidityNtu: Double? = null,
    val maxTurbidityNtu: Double = 1.0,
    val latestDeltaPBar: Double? = null,
    val maxDeltaPBar: Double = 1.5,
    val autoHeadRecommendedSchedule: AutoHeadSchedule? = null,
    val autoHeadConfiguredSchedule: AutoHeadSchedule? = null,
    val autoHeadLastCheckedAtIsoUtc: String? = null,
    val replacementPartItemCode: String = "PART-FILTER-MEDIA",
)

data class AdminActionPrompt(
    val promptId: String,
    val dedupKey: String,
    val assetId: String,
    val filterUnitId: String,
    val unitName: String,
    val technologyType: FilterTechnologyType,
    val headType: FilterHeadType,
    val promptReason: AdminPromptReason,
    val decisionAction: FilterDecisionAction,
    val severity: AdminPromptSeverity,
    val status: AdminPromptStatus = AdminPromptStatus.OPEN,
    val title: String,
    val summary: String,
    val recommendedNextStep: String,
    val quickActionType: AdminQuickActionType,
    val evidenceSnapshot: AdminEvidenceSnapshot,
    val fingerprintRulM3: Double? = null,
    val fingerprintRulDays: Double? = null,
    val fingerprintStatus: String = "",
    val fingerprintReadingId: String? = null,
    val linkedJobCardId: String? = null,
    val occurrenceCount: Int = 1,
    val createdAtIsoUtc: String,
    val updatedAtIsoUtc: String,
)

data class FilterDecisionEvaluation(
    val assetId: String,
    val filterUnitId: String,
    val unitName: String,
    val technologyType: FilterTechnologyType,
    val headType: FilterHeadType,
    val decisionAction: FilterDecisionAction,
    val shouldReplaceFilter: Boolean,
    val rationale: String,
    val evidenceSnapshot: AdminEvidenceSnapshot,
    val createdPrompts: List<AdminActionPrompt>,
    val updatedPrompts: List<AdminActionPrompt>,
    val deduplicatedReasons: List<AdminPromptReason>,
    val activePrompts: List<AdminActionPrompt>,
)

data class VolumeCapturePreview(
    val previousReadingId: String?,
    val previousVolumeM3: Double?,
    val confirmedVolumeM3: Double,
    val deltaVolumeM3: Double?,
    val elapsedHours: Double?,
    val impliedFlowRateM3h: Double?,
    val needsRolloverOrDigitCheck: Boolean,
    val isNearZeroElapsedTime: Boolean,
    val isHighFlowSpike: Boolean,
    val verificationFlag: VolumeVerificationFlag,
    val anomalyFlags: List<String>,
)

data class LifecycleThresholdAlert(
    val alertType: String,
    val severity: String,
    val title: String,
    val message: String,
)

data class FilterLifecycleUpdateResult(
    val reading: VolumeCaptureReading,
    val updatedUnit: FilterMediaLifecycleState,
    val alerts: List<LifecycleThresholdAlert>,
)
