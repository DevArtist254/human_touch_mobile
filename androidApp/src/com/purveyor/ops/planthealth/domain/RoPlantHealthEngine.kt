package com.purveyor.ops.planthealth.domain

import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Pure Kotlin RO 1000 LPH Preventive Maintenance, Shift Reading, Data Validation,
 * and Multi-Mode Consumable RUL Calculation Engine.
 *
 * Implements the exact formulas and engineering rules from `RO_1000LPH_Preventive_Maintenance.xlsx`:
 * - Filter ΔP (bar) = Filter inlet - Filter outlet
 * - Recovery (%) = Product L/h / (Product L/h + Reject L/h) * 100
 * - Rejection (%) = (1 - Product µS/cm / Feed µS/cm) * 100
 * - Condition-based PM tasks (PM-10, PM-16, PM-17, PM-18) are NEVER overdue solely by calendar date.
 * - Membrane CIP & replacement require condition verification (Before -> After).
 */
object RoPlantHealthEngine {

    /**
     * Validates and calculates derived shift metrics (Filter ΔP, RO ΔP, Recovery %,
     * Rejection %, temperature-normalized flow decline %, and sensor/limit warnings).
     */
    fun evaluateShiftReading(
        assetId: String,
        input: ShiftReadingInput,
        config: RoPlantConfig = RoPlantConfig(assetId = assetId),
        readingId: String = "sr-${UUID.randomUUID().toString().take(12)}",
        recordedAtIsoUtc: String = "",
    ): ShiftReadingRecord {
        val warnings = mutableListOf<String>()

        val filterDeltaP = round2(input.filterInletBar - input.filterOutletBar)
        val roDeltaP = round2(input.roInletBar - input.roRejectBar)
        val totalFeedFlow = input.productLph + input.rejectLph
        val recoveryPct = if (totalFeedFlow > 0.0) {
            round1((input.productLph / totalFeedFlow) * 100.0)
        } else {
            0.0
        }
        val rejectionPct = if (input.feedConductivityUsCm > 0.0) {
            round1(((1.0 - (input.productConductivityUsCm / input.feedConductivityUsCm)) * 100.0).coerceIn(0.0, 100.0))
        } else {
            0.0
        }

        // ASTM-style temperature correction factor relative to 25°C commissioning baseline
        val tempK = (input.tempC + 273.15).coerceAtLeast(273.15)
        val refK = config.commissioningTempC + 273.15
        val tcf = exp(2640.0 * ((1.0 / refK) - (1.0 / tempK)))
        val normalizedProductLph = if (tcf > 0.0) input.productLph / tcf else input.productLph
        val normalizedDeclinePct = if (config.ratedCapacityLph > 0.0) {
            round1(max(0.0, ((config.ratedCapacityLph - normalizedProductLph) / config.ratedCapacityLph) * 100.0))
        } else {
            0.0
        }

        // Data Validation Engine checks
        if (filterDeltaP < 0.0) {
            warnings.add("Sensor fault: Filter outlet pressure (${input.filterOutletBar} bar) exceeds inlet (${input.filterInletBar} bar).")
        }
        if (roDeltaP < 0.0) {
            warnings.add("Sensor fault: RO reject pressure (${input.roRejectBar} bar) exceeds RO inlet (${input.roInletBar} bar).")
        }
        if (input.productLph <= 0.0 || input.rejectLph <= 0.0) {
            warnings.add("Flow anomaly: Product and reject flow must both be positive during operation.")
        }
        if (input.feedConductivityUsCm <= 0.0 || input.productConductivityUsCm > input.feedConductivityUsCm) {
            warnings.add("Conductivity fault: Verify feed (${input.feedConductivityUsCm}) and product (${input.productConductivityUsCm}) µS/cm meters.")
        }
        if (input.chlorineMgL != null && input.chlorineMgL > config.maxChlorineMgL) {
            warnings.add("CRITICAL: Residual chlorine detected before RO (${fmt2(input.chlorineMgL)} mg/L). Inspect activated carbon immediately.")
        }
        if (input.hardnessMgL > config.maxSoftenerHardnessMgL) {
            warnings.add("Softener hardness high (${fmt1(input.hardnessMgL)} mg/L > ${fmt1(config.maxSoftenerHardnessMgL)} mg/L limit). Check brine regeneration.")
        }
        if (input.leaksDetected) {
            warnings.add("Water leak reported on shift (${input.dateIso} ${input.shift.label}). Inspect joints and housings.")
        }
        if (filterDeltaP >= config.cartridgeWarnDeltaPBar) {
            warnings.add("High filter differential (${fmt2(filterDeltaP)} bar). Assess cartridge replacement (PM-16).")
        } else if (filterDeltaP >= config.mediaBackwashDeltaPBar) {
            warnings.add("Media filter differential (${fmt2(filterDeltaP)} bar) reached backwash threshold (PM-10).")
        }
        if (normalizedDeclinePct >= config.cipFlowDeclineTriggerPct) {
            warnings.add("Normalized flow declined ${fmt1(normalizedDeclinePct)}% (>= ${fmt1(config.cipFlowDeclineTriggerPct)}%). Assess membrane CIP (PM-17).")
        }
        if (rejectionPct in 0.1..config.membraneMinRejectionPct) {
            warnings.add("Salt rejection dropped to ${fmt1(rejectionPct)}% (< ${fmt1(config.membraneMinRejectionPct)}%). Verify probe & membrane integrity (PM-18).")
        }
        if (input.chemicalPct <= config.antiscalantReorderPct) {
            warnings.add("Chemical tank level low (${fmt0(input.chemicalPct)}%). Schedule antiscalant refill/reorder.")
        }

        return ShiftReadingRecord(
            readingId = readingId,
            assetId = assetId,
            dateIso = input.dateIso,
            shift = input.shift,
            filterInletBar = round2(input.filterInletBar),
            filterOutletBar = round2(input.filterOutletBar),
            roInletBar = round2(input.roInletBar),
            roRejectBar = round2(input.roRejectBar),
            productLph = round1(input.productLph),
            rejectLph = round1(input.rejectLph),
            feedConductivityUsCm = round1(input.feedConductivityUsCm),
            productConductivityUsCm = round1(input.productConductivityUsCm),
            tempC = round1(input.tempC),
            chemicalPct = round1(input.chemicalPct.coerceIn(0.0, 100.0)),
            hardnessMgL = round1(max(0.0, input.hardnessMgL)),
            chlorineMgL = input.chlorineMgL?.let { round3(max(0.0, it)) },
            leaksDetected = input.leaksDetected,
            operatorName = input.operatorName.ifBlank { "Operator" },
            filterDeltaPBar = filterDeltaP,
            roDeltaPBar = roDeltaP,
            recoveryPct = recoveryPct,
            rejectionPct = rejectionPct,
            normalizedFlowDeclinePct = normalizedDeclinePct,
            validationWarnings = warnings,
            recordedAtIsoUtc = recordedAtIsoUtc,
        )
    }

