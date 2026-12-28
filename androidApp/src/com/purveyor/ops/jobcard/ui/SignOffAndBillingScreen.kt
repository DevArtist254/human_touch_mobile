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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.purveyor.ops.ui.PurveyorBrandColors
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
        // Client Handover Mode Banner (Internal non-transport Purveyor pricing is NEVER shown on the technician app)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = if (clientPrivacyMode) PurveyorBrandColors.Cyan else PurveyorBrandColors.SoftCardSurface,
            border = if (clientPrivacyMode) null else BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Client Handover Mode",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (clientPrivacyMode) Color.White else PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = if (clientPrivacyMode) {
                            "All pricing & transport receipts hidden — safe to hand device to client for sign-off."
                        } else {
                            "Internal company pricing is hidden by policy. Only operational scope & transport receipts are visible."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (clientPrivacyMode) PurveyorBrandColors.CyanInk else PurveyorBrandColors.Charcoal,
                    )
                }
                Switch(
                    checked = clientPrivacyMode,
                    onCheckedChange = onTogglePrivacyMode,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PurveyorBrandColors.CyanDark,
                        checkedTrackColor = Color.White,
                    ),
                )
            }
        }

        // Service Handover Summary
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = Color.White,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (clientPrivacyMode) "Client Service Handover Summary" else "Service Handover & Sign-Off Summary",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = PurveyorBrandColors.Ink,
                )
                ClientSiteAssetIdentityBlock(job)

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                Text(
                    text = "1. Verified Time on Site",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                Surface(
                    color = PurveyorBrandColors.CyanSoftContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Active: ${fmt2(costBreakdown.activeHours)}h · Break: ${fmt2(costBreakdown.breakHours)}h · Technicians: ${costBreakdown.technicianCount}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PurveyorBrandColors.CyanInk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }

                // Transport Exemption: Technician may review transport receipts & approved range when not handing device to client
                if (!clientPrivacyMode) {
                    val currency = costBreakdown.currency
                    HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                    Text(
                        text = "2. Transport to Site (Technician Expense)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    if (costBreakdown.transportMinAmount != null && costBreakdown.transportMaxAmount != null) {
                        val rangeStatus = when {
                            costBreakdown.transportOverrideApplied -> "Admin Override Applied"
                            costBreakdown.transportOutOfRange -> "Out of Allowed Range!"
                            else -> "Within Policy Range"
                        }
                        val outOfRange = costBreakdown.transportOutOfRange && !costBreakdown.transportOverrideApplied
                        Text(
                            text = "Allowed Range: ${fmtCurrency(costBreakdown.transportMinAmount, currency)} – ${fmtCurrency(costBreakdown.transportMaxAmount, currency)} ($rangeStatus)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (outOfRange) PurveyorBrandColors.Crimson else PurveyorBrandColors.EmeraldDark,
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
                            Text(
                                text = "Transport Zone: ${cfg.transportZoneRef.ifBlank { "Assigned Zone" }}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = PurveyorBrandColors.Charcoal,
                            )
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
                                label = { Text("Distance Travelled (km)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal,
                                    imeAction = ImeAction.Next,
                                ),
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
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal,
                                    imeAction = ImeAction.Next,
                                ),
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
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val travelReceipts = job.travelSession?.receipts.orEmpty()
                    val transportDisplayAmount = if (travelReceipts.isNotEmpty()) {
                        job.travelSession?.totalReceiptsAmount ?: cfg.actualReceiptCost
                    } else {
                        costBreakdown.transportTotal
                    }
                    Text(
                        text = "Transport Receipts Total (${travelReceipts.size}): ${fmtCurrency(transportDisplayAmount, currency)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.CyanDark,
                    )
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                val completedOrders = workDoneOrders.filter { it.completionStatus == WorkDoneCompletionStatus.COMPLETED }
                if (completedOrders.isNotEmpty()) {
                    Text(
                        text = "Service Performed (${completedOrders.size}/${workDoneOrders.size} photo-verified tasks):",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    completedOrders.forEach { w ->
                        Text(
                            text = "• ${w.title} × ${w.qty} [${w.coverageType.wireName}] — Photo Verified ✓",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.EmeraldDark,
                        )
                    }
                } else {
                    Text(
                        text = "Service Performed (${job.workDoneItems.size} tasks):",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    job.workDoneItems.forEach { w ->
                        Text(
                            text = "• ${w.description} [${w.coverageReason.wireName}]",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                Text(
                    text = "Parts / Filters Replaced (${job.partsUsed.size}):",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                if (job.partsUsed.isEmpty()) {
                    Text("No replacement parts logged.", style = MaterialTheme.typography.bodySmall, color = PurveyorBrandColors.Muted)
                } else {
                    job.partsUsed.forEach { p ->
                        Text(
                            text = "• ${p.itemName} × ${p.qty} ${p.uom} [${p.coverageReason.wireName}]",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                val approvedAdditional = partOrderItems.filter {
                    it.originType == PartOrderOriginType.ADDITIONAL_REQUESTED &&
                        it.approvalStatus == PartApprovalStatus.APPROVED
                }
                if (approvedAdditional.isNotEmpty()) {
                    HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                    val arrivedCount = deliveryTimers.count { it.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE }
                    val inTransitCount = deliveryTimers.count { it.timerStatus == DeliveryTimerStatus.RUNNING_TO_SITE }
                    Text(
                        text = "Approved Additional Parts (${approvedAdditional.size}) · $arrivedCount arrived" +
                            (if (inTransitCount > 0) ", $inTransitCount in transit" else ""),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    approvedAdditional.forEach { p ->
                        Text(
                            text = "• ${p.itemName} × ${p.qty} ${p.uom} [${p.coverageType.wireName}]",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                if (job.preChecklistRecommendation.isNotBlank() || job.postChecklistRecommendation.isNotBlank()) {
                    HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                    Text(
                        text = "Technician Recommendations:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    if (job.preChecklistRecommendation.isNotBlank()) {
                        Text(
                            text = "• Pre-Site: ${job.preChecklistRecommendation.trim()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                    if (job.postChecklistRecommendation.isNotBlank()) {
                        Text(
                            text = "• Post-Site: ${job.postChecklistRecommendation.trim()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                Text(
                    text = "Commercial invoicing & internal rates are finalized automatically on the Purveyor Dashboard / ERPNext.",
                    style = MaterialTheme.typography.labelSmall,
                    color = PurveyorBrandColors.Muted,
                )
            }
        }

        // Dual Signature Pad 1: Technician Sign-Off
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.SoftCardSurface,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Technician Sign-Off",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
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
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.SoftCardSurface,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Client / Site Sign-Off",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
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
                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = "Complete Job Card & Sync to ERPNext",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
            if (job.status == JobCardStatus.SIGN_OFF) {
                OutlinedButton(
                    onClick = onSubmitPendingClientSignOff,
                    enabled = job.technicianSignoff != null,
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text(
                        text = "Client Unavailable → Submit Pending Client Sign-Off",
                        color = PurveyorBrandColors.CyanDark,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        } else {
            Surface(
                color = PurveyorBrandColors.MintCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, PurveyorBrandColors.Emerald.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Job Card Completed (${if (job.isSynced) "Synced to ERPNext" else "Pending Sync"})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.EmeraldDark,
                    modifier = Modifier.padding(14.dp),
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
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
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
                            color = PurveyorBrandColors.Ink,
                            style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }
            if (strokes.isEmpty() && currentStroke.isEmpty()) {
                Text(
                    text = if (capturedHash != null) "Signed ✓ ($capturedTimestamp)" else "Sign inside box with finger/stylus",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (capturedHash != null) PurveyorBrandColors.EmeraldDark else PurveyorBrandColors.Muted,
                    fontWeight = if (capturedHash != null) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { strokes.clear() }) {
            Text("Clear Pad", color = PurveyorBrandColors.Crimson, fontWeight = FontWeight.SemiBold)
        }
        Button(
            onClick = {
                val digest = hashStrokes(strokes)
                onSaveSignatureHash(digest)
            },
            colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = if (capturedHash != null) "Update Signature" else "Confirm Signature",
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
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
