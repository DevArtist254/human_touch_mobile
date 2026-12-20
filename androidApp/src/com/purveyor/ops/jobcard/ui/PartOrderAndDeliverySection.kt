package com.purveyor.ops.jobcard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
import com.purveyor.ops.ui.PurveyorBackHandler
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorFontFamily
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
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
    onUpdateBaselineQty: (partOrderLineId: String, newQty: Double) -> Unit = { _, _ -> },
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
        // 1. Preloaded Pre-Departure Baseline Parts Card (quantity-only editing)
        PreDepartureBaselineCard(
            preDepartureLocked = preDepartureLocked,
            baselineItems = baselineItems,
            allowBaselineEditing = allowBaselineStaging,
            onUpdateBaselineQty = onUpdateBaselineQty,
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

@Composable
private fun PreDepartureBaselineCard(
    preDepartureLocked: Boolean,
    baselineItems: List<JobPartOrderItem>,
    allowBaselineEditing: Boolean,
    onUpdateBaselineQty: (String, Double) -> Unit,
) {
    val shortfallCount = baselineItems.count { it.hasShortfall }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = PurveyorBrandColors.Canvas),
        border = BorderStroke(
            width = 1.5.dp,
            color = PurveyorBrandColors.NavInactiveBlue,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Pre-Departure Part Order (${baselineItems.size})",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = PurveyorBrandColors.NavInactiveBlue,
                ) {
                    Text(
                        text = if (preDepartureLocked) "LOCKED" else "DRAFT",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Text(
                text = if (preDepartureLocked) {
                    "Baseline parts were locked upon Pre-Site Checklist confirmation. Direct edits are blocked — any shortfall below ordered quantities automatically triggered a Parts Request to Inventory."
                } else {
                    "Preloaded from the dispatched Job Card. Adjust only the baseline quantity staged for departure — any shortfall below ordered quantity triggers an Inventory Parts Request on confirmation."
                },
                fontFamily = PurveyorFontFamily,
                fontSize = 11.5.sp,
                color = PurveyorBrandColors.Charcoal,
            )

            if (baselineItems.isEmpty()) {
                Text(
                    text = "No parts were pre-ordered on this Job Card.",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.sp,
                    color = PurveyorBrandColors.Muted,
                )
            } else {
                baselineItems.forEach { item ->
                    PreloadedBaselinePartRow(
                        item = item,
                        canEditQty = allowBaselineEditing && !preDepartureLocked && item.lockState != PartOrderLockState.LOCKED_READ_ONLY,
                        onUpdateQty = { newQty -> onUpdateBaselineQty(item.partOrderLineId, newQty) },
                    )
                }
            }

            if (shortfallCount > 0) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = PurveyorBrandColors.CrimsonSoft,
                    border = BorderStroke(1.dp, PurveyorBrandColors.Crimson.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (preDepartureLocked) {
                            "Inventory Request triggered for $shortfallCount shortfall part(s) where baseline was less than ordered."
                        } else {
                            "$shortfallCount part(s) below ordered quantity — confirming the Pre-Site Checklist will automatically submit a Parts Request to Inventory for the shortfall."
                        },
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.Crimson,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreloadedBaselinePartRow(
    item: JobPartOrderItem,
    canEditQty: Boolean,
    onUpdateQty: (Double) -> Unit,
) {
    var qtyText by remember(item.partOrderLineId) { mutableStateOf(fmtQty(item.qty)) }
    LaunchedEffect(item.qty) {
        val currentParsed = qtyText.toDoubleOrNull()
        if (currentParsed == null || kotlin.math.abs(currentParsed - item.qty) > 0.0001) {
            qtyText = fmtQty(item.qty)
        }
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = PurveyorBrandColors.CyanSoftContainer,
        border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = item.itemName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${item.erpnextItemCode} • ${item.uom} • ${item.coverageType.wireName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Ordered: ${fmtQty(item.orderedQty)} ${item.uom}  •  Baseline: ${fmtQty(item.qty)} ${item.uom}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (item.hasShortfall) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }

                if (canEditQty) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                val next = (item.qty - 1.0).coerceAtLeast(0.0)
                                qtyText = fmtQty(next)
                                onUpdateQty(next)
                            },
                            enabled = item.qty > 0.0,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("−", fontWeight = FontWeight.Bold)
                        }
                        OutlinedTextField(
                            value = qtyText,
                            onValueChange = { raw ->
                                val filtered = raw.filter { it.isDigit() || it == '.' }
                                if (filtered.count { it == '.' } <= 1) {
                                    qtyText = filtered
                                    val parsed = filtered.toDoubleOrNull()
                                    if (parsed != null && parsed >= 0.0) {
                                        onUpdateQty(parsed)
                                    } else if (filtered.isEmpty()) {
                                        onUpdateQty(0.0)
                                    }
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            ),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.width(68.dp),
                        )
                        OutlinedButton(
                            onClick = {
                                val next = item.qty + 1.0
                                qtyText = fmtQty(next)
                                onUpdateQty(next)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("+", fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = "${fmtQty(item.qty)} ${item.uom}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (item.hasShortfall) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (canEditQty) {
                            "Shortfall: ${fmtQty(item.shortfallQty)} ${item.uom} → Will auto-request Inventory on lock"
                        } else {
                            "Inventory Requested: ${fmtQty(item.shortfallQty)} ${item.uom} shortfall"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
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
    PurveyorBackHandler(isBackEnabled = showRequestForm) { showRequestForm = false }
    var itemCode by remember(jobCardId) { mutableStateOf("PART-SOL-VALVE") }
    var itemName by remember(jobCardId) { mutableStateOf("24V Brass Solenoid Valve") }
    var qtyInput by remember(jobCardId) { mutableStateOf("1") }
    var uomInput by remember(jobCardId) { mutableStateOf("Nos") }
    var photoRefInput by remember(jobCardId) { mutableStateOf("") }
    var coverage by remember(jobCardId) { mutableStateOf(CoverageReason.BILLABLE) }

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
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Next,
                        ),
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
                OutlinedTextField(
                    value = photoRefInput,
                    onValueChange = { photoRefInput = it },
                    label = { Text("Photo Attachment Ref (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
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
                            0.0,
                            0.0,
                            coverage,
                            photoRefInput.trim().takeIf { it.isNotBlank() },
                        )
                        showRequestForm = false
                    },
                    enabled = itemCode.isNotBlank() && itemName.isNotBlank(),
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
                                text = "${fmtQty(item.qty)} ${item.uom} • ${item.coverageType.wireName}",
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
                                Text(
                                    text = "Awaiting Dashboard / Inventory Manager approval & dispatch.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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
                            text = "Site-Gated Delivery Timer • Site Geofence: ${timer.geofenceRadiusM.toInt()}m",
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
                                    text = "Site Geo Matched ✓ • Received by ${timer.receivedByName ?: "Site Team"} • Delivery Confirmed.",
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

private fun fmtQty(qty: Double): String = if (qty % 1.0 == 0.0) qty.toInt().toString() else String.format(Locale.US, "%.2f", qty)
