package com.purveyor.ops.jobcard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purveyor.ops.jobcard.domain.AdditionalPartDeliveryTimer
import com.purveyor.ops.jobcard.domain.BillingConfig
import com.purveyor.ops.jobcard.domain.CostBreakdown
import com.purveyor.ops.jobcard.domain.DeliveryTimerStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobPartOrderItem
import com.purveyor.ops.jobcard.domain.JobWorkDoneItem
import com.purveyor.ops.jobcard.domain.PartApprovalStatus
import com.purveyor.ops.jobcard.domain.PartOrderOriginType
import com.purveyor.ops.jobcard.domain.TransportBillingMode
import com.purveyor.ops.jobcard.domain.WorkDoneCompletionStatus
import java.security.MessageDigest
import java.util.Locale

/**
 * Screen 7: Billing Breakdown (Time on Site, Transport to Site, Work Done + Parts),
 * Client Sign-Off Privacy Toggle, interactive Dual Signature Pads, and Pending Client Sign-Off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SignOffAndBillingScreen(
    job: JobCard,
    costBreakdown: CostBreakdown,
    clientPrivacyMode: Boolean,
    partOrderItems: List<JobPartOrderItem> = job.partOrderItems,
    deliveryTimers: List<AdditionalPartDeliveryTimer> = job.deliveryTimers,
    workDoneOrders: List<JobWorkDoneItem> = job.workDoneOrders,
    onTogglePrivacyMode: (Boolean) -> Unit,
    onUpdateBillingConfig: (BillingConfig) -> Unit,
    onCaptureTechnicianSignoff: (String, String) -> Unit,
    onCaptureClientSignoff: (String, String, String, String) -> Unit,
    onCompleteJobCard: () -> Unit,
    onSubmitPendingClientSignOff: () -> Unit,
) {
    val cfg = job.billingConfig
    var techName by remember(job.id) { mutableStateOf(job.technicianSignoff?.technicianName ?: "Field Technician") }
    var clientName by remember(job.id) { mutableStateOf(job.clientSignoff?.clientName.orEmpty()) }
    var clientCompany by remember(job.id) { mutableStateOf(job.clientSignoff?.company ?: job.clientName) }
    var clientPosition by remember(job.id) { mutableStateOf(job.clientSignoff?.positionTitle ?: "Plant Manager") }
    var sharedTripNote by remember(job.id) { mutableStateOf(cfg.sharedTripNote) }
    var distanceInput by remember(job.id) { mutableStateOf(cfg.distanceKm.toString()) }
    var receiptCostInput by remember(job.id) { mutableStateOf(cfg.actualReceiptCost.toString()) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Client Sign-Off Privacy Toggle Banner
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (clientPrivacyMode) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Client Sign-Off Privacy Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (clientPrivacyMode) {
                            "Internal rates & margins hidden — safe to hand device to client."
                        } else {
                            "Showing internal billing rates & breakdown for technician review."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = clientPrivacyMode, onCheckedChange = onTogglePrivacyMode)
            }
        }

        // Billing Breakdown Card (Hidden in Client Privacy Mode!)
        if (!clientPrivacyMode) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Itemized Billing Breakdown", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    ClientSiteAssetIdentityBlock(job)

                    val currency = costBreakdown.currency
                    HorizontalDivider()
                    Text("1. Time Spent on Site", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Active: ${fmt2(costBreakdown.activeHours)}h | Break: ${fmt2(costBreakdown.breakHours)}h | Billable: ${fmt2(costBreakdown.billableHours)}h",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "${costBreakdown.technicianCount} Tech(s) × ${fmt2(costBreakdown.technicianMultiplier)}x × ${fmtCurrency(costBreakdown.hourlyLaborRate, currency)}/hr = ${fmtCurrency(costBreakdown.timeOnSiteTotal, currency)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = cfg.includeBreakInBilling,
                            onCheckedChange = { include ->
                                onUpdateBillingConfig(
                                    cfg.copy(
                                        includeBreakInBilling = include,
                                        breakBillingApprovalNote = if (include) "Approved client standby wait" else null,
                                    ),
                                )
                            },
                        )
                        Text("Include Break time (requires explicit approval)", style = MaterialTheme.typography.bodySmall)
                    }

                    HorizontalDivider()
                    Text("2. Transport to Site", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (costBreakdown.transportMinAmount != null && costBreakdown.transportMaxAmount != null) {
                        val rangeStatus = when {
                            costBreakdown.transportOverrideApplied -> "Admin Override Applied"
                            costBreakdown.transportOutOfRange -> "Out of Allowed Range!"
                            else -> "Within Policy Range"
                        }
                        Text(
                            "Allowed Range: ${fmtCurrency(costBreakdown.transportMinAmount, currency)} – ${fmtCurrency(costBreakdown.transportMaxAmount, currency)} ($rangeStatus)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (costBreakdown.transportOutOfRange && !costBreakdown.transportOverrideApplied) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TransportBillingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = cfg.transportMode == mode,
                                onClick = { onUpdateBillingConfig(cfg.copy(transportMode = mode)) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                    when (cfg.transportMode) {
                        TransportBillingMode.ZONE_FLAT -> {
                            Text("Zone Flat Rate: ${fmtCurrency(cfg.zoneFlatRate, currency)}", style = MaterialTheme.typography.bodyMedium)
                        }
                        TransportBillingMode.DISTANCE -> {
                            OutlinedTextField(
                                value = distanceInput,
                                onValueChange = {
                                    distanceInput = it
                                    it.toDoubleOrNull()?.let { km ->
                                        onUpdateBillingConfig(cfg.copy(distanceKm = km))
                                    }
                                },
                                label = { Text("Distance (km) @ ${fmtCurrency(cfg.ratePerKm, currency)}/km") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        TransportBillingMode.ACTUAL_RECEIPT -> {
                            OutlinedTextField(
                                value = receiptCostInput,
                                onValueChange = {
                                    receiptCostInput = it
                                    it.toDoubleOrNull()?.let { amt ->
                                        onUpdateBillingConfig(cfg.copy(actualReceiptCost = amt))
                                    }
                                },
                                label = { Text("Actual Travel Receipt Total ($currency)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = sharedTripNote,
                        onValueChange = {
                            sharedTripNote = it
                            onUpdateBillingConfig(cfg.copy(sharedTripNote = it))
                        },
                        label = { Text("Multi-Stop / Shared Trip Note (Optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Transport Subtotal: ${fmtCurrency(costBreakdown.transportTotal, currency)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )

                    HorizontalDivider()
                    Text("3. Work Done + Parts / Consumables", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val completedWorkCount = workDoneOrders.count { it.completionStatus == WorkDoneCompletionStatus.COMPLETED }
                    val workSuffix = if (workDoneOrders.isNotEmpty()) " • $completedWorkCount/${workDoneOrders.size} Photo-Verified" else ""
                    Text(
                        "Billable Work Done: ${fmtCurrency(costBreakdown.workDoneBillableTotal, currency)} (Warranty/AMC/Goodwill covered: ${fmtCurrency(costBreakdown.workDoneCoveredTotal, currency)})$workSuffix",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Billable Parts Used: ${fmtCurrency(costBreakdown.partsBillableTotal, currency)} (Warranty/AMC/Goodwill covered: ${fmtCurrency(costBreakdown.partsCoveredTotal, currency)})",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (costBreakdown.additionalPartsBillableTotal > 0.0 || costBreakdown.additionalPartsCoveredTotal > 0.0) {
                        Text(
                            "Approved Additional Parts: ${fmtCurrency(costBreakdown.additionalPartsBillableTotal, currency)} (Covered: ${fmtCurrency(costBreakdown.additionalPartsCoveredTotal, currency)})",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (costBreakdown.partsBillableTotal > 0.0) {
                        Text(
                            "Consumables ERP Floor: ${fmtCurrency(costBreakdown.consumablesErpBaseTotal, currency)} • Upward Adjustment: +${fmtCurrency(costBreakdown.consumablesUpwardAdjustmentTotal, currency)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }

                    if (costBreakdown.deliveryBillableAmount > 0.0 || deliveryTimers.isNotEmpty()) {
                        HorizontalDivider()
                        val arrivedCount = deliveryTimers.count { it.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE }
                        val inTransitCount = deliveryTimers.count { it.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE }
                        Text("4. Additional Part Delivery Charge", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Part Delivery Fee: ${fmtCurrency(costBreakdown.deliveryBillableAmount, currency)} ($arrivedCount arrived" +
                                (if (inTransitCount > 0) ", $inTransitCount in transit" else "") + ")",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("ESTIMATED DRAFT INVOICE TOTAL", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(fmtCurrency(costBreakdown.grandTotal, currency), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        } else {
            // Client-Safe Service Summary (No internal rates, delivery fees, or margins exposed)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Client Service Handover Summary", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    ClientSiteAssetIdentityBlock(job)
                    val completedOrders = workDoneOrders.filter { it.completionStatus == WorkDoneCompletionStatus.COMPLETED }
                    if (completedOrders.isNotEmpty()) {
                        Text("Service Performed (${completedOrders.size} photo-verified tasks):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        completedOrders.forEach { w ->
                            Text("• ${w.title} × ${w.qty} [${w.coverageType.wireName}] — Photo Verified ✓", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text("Service Performed (${job.workDoneItems.size} tasks):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        job.workDoneItems.forEach { w ->
                            Text("• ${w.description} [${w.coverageReason.wireName}]", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Parts / Filters Replaced (${job.partsUsed.size}):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    job.partsUsed.forEach { p ->
                        Text("• ${p.itemName} × ${p.qty} ${p.uom} [${p.coverageReason.wireName}]", style = MaterialTheme.typography.bodySmall)
                    }
                    val approvedAdditional = partOrderItems.filter {
                        it.originType == PartOrderOriginType.ADDITIONAL_REQUESTED &&
                            it.approvalStatus == PartApprovalStatus.APPROVED
                    }
                    if (approvedAdditional.isNotEmpty()) {
                        Text("Approved Additional Parts Delivered (${approvedAdditional.size}):", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        approvedAdditional.forEach { p ->
                            Text("• ${p.itemName} × ${p.qty} ${p.uom} [${p.coverageType.wireName}]", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        // Dual Signature Pad 1: Technician Sign-Off
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Technician Sign-Off", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = techName,
                    onValueChange = { techName = it },
                    label = { Text("Technician Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SignaturePadBox(
                    capturedHash = job.technicianSignoff?.signatureHash,
                    capturedTimestamp = job.technicianSignoff?.signedAtIsoUtc,
                    onSaveSignatureHash = { hash -> onCaptureTechnicianSignoff(techName, hash) },
                )
            }
        }

        // Dual Signature Pad 2: Client Sign-Off
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Client / Site Sign-Off", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = clientName,
                    onValueChange = { clientName = it },
                    label = { Text("Client Signer Full Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = clientCompany,
                        onValueChange = { clientCompany = it },
                        label = { Text("Company") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = clientPosition,
                        onValueChange = { clientPosition = it },
                        label = { Text("Position / Title") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                SignaturePadBox(
                    capturedHash = job.clientSignoff?.signatureHash,
                    capturedTimestamp = job.clientSignoff?.signedAtIsoUtc,
                    onSaveSignatureHash = { hash ->
                        onCaptureClientSignoff(clientName, clientCompany, clientPosition, hash)
                    },
                )
            }
        }

        // Completion Actions
        if (job.status != JobCardStatus.COMPLETED) {
            Button(
                onClick = onCompleteJobCard,
                enabled = job.technicianSignoff != null && job.clientSignoff != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Complete Job Card & Sync to ERPNext")
            }
            if (job.status == JobCardStatus.SIGN_OFF) {
                OutlinedButton(
                    onClick = onSubmitPendingClientSignOff,
                    enabled = job.technicianSignoff != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Client Unavailable → Submit Pending Client Sign-Off")
                }
            }
        } else {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Job Card Completed (${if (job.isSynced) "Synced to ERPNext" else "Pending Sync"})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@Composable
private fun SignaturePadBox(
    capturedHash: String?,
    capturedTimestamp: String?,
    onSaveSignatureHash: (String) -> Unit,
) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }

    Surface(
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .height(120.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { start -> currentStroke = listOf(start) },
                        onDrag = { change, _ ->
                            change.consume()
                            currentStroke = currentStroke + change.position
                        },
                        onDragEnd = {
                            if (currentStroke.isNotEmpty()) {
                                strokes.add(currentStroke)
                                currentStroke = emptyList()
                            }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val allStrokes = strokes + listOf(currentStroke)
                allStrokes.forEach { pts ->
                    if (pts.size > 1) {
                        val path = Path().apply {
                            moveTo(pts.first().x, pts.first().y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                        }
                        drawPath(
                            path = path,
                            color = Color(0xFF102A43),
                            style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }
            if (strokes.isEmpty() && currentStroke.isEmpty()) {
                Text(
                    text = if (capturedHash != null) "Signed ✓ ($capturedTimestamp)" else "Sign inside box with finger/stylus",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = { strokes.clear() }) { Text("Clear Pad") }
        Button(
            onClick = {
                val digest = hashStrokes(strokes)
                onSaveSignatureHash(digest)
            },
        ) {
            Text(if (capturedHash != null) "Update Signature" else "Confirm Signature")
        }
    }
}

private fun hashStrokes(strokes: List<List<Offset>>): String {
    val raw = if (strokes.isEmpty()) {
        "signed-tap-${System.currentTimeMillis()}"
    } else {
        strokes.flatten().joinToString(";") { "${it.x.toInt()},${it.y.toInt()}" }
    }
    val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
    return bytes.joinToString("") { "%02x".format(it) }.take(32)
}

private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)

private fun fmtCurrency(value: Double, currency: String = "KES"): String =
    "$currency ${String.format(Locale.US, "%,.2f", value)}"
