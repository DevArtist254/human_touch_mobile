package com.purveyor.ops.lifecycle.domain

import com.purveyor.ops.time.IsoUtcTime
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

object VolumeUnitConverter {
    fun litersToCubicMeters(liters: Double): Double = round6(liters / 1000.0)

    fun fromMechanicalDials(dials: MechanicalMeterDials): Double {
        val m3 = dials.mainRegisterM3.coerceAtLeast(0).toDouble() +
            dials.dialX01.coerceIn(0, 9) * 0.1 +
            dials.dialX001.coerceIn(0, 9) * 0.01 +
            dials.dialX0001.coerceIn(0, 9) * 0.001 +
            dials.dialX00001.coerceIn(0, 9) * 0.0001
        return round6(m3)
    }

    fun normalizeToM3(value: Double, unit: VolumeInputUnit): Double = when (unit) {
        VolumeInputUnit.M3 -> round6(value)
        VolumeInputUnit.LITERS -> litersToCubicMeters(value)
    }

    private fun round6(v: Double): Double = round(v * 1_000_000.0) / 1_000_000.0
}

/**
 * Pure Kotlin Filter Lifecycle, Backwash, Contaminant Loading & RUL Engine driven by
 * camera-captured cumulative volume readings (m³) and their capture timestamps.
 */
object FilterLifecycleEngine {
    const val MIN_PLAUSIBLE_ELAPSED_HOURS = 10.0 / 3600.0 // 10 seconds
    const val HIGH_FLOW_SPIKE_MULTIPLIER = 2.5
    const val FLOW_LOSS_ALERT_PCT = 20.0
    const val FLOW_LOSS_BACKWASH_PCT = 25.0
    const val RUL_CRITICAL_DAYS = 7.0
    const val RUL_WARNING_CAPACITY_PCT = 85.0
    const val PREDICTIVE_RISK_ALERT_THRESHOLD = 70.0

    /**
     * Computes live preview of Previous Reading (m³), ΔV (m³), Δt (hours), Implied Flow Rate (m³/h),
     * and edge-case warnings (negative delta requiring rollover confirmation, near-zero Δt, flow spike)
     * BEFORE the technician saves the reading.
     */
    fun previewCapture(
        confirmedVolumeM3: Double,
        capturedAtDeviceIsoUtc: String,
        monotonicElapsedMs: Long,
        previousReading: VolumeCaptureReading?,
        isMeterRolloverOrReset: Boolean,
        nominalFlowRateM3h: Double = 2.0,
        currentDeviceId: String? = null,
    ): VolumeCapturePreview {
        val cleanVolume = round6(confirmedVolumeM3)
        if (previousReading == null) {
            return VolumeCapturePreview(
                previousReadingId = null,
                previousVolumeM3 = null,
                confirmedVolumeM3 = cleanVolume,
                deltaVolumeM3 = null,
                elapsedHours = null,
                impliedFlowRateM3h = null,
                needsRolloverOrDigitCheck = false,
                isNearZeroElapsedTime = false,
                isHighFlowSpike = false,
                verificationFlag = VolumeVerificationFlag.VERIFIED,
                anomalyFlags = emptyList(),
            )
        }

        val prevEpochMs = IsoUtcTime.parseToEpochMs(previousReading.capturedAtDeviceIsoUtc)
        val currEpochMs = IsoUtcTime.parseToEpochMs(capturedAtDeviceIsoUtc)
        val wallDeltaHours = (currEpochMs - prevEpochMs).toDouble() / 3_600_000.0

        val sameDevice = !previousReading.deviceId.isNullOrBlank() &&
            previousReading.deviceId == currentDeviceId
        val monoDeltaMs = monotonicElapsedMs - previousReading.monotonicElapsedMs

        // If wall clock was rolled back on the same device boot, fall back to monotonic interval
        val elapsedHours = if (wallDeltaHours <= 0.0 && sameDevice && monoDeltaMs > 0L) {
            round6(monoDeltaMs.toDouble() / 3_600_000.0)
        } else {
            round6(wallDeltaHours)
        }

        val deltaVolumeM3 = if (isMeterRolloverOrReset) {
            cleanVolume
        } else {
            round6(cleanVolume - previousReading.confirmedVolumeM3)
        }

        val anomalies = mutableListOf<String>()
        var needsRolloverCheck = false
        var nearZeroTime = false
        var highFlowSpike = false
        var derivedFlow: Double? = null

        if (deltaVolumeM3 < 0.0) {
            needsRolloverCheck = true
            anomalies.add("NEGATIVE_DELTA_REVIEW")
        } else if (elapsedHours < MIN_PLAUSIBLE_ELAPSED_HOURS) {
            nearZeroTime = true
            anomalies.add("NEAR_ZERO_ELAPSED_TIME")
        } else {
            derivedFlow = round4(deltaVolumeM3 / elapsedHours)
            if (nominalFlowRateM3h > 0.0 && derivedFlow > nominalFlowRateM3h * HIGH_FLOW_SPIKE_MULTIPLIER) {
                highFlowSpike = true
                anomalies.add("HIGH_FLOW_SPIKE")
            }
        }

        val flag = if (anomalies.isEmpty()) {
            VolumeVerificationFlag.VERIFIED
        } else {
            VolumeVerificationFlag.NEEDS_REVIEW
        }

        return VolumeCapturePreview(
            previousReadingId = previousReading.readingId,
            previousVolumeM3 = previousReading.confirmedVolumeM3,
            confirmedVolumeM3 = cleanVolume,
            deltaVolumeM3 = deltaVolumeM3,
            elapsedHours = elapsedHours,
            impliedFlowRateM3h = derivedFlow,
            needsRolloverOrDigitCheck = needsRolloverCheck,
            isNearZeroElapsedTime = nearZeroTime,
            isHighFlowSpike = highFlowSpike,
            verificationFlag = flag,
            anomalyFlags = anomalies,
        )
    }

