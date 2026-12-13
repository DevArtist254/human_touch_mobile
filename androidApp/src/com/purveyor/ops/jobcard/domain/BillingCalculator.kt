package com.purveyor.ops.jobcard.domain

import kotlin.math.round

data class ConsumablePriceValidation(
    val isValid: Boolean,
    val erpUnitPrice: Double,
    val dashboardUnitPrice: Double,
    val upwardAdjustmentAmount: Double,
    val errorMessage: String? = null,
)

data class TransportRangeValidation(
    val isValid: Boolean,
    val billedAmount: Double,
    val minAmount: Double?,
    val maxAmount: Double?,
    val outOfRange: Boolean,
    val overrideApplied: Boolean,
    val errorMessage: String? = null,
)

/**
 * Pure, deterministic billing engine for Purveyor Job Cards (KES).
 *
 * Computes the 4 core billable cost factors:
 * 1. Time Spent on Site: Active hours (excluding Break unless explicitly approved) * technicianCount * multiplier * hourlyRate
 * 2. Transport to Site: Enforced within [transportMinAmount, transportMaxAmount] unless Admin override
 * 3. Work Done: Respects isBillable & Warranty/AMC/Goodwill coverage exclusions
 * 4. Consumables / Parts: ERPNext base price floor (`dashboardUnitPrice >= erpUnitPrice`) + upward-only adjustment
 */
object BillingCalculator {

    private const val MS_PER_HOUR = 3_600_000.0

    fun validateConsumablePrice(
        erpUnitPrice: Double,
        dashboardUnitPrice: Double,
        itemCode: String = "",
    ): ConsumablePriceValidation {
        val erp = erpUnitPrice.coerceAtLeast(0.0)
        if (dashboardUnitPrice < erp - 1e-6) {
            return ConsumablePriceValidation(
                isValid = false,
                erpUnitPrice = round2(erp),
                dashboardUnitPrice = round2(dashboardUnitPrice),
                upwardAdjustmentAmount = 0.0,
                errorMessage = "Dashboard unit price (${round2(dashboardUnitPrice)}) for $itemCode cannot be lower than ERPNext price (${round2(erp)})",
            )
        }
        return ConsumablePriceValidation(
            isValid = true,
            erpUnitPrice = round2(erp),
            dashboardUnitPrice = round2(dashboardUnitPrice),
            upwardAdjustmentAmount = round2((dashboardUnitPrice - erp).coerceAtLeast(0.0)),
            errorMessage = null,
        )
    }

    fun validateTransportAmount(
        billedAmount: Double,
        minAmount: Double?,
        maxAmount: Double?,
        adminOverride: Boolean = false,
    ): TransportRangeValidation {
        val billed = round2(billedAmount.coerceAtLeast(0.0))
        if (minAmount == null || maxAmount == null) {
            return TransportRangeValidation(
                isValid = true,
                billedAmount = billed,
                minAmount = minAmount,
                maxAmount = maxAmount,
                outOfRange = false,
                overrideApplied = false,
            )
        }
        if (minAmount > maxAmount) {
            return TransportRangeValidation(
                isValid = false,
                billedAmount = billed,
                minAmount = minAmount,
                maxAmount = maxAmount,
                outOfRange = true,
                overrideApplied = false,
                errorMessage = "Transport min ($minAmount) cannot exceed max ($maxAmount)",
            )
        }
        val outOfRange = billed < minAmount - 1e-6 || billed > maxAmount + 1e-6
        if (outOfRange && !adminOverride) {
            return TransportRangeValidation(
                isValid = false,
                billedAmount = billed,
                minAmount = minAmount,
                maxAmount = maxAmount,
                outOfRange = true,
                overrideApplied = false,
                errorMessage = "Transport amount ($billed) is outside allowed range [$minAmount, $maxAmount]",
            )
        }
        return TransportRangeValidation(
            isValid = true,
            billedAmount = billed,
            minAmount = minAmount,
            maxAmount = maxAmount,
            outOfRange = outOfRange,
            overrideApplied = outOfRange,
        )
    }

