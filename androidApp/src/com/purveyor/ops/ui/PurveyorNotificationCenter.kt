package com.purveyor.ops.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.purveyor.ops.calendar.ui.OperationsCalendarUiState
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.domain.ChatPrivacyRedactor
import com.purveyor.ops.chat.domain.ChatSenderType
import com.purveyor.ops.chat.domain.ChatViewerRole
import com.purveyor.ops.chat.ui.AssetChatUiState
import com.purveyor.ops.inventory.domain.InventoryRequestStatus
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsUiState
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.WorkDoneApprovalStatus
import com.purveyor.ops.jobcard.domain.WorkDoneOriginType
import com.purveyor.ops.jobcard.ui.JobCardUiState
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsUiState
import com.purveyor.ops.lifecycle.ui.VolumeCaptureUiState
import com.purveyor.ops.planthealth.data.RoAlertSeverity
import com.purveyor.ops.planthealth.domain.PlantHealthSubTab
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.ui.PlantHealthUiState
import java.util.Locale

enum class PurveyorNotificationCategory(val label: String) {
    ALL("All"),
    JOBS("Jobs"),
    PARTS_WORK("Parts & Work"),
    ALERTS("Alerts"),
    HEALTH("Plant Health"),
    METER("Meter & Shifts"),
    CHECKS("Checks & PM"),
    CHAT("Chat"),
}

val TECHNICIAN_NOTIFICATION_CATEGORIES: List<PurveyorNotificationCategory> = listOf(
    PurveyorNotificationCategory.ALL,
    PurveyorNotificationCategory.JOBS,
    PurveyorNotificationCategory.PARTS_WORK,
    PurveyorNotificationCategory.ALERTS,
    PurveyorNotificationCategory.CHAT,
)

val OPERATOR_NOTIFICATION_CATEGORIES: List<PurveyorNotificationCategory> = listOf(
    PurveyorNotificationCategory.ALL,
    PurveyorNotificationCategory.HEALTH,
    PurveyorNotificationCategory.METER,
    PurveyorNotificationCategory.CHECKS,
    PurveyorNotificationCategory.CHAT,
)

enum class PurveyorNotificationSeverity(val sortOrder: Int) {
    CRITICAL(0),
    WARNING(1),
    INFO(2),
    SUCCESS(3),
}

sealed interface PurveyorNotificationTarget {
    data class OpenJob(val jobCardId: String) : PurveyorNotificationTarget
    data class OpenChat(val channelId: String? = null) : PurveyorNotificationTarget
    data object OpenInventory : PurveyorNotificationTarget
    data object OpenAlerts : PurveyorNotificationTarget
    data class OpenPlantHealth(val subTab: PlantHealthSubTab = PlantHealthSubTab.HEALTH) : PurveyorNotificationTarget
    data class OpenMeter(val openShiftWizard: Boolean = false) : PurveyorNotificationTarget
    data object OpenChecklist : PurveyorNotificationTarget
    data object OpenCalendar : PurveyorNotificationTarget
    data object TriggerSync : PurveyorNotificationTarget
    data object DismissOnly : PurveyorNotificationTarget
}

data class PurveyorNotificationItem(
    val id: String,
    val category: PurveyorNotificationCategory,
    val severity: PurveyorNotificationSeverity,
    val title: String,
    val body: String,
    val tag: String,
    val timestampLabel: String,
    val target: PurveyorNotificationTarget,
    val actionLabel: String? = null,
)

/**
 * Aggregates live, single-asset-scoped notifications tailored specifically for Plant Operators
 * and Client Signers: RO Plant Health & telemetry alarms, Meter/Filter RUL & Backwash triggers,
 * AM/PM Shift Reading reminders, Overdue PM Tasks & Daily Checks, Calendar events, and scoped Chat.
 */
