package com.purveyor.ops.lifecycle.domain

import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.domain.PartUsedItem
import com.purveyor.ops.jobcard.domain.TelemetryReading
import com.purveyor.ops.jobcard.domain.WorkDoneItem
import com.purveyor.ops.time.IsoUtcTime
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class PriComputationResult(
    val priScore: Double,
    val recoveryStatus: RecoveryStatus,
    val consecutiveLowRecoveryCycles: Int,
)

/**
 * Pure Kotlin Filter-Change Decision & System Admin Prompting Engine combining:
 * 1. Camera-captured cumulative volume (m³), ΔV, Q_avg, throughput & RUL
 * 2. Automatic vs. Manual filter head backwash / regeneration / CIP & Post-Maintenance Recovery (PRI)
 * 3. Deduplicated / throttled AdminActionPrompt generation with one-click Replacement Job Card creation
 */
object AdminFilterDecisionEngine {

    fun computePostMaintenanceRecoveryIndex(
        nominalFlowM3h: Double,
        preFlowM3h: Double? = null,
        postFlowM3h: Double? = null,
        preDeltaPBar: Double? = null,
        postDeltaPBar: Double? = null,
        maxDeltaPBar: Double = 1.5,
        preTurbidityNtu: Double? = null,
        postTurbidityNtu: Double? = null,
        maxTurbidityNtu: Double = 1.0,
        priorConsecutiveLowRecovery: Int = 0,
    ): PriComputationResult {
        val components = mutableListOf<Double>()

        if (postFlowM3h != null && nominalFlowM3h > 0.0) {
            val flowRec = if (preFlowM3h != null && preFlowM3h < nominalFlowM3h) {
                (postFlowM3h - preFlowM3h) / max(nominalFlowM3h - preFlowM3h, 0.05)
            } else {
                postFlowM3h / nominalFlowM3h
            }
            components.add(flowRec.coerceIn(0.0, 1.0))
        }

        if (postDeltaPBar != null) {
            val dpRec = when {
                preDeltaPBar != null && preDeltaPBar > 0.1 ->
                    (preDeltaPBar - postDeltaPBar) / max(preDeltaPBar - 0.1, 0.1)
                maxDeltaPBar > 0.0 -> 1.0 - (postDeltaPBar / maxDeltaPBar)
                else -> 1.0
            }
            components.add(dpRec.coerceIn(0.0, 1.0))
        }

        if (postTurbidityNtu != null && maxTurbidityNtu > 0.0) {
            val turbRec = when {
                postTurbidityNtu <= maxTurbidityNtu * 0.5 -> 1.0
                postTurbidityNtu <= maxTurbidityNtu -> 0.75
                preTurbidityNtu != null && preTurbidityNtu > postTurbidityNtu ->
                    max(0.2, 1.0 - (postTurbidityNtu / (maxTurbidityNtu * 2.0)))
                else -> 0.2
            }
            components.add(turbRec.coerceIn(0.0, 1.0))
        }

        val pri = if (components.isNotEmpty()) {
            round3(components.average())
        } else {
            0.9
        }

        val (status, consec) = when {
            pri < 0.35 -> RecoveryStatus.IRREVERSIBLE_EXHAUSTION to (priorConsecutiveLowRecovery + 1)
            pri < 0.65 -> {
                val nextConsec = priorConsecutiveLowRecovery + 1
                if (nextConsec >= 2) {
                    RecoveryStatus.IRREVERSIBLE_EXHAUSTION to nextConsec
                } else {
                    RecoveryStatus.LOW_RECOVERY to nextConsec
                }
            }
            else -> RecoveryStatus.HEALTHY to 0
        }
        return PriComputationResult(priScore = pri, recoveryStatus = status, consecutiveLowRecoveryCycles = consec)
    }