    /**
     * Updates the persisted [PlantConsumableStockState] when a live shift reading is saved.
     */
    fun applyShiftReadingToStockState(
        current: PlantConsumableStockState,
        reading: ShiftReadingRecord,
        explicitCartridgeDeltaPBar: Double? = null,
        explicitSaltKg: Double? = null,
        explicitUvHours: Double? = null,
        recentHistory: List<ShiftReadingRecord> = emptyList(),
        config: RoPlantConfig = RoPlantConfig(assetId = current.assetId),
    ): PlantConsumableStockState {
        val updatedAntiscalantL = round1((reading.chemicalPct / 100.0) * current.antiscalantTankCapacityLiters)
        val estimatedDailyChemL = estimateDailyChemicalUsageLiters(
            history = (recentHistory + reading),
            tankCapacityLiters = current.antiscalantTankCapacityLiters,
            fallbackDailyLiters = current.antiscalantDailyUsageLiters,
        )
        val updatedCartridgeDp = explicitCartridgeDeltaPBar?.let { round2(max(0.0, it)) }
            ?: if (reading.filterDeltaPBar > 0.0) reading.filterDeltaPBar else current.cartridgeDeltaPBar

        val updatedMediaDp = if (reading.filterDeltaPBar > 0.0 && explicitCartridgeDeltaPBar != null) {
            reading.filterDeltaPBar
        } else {
            current.multimediaDeltaPBar
        }

        return current.copy(
            latestProductLph = reading.productLph,
            cartridgeDeltaPBar = updatedCartridgeDp,
            multimediaDeltaPBar = updatedMediaDp,
            membraneRejectionPct = reading.rejectionPct,
            normalizedFlowDeclinePct = reading.normalizedFlowDeclinePct,
            chlorineMgL = reading.chlorineMgL,
            hardnessMgL = reading.hardnessMgL,
            antiscalantLiters = updatedAntiscalantL,
            antiscalantDailyUsageLiters = estimatedDailyChemL,
            regenerationSaltKg = explicitSaltKg?.let { round1(max(0.0, it)) } ?: current.regenerationSaltKg,
            uvLampHoursUsed = explicitUvHours?.let { round1(max(0.0, it)) }
                ?: round1(current.uvLampHoursUsed + (config.uvDailyRuntimeHours / 2.0)),
            isSimulatedBaseline = false,
            updatedAtIsoUtc = reading.recordedAtIsoUtc,
        )
    }

    /**
     * Estimates daily antiscalant consumption (L/day) from historical shift chemical % slope
     * (Historical Learning / Trend Forecasting layer).
     */
    fun estimateDailyChemicalUsageLiters(
        history: List<ShiftReadingRecord>,
        tankCapacityLiters: Double,
        fallbackDailyLiters: Double,
    ): Double {
        if (history.size < 2 || tankCapacityLiters <= 0.0) return fallbackDailyLiters
        val ordered = history.sortedWith(compareBy<ShiftReadingRecord>({ it.dateIso }, { it.shift.ordinal }))
        var totalDropPct = 0.0
        var totalShiftSteps = 0
        for (i in 1 until ordered.size) {
            val prev = ordered[i - 1]
            val curr = ordered[i]
            val drop = prev.chemicalPct - curr.chemicalPct
            // Ignore refills (where chemicalPct increases)
            if (drop > 0.0 && drop <= 25.0) {
                totalDropPct += drop
                totalShiftSteps += 1
            }
        }
        if (totalShiftSteps == 0 || totalDropPct <= 0.0) return fallbackDailyLiters
        val pctPerDay = (totalDropPct / totalShiftSteps.toDouble()) * 2.0 // 2 shifts/day (AM+PM)
        val litersPerDay = (pctPerDay / 100.0) * tankCapacityLiters
        return round2(litersPerDay.coerceIn(0.25, tankCapacityLiters * 0.5))
    }