fun buildOperatorNotifications(
    scopedAssetId: String,
    plantHealthState: PlantHealthUiState,
    volumeState: VolumeCaptureUiState,
    calendarState: OperationsCalendarUiState,
    chatState: AssetChatUiState,
    serverConnected: Boolean,
): List<PurveyorNotificationItem> {
    val items = mutableListOf<PurveyorNotificationItem>()
    val cleanAssetId = scopedAssetId.trim()
    val snapshot = plantHealthState.snapshot

    // 1. Live RO Plant Health & telemetry alerts (Chlorine, Hardness, Leaks, ΔP, Recovery, Chemical)
    plantHealthState.activeAlerts.forEach { alert ->
        val isPmAlert = alert.targetSubTab == PlantHealthSubTab.PM_TASKS
        items.add(
            PurveyorNotificationItem(
                id = "op-ro-${alert.id}",
                category = if (isPmAlert) PurveyorNotificationCategory.CHECKS else PurveyorNotificationCategory.HEALTH,
                severity = if (alert.severity == RoAlertSeverity.CRITICAL) {
                    PurveyorNotificationSeverity.CRITICAL
                } else {
                    PurveyorNotificationSeverity.WARNING
                },
                title = alert.title,
                body = alert.detail,
                tag = cleanAssetId,
                timestampLabel = if (alert.severity == RoAlertSeverity.CRITICAL) "CRITICAL" else "WARNING",
                target = PurveyorNotificationTarget.OpenPlantHealth(alert.targetSubTab),
                actionLabel = if (isPmAlert) "Open PM Tasks" else "Inspect Plant",
            ),
        )
    }

    plantHealthState.errorBanner?.takeIf { it.isNotBlank() }?.let { err ->
        items.add(
            PurveyorNotificationItem(
                id = "op-plant-err-${err.hashCode()}",
                category = PurveyorNotificationCategory.HEALTH,
                severity = PurveyorNotificationSeverity.CRITICAL,
                title = "Plant Sync / Telemetry Issue",
                body = err,
                tag = cleanAssetId,
                timestampLabel = "Attention",
                target = PurveyorNotificationTarget.OpenPlantHealth(PlantHealthSubTab.HEALTH),
                actionLabel = "View Plant",
            ),
        )
    }

    // 2. Consumables requiring reorder
    snapshot?.consumables
        ?.filter { it.requiresReorder }
        ?.take(4)
        ?.forEach { card ->
            items.add(
                PurveyorNotificationItem(
                    id = "op-reorder-${card.category.name}",
                    category = PurveyorNotificationCategory.HEALTH,
                    severity = if (card.isUrgent) PurveyorNotificationSeverity.CRITICAL else PurveyorNotificationSeverity.WARNING,
                    title = "Reorder Needed: ${card.title}",
                    body = "${card.remainingLabel} • ${card.recommendedAction}",
                    tag = cleanAssetId,
                    timestampLabel = "${card.healthPercent}% left",
                    target = PurveyorNotificationTarget.OpenPlantHealth(PlantHealthSubTab.HEALTH),
                    actionLabel = "Inspect Health",
                ),
            )
        }

    // 3. Meter & Filter Media Lifecycle (Backwash Due, Maintenance Soon, Critical Replace)
    volumeState.filterUnits
        .filter { it.assetId.equals(cleanAssetId, ignoreCase = true) || cleanAssetId.isBlank() }
        .forEach { unit ->
            when {
                unit.lifecycleStatus == FilterLifecycleStatus.CRITICAL_REPLACE -> {
                    items.add(
                        PurveyorNotificationItem(
                            id = "op-fu-crit-${unit.unitId}",
                            category = PurveyorNotificationCategory.METER,
                            severity = PurveyorNotificationSeverity.CRITICAL,
                            title = "Filter Replace Due: ${unit.unitName}",
                            body = "RUL remaining ${String.format(Locale.US, "%.1f", unit.rulRemainingM3)} m³ • Risk ${unit.predictiveRiskScore.toInt()}/100. Capture meter & alert technician.",
                            tag = unit.unitId,
                            timestampLabel = "CRITICAL",
                            target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = false),
                            actionLabel = "Open Meter",
                        ),
                    )
                }
                unit.backwashRequired || unit.lifecycleStatus == FilterLifecycleStatus.BACKWASH_DUE -> {
                    items.add(
                        PurveyorNotificationItem(
                            id = "op-fu-bw-${unit.unitId}",
                            category = PurveyorNotificationCategory.METER,
                            severity = PurveyorNotificationSeverity.WARNING,
                            title = "Backwash Required: ${unit.unitName}",
                            body = "${String.format(Locale.US, "%.1f", unit.volumeSinceBackwashM3)} / ${String.format(Locale.US, "%.0f", unit.backwashVolumeThresholdM3)} m³ since last backwash.",
                            tag = unit.unitId,
                            timestampLabel = "Backwash Due",
                            target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = false),
                            actionLabel = "Capture Meter",
                        ),
                    )
                }
                unit.lifecycleStatus == FilterLifecycleStatus.MAINTENANCE_SOON -> {
                    items.add(
                        PurveyorNotificationItem(
                            id = "op-fu-maint-${unit.unitId}",
                            category = PurveyorNotificationCategory.METER,
                            severity = PurveyorNotificationSeverity.WARNING,
                            title = "Maintenance Soon: ${unit.unitName}",
                            body = "RUL remaining ${String.format(Locale.US, "%.1f", unit.rulRemainingM3)} m³ (${unit.rulEstimatedDays?.let { "~${it.toInt()}d" } ?: "monitor"}).",
                            tag = unit.unitId,
                            timestampLabel = "Monitor",
                            target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = false),
                            actionLabel = "View RUL",
                        ),
                    )
                }
            }
        }

    // 4. Triggered camera-volume threshold alerts (flow loss, turbidity, rollover)
    volumeState.triggeredAlerts.forEach { alert ->
        val sev = if (alert.severity.equals("CRITICAL", ignoreCase = true)) {
            PurveyorNotificationSeverity.CRITICAL
        } else {
            PurveyorNotificationSeverity.WARNING
        }
        items.add(
            PurveyorNotificationItem(
                id = "op-vol-alert-${alert.alertType}-${alert.title.hashCode()}",
                category = PurveyorNotificationCategory.METER,
                severity = sev,
                title = alert.title,
                body = alert.message,
                tag = cleanAssetId,
                timestampLabel = alert.severity.uppercase(Locale.US),
                target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = false),
                actionLabel = "Review Meter",
            ),
        )
    }

    // 5. Daily AM / PM Shift Reading reminder
    if (snapshot != null) {
        val todayIso = snapshot.reviewDateIso
        val todayShifts = snapshot.shiftReadings.filter { it.dateIso == todayIso }.map { it.shift }.toSet()
        when {
            todayShifts.isEmpty() -> {
                items.add(
                    PurveyorNotificationItem(
                        id = "op-shift-missing-$todayIso",
                        category = PurveyorNotificationCategory.METER,
                        severity = PurveyorNotificationSeverity.WARNING,
                        title = "Shift Readings Due Today",
                        body = "No AM or PM shift reading recorded yet for $todayIso. Log pressures, conductivity & chemical level.",
                        tag = "Shift Log",
                        timestampLabel = "Today",
                        target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = true),
                        actionLabel = "Log Shift",
                    ),
                )
            }
            ShiftCode.AM in todayShifts && ShiftCode.PM !in todayShifts -> {
                items.add(
                    PurveyorNotificationItem(
                        id = "op-shift-pm-$todayIso",
                        category = PurveyorNotificationCategory.METER,
                        severity = PurveyorNotificationSeverity.INFO,
                        title = "PM Shift Reading Remaining",
                        body = "AM shift logged for $todayIso. Record PM shift readings before end of shift to keep RUL accurate.",
                        tag = "PM Shift",
                        timestampLabel = "Today",
                        target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = true),
                        actionLabel = "Log PM Shift",
                    ),
                )
            }
        }
    }

    // 6. Preventive Maintenance Tasks (Overdue & Review Required)
    snapshot?.pmTasks
        ?.filter { it.status == PmTaskStatus.OVERDUE || it.status == PmTaskStatus.REVIEW_REQUIRED }
        ?.take(6)
        ?.forEach { task ->
            val overdue = task.status == PmTaskStatus.OVERDUE
            items.add(
                PurveyorNotificationItem(
                    id = "op-pm-${task.taskKey}-${task.status.name}",
                    category = PurveyorNotificationCategory.CHECKS,
                    severity = if (overdue) PurveyorNotificationSeverity.CRITICAL else PurveyorNotificationSeverity.WARNING,
                    title = "${task.code}: ${task.activity}",
                    body = "${task.status.label}${task.nextDueDateIso?.let { " • Due $it" } ?: ""} • ${task.responsible.label}",
                    tag = task.code,
                    timestampLabel = if (overdue) "Overdue" else "Review",
                    target = PurveyorNotificationTarget.OpenPlantHealth(PlantHealthSubTab.PM_TASKS),
                    actionLabel = "Open PM",
                ),
            )
        }

    // 7. Daily Operator Checklist & Active Leak Flag
    if (plantHealthState.checklistLeakFlagged) {
        items.add(
            PurveyorNotificationItem(
                id = "op-check-leak-$cleanAssetId",
                category = PurveyorNotificationCategory.CHECKS,
                severity = PurveyorNotificationSeverity.CRITICAL,
                title = "Leak Flagged on Operator Checklist",
                body = "An active pipe/vessel leak is flagged on $cleanAssetId. Submit the checklist or alert the technician in Asset Chat.",
                tag = "Leak Flag",
                timestampLabel = "CRITICAL",
                target = PurveyorNotificationTarget.OpenChecklist,
                actionLabel = "Open Checks",
            ),
        )
    }
    if (plantHealthState.checklistDraftEntries.isEmpty()) {
        items.add(
            PurveyorNotificationItem(
                id = "op-check-daily-${snapshot?.reviewDateIso ?: "today"}",
                category = PurveyorNotificationCategory.CHECKS,
                severity = PurveyorNotificationSeverity.INFO,
                title = "Daily Operator Checklist Ready",
                body = "Complete today's daily pump, pressure, brine & leak inspection checks for $cleanAssetId.",
                tag = "Daily Checks",
                timestampLabel = "Today",
                target = PurveyorNotificationTarget.OpenChecklist,
                actionLabel = "Open Checks",
            ),
        )
    }

    // 8. Scheduled Calendar Events for this asset
    calendarState.selectedDayEvents
        .filter { it.assetId.equals(cleanAssetId, ignoreCase = true) || cleanAssetId.isBlank() }
        .take(3)
        .forEach { ev ->
            items.add(
                PurveyorNotificationItem(
                    id = "op-cal-${ev.eventId}",
                    category = PurveyorNotificationCategory.CHECKS,
                    severity = PurveyorNotificationSeverity.INFO,
                    title = ev.title,
                    body = "${ev.dateIso} • ${ev.summaryMetrics.ifBlank { ev.actorName }}",
                    tag = ev.eventCategory.badgeLabel,
                    timestampLabel = ev.dateIso,
                    target = PurveyorNotificationTarget.OpenCalendar,
                    actionLabel = "View Cal",
                ),
            )
        }

    // 9. Scoped Asset Chat activity (strictly this asset only, zero pricing / transport expenses)
    chatState.messages
        .filter { msg ->
            msg.assetId.equals(cleanAssetId, ignoreCase = true) &&
                msg.bodyText.isNotBlank() &&
                msg.messageKind != ChatMessageKind.TRANSPORT_COST_UPDATE &&
                ChatPrivacyRedactor.isVisibleToViewer(msg, ChatViewerRole.OPERATOR) &&
                (
                    msg.messageKind.isAlertKind ||
                        msg.messageKind == ChatMessageKind.JOB_CARD_EVENT ||
                        msg.senderType == ChatSenderType.HUMAN_TECH ||
                        msg.senderType == ChatSenderType.HUMAN_ADMIN ||
                        msg.senderType == ChatSenderType.ENGINE_PROGRAM
                    )
        }
        .takeLast(5)
        .reversed()
        .forEach { rawMsg ->
            val msg = ChatPrivacyRedactor.redactMessageForViewer(rawMsg, ChatViewerRole.OPERATOR)
            val safeTitle = ChatPrivacyRedactor.scrubAllPricingText(
                msg.cardTitle() ?: msg.senderName.ifBlank { "Asset Chat Update" },
            )
            val safeBody = ChatPrivacyRedactor.scrubAllPricingText(msg.bodyText)
            if (safeBody.isBlank()) return@forEach
            items.add(
                PurveyorNotificationItem(
                    id = "op-chat-${msg.messageId}",
                    category = PurveyorNotificationCategory.CHAT,
                    severity = if (msg.messageKind.isAlertKind) {
                        PurveyorNotificationSeverity.WARNING
                    } else {
                        PurveyorNotificationSeverity.INFO
                    },
                    title = safeTitle,
                    body = safeBody,
                    tag = cleanAssetId,
                    timestampLabel = (msg.serverReceivedAtIsoUtc ?: msg.occurredAtDeviceIsoUtc).take(10),
                    target = PurveyorNotificationTarget.OpenChat(msg.channelId),
                    actionLabel = "Open Chat",
                ),
            )
        }

    // 10. Connectivity & Offline Sync Queue
    if (!serverConnected) {
        items.add(
            PurveyorNotificationItem(
                id = "op-sys-offline",
                category = PurveyorNotificationCategory.HEALTH,
                severity = PurveyorNotificationSeverity.WARNING,
                title = "Working Offline",
                body = "Server is currently unreachable. Shift logs, meter photos & checks are saved locally and will sync automatically.",
                tag = "Offline Mode",
                timestampLabel = "Offline",
                target = PurveyorNotificationTarget.TriggerSync,
                actionLabel = "Retry Sync",
            ),
        )
    }

    val pendingUploads = volumeState.pendingSyncCount + plantHealthState.pendingSyncCount + chatState.pendingSyncCount
    if (pendingUploads > 0) {
        items.add(
            PurveyorNotificationItem(
                id = "op-sync-pending-$pendingUploads",
                category = PurveyorNotificationCategory.METER,
                severity = PurveyorNotificationSeverity.WARNING,
                title = "$pendingUploads Pending Upload${if (pendingUploads > 1) "s" else ""}",
                body = "Local meter readings, shift entries, or chat messages are queued to sync to Purveyor Ops.",
                tag = "Sync Queue",
                timestampLabel = "Pending",
                target = PurveyorNotificationTarget.TriggerSync,
                actionLabel = "Sync Now",
            ),
        )
    }

    return items
        .distinctBy { it.id }
        .sortedBy { it.severity.sortOrder }
}