    fun applyMaintenanceCycle(
        unit: FilterMediaLifecycleState,
        cycle: MaintenanceCycleInput,
        performedAtIsoUtc: String,
    ): FilterMediaLifecycleState {
        if (cycle.cycleType == "AUTO_HEAD_CHECK") {
            return unit.copy(
                latestDeltaPBar = cycle.postDeltaPBar ?: unit.latestDeltaPBar,
                autoHeadConfiguredSchedule = cycle.observedAutoSchedule ?: unit.autoHeadConfiguredSchedule,
                autoHeadLastCheckedAtIsoUtc = performedAtIsoUtc,
            )
        }

        val pri = computePostMaintenanceRecoveryIndex(
            nominalFlowM3h = unit.nominalFlowRateM3h,
            preFlowM3h = cycle.preFlowM3h,
            postFlowM3h = cycle.postFlowM3h,
            preDeltaPBar = cycle.preDeltaPBar,
            postDeltaPBar = cycle.postDeltaPBar,
            maxDeltaPBar = unit.maxDeltaPBar,
            preTurbidityNtu = cycle.preTurbidityNtu,
            postTurbidityNtu = cycle.postTurbidityNtu,
            maxTurbidityNtu = unit.maxTurbidityNtu,
            priorConsecutiveLowRecovery = unit.consecutiveLowRecoveryCycles,
        )

        val nominalQ = max(unit.nominalFlowRateM3h, 0.001)
        val newFlowLoss = if (cycle.postFlowM3h != null) {
            round2(max(0.0, ((nominalQ - cycle.postFlowM3h) / nominalQ) * 100.0))
        } else {
            0.0
        }

        val nextStatus = when {
            pri.recoveryStatus == RecoveryStatus.IRREVERSIBLE_EXHAUSTION -> FilterLifecycleStatus.CRITICAL_REPLACE
            pri.recoveryStatus == RecoveryStatus.LOW_RECOVERY &&
                unit.lifecycleStatus in setOf(FilterLifecycleStatus.HEALTHY, FilterLifecycleStatus.BACKWASH_DUE) ->
                FilterLifecycleStatus.MAINTENANCE_SOON
            unit.lifecycleStatus == FilterLifecycleStatus.BACKWASH_DUE -> FilterLifecycleStatus.HEALTHY
            else -> unit.lifecycleStatus
        }

        return unit.copy(
            volumeSinceBackwashM3 = 0.0,
            backwashRequired = false,
            flowLossPct = newFlowLoss,
            latestFlowRateM3h = cycle.postFlowM3h ?: unit.latestFlowRateM3h,
            latestDeltaPBar = cycle.postDeltaPBar ?: unit.latestDeltaPBar,
            latestTurbidityNtu = cycle.postTurbidityNtu ?: unit.latestTurbidityNtu,
            backwashCycleCount = unit.backwashCycleCount + 1,
            lastBackwashAtIsoUtc = performedAtIsoUtc,
            latestPriScore = pri.priScore,
            recoveryStatus = pri.recoveryStatus,
            consecutiveLowRecoveryCycles = pri.consecutiveLowRecoveryCycles,
            autoHeadConfiguredSchedule = cycle.observedAutoSchedule ?: unit.autoHeadConfiguredSchedule,
            autoHeadLastCheckedAtIsoUtc = if (cycle.observedAutoSchedule != null) performedAtIsoUtc else unit.autoHeadLastCheckedAtIsoUtc,
            lifecycleStatus = nextStatus,
        )
    }