    /**
     * Applies a newly confirmed [VolumeCaptureReading] to its [FilterMediaLifecycleState],
     * computing cumulative V, Bed Volumes (BV), contaminant loading (M_s, M_ads, M_Fe, M_removed),
     * hydraulic flow loss (Q_loss), Backwash Trigger, Predictive Maintenance risk, and RUL in m³ & days.
     */
    fun applyReadingToFilterUnit(
        unit: FilterMediaLifecycleState,
        reading: VolumeCaptureReading,
        previousVerifiedHistory: List<VolumeCaptureReading>,
    ): FilterLifecycleUpdateResult {
        val alerts = mutableListOf<LifecycleThresholdAlert>()

        if (reading.verificationFlag != VolumeVerificationFlag.VERIFIED) {
            alerts.add(
                LifecycleThresholdAlert(
                    alertType = "VOLUME_ANOMALY_REVIEW",
                    severity = "WARNING",
                    title = "Meter Reading Flagged for Review",
                    message = "Capture ${reading.confirmedVolumeM3} m³ flagged: ${reading.anomalyFlags.joinToString(", ")}.",
                ),
            )
            return FilterLifecycleUpdateResult(reading = reading, updatedUnit = unit, alerts = alerts)
        }

        val deltaV = max(0.0, reading.deltaVolumeM3 ?: 0.0)
        val cumulativeV = round6(unit.cumulativeVolumeM3 + deltaV)
        val volSinceBw = round6(unit.volumeSinceBackwashM3 + deltaV)
        val ratedCap = max(unit.ratedCapacityM3, 0.001)
        val bwThreshold = max(unit.backwashVolumeThresholdM3, 0.001)
        val bedVol = max(unit.bedVolumeM3, 0.0001)
        val nominalQ = max(unit.nominalFlowRateM3h, 0.001)

        val bedVolumes = round2(cumulativeV / bedVol)

        val tss = reading.influentTssMgL ?: 0.0
        val toc = reading.influentTocMgL ?: 0.0
        val iron = reading.influentIronMgL ?: 0.0
        val tdsDelta = max(0.0, (reading.influentTdsPpm ?: 0.0) - (reading.effluentTdsPpm ?: 0.0))

        val solidsKg = round6(unit.solidsLoadingKg + (deltaV * tss / 1000.0))
        val adsorptionKg = round6(unit.adsorptionLoadingKg + (deltaV * toc / 1000.0))
        val ironKg = round6(unit.ironLoadingKg + (deltaV * iron / 1000.0))
        val removedKg = round6(unit.contaminantRemovedKg + (deltaV * tdsDelta / 1000.0))

        val effectiveFlow = reading.derivedFlowRateM3h ?: unit.latestFlowRateM3h
        val flowLossPct = if (effectiveFlow != null && nominalQ > 0.0) {
            round2(max(0.0, ((nominalQ - effectiveFlow) / nominalQ) * 100.0))
        } else {
            unit.flowLossPct
        }

        val dailyThroughput = computeDailyThroughputM3Day(
            history = (previousVerifiedHistory + reading).takeLast(10),
            latestFlowM3h = effectiveFlow,
        ) ?: unit.dailyThroughputM3Day

        val rulRemainingM3 = round4(max(0.0, ratedCap - cumulativeV))
        val rulDays = if (dailyThroughput != null && dailyThroughput > 0.0) {
            round2(rulRemainingM3 / dailyThroughput)
        } else {
            null
        }

        val backwashRequired = volSinceBw >= bwThreshold || flowLossPct >= FLOW_LOSS_BACKWASH_PCT
        val latestTurb = reading.turbidityNtu ?: unit.latestTurbidityNtu
        val capacityUsedPct = min(100.0, (cumulativeV / ratedCap) * 100.0)
        val turbComponent = if (latestTurb != null && unit.maxTurbidityNtu > 0.0) {
            min(100.0, (latestTurb / unit.maxTurbidityNtu) * 50.0)
        } else {
            0.0
        }
        val riskScore = round2(min(100.0, 0.55 * capacityUsedPct + 0.30 * flowLossPct + 0.15 * turbComponent))

        val status = when {
            rulRemainingM3 <= 0.0 || (rulDays != null && rulDays <= RUL_CRITICAL_DAYS) || riskScore >= 85.0 ->
                FilterLifecycleStatus.CRITICAL_REPLACE
            riskScore >= PREDICTIVE_RISK_ALERT_THRESHOLD || capacityUsedPct >= RUL_WARNING_CAPACITY_PCT ->
                FilterLifecycleStatus.MAINTENANCE_SOON
            backwashRequired -> FilterLifecycleStatus.BACKWASH_DUE
            else -> FilterLifecycleStatus.HEALTHY
        }

        if (backwashRequired) {
            alerts.add(
                LifecycleThresholdAlert(
                    alertType = "BACKWASH_TRIGGER",
                    severity = "WARNING",
                    title = "Backwash Due: ${unit.unitName}",
                    message = "Treated ${round2(volSinceBw)} m³ since backwash (limit ${round2(bwThreshold)} m³), flow loss $flowLossPct%.",
                ),
            )
        }
        if (flowLossPct >= FLOW_LOSS_ALERT_PCT && effectiveFlow != null) {
            alerts.add(
                LifecycleThresholdAlert(
                    alertType = "HYDRAULIC_FLOW_LOSS",
                    severity = if (flowLossPct >= 35.0) "CRITICAL" else "WARNING",
                    title = "Hydraulic Flow Loss ($flowLossPct%)",
                    message = "Derived flow $effectiveFlow m³/h vs nominal $nominalQ m³/h.",
                ),
            )
        }
        if (latestTurb != null && latestTurb > unit.maxTurbidityNtu) {
            alerts.add(
                LifecycleThresholdAlert(
                    alertType = "TURBIDITY_EXCEEDANCE",
                    severity = "CRITICAL",
                    title = "Turbidity Breakthrough",
                    message = "Turbidity $latestTurb NTU exceeded threshold ${unit.maxTurbidityNtu} NTU.",
                ),
            )
        }
        if (status == FilterLifecycleStatus.CRITICAL_REPLACE || status == FilterLifecycleStatus.MAINTENANCE_SOON) {
            alerts.add(
                LifecycleThresholdAlert(
                    alertType = if (status == FilterLifecycleStatus.CRITICAL_REPLACE) "RUL_CRITICAL" else "PREDICTIVE_MAINTENANCE",
                    severity = if (status == FilterLifecycleStatus.CRITICAL_REPLACE) "CRITICAL" else "WARNING",
                    title = "${status.label}: ${unit.unitName}",
                    message = "RUL ${round2(rulRemainingM3)} m³ (~${rulDays ?: "N/A"} days remaining), risk $riskScore/100.",
                ),
            )
        }

        val updated = unit.copy(
            cumulativeVolumeM3 = cumulativeV,
            volumeSinceBackwashM3 = volSinceBw,
            latestFlowRateM3h = effectiveFlow,
            dailyThroughputM3Day = dailyThroughput,
            flowLossPct = flowLossPct,
            bedVolumesTreated = bedVolumes,
            solidsLoadingKg = solidsKg,
            adsorptionLoadingKg = adsorptionKg,
            ironLoadingKg = ironKg,
            contaminantRemovedKg = removedKg,
            latestTurbidityNtu = latestTurb,
            rulRemainingM3 = rulRemainingM3,
            rulEstimatedDays = rulDays,
            backwashRequired = backwashRequired,
            predictiveRiskScore = riskScore,
            lifecycleStatus = status,
            lastVolumeReadingId = reading.readingId,
            lastVolumeCapturedAtIsoUtc = reading.capturedAtDeviceIsoUtc,
        )
        return FilterLifecycleUpdateResult(reading = reading, updatedUnit = updated, alerts = alerts)
    }

