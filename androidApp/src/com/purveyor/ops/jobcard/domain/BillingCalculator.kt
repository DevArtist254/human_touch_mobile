package com.purveyor.ops.jobcard.domain

import kotlin.math.round

/**
 * Pure, deterministic billing engine for Purveyor Job Cards.
 *
 * Computes the 3 core billable cost factors + parts/consumables:
 * 1. Time Spent on Site: Active hours (excluding Break unless explicitly approved) * technicianCount * hourlyRate
 * 2. Transport to Site: Zone flat rate, Distance (km * rate/km), or Actual receipt cost
 * 3. Each Work Done + Parts/Consumables: Respects isBillable & Warranty/AMC/Goodwill coverage exclusions
 */
object BillingCalculator {

    private const val MS_PER_HOUR = 3_600_000.0

    fun calculate(
        timerSessions: List<TimerSessionRecord>,
        workDoneItems: List<WorkDoneItem>,
        partsUsed: List<PartUsedItem>,
        config: BillingConfig,
        activeOverrideMs: Long? = null,
        breakOverrideMs: Long? = null,
    ): CostBreakdown {
        val totalActiveMs = activeOverrideMs ?: timerSessions.sumOf { it.activeMs.coerceAtLeast(0L) }
        val totalBreakMs = breakOverrideMs ?: timerSessions.sumOf { it.breakMs.coerceAtLeast(0L) }

        val activeHours = round4(totalActiveMs / MS_PER_HOUR)
        val breakHours = round4(totalBreakMs / MS_PER_HOUR)
        val billableHours = if (config.includeBreakInBilling) {
            round4((totalActiveMs + totalBreakMs) / MS_PER_HOUR)
        } else {
            activeHours
        }

        val techCount = config.technicianCount.coerceAtLeast(1)
        val hourlyRate = config.hourlyLaborRate.coerceAtLeast(0.0)
        val timeOnSiteTotal = round2(billableHours * techCount * hourlyRate)

        val transportTotal = when (config.transportMode) {
            TransportBillingMode.ZONE_FLAT -> round2(config.zoneFlatRate.coerceAtLeast(0.0))
            TransportBillingMode.DISTANCE -> round2(
                config.distanceKm.coerceAtLeast(0.0) * config.ratePerKm.coerceAtLeast(0.0),
            )
            TransportBillingMode.ACTUAL_RECEIPT -> round2(config.actualReceiptCost.coerceAtLeast(0.0))
        }

        var workBillable = 0.0
        var workCovered = 0.0
        for (item in workDoneItems) {
            val gross = round2(item.qty.coerceAtLeast(0.0) * item.unitRate.coerceAtLeast(0.0))
            if (isEffectivelyBillable(item.isBillable, item.coverageReason)) {
                workBillable += gross
            } else {
                workCovered += gross
            }
        }

        var partsBillable = 0.0
        var partsCovered = 0.0
        for (part in partsUsed) {
            val gross = round2(part.qty.coerceAtLeast(0.0) * part.unitRate.coerceAtLeast(0.0))
            if (isEffectivelyBillable(part.isBillable, part.coverageReason)) {
                partsBillable += gross
            } else {
                partsCovered += gross
            }
        }

        workBillable = round2(workBillable)
        workCovered = round2(workCovered)
        partsBillable = round2(partsBillable)
        partsCovered = round2(partsCovered)
        val grandTotal = round2(timeOnSiteTotal + transportTotal + workBillable + partsBillable)

        return CostBreakdown(
            activeHours = activeHours,
            breakHours = breakHours,
            billableHours = billableHours,
            technicianCount = techCount,
            hourlyLaborRate = hourlyRate,
            timeOnSiteTotal = timeOnSiteTotal,
            transportMode = config.transportMode,
            transportTotal = transportTotal,
            workDoneBillableTotal = workBillable,
            workDoneCoveredTotal = workCovered,
            partsBillableTotal = partsBillable,
            partsCoveredTotal = partsCovered,
            grandTotal = grandTotal,
        )
    }

    fun computeWorkItemLineTotal(item: WorkDoneItem): Double {
        if (!isEffectivelyBillable(item.isBillable, item.coverageReason)) return 0.0
        return round2(item.qty.coerceAtLeast(0.0) * item.unitRate.coerceAtLeast(0.0))
    }

    fun computePartLineTotal(part: PartUsedItem): Double {
        if (!isEffectivelyBillable(part.isBillable, part.coverageReason)) return 0.0
        return round2(part.qty.coerceAtLeast(0.0) * part.unitRate.coerceAtLeast(0.0))
    }

    private fun isEffectivelyBillable(isBillable: Boolean, reason: CoverageReason): Boolean =
        isBillable && reason == CoverageReason.BILLABLE

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0

    private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
}