    /**
     * Evaluates replacement vs. routine maintenance across combined volume/RUL, backwash PRI,
     * automatic-head schedule health, and meter/flow anomalies, applying deduplication & escalation
     * against [existingOpenPrompts].
     */
    fun evaluateFilterLifecycleAndPromptAdmin(
        unit: FilterMediaLifecycleState,
        latestReading: VolumeCaptureReading?,
        existingOpenPrompts: List<AdminActionPrompt>,
        nowIsoUtc: String,
    ): FilterDecisionEvaluation {
        val ratedCap = max(unit.ratedCapacityM3, 0.001)
        val capacityUsedPct = round2(min(100.0, (unit.cumulativeVolumeM3 / ratedCap) * 100.0))
        val rulM3 = round2(max(0.0, unit.rulRemainingM3))
        val rulDays = unit.rulEstimatedDays
        val bwThreshold = max(unit.backwashVolumeThresholdM3, 0.001)
        val backwashDue = unit.backwashRequired || unit.volumeSinceBackwashM3 >= bwThreshold || unit.flowLossPct >= 25.0
        val turbidityBreach = unit.latestTurbidityNtu != null && unit.latestTurbidityNtu > unit.maxTurbidityNtu
        val terminalDp = unit.latestDeltaPBar != null && unit.latestDeltaPBar >= unit.maxDeltaPBar
        val rulCritical = rulM3 <= 0.0 || (rulDays != null && rulDays <= 7.0)
        val rulWarning = capacityUsedPct >= 85.0 || (rulDays != null && rulDays <= 21.0)

        val evidence = AdminEvidenceSnapshot(
            confirmedVolumeM3 = latestReading?.confirmedVolumeM3 ?: unit.cumulativeVolumeM3,
            cumulativeVolumeM3 = unit.cumulativeVolumeM3,
            deltaVolumeM3 = latestReading?.deltaVolumeM3,
            capturedAtIsoUtc = latestReading?.capturedAtDeviceIsoUtc ?: unit.lastVolumeCapturedAtIsoUtc,
            derivedFlowRateM3h = latestReading?.derivedFlowRateM3h ?: unit.latestFlowRateM3h,
            dailyThroughputM3Day = unit.dailyThroughputM3Day,
            flowLossPct = unit.flowLossPct,
            estimatedRulM3 = rulM3,
            estimatedRulDays = rulDays,
            capacityUsedPct = capacityUsedPct,
            backwashCycleCount = unit.backwashCycleCount,
            volumeSinceBackwashM3 = unit.volumeSinceBackwashM3,
            latestPriScore = unit.latestPriScore,
            recoveryStatus = unit.recoveryStatus,
            consecutiveLowRecoveryCycles = unit.consecutiveLowRecoveryCycles,
            latestTurbidityNtu = unit.latestTurbidityNtu,
            maxTurbidityNtu = unit.maxTurbidityNtu,
            latestDeltaPBar = unit.latestDeltaPBar,
            maxDeltaPBar = unit.maxDeltaPBar,
            autoHeadRecommendedSchedule = unit.autoHeadRecommendedSchedule,
            autoHeadConfiguredSchedule = unit.autoHeadConfiguredSchedule,
            autoHeadLastCheckedAtIsoUtc = unit.autoHeadLastCheckedAtIsoUtc,
            replacementPartItemCode = unit.replacementPartItemCode,
        )

        val candidates = mutableListOf<AdminActionPrompt>()
        var primaryDecision = FilterDecisionAction.MONITOR
        val rationaleParts = mutableListOf<String>()

        // 1. Replacement vs. Routine Maintenance Evaluation
        if (unit.technologyType.isConsumableNonBackwashable) {
            if (terminalDp || rulCritical || turbidityBreach) {
                primaryDecision = FilterDecisionAction.REPLACE_FILTER
                val triggers = buildList {
                    if (terminalDp) add("terminal ΔP ${fmt2(unit.latestDeltaPBar)} bar >= ${fmt2(unit.maxDeltaPBar)} bar")
                    if (rulCritical) add("RUL ${fmt1(rulM3)} m³ (~${rulDays?.let(::fmt1) ?: "0"} days)")
                    if (turbidityBreach) add("turbidity ${fmt2(unit.latestTurbidityNtu)} NTU > ${fmt2(unit.maxTurbidityNtu)} NTU")
                }
                rationaleParts.add("Consumable ${unit.technologyType.label} reached replacement limit: ${triggers.joinToString(", ")}.")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.FILTER_CHANGE_DUE,
                        decision = FilterDecisionAction.REPLACE_FILTER,
                        severity = AdminPromptSeverity.CRITICAL,
                        title = "Filter Change Due: ${unit.unitName}",
                        summary = "Consumable ${unit.technologyType.label} hit terminal limit (${triggers.joinToString(", ")}).",
                        nextStep = "Create Filter Replacement Job Card and check ERPNext stock (${unit.replacementPartItemCode}).",
                        quickAction = AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                        evidence = evidence,
                        fingerprintStatus = "REPLACE_DUE:${unit.recoveryStatus.wireName}:DP=${unit.latestDeltaPBar}:TB=${unit.latestTurbidityNtu}",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            } else if (capacityUsedPct >= 80.0 || (rulDays != null && rulDays <= 14.0)) {
                primaryDecision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT
                rationaleParts.add("Consumable ${unit.technologyType.label} nearing end of life (${fmt1(capacityUsedPct)}% used).")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.FILTER_CHANGE_WARNING,
                        decision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
                        severity = AdminPromptSeverity.WARNING,
                        title = "Filter Replacement Soon: ${unit.unitName}",
                        summary = "${fmt1(capacityUsedPct)}% rated capacity consumed (${fmt1(rulM3)} m³ / ~${rulDays?.let(::fmt1) ?: "N/A"} days left).",
                        nextStep = "Reserve ${unit.replacementPartItemCode} in ERPNext and schedule replacement Job Card.",
                        quickAction = AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                        evidence = evidence,
                        fingerprintStatus = "REPLACE_WARN:${capacityUsedPct >= 90.0}",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            }
        } else {
            val irreversible = unit.recoveryStatus == RecoveryStatus.IRREVERSIBLE_EXHAUSTION || unit.consecutiveLowRecoveryCycles >= 2
            val lowRecovery = unit.recoveryStatus == RecoveryStatus.LOW_RECOVERY

            if (irreversible || rulCritical || (lowRecovery && turbidityBreach)) {
                primaryDecision = FilterDecisionAction.REPLACE_FILTER
                val triggers = buildList {
                    if (irreversible) add("irreversible exhaustion (PRI=${unit.latestPriScore ?: "N/A"}, ${unit.consecutiveLowRecoveryCycles} low-recovery cycles)")
                    if (rulCritical) add("RUL ${fmt1(rulM3)} m³ (~${rulDays?.let(::fmt1) ?: "0"} days)")
                    if (lowRecovery && turbidityBreach) add("low recovery + turbidity ${fmt2(unit.latestTurbidityNtu)} NTU")
                }
                rationaleParts.add("Media replacement required: ${triggers.joinToString(", ")}.")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.FILTER_CHANGE_DUE,
                        decision = FilterDecisionAction.REPLACE_FILTER,
                        severity = AdminPromptSeverity.CRITICAL,
                        title = "Filter Change Due: ${unit.unitName} (${unit.technologyType.label})",
                        summary = "After ${unit.backwashCycleCount} cycle(s): ${triggers.joinToString(", ")}.",
                        nextStep = "Create Filter Replacement Job Card, assign technician, and verify ERPNext stock for ${unit.replacementPartItemCode}.",
                        quickAction = AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                        evidence = evidence,
                        fingerprintStatus = "REPLACE_DUE:${unit.recoveryStatus.wireName}:${unit.consecutiveLowRecoveryCycles}:$turbidityBreach",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            } else if (lowRecovery || rulWarning) {
                primaryDecision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT
                val triggers = buildList {
                    if (lowRecovery) add("low post-${unit.technologyType.maintenanceVerb.lowercase(Locale.US)} recovery (PRI=${unit.latestPriScore ?: "N/A"})")
                    if (rulWarning) add("RUL warning (${fmt1(capacityUsedPct)}% used, ${fmt1(rulM3)} m³ / ~${rulDays?.let(::fmt1) ?: "N/A"} days)")
                }
                rationaleParts.add("Filter replacement review recommended: ${triggers.joinToString(", ")}.")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.FILTER_CHANGE_WARNING,
                        decision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
                        severity = AdminPromptSeverity.WARNING,
                        title = "Filter Replacement Review: ${unit.unitName}",
                        summary = "Combined volume & recovery warning: ${triggers.joinToString(", ")}.",
                        nextStep = "Check ERPNext stock (${unit.replacementPartItemCode}) and schedule preventive replacement Job Card.",
                        quickAction = AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                        evidence = evidence,
                        fingerprintStatus = "REPLACE_WARN:${unit.recoveryStatus.wireName}:${capacityUsedPct >= 90.0}",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            } else if (backwashDue || turbidityBreach) {
                // Healthy recovery + ample RUL => routine backwash/CIP/regeneration ONLY (no filter change prompt!)
                primaryDecision = FilterDecisionAction.PERFORM_BACKWASH_OR_MAINTENANCE
                rationaleParts.add(
                    "Perform routine ${unit.technologyType.maintenanceVerb} (${fmt1(unit.volumeSinceBackwashM3)} m³ since last cycle, " +
                        "flow loss ${fmt1(unit.flowLossPct)}%); recovery is ${unit.recoveryStatus.label} with ${fmt1(rulM3)} m³ RUL remaining.",
                )
            }
        }

        // 2. Automatic Filter Head Checks (Weekly / Bi-Weekly setting mismatch & overdue inspection)
        if (unit.headType == FilterHeadType.AUTOMATIC) {
            val rec = unit.autoHeadRecommendedSchedule
            val cfg = unit.autoHeadConfiguredSchedule
            if (rec != null && cfg != null && rec != cfg) {
                val severity = if (backwashDue || unit.flowLossPct >= 20.0) {
                    AdminPromptSeverity.CRITICAL
                } else {
                    AdminPromptSeverity.WARNING
                }
                if (primaryDecision == FilterDecisionAction.MONITOR) {
                    primaryDecision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING
                }
                rationaleParts.add("Auto-head schedule mismatch: configured ${cfg.label} vs recommended ${rec.label}.")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH,
                        decision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING,
                        severity = severity,
                        title = "Auto-Head Schedule Mismatch: ${unit.unitName}",
                        summary = "Automatic head configured for ${cfg.label} but recommended schedule is ${rec.label}.",
                        nextStep = "Review auto-head timer/meter valve settings and reprogram from ${cfg.label} to ${rec.label}.",
                        quickAction = AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE,
                        evidence = evidence,
                        fingerprintStatus = "MISMATCH:${cfg.wireName}->${rec.wireName}",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            }

            val intervalDays = rec?.let { min(unit.autoHeadCheckIntervalDays, it.intervalDays) }
                ?: unit.autoHeadCheckIntervalDays
            val nowMs = IsoUtcTime.parseToEpochMs(nowIsoUtc)
            val daysSinceCheck = unit.autoHeadLastCheckedAtIsoUtc?.let { lastIso ->
                val lastMs = IsoUtcTime.parseToEpochMs(lastIso)
                round1((nowMs - lastMs).toDouble() / 86_400_000.0)
            }
            if (daysSinceCheck == null || daysSinceCheck > intervalDays.toDouble()) {
                val severity = if (daysSinceCheck != null && daysSinceCheck > intervalDays * 2.0) {
                    AdminPromptSeverity.CRITICAL
                } else {
                    AdminPromptSeverity.WARNING
                }
                if (primaryDecision == FilterDecisionAction.MONITOR) {
                    primaryDecision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING
                }
                val overdueText = if (daysSinceCheck != null) {
                    "${fmt1(daysSinceCheck)} days since last check; interval $intervalDays days"
                } else {
                    "never checked; required every $intervalDays days"
                }
                rationaleParts.add("Automatic head check overdue: $overdueText.")
                candidates.add(
                    buildCandidate(
                        unit = unit,
                        reason = AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE,
                        decision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING,
                        severity = severity,
                        title = "Auto-Head Check Overdue: ${unit.unitName}",
                        summary = "Automatic backwash head verification is overdue ($overdueText).",
                        nextStep = "Assign technician to inspect auto-head clock, brine/backwash schedule, and valve cycle.",
                        quickAction = AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE,
                        evidence = evidence,
                        fingerprintStatus = "OVERDUE:${severity.wireName}:$intervalDays",
                        readingId = latestReading?.readingId,
                        nowIsoUtc = nowIsoUtc,
                    ),
                )
            }
        }

        // 3. Meter / Flow / Time Anomaly Prompt
        if (latestReading != null &&
            (latestReading.verificationFlag == VolumeVerificationFlag.NEEDS_REVIEW || latestReading.anomalyFlags.isNotEmpty())
        ) {
            if (primaryDecision == FilterDecisionAction.MONITOR) {
                primaryDecision = FilterDecisionAction.INSPECT_METER_READING
            }
            val flags = latestReading.anomalyFlags.ifEmpty { listOf("NEEDS_REVIEW") }.joinToString(", ")
            rationaleParts.add("Meter/flow anomaly on reading ${latestReading.readingId}: $flags.")
            candidates.add(
                buildCandidate(
                    unit = unit,
                    reason = AdminPromptReason.METER_OR_FLOW_ANOMALY,
                    decision = FilterDecisionAction.INSPECT_METER_READING,
                    severity = AdminPromptSeverity.WARNING,
                    title = "Meter / Flow Anomaly: ${unit.unitName}",
                    summary = "Capture ${latestReading.readingId} (${fmt2(latestReading.confirmedVolumeM3)} m³) flagged: $flags.",
                    nextStep = "Inspect captured meter photo, verify digits/rollover flag, and check device clock.",
                    quickAction = AdminQuickActionType.INSPECT_METER_READING,
                    evidence = evidence,
                    fingerprintStatus = "ANOMALY:$flags",
                    readingId = latestReading.readingId,
                    nowIsoUtc = nowIsoUtc,
                ),
            )
        }

        // 4. Deduplicate & Escalate against existing open, acknowledged, or dispatched prompts
        val existingByDedup = existingOpenPrompts
            .filter {
                it.status == AdminPromptStatus.OPEN ||
                    it.status == AdminPromptStatus.ACKNOWLEDGED ||
                    it.status == AdminPromptStatus.JOB_CARD_CREATED
            }
            .associateBy { it.dedupKey }

        val created = mutableListOf<AdminActionPrompt>()
        val updated = mutableListOf<AdminActionPrompt>()
        val deduplicated = mutableListOf<AdminPromptReason>()
        val active = mutableListOf<AdminActionPrompt>()

        for (candidate in candidates) {
            val existing = existingByDedup[candidate.dedupKey]
            if (existing == null) {
                created.add(candidate)
                active.add(candidate)
            } else if (hasMaterialChange(existing, candidate, ratedCap)) {
                val nextStatus = when {
                    existing.status == AdminPromptStatus.JOB_CARD_CREATED -> AdminPromptStatus.JOB_CARD_CREATED
                    candidate.severity.rank > existing.severity.rank -> AdminPromptStatus.OPEN
                    else -> existing.status
                }
                val merged = candidate.copy(
                    promptId = existing.promptId,
                    status = nextStatus,
                    linkedJobCardId = existing.linkedJobCardId,
                    occurrenceCount = existing.occurrenceCount + 1,
                    createdAtIsoUtc = existing.createdAtIsoUtc,
                    updatedAtIsoUtc = nowIsoUtc,
                )
                updated.add(merged)
                active.add(merged)
            } else {
                deduplicated.add(candidate.promptReason)
                active.add(existing)
            }
        }

        return FilterDecisionEvaluation(
            assetId = unit.assetId,
            filterUnitId = unit.unitId,
            unitName = unit.unitName,
            technologyType = unit.technologyType,
            headType = unit.headType,
            decisionAction = primaryDecision,
            shouldReplaceFilter = primaryDecision in setOf(
                FilterDecisionAction.REPLACE_FILTER,
                FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
            ),
            rationale = rationaleParts.joinToString(" ").ifBlank { "Filter operating within normal lifecycle limits." },
            evidenceSnapshot = evidence,
            createdPrompts = created,
            updatedPrompts = updated,
            deduplicatedReasons = deduplicated,
            activePrompts = active,
        )
    }

