package com.purveyor.ops.calendar.domain

import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptReason
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.time.IsoUtcTime
import java.util.Locale
import kotlin.math.round

/**
 * Pure Kotlin Operations Calendar Aggregator combining local/offline Job Cards, Camera Volume
 * Captures, Admin Prompts, and cached remote events with strict single-asset isolation and
 * billing redaction for QR-scoped Operator / Client_Signer sessions.
 */
object OperationsCalendarAggregator {
    private const val OFFLINE_SYNC_LAG_MS = 300_000L // 5 minutes

    fun aggregate(
        startDateIso: String,
        endDateIso: String,
        viewerRole: CalendarViewerRole,
        scopedAssetId: String?,
        filterCategory: CalendarFilterCategory = CalendarFilterCategory.ALL,
        assetFilter: String? = null,
        siteFilter: String? = null,
        jobCards: List<JobCard> = emptyList(),
        volumeReadings: List<VolumeCaptureReading> = emptyList(),
        adminPrompts: List<AdminActionPrompt> = emptyList(),
        extraCachedEvents: List<CalendarEventItem> = emptyList(),
        defaultDateIso: String = startDateIso,
    ): CalendarOverviewSnapshot {
        // Enforce strict single-asset scope for QR Operator / Client_Signer
        val enforcedAssetId = if (viewerRole.isSingleAssetScoped) {
            scopedAssetId
        } else {
            assetFilter?.takeIf { it.isNotBlank() && it != "ALL" }
        }
        val canViewBilling = viewerRole.canViewBilling

        val allDates = CalendarDateUtils.datesInRange(startDateIso, endDateIso)
        val eventsByDate = LinkedHashMap<String, MutableList<CalendarEventItem>>()
        allDates.forEach { eventsByDate[it] = mutableListOf() }

        val seenIds = HashSet<String>()

        fun acceptEvent(ev: CalendarEventItem) {
            if (ev.dateIso !in eventsByDate) return
            if (enforcedAssetId != null && ev.assetId != enforcedAssetId) return
            if (!siteFilter.isNullOrBlank() && siteFilter != "ALL" &&
                !ev.siteName.contains(siteFilter, ignoreCase = true)
            ) {
                return
            }
            if (!matchesCategory(ev.eventCategory, filterCategory)) return
            if (!seenIds.add(ev.eventId)) return

            val redacted = if (canViewBilling) ev else ev.copy(billableTotal = null)
            eventsByDate[ev.dateIso]?.add(redacted)
        }

        // 1. Local/Offline Technician Job Cards (plotted on canonical work timestamp!)
        for (jc in jobCards) {
            val occurredIso = jc.deviceTimestampIsoUtc
                ?: jc.timerSessions.firstOrNull()?.startedAtIsoUtc
                ?: jc.technicianSignoff?.signedAtIsoUtc
                ?: "${defaultDateIso}T09:00:00.000Z"
            val dateIso = CalendarDateUtils.extractDateIso(occurredIso) ?: defaultDateIso
            val activeHrs = round2(
                if (jc.costBreakdown.activeHours > 0.0) {
                    jc.costBreakdown.activeHours
                } else {
                    jc.timerSessions.sumOf { it.activeMs }.toDouble() / 3_600_000.0
                },
            )
            val syncFlag = when {
                !jc.isSynced && jc.status in setOf(JobCardStatus.COMPLETED, JobCardStatus.PENDING_CLIENT_SIGN_OFF) ->
                    CalendarSyncFlag.OFFLINE_SYNCED
                else -> CalendarSyncFlag.VERIFIED
            }
            val ev = CalendarEventItem(
                eventId = "cal-jc-${jc.id}",
                dateIso = dateIso,
                eventCategory = CalendarEventCategory.TECH_JOB_CARD,
                assetId = jc.assetId,
                assetName = jc.assetName,
                siteName = jc.siteName.ifBlank { jc.siteLocation },
                systemType = jc.systemType,
                actorName = jc.technicianSignoff?.technicianName ?: "Field Technician",
                actorRole = "Technician",
                occurredAtIsoUtc = occurredIso,
                serverReceivedAtIsoUtc = null,
                syncFlag = syncFlag,
                title = "${jc.jobType.wireName} (${jc.status.displayLabel})",
                summaryMetrics = "${jc.jobCardNo} • ${fmt2(activeHrs)} hrs active • " +
                    "${jc.workDoneItems.size} task(s) • ${jc.partsUsed.size} part(s)",
                thumbnailUrl = jc.afterTelemetry.photoUri ?: jc.beforeTelemetry.photoUri,
                linkedRecordId = jc.id,
                billableTotal = if (canViewBilling) round2(jc.costBreakdown.grandTotal) else null,
            )
            acceptEvent(ev)
        }

        // 2. Local/Offline Camera Volume Captures (plotted on capturedAtDeviceIsoUtc!)
        for (r in volumeReadings) {
            val dateIso = CalendarDateUtils.extractDateIso(r.capturedAtDeviceIsoUtc) ?: continue
            val syncFlag = resolveVolumeSyncFlag(r)
            val dvPart = r.deltaVolumeM3?.let { " (+${fmt2(it)} m³)" } ?: " (baseline)"
            val qPart = r.derivedFlowRateM3h?.let { " • Q: ${fmt2(it)} m³/h" } ?: ""
            val ev = CalendarEventItem(
                eventId = "cal-vol-${r.readingId}",
                dateIso = dateIso,
                eventCategory = CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
                assetId = r.assetId,
                assetName = r.assetId,
                siteName = r.assetId,
                systemType = r.meterType.label,
                actorName = if (r.deviceId == null) "Site Operator" else "Technician (${r.deviceId})",
                actorRole = if (r.deviceId == null) "Operator" else "Technician",
                occurredAtIsoUtc = r.capturedAtDeviceIsoUtc,
                serverReceivedAtIsoUtc = r.serverReceivedAtIsoUtc,
                syncFlag = syncFlag,
                title = "Volume Capture (${r.meterSerialOrLabel.ifBlank { r.meterType.label }})",
                summaryMetrics = "Meter: ${fmt2(r.confirmedVolumeM3)} m³$dvPart$qPart",
                thumbnailUrl = r.photoRemoteUrl ?: r.photoUri,
                linkedRecordId = r.readingId,
                billableTotal = null,
            )
            acceptEvent(ev)
        }

        // 3. Admin Filter-Change Prompts & Overdue Auto-Head Alerts
        for (p in adminPrompts) {
            val dateIso = CalendarDateUtils.extractDateIso(p.updatedAtIsoUtc)
                ?: CalendarDateUtils.extractDateIso(p.createdAtIsoUtc)
                ?: continue
            val ev = CalendarEventItem(
                eventId = "cal-prm-${p.promptId}",
                dateIso = dateIso,
                eventCategory = CalendarEventCategory.ADMIN_PROMPT_OR_CALL,
                assetId = p.assetId,
                assetName = "${p.assetId} — ${p.unitName}",
                siteName = p.assetId,
                systemType = p.technologyType.label,
                actorName = "Purveyor Decision Engine",
                actorRole = "Admin",
                occurredAtIsoUtc = p.updatedAtIsoUtc,
                serverReceivedAtIsoUtc = p.updatedAtIsoUtc,
                syncFlag = CalendarSyncFlag.VERIFIED,
                title = "[${p.severity.wireName}] ${p.title}",
                summaryMetrics = p.summary,
                thumbnailUrl = null,
                linkedRecordId = p.promptId,
                billableTotal = null,
            )
            acceptEvent(ev)
        }

        // 4. Cached Remote Events (e.g., Backwash Records, Auto-Head Checks, Historical Synced Items)
        for (cached in extraCachedEvents) {
            acceptEvent(cached)
        }

        // Build per-day rollups
        val summaries = allDates.map { dateIso ->
            val dayEvents = eventsByDate[dateIso].orEmpty().sortedBy { it.occurredAtIsoUtc }
            eventsByDate[dateIso] = dayEvents.toMutableList()

            var completedJobs = 0
            var scheduledJobs = 0
            var activeHours = 0.0
            var volLogs = 0
            var deltaVol = 0.0
            var backwashes = 0
            var headChecks = 0
            var alertsDue = 0
            var complianceGap = false

            for (ev in dayEvents) {
                when (ev.eventCategory) {
                    CalendarEventCategory.TECH_JOB_CARD -> {
                        val matchingJc = jobCards.firstOrNull { it.id == ev.linkedRecordId }
                        val isCompleted = matchingJc?.status in setOf(
                            JobCardStatus.COMPLETED,
                            JobCardStatus.PENDING_CLIENT_SIGN_OFF,
                        ) || ev.title.contains("Completed", ignoreCase = true)
                        if (isCompleted) completedJobs++ else scheduledJobs++
                        val hrs = matchingJc?.let {
                            if (it.costBreakdown.activeHours > 0.0) {
                                it.costBreakdown.activeHours
                            } else {
                                it.timerSessions.sumOf { s -> s.activeMs }.toDouble() / 3_600_000.0
                            }
                        } ?: extractHoursFromSummary(ev.summaryMetrics)
                        activeHours += hrs
                    }

                    CalendarEventCategory.OPERATOR_VOLUME_CAPTURE -> {
                        volLogs++
                        val matchingReading = volumeReadings.firstOrNull { it.readingId == ev.linkedRecordId }
                        if (matchingReading != null) {
                            if (matchingReading.verificationFlag == VolumeVerificationFlag.VERIFIED) {
                                deltaVol += (matchingReading.deltaVolumeM3 ?: 0.0).coerceAtLeast(0.0)
                            } else {
                                complianceGap = true
                            }
                        } else {
                            deltaVol += extractDeltaVolumeFromSummary(ev.summaryMetrics)
                        }
                    }

                    CalendarEventCategory.BACKWASH_RECORD -> backwashes++
                    CalendarEventCategory.AUTO_HEAD_CHECK -> headChecks++
                    CalendarEventCategory.ADMIN_PROMPT_OR_CALL -> {
                        alertsDue++
                        val matchingPrompt = adminPrompts.firstOrNull { it.promptId == ev.linkedRecordId }
                        if (matchingPrompt == null || matchingPrompt.promptReason in setOf(
                                AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE,
                                AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH,
                                AdminPromptReason.METER_OR_FLOW_ANOMALY,
                            )
                        ) {
                            complianceGap = true
                        }
                    }
                }
            }

            CalendarDaySummary(
                dateIso = dateIso,
                techJobsCompletedCount = completedJobs,
                techJobsScheduledCount = scheduledJobs,
                totalTechActiveHours = round2(activeHours),
                operatorVolumeLogsCount = volLogs,
                totalDeltaVolumeM3 = round2(deltaVol),
                backwashEventsCount = backwashes,
                autoHeadChecksCompleted = headChecks,
                alertsAndCallsDueCount = alertsDue,
                complianceGapFlag = complianceGap,
            )
        }

        return CalendarOverviewSnapshot(
            startDateIso = startDateIso,
            endDateIso = endDateIso,
            viewerRole = viewerRole,
            scopedAssetId = enforcedAssetId,
            daySummaries = summaries,
            eventsByDate = eventsByDate.mapValues { it.value.toList() },
        )
    }