/**
 * Aggregates live operational notifications across Job Cards, Work Done Orders, Pre-Departure
 * Part Shortfalls, Filter Alerts, Inventory Requests, Asset Chat, and Offline Sync queues.
 */
fun buildPurveyorNotifications(
    jobCardState: JobCardUiState,
    adminPromptsState: AdminFilterPromptsUiState,
    inventoryState: InventoryAndAttachmentsUiState,
    chatState: AssetChatUiState,
    serverConnected: Boolean,
    plantHealthState: PlantHealthUiState? = null,
    assignedAssetIds: Set<String>? = null,
): List<PurveyorNotificationItem> {
    val items = mutableListOf<PurveyorNotificationItem>()

    // 0. Live RO Plant Health & Operator Alerts (chlorine/hardness/leaks, reorders, overdue PM)
    // For technicians, only show asset alerts when the technician is actively assigned to that asset.
    val plantAssetAllowed = assignedAssetIds == null ||
        (plantHealthState != null && plantHealthState.assetId.isNotBlank() && plantHealthState.assetId in assignedAssetIds)
    if (plantAssetAllowed) {
        plantHealthState?.activeAlerts?.forEach { alert ->
            items.add(
                PurveyorNotificationItem(
                    id = "ro-${alert.id}",
                    category = PurveyorNotificationCategory.ALERTS,
                    severity = if (alert.severity == RoAlertSeverity.CRITICAL) {
                        PurveyorNotificationSeverity.CRITICAL
                    } else {
                        PurveyorNotificationSeverity.WARNING
                    },
                    title = alert.title,
                    body = alert.detail,
                    tag = plantHealthState.assetId,
                    timestampLabel = "RO Plant",
                    target = PurveyorNotificationTarget.OpenAlerts,
                    actionLabel = "Inspect Plant",
                ),
            )
        }
    }

    // 1. Live error / workflow banners
    jobCardState.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
        items.add(
            PurveyorNotificationItem(
                id = "jc-err-${err.hashCode()}",
                category = PurveyorNotificationCategory.JOBS,
                severity = PurveyorNotificationSeverity.CRITICAL,
                title = "Action Required on Active Job",
                body = err,
                tag = jobCardState.activeJob?.jobCardNo ?: "Job Card",
                timestampLabel = "Just now",
                target = jobCardState.activeJob?.let { PurveyorNotificationTarget.OpenJob(it.id) }
                    ?: PurveyorNotificationTarget.DismissOnly,
                actionLabel = if (jobCardState.activeJob != null) "Review Job" else null,
            ),
        )
    }

    jobCardState.bannerMessage?.takeIf { it.isNotBlank() }?.let { banner ->
        items.add(
            PurveyorNotificationItem(
                id = "jc-banner-${banner.hashCode()}",
                category = PurveyorNotificationCategory.JOBS,
                severity = PurveyorNotificationSeverity.SUCCESS,
                title = "Job Workflow Update",
                body = banner,
                tag = jobCardState.activeJob?.jobCardNo ?: "Live Sync",
                timestampLabel = "Recent",
                target = jobCardState.activeJob?.let { PurveyorNotificationTarget.OpenJob(it.id) }
                    ?: PurveyorNotificationTarget.DismissOnly,
                actionLabel = if (jobCardState.activeJob != null) "Open Job" else null,
            ),
        )
    }

    // 2. Connectivity & offline sync queue status
    if (!serverConnected) {
        items.add(
            PurveyorNotificationItem(
                id = "sys-offline",
                category = PurveyorNotificationCategory.ALERTS,
                severity = PurveyorNotificationSeverity.WARNING,
                title = "Working Offline",
                body = "Live API is unreachable. Changes are being safely queued locally and will auto-sync on reconnect.",
                tag = "Connectivity",
                timestampLabel = "Offline",
                target = PurveyorNotificationTarget.TriggerSync,
                actionLabel = "Retry Sync",
            ),
        )
    }

    if (jobCardState.totalPendingSyncCount > 0) {
        items.add(
            PurveyorNotificationItem(
                id = "sync-pending-${jobCardState.totalPendingSyncCount}",
                category = PurveyorNotificationCategory.JOBS,
                severity = PurveyorNotificationSeverity.WARNING,
                title = "${jobCardState.totalPendingSyncCount} Pending Offline Update(s)",
                body = "Queued job card, travel, parts, or work-done updates waiting to synchronize with the Purveyor Dashboard.",
                tag = "Sync Queue",
                timestampLabel = "Pending",
                target = PurveyorNotificationTarget.TriggerSync,
                actionLabel = "Sync Now",
            ),
        )
    }

    // 3. Pre-departure part shortfalls & active delivery timers
    val activeJobNo = jobCardState.activeJob?.jobCardNo ?: "Active Job"
    val activeJobId = jobCardState.activeJob?.id
    val shortfallParts = jobCardState.partOrderItems.filter { it.hasShortfall }
    if (shortfallParts.isNotEmpty()) {
        val summaryNames = shortfallParts.take(2).joinToString(", ") { it.itemName }
        items.add(
            PurveyorNotificationItem(
                id = "parts-shortfall-${activeJobId ?: "job"}-${shortfallParts.size}",
                category = PurveyorNotificationCategory.PARTS_WORK,
                severity = PurveyorNotificationSeverity.WARNING,
                title = "Part Shortfall Detected (${shortfallParts.size} item${if (shortfallParts.size > 1) "s" else ""})",
                body = "$summaryNames below ordered quantity. Confirming Pre-Site Checklist automatically submits an Inventory Parts Request.",
                tag = activeJobNo,
                timestampLabel = if (jobCardState.preDeparturePartsLocked) "Requested" else "Pre-Departure",
                target = PurveyorNotificationTarget.OpenInventory,
                actionLabel = "View Parts",
            ),
        )
    }

    jobCardState.deliveryTimers
        .filter { it.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE }
        .forEach { timer ->
            items.add(
                PurveyorNotificationItem(
                    id = "delivery-timer-${timer.deliveryTimerId}",
                    category = PurveyorNotificationCategory.PARTS_WORK,
                    severity = PurveyorNotificationSeverity.INFO,
                    title = "Additional Part In Transit",
                    body = "Part delivery timer running for $activeJobNo. Confirm arrival on site once received.",
                    tag = activeJobNo,
                    timestampLabel = "In Transit",
                    target = activeJobId?.let { PurveyorNotificationTarget.OpenJob(it) }
                        ?: PurveyorNotificationTarget.OpenInventory,
                    actionLabel = "Track Delivery",
                ),
            )
        }

    // 4. Additional Work Done Orders status
    jobCardState.workDoneOrders
        .filter { it.originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER }
        .forEach { order ->
            val sev = when (order.approvalStatus) {
                WorkDoneApprovalStatus.APPROVED -> PurveyorNotificationSeverity.SUCCESS
                WorkDoneApprovalStatus.REJECTED -> PurveyorNotificationSeverity.CRITICAL
                WorkDoneApprovalStatus.PENDING_APPROVAL -> PurveyorNotificationSeverity.WARNING
                WorkDoneApprovalStatus.NOT_REQUIRED -> PurveyorNotificationSeverity.INFO
            }
            val statusText = when (order.approvalStatus) {
                WorkDoneApprovalStatus.APPROVED -> "Approved by Dashboard"
                WorkDoneApprovalStatus.REJECTED -> "Rejected by Dashboard"
                WorkDoneApprovalStatus.PENDING_APPROVAL -> "Awaiting Dashboard Approval"
                WorkDoneApprovalStatus.NOT_REQUIRED -> "Included in Scope"
            }
            items.add(
                PurveyorNotificationItem(
                    id = "wd-order-${order.workItemId}-${order.approvalStatus.name}",
                    category = PurveyorNotificationCategory.PARTS_WORK,
                    severity = sev,
                    title = "Work Order: ${order.title}",
                    body = "$statusText • Qty ${order.qty}${order.rejectionReason?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}",
                    tag = activeJobNo,
                    timestampLabel = order.approvalStatus.displayLabel,
                    target = activeJobId?.let { PurveyorNotificationTarget.OpenJob(it) }
                        ?: PurveyorNotificationTarget.DismissOnly,
                    actionLabel = "View Scope",
                ),
            )
        }

    // 5. Dispatched jobs awaiting technician acceptance
    jobCardState.allJobs
        .filter { it.status == JobCardStatus.ASSIGNED }
        .take(5)
        .forEach { assignedJob ->
            items.add(
                PurveyorNotificationItem(
                    id = "job-assigned-${assignedJob.id}",
                    category = PurveyorNotificationCategory.JOBS,
                    severity = if (assignedJob.urgency.wireName.equals("Critical", ignoreCase = true) ||
                        assignedJob.urgency.wireName.equals("High", ignoreCase = true)
                    ) {
                        PurveyorNotificationSeverity.CRITICAL
                    } else {
                        PurveyorNotificationSeverity.INFO
                    },
                    title = "Assigned Job: ${assignedJob.jobCardNo}",
                    body = "${assignedJob.clientName} · ${assignedJob.siteName} (${assignedJob.jobType.wireName})",
                    tag = assignedJob.assetId.ifBlank { assignedJob.systemType },
                    timestampLabel = assignedJob.urgency.wireName,
                    target = PurveyorNotificationTarget.OpenJob(assignedJob.id),
                    actionLabel = "Review & Accept",
                ),
            )
        }

    // 6. Filter-Change Decision Engine Alerts (strictly scoped to assigned assets when provided)
    adminPromptsState.prompts
        .filter { prompt ->
            prompt.status != AdminPromptStatus.RESOLVED &&
                (assignedAssetIds == null || prompt.assetId in assignedAssetIds)
        }
        .take(6)
        .forEach { prompt ->
            val sev = when (prompt.severity.wireName.uppercase()) {
                "CRITICAL" -> PurveyorNotificationSeverity.CRITICAL
                "WARNING" -> PurveyorNotificationSeverity.WARNING
                else -> PurveyorNotificationSeverity.INFO
            }
            items.add(
                PurveyorNotificationItem(
                    id = "prompt-${prompt.promptId}-${prompt.status.name}",
                    category = PurveyorNotificationCategory.ALERTS,
                    severity = sev,
                    title = prompt.title,
                    body = prompt.summary,
                    tag = prompt.assetId,
                    timestampLabel = prompt.severity.wireName,
                    target = PurveyorNotificationTarget.OpenAlerts,
                    actionLabel = "Open Alerts",
                ),
            )
        }

    // 7. Inventory Parts Requests
    inventoryState.inventoryRequests
        .take(5)
        .forEach { req ->
            val sev = when (req.status) {
                InventoryRequestStatus.REJECTED -> PurveyorNotificationSeverity.CRITICAL
                InventoryRequestStatus.APPROVED,
                InventoryRequestStatus.PARTIALLY_APPROVED,
                InventoryRequestStatus.READY_FOR_PICKUP,
                InventoryRequestStatus.DISPATCHED,
                InventoryRequestStatus.FULFILLED_ON_JOB,
                -> PurveyorNotificationSeverity.SUCCESS
                else -> PurveyorNotificationSeverity.WARNING
            }
            items.add(
                PurveyorNotificationItem(
                    id = "inv-req-${req.requestId}-${req.status.name}",
                    category = PurveyorNotificationCategory.PARTS_WORK,
                    severity = sev,
                    title = "Parts Request: ${req.status.label}",
                    body = "${req.lines.size} line(s) for ${req.assetId.ifBlank { req.jobCardId }}${req.notes.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""}",
                    tag = req.assetId.ifBlank { "Inventory" },
                    timestampLabel = req.urgency.wireName,
                    target = PurveyorNotificationTarget.OpenInventory,
                    actionLabel = "Open Parts",
                ),
            )
        }

    // 8. Chat channels & system engine cards
    chatState.messages
        .filter {
            it.messageKind.isAlertKind ||
                it.messageKind == ChatMessageKind.JOB_CARD_EVENT ||
                it.messageKind == ChatMessageKind.INVENTORY_REQUEST_CARD ||
                it.messageKind == ChatMessageKind.ADDITIONAL_PART_APPROVED ||
                it.messageKind == ChatMessageKind.WORK_DONE_ORDER_APPROVED
        }
        .takeLast(5)
        .reversed()
        .forEach { msg ->
            items.add(
                PurveyorNotificationItem(
                    id = "chat-msg-${msg.messageId}",
                    category = PurveyorNotificationCategory.CHAT,
                    severity = if (msg.messageKind.isAlertKind) {
                        PurveyorNotificationSeverity.WARNING
                    } else {
                        PurveyorNotificationSeverity.INFO
                    },
                    title = msg.cardTitle() ?: msg.senderName.ifBlank { "Channel Update" },
                    body = msg.bodyText,
                    tag = msg.assetId.ifBlank { "#channel" },
                    timestampLabel = (msg.serverReceivedAtIsoUtc ?: msg.occurredAtDeviceIsoUtc).take(10),
                    target = PurveyorNotificationTarget.OpenChat(msg.channelId),
                    actionLabel = "Open Chat",
                ),
            )
        }

    return items.distinctBy { it.id }
}