    fun computeDailyThroughputM3Day(
        history: List<VolumeCaptureReading>,
        latestFlowM3h: Double?,
    ): Double? {
        val intervals = history.filter {
            it.verificationFlag == VolumeVerificationFlag.VERIFIED &&
                (it.deltaVolumeM3 ?: -1.0) >= 0.0 &&
                (it.elapsedHoursSincePrev ?: 0.0) > 0.0
        }
        if (intervals.isNotEmpty()) {
            val totalDv = intervals.sumOf { it.deltaVolumeM3 ?: 0.0 }
            val totalHours = intervals.sumOf { it.elapsedHoursSincePrev ?: 0.0 }
            if (totalHours > 0.0) {
                return round4((totalDv / totalHours) * 24.0)
            }
        }
        if (latestFlowM3h != null && latestFlowM3h > 0.0) {
            return round4(latestFlowM3h * 24.0)
        }
        return null
    }

    fun toBackendPayloadJson(
        reading: VolumeCaptureReading,
        isOfflineQueued: Boolean = true,
    ): JSONObject = JSONObject().apply {
        put("reading_id", reading.readingId)
        put("idempotency_key", reading.idempotencyKey)
        if (reading.filterUnitId != null) put("filter_unit_id", reading.filterUnitId)
        put("meter_type", reading.meterType.wireName)
        put("meter_serial_or_label", reading.meterSerialOrLabel)
        put("photo_uri", reading.photoUri)
        if (reading.photoRemoteUrl != null) put("photo_remote_url", reading.photoRemoteUrl)
        if (reading.photoSha256 != null) put("photo_sha256", reading.photoSha256)
        reading.ocrSuggestedVolumeM3?.let { put("ocr_suggested_volume_m3", it) }
        reading.ocrConfidence?.let { put("ocr_confidence", it) }
        put("confirmed_volume_m3", reading.confirmedVolumeM3)
        put("input_unit", "m3")
        put("captured_at_device", reading.capturedAtDeviceIsoUtc)
        put("monotonic_elapsed_ms", reading.monotonicElapsedMs)
        put("is_meter_rollover_or_reset", reading.isMeterRolloverOrReset)
        put("is_offline_queued", isOfflineQueued)
        reading.turbidityNtu?.let { put("turbidity_ntu", it) }
        reading.influentTssMgL?.let { put("influent_tss_mg_l", it) }
        reading.influentTocMgL?.let { put("influent_toc_mg_l", it) }
        reading.influentIronMgL?.let { put("influent_iron_mg_l", it) }
        reading.influentTdsPpm?.let { put("influent_tds_ppm", it) }
        reading.effluentTdsPpm?.let { put("effluent_tds_ppm", it) }
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round4(v: Double): Double = round(v * 10_000.0) / 10_000.0
    private fun round6(v: Double): Double = round(v * 1_000_000.0) / 1_000_000.0
}
