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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.purveyor.ops.chat.domain.ChatMessageKind
import com.purveyor.ops.chat.ui.AssetChatUiState
import com.purveyor.ops.inventory.domain.InventoryRequestStatus
import com.purveyor.ops.inventory.ui.InventoryAndAttachmentsUiState
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.WorkDoneApprovalStatus
import com.purveyor.ops.jobcard.domain.WorkDoneOriginType
import com.purveyor.ops.jobcard.ui.JobCardUiState
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.ui.AdminFilterPromptsUiState

enum class PurveyorNotificationCategory(val label: String) {
    ALL("All"),
    JOBS("Jobs"),
    PARTS_WORK("Parts & Work"),
    ALERTS("Alerts"),
    CHAT("Chat"),
}

enum class PurveyorNotificationSeverity {
    CRITICAL,
    WARNING,
    INFO,
    SUCCESS,
}

sealed interface PurveyorNotificationTarget {
    data class OpenJob(val jobCardId: String) : PurveyorNotificationTarget
    data class OpenChat(val channelId: String? = null) : PurveyorNotificationTarget
    data object OpenInventory : PurveyorNotificationTarget
    data object OpenAlerts : PurveyorNotificationTarget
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
 * Aggregates live operational notifications across Job Cards, Work Done Orders, Pre-Departure
 * Part Shortfalls, Filter Alerts, Inventory Requests, Asset Chat, and Offline Sync queues.
 */
fun buildPurveyorNotifications(
    jobCardState: JobCardUiState,
    adminPromptsState: AdminFilterPromptsUiState,
    inventoryState: InventoryAndAttachmentsUiState,
    chatState: AssetChatUiState,
    serverConnected: Boolean,
): List<PurveyorNotificationItem> {
    val items = mutableListOf<PurveyorNotificationItem>()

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

    // 6. Filter-Change Decision Engine Alerts
    adminPromptsState.prompts
        .filter { it.status != AdminPromptStatus.RESOLVED }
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
 * Allows filtering by category, marking items read, refreshing live data, and jumping straight to
 * the relevant job card, parts queue, filter alert, or chat channel.
 */
@Composable
fun PurveyorNotificationCenterDialog(
    notifications: List<PurveyorNotificationItem>,
    readIds: Set<String>,
    onDismiss: () -> Unit,
    onSelectNotification: (PurveyorNotificationItem) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
) {
    var selectedCategory by remember { mutableStateOf(PurveyorNotificationCategory.ALL) }
    val unreadCount = notifications.count { it.id !in readIds }
    val visibleNotifications = remember(notifications, selectedCategory) {
        if (selectedCategory == PurveyorNotificationCategory.ALL) {
            notifications
        } else {
            notifications.filter { it.category == selectedCategory }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 28.dp),
            shape = RoundedCornerShape(14.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.5.dp, PurveyorBrandColors.NavInactiveBlue),
            shadowElevation = 10.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp),
            ) {
                // Header banner in Purveyor Cyan
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PurveyorBrandColors.Cyan)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = PurveyorNavIcons.NotificationsBell,
                                contentDescription = null,
                                tint = PurveyorBrandColors.Ink,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "Notification Center",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                            )
                            if (unreadCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = PurveyorBrandColors.Crimson,
                                ) {
                                    Text(
                                        text = "$unreadCount new",
                                        fontFamily = PurveyorFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button, onClick = onDismiss),
                        ) {
                            Text(
                                text = "Close",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Crimson,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Job assignments, parts & work approvals, filter alerts & chat updates.",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.sp,
                            color = PurveyorBrandColors.Ink,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Category filter row + quick actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PurveyorNotificationCategory.entries.forEach { cat ->
                        val count = if (cat == PurveyorNotificationCategory.ALL) {
                            notifications.size
                        } else {
                            notifications.count { it.category == cat }
                        }
                        val selected = selectedCategory == cat
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) PurveyorBrandColors.NavInactiveBlue else Color(0xFFE5E7EB),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Tab) { selectedCategory = cat },
                        ) {
                            Text(
                                text = "${cat.label} ($count)",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color.White else PurveyorBrandColors.Ink,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.BorderLight)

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
                            text = "You're all caught up",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = "No notifications in ${selectedCategory.label}. Pull live updates to check for new dispatches or approvals.",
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

                HorizontalDivider(color = PurveyorBrandColors.BorderLight)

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
                            color = if (unreadCount > 0) PurveyorBrandColors.NavInactiveBlue else PurveyorBrandColors.Muted,
                        )
                    }
                    Button(
                        onClick = onRefresh,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Crimson,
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
private fun NotificationCardRow(
    item: PurveyorNotificationItem,
    isUnread: Boolean,
    onClick: () -> Unit,
) {
    val accentColor = when (item.severity) {
        PurveyorNotificationSeverity.CRITICAL -> PurveyorBrandColors.Crimson
        PurveyorNotificationSeverity.WARNING -> Color(0xFFD97706)
        PurveyorNotificationSeverity.SUCCESS -> Color(0xFF15803D)
        PurveyorNotificationSeverity.INFO -> PurveyorBrandColors.NavInactiveBlue
    }
    val containerColor = if (isUnread) {
        when (item.severity) {
            PurveyorNotificationSeverity.CRITICAL -> PurveyorBrandColors.CrimsonSoft.copy(alpha = 0.65f)
            PurveyorNotificationSeverity.INFO -> PurveyorBrandColors.CyanSoftContainer.copy(alpha = 0.7f)
            else -> Color(0xFFF8FAFC)
        }
    } else {
        Color.White
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(if (isUnread) 1.5.dp else 1.dp, if (isUnread) accentColor else PurveyorBrandColors.BorderLight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // Left unread/severity indicator dot
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (isUnread) accentColor else PurveyorBrandColors.BorderLight),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 13.sp,
                        fontWeight = if (isUnread) FontWeight.Bold else FontWeight.SemiBold,
                        color = PurveyorBrandColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = item.timestampLabel,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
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
                        shape = RoundedCornerShape(4.dp),
                        color = accentColor.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = item.tag,
                            fontFamily = PurveyorFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (!item.actionLabel.isNullOrBlank()) {
                        Text(
                            text = "${item.actionLabel} →",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.NavInactiveBlue,
                        )
                    }
                }
            }
        }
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