/**
 * Crisp filled black notification bell button for the top header bar with a Purveyor Crimson
 * unread count badge, matching the Step 3 Pre-Site Checklist header mockup.
 */
@Composable
fun PurveyorNotificationBellButton(
    unreadCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = if (unreadCount > 0) {
                    "Notifications, $unreadCount unread"
                } else {
                    "Notifications"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = PurveyorNavIcons.NotificationsBell,
            contentDescription = null,
            tint = PurveyorBrandColors.Jet,
            modifier = Modifier.size(22.dp),
        )
        if (unreadCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-1).dp, y = 2.dp)
                    .clip(CircleShape)
                    .background(PurveyorBrandColors.Crimson)
                    .padding(horizontal = if (unreadCount > 9) 4.dp else 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                    fontFamily = PurveyorFontFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    lineHeight = 10.sp,
                )
            }
        }
    }
}

/**
 * Interactive Notification Center modal dialog displayed when the user taps the header bell icon.
 * Supports role-specific categories (Technician vs. Operator), an "Unread only" toggle,
 * dark telemetry counts strip, mark-all-read, live refresh, and deep-link navigation.
 */
@Composable
fun PurveyorNotificationCenterDialog(
    notifications: List<PurveyorNotificationItem>,
    readIds: Set<String>,
    onDismiss: () -> Unit,
    onSelectNotification: (PurveyorNotificationItem) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
    title: String = "Notification Center",
    subtitle: String = "Job assignments, parts & work approvals, filter alerts & chat updates.",
    assetBadge: String? = null,
    categories: List<PurveyorNotificationCategory> = TECHNICIAN_NOTIFICATION_CATEGORIES,
) {
    var selectedCategory by remember(categories) { mutableStateOf(PurveyorNotificationCategory.ALL) }
    var unreadOnly by remember { mutableStateOf(false) }

    val unreadCount = notifications.count { it.id !in readIds }
    val criticalCount = notifications.count { it.severity == PurveyorNotificationSeverity.CRITICAL }
    val warningCount = notifications.count { it.severity == PurveyorNotificationSeverity.WARNING }

    val visibleNotifications = remember(notifications, selectedCategory, unreadOnly, readIds) {
        notifications.filter { item ->
            val catMatch = selectedCategory == PurveyorNotificationCategory.ALL || item.category == selectedCategory
            val readMatch = !unreadOnly || item.id !in readIds
            catMatch && readMatch
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 24.dp),
            shape = RoundedCornerShape(18.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            shadowElevation = 12.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 660.dp),
            ) {
                // Header banner in Purveyor Cyan with dark telemetry summary strip
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PurveyorBrandColors.Cyan)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = PurveyorNavIcons.NotificationsBell,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = title,
                                fontFamily = PurveyorFontFamily,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!assetBadge.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xFF0E141B).copy(alpha = 0.28f),
                                ) {
                                    Text(
                                        text = assetBadge,
                                        fontFamily = PurveyorFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button, onClick = onDismiss),
                        ) {
                            Text(
                                text = "Close",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Crimson,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Text(
                        text = subtitle,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        color = Color.White.copy(alpha = 0.92f),
                    )

                    // Dark telemetry KPI strip matching Meter & Admin cards
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF0E141B),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NotificationMetricPill(
                                label = "CRITICAL",
                                value = criticalCount.toString(),
                                valueColor = if (criticalCount > 0) Color(0xFFFF6B72) else Color.White,
                            )
                            NotificationMetricPill(
                                label = "WARNINGS",
                                value = warningCount.toString(),
                                valueColor = if (warningCount > 0) Color(0xFFFBBF24) else Color.White,
                            )
                            NotificationMetricPill(
                                label = "UNREAD",
                                value = unreadCount.toString(),
                                valueColor = if (unreadCount > 0) PurveyorBrandColors.Cyan else PurveyorBrandColors.Emerald,
                            )
                        }
                    }
                }

                // Category filter row + Unread-only toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    categories.forEach { cat ->
                        val count = if (cat == PurveyorNotificationCategory.ALL) {
                            notifications.size
                        } else {
                            notifications.count { it.category == cat }
                        }
                        val selected = selectedCategory == cat
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) PurveyorBrandColors.Cyan else PurveyorBrandColors.SoftCardSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) PurveyorBrandColors.CyanDark else PurveyorBrandColors.NeutralBorder,
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Tab) { selectedCategory = cat },
                        ) {
                            Text(
                                text = "${cat.label} ($count)",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color.White else PurveyorBrandColors.Ink,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            )
                        }
                    }

                    // Unread-only toggle chip
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (unreadOnly) PurveyorBrandColors.Crimson else PurveyorBrandColors.SoftCardSurface,
                        border = BorderStroke(
                            1.dp,
                            if (unreadOnly) PurveyorBrandColors.Crimson else PurveyorBrandColors.NeutralBorder,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(role = Role.Checkbox) { unreadOnly = !unreadOnly },
                    ) {
                        Text(
                            text = if (unreadOnly) "Unread ✓" else "Unread ($unreadCount)",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (unreadOnly) Color.White else PurveyorBrandColors.Charcoal,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        )
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)

                // Notification list
                if (visibleNotifications.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = PurveyorNavIcons.NotificationsBell,
                            contentDescription = null,
                            tint = PurveyorBrandColors.Muted.copy(alpha = 0.45f),
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = if (unreadOnly) "No unread notifications" else "You're all caught up",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = if (unreadOnly) {
                                "All items in ${selectedCategory.label} have been read. Toggle Unread off to view history."
                            } else {
                                "No notifications in ${selectedCategory.label}. Tap Refresh Updates to check for new alerts."
                            },
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        visibleNotifications.forEach { item ->
                            val isUnread = item.id !in readIds
                            NotificationCardRow(
                                item = item,
                                isUnread = isUnread,
                                onClick = { onSelectNotification(item) },
                            )
                        }
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)

                // Footer actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onMarkAllRead,
                        enabled = unreadCount > 0,
                    ) {
                        Text(
                            text = "Mark all read",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (unreadCount > 0) PurveyorBrandColors.CyanDark else PurveyorBrandColors.Muted,
                        )
                    }
                    Button(
                        onClick = onRefresh,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Emerald,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = "Refresh Updates",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationMetricPill(
    label: String,
    value: String,
    valueColor: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            fontFamily = PurveyorFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.68f),
        )
        Text(
            text = value,
            fontFamily = PurveyorFontFamily,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor,
        )
    }
}