    fun calculate(
        timerSessions: List<TimerSessionRecord>,
        workDoneItems: List<WorkDoneItem>,
        partsUsed: List<PartUsedItem>,
        config: BillingConfig,
        activeOverrideMs: Long? = null,
        breakOverrideMs: Long? = null,
        partOrderItems: List<JobPartOrderItem> = emptyList(),
        deliveryTimers: List<AdditionalPartDeliveryTimer> = emptyList(),
        workDoneOrders: List<JobWorkDoneItem> = emptyList(),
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
        val multiplier = config.technicianMultiplier.coerceAtLeast(0.1)
        val hourlyRate = config.hourlyLaborRate.coerceAtLeast(0.0)
        val timeOnSiteTotal = round2(billableHours * techCount * multiplier * hourlyRate)

        val rawTransport = config.transportBilledAmount?.coerceAtLeast(0.0)
            ?: when (config.transportMode) {
                TransportBillingMode.ZONE_FLAT -> config.zoneFlatRate.coerceAtLeast(0.0)
                TransportBillingMode.DISTANCE -> config.distanceKm.coerceAtLeast(0.0) * config.ratePerKm.coerceAtLeast(0.0)
                TransportBillingMode.ACTUAL_RECEIPT -> config.actualReceiptCost.coerceAtLeast(0.0)
            }
        val transportValidation = validateTransportAmount(
            billedAmount = rawTransport,
            minAmount = config.transportMinAmount,
            maxAmount = config.transportMaxAmount,
            adminOverride = config.transportAdminOverride,
        )
        val transportTotal = transportValidation.billedAmount

        var workBillable = 0.0
        var workCovered = 0.0
        if (workDoneOrders.isNotEmpty()) {
            val authoritative = WorkDoneEvaluator.computeAuthoritativeTotals(workDoneOrders)
            workBillable = authoritative.workDoneBillableTotal
            workCovered = authoritative.workDoneCoveredTotal
        } else {
            for (item in workDoneItems) {
                val gross = round2(item.qty.coerceAtLeast(0.0) * item.unitRate.coerceAtLeast(0.0))
                if (isEffectivelyBillable(item.isBillable, item.coverageReason)) {
                    workBillable += gross
                } else {
                    workCovered += gross
                }
            }
        }

        var partsBillable = 0.0
        var partsCovered = 0.0
        var consumablesErpBase = 0.0
        var consumablesUpwardAdj = 0.0
        for (part in partsUsed) {
            val effectivePrice = maxOf(part.dashboardUnitPrice, part.erpUnitPrice).coerceAtLeast(0.0)
            val erpPrice = part.erpUnitPrice.coerceAtLeast(0.0)
            val upwardAdj = (effectivePrice - erpPrice).coerceAtLeast(0.0)
            val qty = part.qty.coerceAtLeast(0.0)
            val gross = round2(qty * effectivePrice)
            if (isEffectivelyBillable(part.isBillable, part.coverageReason)) {
                partsBillable += gross
                consumablesErpBase += round2(qty * erpPrice)
                consumablesUpwardAdj += round2(qty * upwardAdj)
            } else {
                partsCovered += gross
            }
        }

        var additionalPartsBillable = 0.0
        var additionalPartsCovered = 0.0
        for (line in partOrderItems) {
            if (line.originType == PartOrderOriginType.ADDITIONAL_REQUESTED &&
                line.approvalStatus == PartApprovalStatus.APPROVED
            ) {
                val effectivePrice = maxOf(line.dashboardUnitPrice, line.erpUnitPrice).coerceAtLeast(0.0)
                val qty = line.qty.coerceAtLeast(0.0)
                val gross = round2(qty * effectivePrice)
                if (isEffectivelyBillable(line.isBillable, line.coverageType)) {
                    additionalPartsBillable += gross
                } else {
                    additionalPartsCovered += gross
                }
            }
        }

        val deliveryBillable = round2(
            deliveryTimers
                .filter { it.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE }
                .sumOf { it.deliveryBillableAmount.coerceAtLeast(0.0) },
        )

        workBillable = round2(workBillable)
        workCovered = round2(workCovered)
        partsBillable = round2(partsBillable)
        partsCovered = round2(partsCovered)
        additionalPartsBillable = round2(additionalPartsBillable)
        additionalPartsCovered = round2(additionalPartsCovered)
        consumablesErpBase = round2(consumablesErpBase)
        consumablesUpwardAdj = round2(consumablesUpwardAdj)
        val grandTotal = round2(
            timeOnSiteTotal + transportTotal + workBillable + partsBillable +
                additionalPartsBillable + deliveryBillable,
        )

        return CostBreakdown(
            currency = config.currency,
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
            additionalPartsBillableTotal = additionalPartsBillable,
            additionalPartsCoveredTotal = additionalPartsCovered,
            deliveryBillableAmount = deliveryBillable,
            grandTotal = grandTotal,
            technicianMultiplier = multiplier,
            transportMinAmount = config.transportMinAmount,
            transportMaxAmount = config.transportMaxAmount,
            transportOutOfRange = transportValidation.outOfRange,
            transportOverrideApplied = transportValidation.overrideApplied,
            consumablesErpBaseTotal = consumablesErpBase,
            consumablesUpwardAdjustmentTotal = consumablesUpwardAdj,
        )
    }

    fun computeWorkItemLineTotal(item: WorkDoneItem): Double {
        if (!isEffectivelyBillable(item.isBillable, item.coverageReason)) return 0.0
        return round2(item.qty.coerceAtLeast(0.0) * item.unitRate.coerceAtLeast(0.0))
    }

    fun computePartLineTotal(part: PartUsedItem): Double {
        if (!isEffectivelyBillable(part.isBillable, part.coverageReason)) return 0.0
        val effectivePrice = maxOf(part.dashboardUnitPrice, part.erpUnitPrice).coerceAtLeast(0.0)
        return round2(part.qty.coerceAtLeast(0.0) * effectivePrice)
    }

    private fun isEffectivelyBillable(isBillable: Boolean, reason: CoverageReason): Boolean =
        isBillable && reason == CoverageReason.BILLABLE

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0

    private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
}