    /**
     * One-click handoff preparing an `Assigned` Remediation [JobCard] directly from an [AdminActionPrompt].
     */
    fun buildReplacementJobCardDraft(
        prompt: AdminActionPrompt,
        clientName: String = "Client (${prompt.assetId})",
        erpnextCustomerId: String = "CUST-GENERAL",
        siteLocation: String = "Site — ${prompt.assetId}",
    ): JobCard {
        val id = "jc-repl-${UUID.randomUUID().toString().take(8)}"
        val jobNo = "PJC-REPL-${UUID.randomUUID().toString().take(4).uppercase(Locale.US)}"
        val ev = prompt.evidenceSnapshot
        val isFilterReplacement = prompt.promptReason == AdminPromptReason.FILTER_CHANGE_DUE ||
            prompt.promptReason == AdminPromptReason.FILTER_CHANGE_WARNING
        val (workTitle, workCategory, serviceCode, suggestedRateKes) = when (prompt.promptReason) {
            AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE -> listOf(
                "Auto-Head Clock, Valve & Backwash Verification — ${prompt.unitName}",
                "Auto-Head Verification",
                "SVC-AUTOHEAD-CHECK",
                3500.0,
            )
            AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH -> listOf(
                "Reprogram Auto-Head Schedule — ${prompt.unitName}",
                "Auto-Head Calibration",
                "SVC-AUTOHEAD-REPROG",
                4000.0,
            )
            AdminPromptReason.METER_OR_FLOW_ANOMALY -> listOf(
                "Flow Meter Inspection & Calibration Audit — ${prompt.unitName}",
                "Meter Inspection",
                "SVC-METER-AUDIT",
                3000.0,
            )
            else -> listOf(
                "Replace ${prompt.unitName} (${prompt.technologyType.label}) — ${prompt.promptReason.label}",
                "Filter Replacement",
                "SVC-FILTER-REPLACE",
                6500.0,
            )
        }
        return JobCard(
            id = id,
            jobCardNo = jobNo,
            assetId = prompt.assetId,
            assetName = "${prompt.assetId} — ${prompt.unitName}",
            systemType = prompt.technologyType.label,
            clientName = clientName,
            erpnextCustomerId = erpnextCustomerId,
            siteName = prompt.assetId,
            siteLocation = siteLocation,
            scheduledTimeLabel = "Dispatch Priority: ${prompt.severity.wireName}",
            jobType = JobType.COMPLAINS_FAULTS,
            urgency = if (prompt.severity == AdminPromptSeverity.CRITICAL) JobUrgency.CRITICAL else JobUrgency.HIGH,
            status = JobCardStatus.ASSIGNED,
            previousContextNote = "Filter Alert (${prompt.promptReason.label}): ${prompt.summary} | " +
                "RUL=${fmt1(ev.estimatedRulM3)} m³ (~${ev.estimatedRulDays?.let(::fmt1) ?: "N/A"}d), " +
                "PRI=${ev.latestPriScore?.let(::fmt2) ?: "Not recorded"}, Cycles=${ev.backwashCycleCount}",
            beforeTelemetry = TelemetryReading(
                pressureBar = ev.latestDeltaPBar,
                flowLph = ev.derivedFlowRateM3h?.let { round1(it * 1000.0) },
                turbidityNtu = ev.latestTurbidityNtu,
            ),
            workDoneItems = listOf(
                WorkDoneItem(
                    id = "wd-${UUID.randomUUID().toString().take(6)}",
                    description = workTitle as String,
                    category = workCategory as String,
                    serviceItemCode = serviceCode as String,
                    qty = 1.0,
                    unitRate = suggestedRateKes as Double,
                    isBillable = true,
                    coverageReason = CoverageReason.BILLABLE,
                    linkedFilterUnitId = prompt.filterUnitId,
                    linkedPromptId = prompt.promptId,
                ),
            ),
            partsUsed = if (isFilterReplacement) {
                listOf(
                    PartUsedItem(
                        erpnextItemCode = ev.replacementPartItemCode,
                        itemName = "${prompt.unitName} Replacement Media / Cartridge",
                        qty = 1.0,
                        uom = "Nos",
                        unitRate = 0.0,
                        isBillable = true,
                        coverageReason = CoverageReason.BILLABLE,
                        resetsFilterUnitId = prompt.filterUnitId,
                    ),
                )
            } else {
                emptyList()
            },
            billingConfig = BillingConfig(
                hourlyLaborRate = 3500.0,
                zoneFlatRate = 3000.0,
            ),
            idempotencyKey = "admin-prompt-jc:${prompt.promptId}",
        )
    }