    private fun matchesCategory(evCat: CalendarEventCategory, filter: CalendarFilterCategory): Boolean = when (filter) {
        CalendarFilterCategory.ALL -> true
        CalendarFilterCategory.TECH_WORK -> evCat == CalendarEventCategory.TECH_JOB_CARD || evCat == CalendarEventCategory.BACKWASH_RECORD
        CalendarFilterCategory.OPERATOR_LOGS -> evCat in setOf(
            CalendarEventCategory.OPERATOR_VOLUME_CAPTURE,
            CalendarEventCategory.BACKWASH_RECORD,
            CalendarEventCategory.AUTO_HEAD_CHECK,
        )
        CalendarFilterCategory.ALERTS_FOLLOWUPS -> evCat == CalendarEventCategory.ADMIN_PROMPT_OR_CALL
    }

    private fun resolveVolumeSyncFlag(r: VolumeCaptureReading): CalendarSyncFlag {
        if (r.anomalyFlags.any { it.contains("CLOCK_SKEW", ignoreCase = true) }) {
            return CalendarSyncFlag.CLOCK_SKEW_FLAGGED
        }
        if (r.verificationFlag == VolumeVerificationFlag.NEEDS_REVIEW) {
            return CalendarSyncFlag.GEO_MISMATCH_FLAGGED
        }
        if (!r.isSynced) return CalendarSyncFlag.OFFLINE_SYNCED
        val srv = r.serverReceivedAtIsoUtc
        if (!srv.isNullOrBlank()) {
            val lagMs = IsoUtcTime.parseToEpochMs(srv) - IsoUtcTime.parseToEpochMs(r.capturedAtDeviceIsoUtc)
            if (lagMs > OFFLINE_SYNC_LAG_MS) return CalendarSyncFlag.OFFLINE_SYNCED
        }
        return CalendarSyncFlag.VERIFIED
    }

    private fun extractHoursFromSummary(summary: String): Double {
        val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*hrs?").find(summary) ?: return 0.0
        return m.groupValues[1].toDoubleOrNull() ?: 0.0
    }

    private fun extractDeltaVolumeFromSummary(summary: String): Double {
        val m = Regex("\\+([0-9]+(?:\\.[0-9]+)?)\\s*m³").find(summary) ?: return 0.0
        return m.groupValues[1].toDoubleOrNull() ?: 0.0
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}
