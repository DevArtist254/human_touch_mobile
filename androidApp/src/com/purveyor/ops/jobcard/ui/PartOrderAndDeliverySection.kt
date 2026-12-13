package com.purveyor.ops.jobcard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purveyor.ops.jobcard.domain.AdditionalPartDeliveryTimer
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.jobcard.domain.DeliveryPricingMode
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.PartApprovalStatus
import com.purveyor.ops.jobcard.domain.PartOrderLockState
import com.purveyor.ops.jobcard.domain.PartOrderOriginType
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import java.util.Locale

/**
 * Displays the Locked Pre-Departure Baseline Parts list, Additional Part Order approval flow,
 * and Site-Geolocation-Gated Part Delivery Timers inside Pre-Site Checklist & Active Work screens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PartOrderAndDeliverySection(
    jobCardId: String,
    preDepartureLocked: Boolean,
    partOrderItems: List<JobPartOrderItem>,
    deliveryTimers: List<AdditionalPartDeliveryTimer>,
    liveDeliveryElapsedByTimerId: Map<String, Long>,
    allowBaselineStaging: Boolean,
    showAdditionalRequestsAndTimers: Boolean,
    defaultReceiverName: String = "Site Technician",
    onStageBaselinePart: (
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String,
        erpUnitPrice: Double,
        dashboardUnitPrice: Double,
        coverageType: CoverageReason,
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onDeleteDraftPart: (String) -> Unit = {},
    onRequestAdditionalPart: (
        erpnextItemCode: String,
        itemName: String,
        qty: Double,
        uom: String,
        erpUnitPrice: Double,
        dashboardUnitPrice: Double,
        coverageType: CoverageReason,
        photoAttachmentId: String?,
    ) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onApproveAdditionalPart: (
        partOrderLineId: String,
        pricingMode: DeliveryPricingMode,
        deliveryRate: Double,
        deliveryBaseFee: Double,
    ) -> Unit = { _, _, _, _ -> },
    onRejectAdditionalPart: (partOrderLineId: String, reason: String) -> Unit = { _, _ -> },
    onStopDeliveryTimer: (
        deliveryTimerId: String,
        receivedByName: String,
        adminGeoOverride: Boolean,
        geoOverrideReason: String?,
    ) -> Unit = { _, _, _, _ -> },
) {
    val baselineItems = partOrderItems.filter { it.originType == PartOrderOriginType.PRE_DEPARTURE_BASELINE }
    val additionalItems = partOrderItems.filter { it.originType == PartOrderOriginType.ADDITIONAL_REQUESTED }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Pre-Departure Baseline Parts Card
        PreDepartureBaselineCard(
            jobCardId = jobCardId,
            preDepartureLocked = preDepartureLocked,
            baselineItems = baselineItems,
            allowBaselineStaging = allowBaselineStaging,
            onStageBaselinePart = onStageBaselinePart,
            onDeleteDraftPart = onDeleteDraftPart,
        )

        if (showAdditionalRequestsAndTimers) {
            // 2. Additional Part Orders (Approval Required)
            AdditionalPartOrdersCard(
                jobCardId = jobCardId,
                additionalItems = additionalItems,
                onRequestAdditionalPart = onRequestAdditionalPart,
                onApproveAdditionalPart = onApproveAdditionalPart,
                onRejectAdditionalPart = onRejectAdditionalPart,
            )

            // 3. Site-Gated Part Delivery Timers
            if (deliveryTimers.isNotEmpty()) {
                PartDeliveryTimersCard(
                    partOrderItems = partOrderItems,
                    deliveryTimers = deliveryTimers,
                    liveDeliveryElapsedByTimerId = liveDeliveryElapsedByTimerId,
                    defaultReceiverName = defaultReceiverName,
                    onStopDeliveryTimer = onStopDeliveryTimer,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreDepartureBaselineCard(
    jobCardId: String,
    preDepartureLocked: Boolean,
    baselineItems: List<JobPartOrderItem>,
    allowBaselineStaging: Boolean,
    onStageBaselinePart: (String, String, Double, String, Double, Double, CoverageReason) -> Unit,
    onDeleteDraftPart: (String) -> Unit,
) {
    var showStageForm by remember(jobCardId) { mutableStateOf(false) }
    var itemCode by remember(jobCardId) { mutableStateOf("PART-MEM-4040") }
    var itemName by remember(jobCardId) { mutableStateOf("4040 RO Membrane") }
    var qtyInput by remember(jobCardId) { mutableStateOf("1") }
    var uomInput by remember(jobCardId) { mutableStateOf("Nos") }
    var erpPriceInput by remember(jobCardId) { mutableStateOf("14500") }
    var dashPriceInput by remember(jobCardId) { mutableStateOf("15500") }
    var coverage by remember(jobCardId) { mutableStateOf(CoverageReason.BILLABLE) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(
            width = 1.dp,
            color = if (preDepartureLocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Pre-Departure Part Order (${baselineItems.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (preDepartureLocked) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ) {
                    Text(
                        text = if (preDepartureLocked) "LOCKED READ-ONLY" else "DRAFT",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (preDepartureLocked) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = if (preDepartureLocked) {
                    "Baseline parts were locked upon Pre-Site Checklist confirmation. Direct edits and deletions are blocked — request any extra parts below for approval."
                } else {
                    "Stage pre-departure baseline parts before confirming the Pre-Site Checklist. Once confirmed, this baseline list becomes strictly read-only."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (baselineItems.isEmpty()) {
                Text(
                    text = "No baseline parts staged yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                baselineItems.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "${item.itemName} (${item.erpnextItemCode})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "${fmtQty(item.qty)} ${item.uom} × KES ${fmtMoney(item.dashboardUnitPrice)} • ${item.coverageType.wireName} • Subtotal: KES ${fmtMoney(item.lineSubtotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    text = if (item.lockState == PartOrderLockState.LOCKED_READ_ONLY) {
                                        "LOCKED_READ_ONLY (Baseline)"
                                    } else {
                                        "DRAFT (Editable until checklist lock)"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (!preDepartureLocked && item.lockState != PartOrderLockState.LOCKED_READ_ONLY) {
                                TextButton(onClick = { onDeleteDraftPart(item.partOrderLineId) }) {
                                    Text("Remove")
                                }
                            }
                        }
                    }
                }
            }

            if (allowBaselineStaging && !preDepartureLocked) {
                OutlinedButton(
                    onClick = { showStageForm = !showStageForm },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (showStageForm) "Hide Baseline Part Form" else "+ Stage Pre-Departure Baseline Part")
                }

                if (showStageForm) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = itemCode,
                            onValueChange = { itemCode = it },
                            label = { Text("ERP Item Code") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = itemName,
                            onValueChange = { itemName = it },
                            label = { Text("Part Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = qtyInput,
                            onValueChange = { qtyInput = it },
                            label = { Text("Qty") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = uomInput,
                            onValueChange = { uomInput = it },
                            label = { Text("UOM") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = erpPriceInput,
                            onValueChange = { erpPriceInput = it },
                            label = { Text("ERP Floor (KES)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = dashPriceInput,
                            onValueChange = { dashPriceInput = it },
                            label = { Text("Billed Rate (KES)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    val erpVal = erpPriceInput.toDoubleOrNull() ?: 0.0
                    val dashVal = dashPriceInput.toDoubleOrNull() ?: 0.0
                    if (dashVal < erpVal) {
                        Text(
                            text = "Billed rate cannot be below ERP unit price (KES ${fmtMoney(erpVal)}).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CoverageReason.entries.forEach { reason ->
                            FilterChip(
                                selected = coverage == reason,
                                onClick = { coverage = reason },
                                label = { Text(reason.wireName) },
                            )
                        }
                    }
                    Button(
                        onClick = {
                            onStageBaselinePart(
                                itemCode.trim(),
                                itemName.trim(),
                                qtyInput.toDoubleOrNull() ?: 1.0,
                                uomInput.trim().ifBlank { "Nos" },
                                erpVal,
                                dashVal,
                                coverage,
                            )
                            showStageForm = false
                        },
                        enabled = itemCode.isNotBlank() && itemName.isNotBlank() && dashVal >= erpVal,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Add to Pre-Departure Baseline")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdditionalPartOrdersCard(
    jobCardId: String,
    additionalItems: List<JobPartOrderItem>,
    onRequestAdditionalPart: (String, String, Double, String, Double, Double, CoverageReason, String?) -> Unit,
    onApproveAdditionalPart: (String, DeliveryPricingMode, Double, Double) -> Unit,
    onRejectAdditionalPart: (String, String) -> Unit,
) {
    var showRequestForm by remember(jobCardId) { mutableStateOf(false) }
    var itemCode by remember(jobCardId) { mutableStateOf("PART-SOL-VALVE") }
    var itemName by remember(jobCardId) { mutableStateOf("24V Brass Solenoid Valve") }
    var qtyInput by remember(jobCardId) { mutableStateOf("1") }
    var uomInput by remember(jobCardId) { mutableStateOf("Nos") }
    var erpPriceInput by remember(jobCardId) { mutableStateOf("4200") }
    var dashPriceInput by remember(jobCardId) { mutableStateOf("4800") }
    var photoRefInput by remember(jobCardId) { mutableStateOf("") }
    var coverage by remember(jobCardId) { mutableStateOf(CoverageReason.BILLABLE) }

    var activeApprovalLineId by remember(jobCardId) { mutableStateOf<String?>(null) }
    var approvalPricingMode by remember(jobCardId) { mutableStateOf(DeliveryPricingMode.PER_HOUR) }
    var approvalRateInput by remember(jobCardId) { mutableStateOf("1500") }
    var approvalBaseFeeInput by remember(jobCardId) { mutableStateOf("500") }
    var rejectionReasonInput by remember(jobCardId) { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Additional Part Orders (${additionalItems.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Approval Required",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            OutlinedButton(
                onClick = { showRequestForm = !showRequestForm },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showRequestForm) "Hide Additional Part Form" else "+ Request Additional Part")
            }

            if (showRequestForm) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = itemCode,
                        onValueChange = { itemCode = it },
                        label = { Text("ERP Item Code") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = itemName,
                        onValueChange = { itemName = it },
                        label = { Text("Part Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = qtyInput,
                        onValueChange = { qtyInput = it },
                        label = { Text("Qty") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = uomInput,
                        onValueChange = { uomInput = it },
                        label = { Text("UOM") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = erpPriceInput,
                        onValueChange = { erpPriceInput = it },
                        label = { Text("ERP Floor (KES)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = dashPriceInput,
                        onValueChange = { dashPriceInput = it },
                        label = { Text("Billed Rate (KES)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = photoRefInput,
                    onValueChange = { photoRefInput = it },
                    label = { Text("Photo Attachment Ref (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val erpVal = erpPriceInput.toDoubleOrNull() ?: 0.0
                val dashVal = dashPriceInput.toDoubleOrNull() ?: 0.0
                if (dashVal < erpVal) {
                    Text(
                        text = "Billed rate cannot be below ERP unit price (KES ${fmtMoney(erpVal)}).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CoverageReason.entries.forEach { reason ->
                        FilterChip(
                            selected = coverage == reason,
                            onClick = { coverage = reason },
                            label = { Text(reason.wireName) },
                        )
                    }
                }
                Button(
                    onClick = {
                        onRequestAdditionalPart(
                            itemCode.trim(),
                            itemName.trim(),
                            qtyInput.toDoubleOrNull() ?: 1.0,
                            uomInput.trim().ifBlank { "Nos" },
                            erpVal,
                            dashVal,
                            coverage,
                            photoRefInput.trim().takeIf { it.isNotBlank() },
                        )
                        showRequestForm = false
                    },
                    enabled = itemCode.isNotBlank() && itemName.isNotBlank() && dashVal >= erpVal,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Submit for Approval (PENDING_APPROVAL)")
                }
            }

            if (additionalItems.isEmpty()) {
                Text(
                    text = "No additional parts requested after lock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                additionalItems.forEach { item ->
                    val statusColor = when (item.approvalStatus) {
                        PartApprovalStatus.APPROVED -> MaterialTheme.colorScheme.primaryContainer
                        PartApprovalStatus.REJECTED -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                    val statusTextColor = when (item.approvalStatus) {
                        PartApprovalStatus.APPROVED -> MaterialTheme.colorScheme.onPrimaryContainer
                        PartApprovalStatus.REJECTED -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onTertiaryContainer
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${item.itemName} (${item.erpnextItemCode})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(shape = RoundedCornerShape(999.dp), color = statusColor) {
                                    Text(
                                        text = item.approvalStatus.wireName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = statusTextColor,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Text(
                                text = "${fmtQty(item.qty)} ${item.uom} × KES ${fmtMoney(item.dashboardUnitPrice)} • ${item.coverageType.wireName} • Billable: KES ${fmtMoney(item.lineSubtotal)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            item.rejectionReason?.let { reason ->
                                Text(
                                    text = "Rejection reason: $reason",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (item.approvalStatus == PartApprovalStatus.PENDING_APPROVAL) {
                                val expanded = activeApprovalLineId == item.partOrderLineId
                                TextButton(
                                    onClick = {
                                        activeApprovalLineId = if (expanded) null else item.partOrderLineId
                                    },
                                ) {
                                    Text(if (expanded) "Close Supervisor Action" else "Supervisor / Inventory Review")
                                }
                                if (expanded) {
                                    HorizontalDivider()
                                    Text(
                                        text = "Delivery Pricing Mode (starts timer immediately on approval):",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        DeliveryPricingMode.entries.forEach { mode ->
                                            FilterChip(
                                                selected = approvalPricingMode == mode,
                                                onClick = { approvalPricingMode = mode },
                                                label = { Text(mode.displayLabel) },
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        OutlinedTextField(
                                            value = approvalRateInput,
                                            onValueChange = { approvalRateInput = it },
                                            label = {
                                                Text(
                                                    if (approvalPricingMode == DeliveryPricingMode.FIXED_FEE) {
                                                        "Fixed Fee (KES)"
                                                    } else {
                                                        "Rate / Hr (KES)"
                                                    },
                                                )
                                            },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (approvalPricingMode == DeliveryPricingMode.FLAT_PLUS_PER_HOUR) {
                                            OutlinedTextField(
                                                value = approvalBaseFeeInput,
                                                onValueChange = { approvalBaseFeeInput = it },
                                                label = { Text("Base Fee (KES)") },
                                                singleLine = true,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            onApproveAdditionalPart(
                                                item.partOrderLineId,
                                                approvalPricingMode,
                                                approvalRateInput.toDoubleOrNull() ?: 1500.0,
                                                if (approvalPricingMode == DeliveryPricingMode.FLAT_PLUS_PER_HOUR) {
                                                    approvalBaseFeeInput.toDoubleOrNull() ?: 0.0
                                                } else {
                                                    0.0
                                                },
                                            )
                                            activeApprovalLineId = null
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Approve & Start Delivery Timer")
                                    }
                                    OutlinedTextField(
                                        value = rejectionReasonInput,
                                        onValueChange = { rejectionReasonInput = it },
                                        label = { Text("Rejection Reason (if declining)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            onRejectAdditionalPart(item.partOrderLineId, rejectionReasonInput)
                                            rejectionReasonInput = ""
                                            activeApprovalLineId = null
                                        },
                                        enabled = rejectionReasonInput.trim().length >= 3,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Reject Request")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartDeliveryTimersCard(
    partOrderItems: List<JobPartOrderItem>,
    deliveryTimers: List<AdditionalPartDeliveryTimer>,
    liveDeliveryElapsedByTimerId: Map<String, Long>,
    defaultReceiverName: String,
    onStopDeliveryTimer: (String, String, Boolean, String?) -> Unit,
) {
    val itemById = partOrderItems.associateBy { it.partOrderLineId }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Site-Gated Part Delivery Timers (${deliveryTimers.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Delivery timers run continuously from approval and CANNOT stop until site geolocation matches within geofence (anti-mock GPS enforced).",
                style = MaterialTheme.typography.bodySmall,
            )

            deliveryTimers.forEach { timer ->
                val linked = itemById[timer.partOrderLineId]
                val elapsedMs = liveDeliveryElapsedByTimerId[timer.deliveryTimerId] ?: timer.elapsedDeliveryMs
                var receiverName by remember(timer.deliveryTimerId) {
                    mutableStateOf(timer.receivedByName ?: defaultReceiverName)
                }
                var showAdminOverride by remember(timer.deliveryTimerId) { mutableStateOf(false) }
                var overrideReason by remember(timer.deliveryTimerId) { mutableStateOf("") }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = linked?.let { "${it.itemName} (${it.erpnextItemCode})" }
                                    ?: "Part Line ${timer.partOrderLineId}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (timer.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                },
                            ) {
                                Text(
                                    text = timer.timerStatus.wireName,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Text(
                            text = "Delivery Elapsed: ${TravelExpenseEvaluator.formatDurationHms(elapsedMs)}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )

                        Text(
                            text = "Pricing: ${timer.deliveryPricingMode.displayLabel} @ KES ${fmtMoney(timer.deliveryRate)}" +
                                (if (timer.deliveryBaseFee > 0.0) " (+ KES ${fmtMoney(timer.deliveryBaseFee)} base)" else "") +
                                " • Site Geofence: ${timer.geofenceRadiusM.toInt()}m",
                            style = MaterialTheme.typography.bodySmall,
                        )

                        if (timer.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE) {
                            if (!timer.siteGeoMatched && (timer.distanceToSiteM != null || timer.isMockLocation)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    val msg = when {
                                        timer.isMockLocation -> "Blocked: Mock GPS detected — disable mock location provider to stop delivery timer."
                                        timer.distanceToSiteM != null -> "Blocked: ${timer.distanceToSiteM.toInt()}m from target site (limit ${timer.geofenceRadiusM.toInt()}m) — move inside site geofence to stop timer."
                                        else -> "Blocked: Site geolocation sync match required before stopping timer."
                                    }
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(8.dp),
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = receiverName,
                                onValueChange = { receiverName = it },
                                label = { Text("Received at Site By") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Button(
                                onClick = {
                                    onStopDeliveryTimer(timer.deliveryTimerId, receiverName, false, null)
                                },
                                enabled = receiverName.trim().length >= 2,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Verify Site Geo & Stop Delivery Timer")
                            }

                            TextButton(onClick = { showAdminOverride = !showAdminOverride }) {
                                Text(
                                    if (showAdminOverride) {
                                        "Hide Supervisor Geo-Override"
                                    } else {
                                        "GPS / Signal Issue? Supervisor Geo-Override"
                                    },
                                )
                            }

                            if (showAdminOverride) {
                                OutlinedTextField(
                                    value = overrideReason,
                                    onValueChange = { overrideReason = it },
                                    label = { Text("Documented Override Reason (min 5 chars)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(
                                    onClick = {
                                        onStopDeliveryTimer(
                                            timer.deliveryTimerId,
                                            receiverName,
                                            true,
                                            overrideReason.trim(),
                                        )
                                        showAdminOverride = false
                                        overrideReason = ""
                                    },
                                    enabled = receiverName.trim().length >= 2 && overrideReason.trim().length >= 5,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Stop Timer with Audited Admin Override")
                                }
                            }
                        } else if (timer.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Site Geo Matched ✓ • Received by ${timer.receivedByName ?: "Site Team"} • Delivery Charge: KES ${fmtMoney(timer.deliveryBillableAmount)} added to Job Card total.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun fmtMoney(amount: Double): String = String.format(Locale.US, "%,.2f", amount)
private fun fmtQty(qty: Double): String = if (qty % 1.0 == 0.0) qty.toInt().toString() else String.format(Locale.US, "%.2f", qty)