    /**
     * Evaluates a single PM task (`PM-01`..`PM-18`) against `reviewDateIso` and live telemetry.
     * Enforces: Condition-based work is NEVER overdue solely by calendar date.
     */
    fun evaluatePmTask(
        task: PmTaskRecord,
        reviewDateIso: String,
        stock: PlantConsumableStockState,
        serviceHistory: List<MajorServiceRecord>,
        config: RoPlantConfig = RoPlantConfig(assetId = task.assetId),
    ): PmTaskRecord {
        if (task.frequency == PmFrequency.EVERY_SHIFT) {
            return task.copy(
                nextDueDateIso = null,
                conditionReviewRequired = false,
                status = PmTaskStatus.EACH_SHIFT,
            )
        }

        if (task.frequency == PmFrequency.CONDITION_BASED) {
            val pendingForTask = serviceHistory.any {
                it.status == MajorServiceStatus.ASSESSMENT_PENDING &&
                    it.serviceType.relatedPmCode == task.code
            }
            val triggered = when (task.code) {
                "PM-10" -> stock.multimediaDeltaPBar >= config.mediaBackwashDeltaPBar || pendingForTask
                "PM-16" -> stock.cartridgeDeltaPBar >= config.cartridgeWarnDeltaPBar || pendingForTask
                "PM-17" -> stock.normalizedFlowDeclinePct >= config.cipFlowDeclineTriggerPct || pendingForTask
                "PM-18" -> (stock.membraneRejectionPct > 0.0 && stock.membraneRejectionPct < config.membraneMinRejectionPct) || pendingForTask
                else -> task.conditionReviewRequired || pendingForTask
            }
            return task.copy(
                nextDueDateIso = null,
                conditionReviewRequired = triggered,
                status = if (triggered) PmTaskStatus.REVIEW_REQUIRED else PmTaskStatus.MONITOR,
            )
        }

        val interval = task.intervalDays ?: when (task.frequency) {
            PmFrequency.DAILY, PmFrequency.DAILY_AS_REQUIRED -> 1
            PmFrequency.WEEKLY -> 7
            PmFrequency.MONTHLY -> 30
            PmFrequency.EVERY_SHIFT, PmFrequency.CONDITION_BASED -> 1
        }
        val nextDue = task.lastCompletedDateIso?.let { RoCalendarDate.addDays(it, interval) }
        val isOverdue = if (nextDue != null) {
            (RoCalendarDate.daysBetween(nextDue, reviewDateIso) ?: 0) > 0
        } else {
            true
        }
        return task.copy(
            intervalDays = interval,
            nextDueDateIso = nextDue,
            conditionReviewRequired = false,
            status = if (isOverdue) PmTaskStatus.OVERDUE else PmTaskStatus.SCHEDULED,
        )
    }

    /**
     * Computes all 8 consumable health cards and aggregates the Plant Health Dashboard KPIs.
     */
    fun buildDashboardSnapshot(
        assetId: String,
        reviewDateIso: String,
        stock: PlantConsumableStockState,
        pmTasks: List<PmTaskRecord>,
        shiftReadings: List<ShiftReadingRecord>,
        serviceHistory: List<MajorServiceRecord>,
        isOnline: Boolean = true,
        config: RoPlantConfig = RoPlantConfig(
            assetId = assetId,
            siteName = stock.siteName,
            ratedCapacityLph = stock.ratedCapacityLph,
            antiscalantTankCapacityLiters = stock.antiscalantTankCapacityLiters,
            antiscalantDailyUsageLiters = stock.antiscalantDailyUsageLiters,
            saltCapacityKg = stock.regenerationSaltCapacityKg,
            saltDailyUsageKg = stock.regenerationSaltDailyUsageKg,
            uvLampRatedHours = stock.uvLampRatedHours,
        ),
    ): PlantHealthDashboardSnapshot {
        val consumables = computeConsumableCards(stock, config)
        val evaluatedPm = pmTasks.map {
            evaluatePmTask(
                task = it,
                reviewDateIso = reviewDateIso,
                stock = stock,
                serviceHistory = serviceHistory,
                config = config,
            )
        }

        val urgentItems = consumables.filter { it.isUrgent }
        val reorderItems = consumables.filter { it.requiresReorder }
        val ratedLph = max(config.ratedCapacityLph, 1.0)
        val prodPct = round1((stock.latestProductLph / ratedLph) * 100.0)

        val urgentSummary = when {
            urgentItems.isEmpty() -> "All systems nominal"
            urgentItems.size <= 2 -> urgentItems.joinToString(" and ") { it.category.shortName }
            else -> "${urgentItems.take(2).joinToString(", ") { it.category.shortName }} +${urgentItems.size - 2}"
        }
        val reorderSummary = when {
            reorderItems.isEmpty() -> "Stock levels healthy"
            reorderItems.size <= 2 -> reorderItems.joinToString(" and ") { it.category.shortName }
            else -> "${reorderItems.take(2).joinToString(", ") { it.category.shortName }} +${reorderItems.size - 2}"
        }

        val latestWarnings = shiftReadings.firstOrNull()?.validationWarnings.orEmpty()

        return PlantHealthDashboardSnapshot(
            assetId = assetId,
            plantSubtitle = "$assetId · ${config.ratedCapacityLph.roundToInt()} LPH · ${stock.siteName.ifBlank { "Site" }}",
            reviewDateIso = reviewDateIso,
            isOnline = isOnline,
            isSimulatedBaseline = stock.isSimulatedBaseline,
            currentProductionLph = round1(stock.latestProductLph),
            ratedCapacityLph = ratedLph,
            productionPctOfRated = prodPct,
            consumablesTrackedCount = consumables.size,
            urgentAttentionCount = urgentItems.size,
            urgentAttentionSummary = urgentSummary,
            reorderRequiredCount = reorderItems.size,
            reorderRequiredSummary = reorderSummary,
            overduePmCount = evaluatedPm.count { it.status == PmTaskStatus.OVERDUE },
            reviewRequiredPmCount = evaluatedPm.count { it.status == PmTaskStatus.REVIEW_REQUIRED },
            consumables = consumables,
            pmTasks = evaluatedPm,
            shiftReadings = shiftReadings,
            serviceHistory = serviceHistory,
            validationWarnings = latestWarnings,
        )
    }