    private fun buildCandidate(
        unit: FilterMediaLifecycleState,
        reason: AdminPromptReason,
        decision: FilterDecisionAction,
        severity: AdminPromptSeverity,
        title: String,
        summary: String,
        nextStep: String,
        quickAction: AdminQuickActionType,
        evidence: AdminEvidenceSnapshot,
        fingerprintStatus: String,
        readingId: String?,
        nowIsoUtc: String,
    ): AdminActionPrompt = AdminActionPrompt(
        promptId = "aprm-${UUID.randomUUID().toString().take(8)}",
        dedupKey = "${unit.unitId}:${reason.wireName}",
        assetId = unit.assetId,
        filterUnitId = unit.unitId,
        unitName = unit.unitName,
        technologyType = unit.technologyType,
        headType = unit.headType,
        promptReason = reason,
        decisionAction = decision,
        severity = severity,
        status = AdminPromptStatus.OPEN,
        title = title,
        summary = summary,
        recommendedNextStep = nextStep,
        quickActionType = quickAction,
        evidenceSnapshot = evidence,
        fingerprintRulM3 = evidence.estimatedRulM3,
        fingerprintRulDays = evidence.estimatedRulDays,
        fingerprintStatus = fingerprintStatus,
        fingerprintReadingId = readingId,
        occurrenceCount = 1,
        createdAtIsoUtc = nowIsoUtc,
        updatedAtIsoUtc = nowIsoUtc,
    )

    private fun hasMaterialChange(
        existing: AdminActionPrompt,
        candidate: AdminActionPrompt,
        ratedCapacityM3: Double,
    ): Boolean {
        if (candidate.severity.rank > existing.severity.rank) return true
        if (candidate.fingerprintStatus != existing.fingerprintStatus) return true
        val prevRul = existing.fingerprintRulM3
        val newRul = candidate.fingerprintRulM3
        if (prevRul != null && newRul != null) {
            val threshold = max(10.0, ratedCapacityM3 * 0.05)
            if (abs(prevRul - newRul) >= threshold) return true
        }
        val prevDays = existing.fingerprintRulDays
        val newDays = candidate.fingerprintRulDays
        if (prevDays != null && newDays != null && (prevDays - newDays) >= 2.0) {
            return true
        }
        if (candidate.promptReason == AdminPromptReason.METER_OR_FLOW_ANOMALY &&
            candidate.fingerprintReadingId != null &&
            candidate.fingerprintReadingId != existing.fingerprintReadingId
        ) {
            return true
        }
        return false
    }

    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
    private fun fmt1(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double?): String = if (v == null) "N/A" else String.format(Locale.US, "%.2f", v)
}