@Composable
private fun NotificationCardRow(
    item: PurveyorNotificationItem,
    isUnread: Boolean,
    onClick: () -> Unit,
) {
    val accentColor = when (item.severity) {
        PurveyorNotificationSeverity.CRITICAL -> PurveyorBrandColors.Crimson
        PurveyorNotificationSeverity.WARNING -> PurveyorBrandColors.Amber
        PurveyorNotificationSeverity.SUCCESS -> PurveyorBrandColors.EmeraldDark
        PurveyorNotificationSeverity.INFO -> PurveyorBrandColors.CyanDark
    }
    val containerColor = if (isUnread) {
        when (item.severity) {
            PurveyorNotificationSeverity.CRITICAL -> PurveyorBrandColors.CrimsonSoft.copy(alpha = 0.55f)
            PurveyorNotificationSeverity.WARNING -> PurveyorBrandColors.AmberSoft.copy(alpha = 0.55f)
            PurveyorNotificationSeverity.SUCCESS -> PurveyorBrandColors.MintCard.copy(alpha = 0.6f)
            PurveyorNotificationSeverity.INFO -> PurveyorBrandColors.CyanSoftContainer.copy(alpha = 0.65f)
        }
    } else {
        PurveyorBrandColors.Canvas
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(
            if (isUnread) 1.5.dp else 1.dp,
            if (isUnread) accentColor.copy(alpha = 0.7f) else PurveyorBrandColors.NeutralBorder,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            // Left vertical severity bar
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(if (isUnread) accentColor else PurveyorBrandColors.NeutralBorder),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (isUnread) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(accentColor),
                                )
                            }
                            Text(
                                text = item.title,
                                fontFamily = PurveyorFontFamily,
                                fontSize = 13.sp,
                                fontWeight = if (isUnread) FontWeight.Bold else FontWeight.SemiBold,
                                color = PurveyorBrandColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = item.timestampLabel,
                            fontFamily = PurveyorFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                        )
                    }

                    Text(
                        text = item.body,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        color = PurveyorBrandColors.Charcoal,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = accentColor.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = item.tag,
                                fontFamily = PurveyorFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = accentColor,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (!item.actionLabel.isNullOrBlank()) {
                            Text(
                                text = "${item.actionLabel} →",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.CyanDark,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun OperatorNotificationCenterPreview() {
    PurveyorTheme {
        PurveyorNotificationCenterDialog(
            title = "Operator Alerts",
            subtitle = "Plant health alerts, meter & shift reminders, daily checks & asset chat.",
            assetBadge = "RO-EMBAKASI-01",
            categories = OPERATOR_NOTIFICATION_CATEGORIES,
            notifications = listOf(
                PurveyorNotificationItem(
                    id = "op-1",
                    category = PurveyorNotificationCategory.HEALTH,
                    severity = PurveyorNotificationSeverity.CRITICAL,
                    title = "Chlorine Breakthrough Detected",
                    body = "Free chlorine > 0.1 mg/L after activated carbon filter. Protect RO membranes immediately.",
                    tag = "RO-EMBAKASI-01",
                    timestampLabel = "CRITICAL",
                    target = PurveyorNotificationTarget.OpenPlantHealth(PlantHealthSubTab.HEALTH),
                    actionLabel = "Inspect Plant",
                ),
                PurveyorNotificationItem(
                    id = "op-2",
                    category = PurveyorNotificationCategory.METER,
                    severity = PurveyorNotificationSeverity.WARNING,
                    title = "Backwash Required: FRP 1354 Sand Vessel",
                    body = "124.5 / 120 m³ since last backwash. Run backwash cycle & capture meter photo.",
                    tag = "FU-RO-EMBAKASI-01-03",
                    timestampLabel = "Backwash Due",
                    target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = false),
                    actionLabel = "Capture Meter",
                ),
                PurveyorNotificationItem(
                    id = "op-3",
                    category = PurveyorNotificationCategory.METER,
                    severity = PurveyorNotificationSeverity.INFO,
                    title = "PM Shift Reading Remaining",
                    body = "AM shift logged for 2026-12-24. Record PM pressures, conductivity & chemical level.",
                    tag = "PM Shift",
                    timestampLabel = "Today",
                    target = PurveyorNotificationTarget.OpenMeter(openShiftWizard = true),
                    actionLabel = "Log PM Shift",
                ),
                PurveyorNotificationItem(
                    id = "op-4",
                    category = PurveyorNotificationCategory.CHECKS,
                    severity = PurveyorNotificationSeverity.WARNING,
                    title = "PM-04: Cartridge Filter ΔP Inspection",
                    body = "Overdue • Due 2026-12-22 • Plant Operator",
                    tag = "PM-04",
                    timestampLabel = "Overdue",
                    target = PurveyorNotificationTarget.OpenPlantHealth(PlantHealthSubTab.PM_TASKS),
                    actionLabel = "Open PM",
                ),
            ),
            readIds = setOf("op-3"),
            onDismiss = {},
            onSelectNotification = {},
            onMarkAllRead = {},
            onRefresh = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun PurveyorNotificationCenterPreview() {
    PurveyorTheme {
        PurveyorNotificationCenterDialog(
            notifications = listOf(
                PurveyorNotificationItem(
                    id = "1",
                    category = PurveyorNotificationCategory.JOBS,
                    severity = PurveyorNotificationSeverity.INFO,
                    title = "Assigned Job: JC-20261217-101",
                    body = "Highlands Dairy Ltd · Limuru Bottling Plant (Quarterly Preventive Service)",
                    tag = "RO-LIMURU-03",
                    timestampLabel = "High",
                    target = PurveyorNotificationTarget.OpenJob("jc-1"),
                    actionLabel = "Review & Accept",
                ),
                PurveyorNotificationItem(
                    id = "2",
                    category = PurveyorNotificationCategory.PARTS_WORK,
                    severity = PurveyorNotificationSeverity.WARNING,
                    title = "Part Shortfall Detected (1 item)",
                    body = "4040 RO Membrane Element below ordered quantity. Confirming Pre-Site Checklist triggers Inventory Request.",
                    tag = "JC-20261217-101",
                    timestampLabel = "Pre-Departure",
                    target = PurveyorNotificationTarget.OpenInventory,
                    actionLabel = "View Parts",
                ),
                PurveyorNotificationItem(
                    id = "3",
                    category = PurveyorNotificationCategory.ALERTS,
                    severity = PurveyorNotificationSeverity.CRITICAL,
                    title = "Filter Change Due: Stage 2 RO Membrane",
                    body = "96% capacity consumed — terminal ΔP reached.",
                    tag = "RO-LIMURU-03",
                    timestampLabel = "CRITICAL",
                    target = PurveyorNotificationTarget.OpenAlerts,
                    actionLabel = "Open Alerts",
                ),
            ),
            readIds = setOf("3"),
            onDismiss = {},
            onSelectNotification = {},
            onMarkAllRead = {},
            onRefresh = {},
        )
    }
}