    fun computeConsumableCards(
        stock: PlantConsumableStockState,
        config: RoPlantConfig,
    ): List<ConsumableHealthCardState> {
        // 1. Cartridge filters — Differential pressure
        val dpRange = max(config.cartridgeReplaceDeltaPBar - config.cartridgeCleanDeltaPBar, 0.1)
        val cartridgeHealth = (((config.cartridgeReplaceDeltaPBar - stock.cartridgeDeltaPBar) / dpRange) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        val cartridgeDays = max(0, ((config.cartridgeReplaceDeltaPBar - stock.cartridgeDeltaPBar) / 0.0375).roundToInt())
        val cartridgeStatus = when {
            stock.cartridgeDeltaPBar >= config.cartridgeWarnDeltaPBar || cartridgeHealth <= 20 -> ConsumableHealthStatus.REPLACE_SOON
            cartridgeHealth <= 45 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val cartridgeCard = ConsumableHealthCardState(
            category = RoConsumableCategory.CARTRIDGE_FILTERS,
            title = RoConsumableCategory.CARTRIDGE_FILTERS.displayTitle,
            metricSubtitle = RoConsumableCategory.CARTRIDGE_FILTERS.metricSubtitle,
            status = cartridgeStatus,
            healthPercent = cartridgeHealth,
            remainingDays = cartridgeDays,
            remainingLabel = "~$cartridgeDays days remaining",
            currentReadingLabel = "Current reading: ${fmt2(stock.cartridgeDeltaPBar)} bar",
            recommendedAction = if (cartridgeStatus == ConsumableHealthStatus.REPLACE_SOON) {
                "Replace 5µm cartridge filters before ΔP reaches ${fmt2(config.cartridgeReplaceDeltaPBar)} bar (PM-16)."
            } else {
                "Monitor cartridge differential pressure daily (PM-09)."
            },
            isUrgent = cartridgeStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        // 2. RO membranes — Normalized performance (condition-based)
        val rejectionScore = ((stock.membraneRejectionPct - 85.0) / 15.0 * 100.0).coerceIn(0.0, 100.0)
        val flowScore = (100.0 - stock.normalizedFlowDeclinePct * 4.0).coerceIn(0.0, 100.0)
        val membraneHealth = ((rejectionScore * 0.55) + (flowScore * 0.45)).roundToInt().coerceIn(0, 100)
        val membraneStatus = when {
            stock.membraneRejectionPct < config.membraneMinRejectionPct -> ConsumableHealthStatus.REPLACE_SOON
            stock.normalizedFlowDeclinePct >= config.cipFlowDeclineTriggerPct || membraneHealth < 55 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val membraneCard = ConsumableHealthCardState(
            category = RoConsumableCategory.RO_MEMBRANES,
            title = RoConsumableCategory.RO_MEMBRANES.displayTitle,
            metricSubtitle = RoConsumableCategory.RO_MEMBRANES.metricSubtitle,
            status = membraneStatus,
            healthPercent = membraneHealth,
            remainingDays = null,
            remainingLabel = "Condition based",
            currentReadingLabel = "Current reading: ${fmt0(stock.membraneRejectionPct)}% rejection",
            recommendedAction = when (membraneStatus) {
                ConsumableHealthStatus.REPLACE_SOON -> "Verify irreversible rejection loss before membrane replacement (PM-18)."
                ConsumableHealthStatus.MONITOR -> "Normalized flow declined ${fmt1(stock.normalizedFlowDeclinePct)}%. Assess membrane CIP (PM-17)."
                else -> "Compare weekly normalized flow against commissioning baseline (PM-15)."
            },
            isUrgent = membraneStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        // 3. Activated carbon — Capacity & chlorine
        val chlorineDetected = stock.chlorineMgL != null && stock.chlorineMgL > config.maxChlorineMgL
        val carbonHealth = if (chlorineDetected) {
            10
        } else {
            ((stock.carbonRemainingDays.toDouble() / max(config.carbonRatedDays, 1).toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }
        val carbonStatus = when {
            chlorineDetected || stock.carbonRemainingDays <= 7 -> ConsumableHealthStatus.REPLACE_SOON
            carbonHealth <= 40 || stock.carbonRemainingDays <= 30 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val chlorineText = if (stock.chlorineMgL == null || stock.chlorineMgL <= 0.001) {
            "Chlorine not detected"
        } else {
            "${fmt2(stock.chlorineMgL)} mg/L chlorine"
        }
        val carbonCard = ConsumableHealthCardState(
            category = RoConsumableCategory.ACTIVATED_CARBON,
            title = RoConsumableCategory.ACTIVATED_CARBON.displayTitle,
            metricSubtitle = RoConsumableCategory.ACTIVATED_CARBON.metricSubtitle,
            status = carbonStatus,
            healthPercent = carbonHealth,
            remainingDays = if (chlorineDetected) 0 else stock.carbonRemainingDays,
            remainingLabel = if (chlorineDetected) "Chlorine breakthrough" else "~${stock.carbonRemainingDays} days remaining",
            currentReadingLabel = "Current reading: $chlorineText",
            recommendedAction = if (chlorineDetected) {
                "Stop feed to RO membrane and replace/backwash activated carbon media immediately (PM-08)."
            } else {
                "Continue daily residual chlorine check before RO inlet (PM-08)."
            },
            isUrgent = carbonStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        // 4. Softener resin — Exchange capacity
        val hardnessExceeded = stock.hardnessMgL > config.maxSoftenerHardnessMgL
        val resinHealth = if (hardnessExceeded) {
            30
        } else {
            ((stock.resinRemainingDays.toDouble() / max(config.resinRatedDays, 1).toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }
        val resinStatus = when {
            hardnessExceeded -> ConsumableHealthStatus.MONITOR
            resinHealth <= 20 -> ConsumableHealthStatus.REPLACE_SOON
            resinHealth <= 40 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val resinCard = ConsumableHealthCardState(
            category = RoConsumableCategory.SOFTENER_RESIN,
            title = RoConsumableCategory.SOFTENER_RESIN.displayTitle,
            metricSubtitle = RoConsumableCategory.SOFTENER_RESIN.metricSubtitle,
            status = resinStatus,
            healthPercent = resinHealth,
            remainingDays = stock.resinRemainingDays,
            remainingLabel = "~${stock.resinRemainingDays} days remaining",
            currentReadingLabel = "Current reading: ${fmt0Or1(stock.hardnessMgL)} mg/L hardness",
            recommendedAction = if (hardnessExceeded) {
                "Softener outlet hardness exceeded ${fmt1(config.maxSoftenerHardnessMgL)} mg/L. Regenerate resin & inspect brine tank (PM-07)."
            } else {
                "Test softener outlet hardness daily as CaCO₃ (PM-07)."
            },
            isUrgent = resinStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        // 5. Antiscalant — Chemical consumption
        val antiCap = max(stock.antiscalantTankCapacityLiters, 1.0)
        val antiPct = ((stock.antiscalantLiters / antiCap) * 100.0).roundToInt().coerceIn(0, 100)
        val antiDaily = max(stock.antiscalantDailyUsageLiters, 0.1)
        val antiDays = max(0, (stock.antiscalantLiters / antiDaily).roundToInt())
        val antiReorder = antiPct <= config.antiscalantReorderPct.roundToInt() || antiDays <= 7
        val antiUrgent = antiPct <= 12 || antiDays <= 3
        val antiStatus = when {
            antiReorder -> ConsumableHealthStatus.REORDER
            antiPct <= 40 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val antiscalantCard = ConsumableHealthCardState(
            category = RoConsumableCategory.ANTISCALANT,
            title = RoConsumableCategory.ANTISCALANT.displayTitle,
            metricSubtitle = RoConsumableCategory.ANTISCALANT.metricSubtitle,
            status = antiStatus,
            healthPercent = antiPct,
            remainingDays = antiDays,
            remainingLabel = "~$antiDays days remaining",
            currentReadingLabel = "Current reading: ${fmt0Or1(stock.antiscalantLiters)} litres",
            recommendedAction = if (antiReorder) {
                "Reorder approved RO antiscalant and refill dosing tank before depletion (PM-05)."
            } else {
                "Check chemical tank level daily and verify dosing pump weekly (PM-05 / PM-11)."
            },
            isUrgent = antiUrgent,
            requiresReorder = antiReorder,
        )

        // 6. Regeneration salt — Salt consumption
        val saltCap = max(stock.regenerationSaltCapacityKg, 1.0)
        val saltPct = ((stock.regenerationSaltKg / saltCap) * 100.0).roundToInt().coerceIn(0, 100)
        val saltDaily = max(stock.regenerationSaltDailyUsageKg, 0.1)
        val saltDays = max(0, (stock.regenerationSaltKg / saltDaily).roundToInt())
        val saltReorder = saltPct <= config.saltReorderPct.roundToInt() || saltDays <= 7
        val saltUrgent = saltPct <= 15 || saltDays <= 4
        val saltStatus = when {
            saltReorder -> ConsumableHealthStatus.REORDER
            saltPct <= 35 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val saltCard = ConsumableHealthCardState(
            category = RoConsumableCategory.REGENERATION_SALT,
            title = RoConsumableCategory.REGENERATION_SALT.displayTitle,
            metricSubtitle = RoConsumableCategory.REGENERATION_SALT.metricSubtitle,
            status = saltStatus,
            healthPercent = saltPct,
            remainingDays = saltDays,
            remainingLabel = "~$saltDays days remaining",
            currentReadingLabel = "Current reading: ${fmt0Or1(stock.regenerationSaltKg)} kg",
            recommendedAction = if (saltReorder) {
                "Reorder regeneration salt bags immediately and check brine tank for salt bridging (PM-06)."
            } else {
                "Inspect salt level and bridging daily (PM-06)."
            },
            isUrgent = saltUrgent,
            requiresReorder = saltReorder,
        )

        // 7. UV lamp — Operating hours
        val uvRated = max(stock.uvLampRatedHours, 1.0)
        val uvRemainingHrs = max(0.0, uvRated - stock.uvLampHoursUsed)
        val uvHealth = ((uvRemainingHrs / uvRated) * 100.0).roundToInt().coerceIn(0, 100)
        val uvDays = max(0, ceil(uvRemainingHrs / max(config.uvDailyRuntimeHours * 1.77, 1.0)).toInt())
        val uvStatus = when {
            uvHealth <= 15 || uvRemainingHrs <= 500.0 -> ConsumableHealthStatus.REPLACE_SOON
            uvHealth <= 30 -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val uvCard = ConsumableHealthCardState(
            category = RoConsumableCategory.UV_LAMP,
            title = RoConsumableCategory.UV_LAMP.displayTitle,
            metricSubtitle = RoConsumableCategory.UV_LAMP.metricSubtitle,
            status = uvStatus,
            healthPercent = uvHealth,
            remainingDays = uvDays,
            remainingLabel = "~$uvDays days remaining",
            currentReadingLabel = "Current reading: ${formatCommaNumber(stock.uvLampHoursUsed.roundToInt())} hours used",
            recommendedAction = if (uvStatus == ConsumableHealthStatus.REPLACE_SOON) {
                "Schedule UV lamp replacement before exceeding ${formatCommaNumber(uvRated.roundToInt())} rated hours."
            } else {
                "Track cumulative UV operating hours and clean quartz sleeve during monthly PM."
            },
            isUrgent = uvStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        // 8. Multimedia filter — Media condition (condition-based)
        val mediaRange = max(config.mediaMaxDeltaPBar - config.mediaCleanDeltaPBar, 0.1)
        val mediaHealth = (((config.mediaMaxDeltaPBar - stock.multimediaDeltaPBar) / mediaRange) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        val mediaStatus = when {
            stock.multimediaDeltaPBar >= config.mediaMaxDeltaPBar * 0.9 -> ConsumableHealthStatus.REPLACE_SOON
            stock.multimediaDeltaPBar >= config.mediaBackwashDeltaPBar -> ConsumableHealthStatus.MONITOR
            else -> ConsumableHealthStatus.HEALTHY
        }
        val multimediaCard = ConsumableHealthCardState(
            category = RoConsumableCategory.MULTIMEDIA_FILTER,
            title = RoConsumableCategory.MULTIMEDIA_FILTER.displayTitle,
            metricSubtitle = RoConsumableCategory.MULTIMEDIA_FILTER.metricSubtitle,
            status = mediaStatus,
            healthPercent = mediaHealth,
            remainingDays = null,
            remainingLabel = "Condition based",
            currentReadingLabel = "Current reading: ${fmt2(stock.multimediaDeltaPBar)} bar ΔP",
            recommendedAction = if (stock.multimediaDeltaPBar >= config.mediaBackwashDeltaPBar) {
                "Differential reached ${fmt2(stock.multimediaDeltaPBar)} bar. Perform media filter backwash (PM-10)."
            } else {
                "Media filter healthy. Trigger backwash when ΔP reaches ${fmt2(config.mediaBackwashDeltaPBar)} bar (PM-10)."
            },
            isUrgent = mediaStatus == ConsumableHealthStatus.REPLACE_SOON,
            requiresReorder = false,
        )

        return listOf(
            cartridgeCard,
            membraneCard,
            carbonCard,
            resinCard,
            antiscalantCard,
            saltCard,
            uvCard,
            multimediaCard,
        )
    }

    /**
     * Applies a completed major service event (e.g., Cartridge replacement, Membrane CIP,
     * RO membrane replacement, Media backwash, UV lamp replacement, Chemical refill)
     * directly to the asset's consumable stock state.
     */
    fun applyCompletedServiceToStock(
        stock: PlantConsumableStockState,
        serviceType: MajorServiceType,
        afterMetricNumber: Double?,
        updatedAtIsoUtc: String,
    ): PlantConsumableStockState = when (serviceType) {
        MajorServiceType.CARTRIDGE_REPLACEMENT -> stock.copy(
            cartridgeDeltaPBar = afterMetricNumber?.coerceAtLeast(0.05) ?: 0.20,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.MEMBRANE_CIP -> stock.copy(
            normalizedFlowDeclinePct = afterMetricNumber?.coerceIn(0.0, 50.0) ?: 2.0,
            latestProductLph = round1(stock.ratedCapacityLph * (1.0 - ((afterMetricNumber ?: 2.0) / 100.0))),
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.RO_MEMBRANE_REPLACEMENT -> stock.copy(
            membraneRejectionPct = afterMetricNumber?.coerceIn(50.0, 99.9) ?: 98.5,
            normalizedFlowDeclinePct = 0.0,
            latestProductLph = stock.ratedCapacityLph,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.MEDIA_BACKWASH -> stock.copy(
            multimediaDeltaPBar = afterMetricNumber?.coerceAtLeast(0.05) ?: 0.18,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.CARBON_REPLACEMENT -> stock.copy(
            carbonRemainingDays = afterMetricNumber?.roundToInt()?.coerceAtLeast(1) ?: 180,
            chlorineMgL = null,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.SOFTENER_REGEN -> stock.copy(
            hardnessMgL = afterMetricNumber?.coerceAtLeast(0.0) ?: 1.0,
            resinRemainingDays = 180,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.UV_LAMP_REPLACEMENT -> stock.copy(
            uvLampHoursUsed = afterMetricNumber?.coerceAtLeast(0.0) ?: 0.0,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        MajorServiceType.CHEMICAL_REFILL -> stock.copy(
            antiscalantLiters = afterMetricNumber?.coerceAtLeast(0.0) ?: stock.antiscalantTankCapacityLiters,
            isSimulatedBaseline = false,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
    }

    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
    private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt0Or1(v: Double): String =
        if (abs(v - round(v)) < 0.05) fmt0(v) else fmt1(v)

    private fun formatCommaNumber(n: Int): String = String.format(Locale.US, "%,d", n)
}

/**
 * Baseline seed matching the 1000 LPH RO Preventive Maintenance workbook (`PM-01`..`PM-18`,
 * 14 AM/PM shift logs, 5 major service history entries, and 8 tracked consumable baselines).
 */
object RoPlantDemoSeed {

    fun defaultStockState(assetId: String, siteName: String = "Demo plant"): PlantConsumableStockState =
        PlantConsumableStockState(
            assetId = assetId,
            siteName = siteName,
            ratedCapacityLph = 1000.0,
            latestProductLph = 985.0,
            cartridgeDeltaPBar = 0.85,
            multimediaDeltaPBar = 0.25,
            membraneRejectionPct = 98.0,
            normalizedFlowDeclinePct = 4.0,
            carbonRemainingDays = 21,
            chlorineMgL = null,
            resinRemainingDays = 150,
            hardnessMgL = 2.0,
            antiscalantLiters = 12.0,
            antiscalantTankCapacityLiters = 50.0,
            antiscalantDailyUsageLiters = 2.0,
            regenerationSaltKg = 15.0,
            regenerationSaltCapacityKg = 125.0,
            regenerationSaltDailyUsageKg = 5.0,
            uvLampHoursUsed = 3240.0,
            uvLampRatedHours = 9000.0,
            isSimulatedBaseline = true,
            updatedAtIsoUtc = "2026-12-22T18:00:00.000Z",
        )

    fun defaultPmTasks(assetId: String, reviewDateIso: String = "2026-12-22"): List<PmTaskRecord> {
        val d0 = reviewDateIso
        val dMinus3 = RoCalendarDate.addDays(d0, -3) ?: d0
        val dMinus4 = RoCalendarDate.addDays(d0, -4) ?: d0
        val dMinus5 = RoCalendarDate.addDays(d0, -5) ?: d0
        val dMinus8 = RoCalendarDate.addDays(d0, -8) ?: d0
        val dMinus20 = RoCalendarDate.addDays(d0, -20) ?: d0
        val dMinus25 = RoCalendarDate.addDays(d0, -25) ?: d0
        val dMinus32 = RoCalendarDate.addDays(d0, -32) ?: d0
        val dMinus90 = RoCalendarDate.addDays(d0, -90) ?: d0
        val dMinus365 = RoCalendarDate.addDays(d0, -365) ?: d0

        fun task(
            code: String,
            activity: String,
            freq: PmFrequency,
            interval: Int?,
            role: PmResponsibleRole,
            lastCompleted: String?,
            obs: String,
            basis: String,
            condReview: Boolean = false,
        ) = PmTaskRecord(
            taskKey = "$assetId:$code",
            assetId = assetId,
            code = code,
            activity = activity,
            frequency = freq,
            intervalDays = interval,
            responsible = role,
            lastCompletedDateIso = lastCompleted,
            nextDueDateIso = if (interval != null && lastCompleted != null) RoCalendarDate.addDays(lastCompleted, interval) else null,
            observation = obs,
            actionBasis = basis,
            conditionReviewRequired = condReview,
            status = PmTaskStatus.SCHEDULED,
        )

        return listOf(
            task("PM-01", "Record pressure readings", PmFrequency.EVERY_SHIFT, null, PmResponsibleRole.OPERATOR, d0, "Feed 2.5 bar; RO 10.2 bar", "Compare with commissioning limits"),
            task("PM-02", "Record product and reject flow", PmFrequency.EVERY_SHIFT, null, PmResponsibleRole.OPERATOR, d0, "1000 / 750 L/h", "Verify design flow and recovery"),
            task("PM-03", "Check TDS and conductivity", PmFrequency.EVERY_SHIFT, null, PmResponsibleRole.OPERATOR, d0, "Feed 650; product 13 µS/cm", "Verify product quality limits"),
            task("PM-04", "Inspect water leaks", PmFrequency.DAILY, 1, PmResponsibleRole.OPERATOR, d0, "No visible leaks", "Inspect joints and housings"),
            task("PM-05", "Check chemical tank levels", PmFrequency.DAILY, 1, PmResponsibleRole.OPERATOR, d0, "65% full", "Refill approved chemical as needed"),
            task("PM-06", "Check regeneration salt", PmFrequency.DAILY, 1, PmResponsibleRole.OPERATOR, d0, "20 kg available", "Check salt bridging"),
            task("PM-07", "Test softener outlet hardness", PmFrequency.DAILY, 1, PmResponsibleRole.OPERATOR, d0, "2 mg/L as CaCO3", "Compare with design limit"),
            task("PM-08", "Check residual chlorine before RO", PmFrequency.DAILY_AS_REQUIRED, 1, PmResponsibleRole.OPERATOR, d0, "Not detected", "Use approved test and detection limit"),
            task("PM-09", "Check cartridge filter pressure drop", PmFrequency.DAILY, 1, PmResponsibleRole.OPERATOR, d0, "0.3 bar", "Compare with filter limit"),
            task("PM-10", "Backwash media filters", PmFrequency.CONDITION_BASED, null, PmResponsibleRole.OPERATOR, dMinus3, "0.4 bar differential", "Follow media filter design", condReview = true),
            task("PM-11", "Inspect chemical dosing pump", PmFrequency.WEEKLY, 7, PmResponsibleRole.TECHNICIAN, dMinus8, "Primed; no leaks", "Verify dosing rate"),
            task("PM-12", "Inspect electrical panel externally", PmFrequency.WEEKLY, 7, PmResponsibleRole.TECHNICIAN, dMinus4, "No visible damage", "Qualified staff for internal work"),
            task("PM-13", "Verify instrument accuracy", PmFrequency.MONTHLY, 30, PmResponsibleRole.TECHNICIAN, dMinus25, "Conductivity check passed", "Use calibration procedure"),
            task("PM-14", "Inspect pump condition", PmFrequency.MONTHLY, 30, PmResponsibleRole.TECHNICIAN, dMinus32, "No abnormal vibration", "Check noise and load"),
            task("PM-15", "Review normalized membrane performance", PmFrequency.WEEKLY, 7, PmResponsibleRole.TECHNICIAN, dMinus5, "Flow decline 4%", "Compare normalized baseline"),
            task("PM-16", "Replace cartridge filters", PmFrequency.CONDITION_BASED, null, PmResponsibleRole.TECHNICIAN, dMinus20, "0.8 bar differential", "Replace at approved differential limit", condReview = true),
            task("PM-17", "Perform membrane CIP", PmFrequency.CONDITION_BASED, null, PmResponsibleRole.TECHNICIAN, dMinus90, "Normalized flow decline 11%", "Assess CIP per membrane manual", condReview = true),
            task("PM-18", "Replace RO membranes", PmFrequency.CONDITION_BASED, null, PmResponsibleRole.TECHNICIAN, dMinus365, "Rejection 98%; no replacement", "Replace if verified irreversible failure", condReview = false),
        )
    }

    fun defaultShiftReadings(assetId: String, anchorDateIso: String = "2026-12-22"): List<ShiftReadingRecord> {
        val config = RoPlantConfig(assetId = assetId)
        val entries = mutableListOf<ShiftReadingRecord>()
        var step = 0
        for (dayOffset in -6..0) {
            val date = RoCalendarDate.addDays(anchorDateIso, dayOffset) ?: anchorDateIso
            for (shift in listOf(ShiftCode.AM, ShiftCode.PM)) {
                val productLph = 1000.0 - (step * 3.0)
                val feedCond = 650.0 + step.toDouble()
                val prodCond = 13.0 + (step * 0.1)
                val chemPct = 65.0 - step.toDouble()
                val op = if (shift == ShiftCode.AM) "Operator A" else "Operator B"
                entries.add(
                    RoPlantHealthEngine.evaluateShiftReading(
                        assetId = assetId,
                        input = ShiftReadingInput(
                            dateIso = date,
                            shift = shift,
                            filterInletBar = 2.5,
                            filterOutletBar = 2.2,
                            roInletBar = 10.2,
                            roRejectBar = 9.7,
                            productLph = productLph,
                            rejectLph = 750.0,
                            feedConductivityUsCm = feedCond,
                            productConductivityUsCm = prodCond,
                            tempC = 25.0,
                            chemicalPct = chemPct,
                            hardnessMgL = 2.0,
                            chlorineMgL = null,
                            leaksDetected = false,
                            operatorName = op,
                        ),
                        config = config,
                        readingId = "seed-$assetId-$date-${shift.label}",
                        recordedAtIsoUtc = "${date}T${if (shift == ShiftCode.AM) "08:00:00.000Z" else "18:00:00.000Z"}",
                    ),
                )
                step += 1
            }
        }
        return entries.sortedWith(
            compareByDescending<ShiftReadingRecord> { it.dateIso }
                .thenByDescending { it.shift.ordinal },
        )
    }

    fun defaultServiceHistory(assetId: String, reviewDateIso: String = "2026-12-22"): List<MajorServiceRecord> {
        val d0 = reviewDateIso
        val dMinus20 = RoCalendarDate.addDays(d0, -20) ?: d0
        val dMinus90 = RoCalendarDate.addDays(d0, -90) ?: d0
        val dMinus365 = RoCalendarDate.addDays(d0, -365) ?: d0
        return listOf(
            MajorServiceRecord(
                serviceId = "svc-$assetId-pending-cart",
                assetId = assetId,
                dateIso = d0,
                serviceType = MajorServiceType.CARTRIDGE_REPLACEMENT,
                status = MajorServiceStatus.ASSESSMENT_PENDING,
                triggerReason = "Differential trending upward",
                beforeMetric = "0.8 bar",
                afterMetric = "",
                partsMaterials = "",
                technicianName = "Technician A",
                verificationNotes = "Confirm site limit",
            ),
            MajorServiceRecord(
                serviceId = "svc-$assetId-pending-cip",
                assetId = assetId,
                dateIso = d0,
                serviceType = MajorServiceType.MEMBRANE_CIP,
                status = MajorServiceStatus.ASSESSMENT_PENDING,
                triggerReason = "Normalized flow decline",
                beforeMetric = "11% decline",
                afterMetric = "",
                partsMaterials = "",
                technicianName = "Technician B",
                verificationNotes = "Verify baseline and foulant",
            ),
            MajorServiceRecord(
                serviceId = "svc-$assetId-done-cart",
                assetId = assetId,
                dateIso = dMinus20,
                serviceType = MajorServiceType.CARTRIDGE_REPLACEMENT,
                status = MajorServiceStatus.COMPLETED,
                triggerReason = "High filter differential",
                beforeMetric = "0.9 bar",
                afterMetric = "0.2 bar",
                partsMaterials = "5 cartridges",
                technicianName = "Technician A",
                verificationNotes = "Verified clean differential after restart",
            ),
            MajorServiceRecord(
                serviceId = "svc-$assetId-done-cip",
                assetId = assetId,
                dateIso = dMinus90,
                serviceType = MajorServiceType.MEMBRANE_CIP,
                status = MajorServiceStatus.COMPLETED,
                triggerReason = "Normalized flow decline",
                beforeMetric = "12% decline",
                afterMetric = "2% decline",
                partsMaterials = "Approved CIP chemicals",
                technicianName = "Technician B",
                verificationNotes = "Normalized permeate flow restored",
            ),
            MajorServiceRecord(
                serviceId = "svc-$assetId-done-memb",
                assetId = assetId,
                dateIso = dMinus365,
                serviceType = MajorServiceType.RO_MEMBRANE_REPLACEMENT,
                status = MajorServiceStatus.COMPLETED,
                triggerReason = "Verified irreversible rejection loss",
                beforeMetric = "85% rejection",
                afterMetric = "98% rejection",
                partsMaterials = "Per installed configuration",
                technicianName = "Technician B",
                verificationNotes = "Commissioning rejection verified",
            ),
        )
    }
}
