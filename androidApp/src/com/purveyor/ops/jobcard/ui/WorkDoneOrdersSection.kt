package com.purveyor.ops.jobcard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobWorkDoneItem
import com.purveyor.ops.jobcard.domain.WorkDoneApprovalStatus
import com.purveyor.ops.jobcard.domain.WorkDoneCompletionStatus
import com.purveyor.ops.jobcard.domain.WorkDoneEvaluator
import com.purveyor.ops.jobcard.domain.WorkDoneOriginType
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.ui.PurveyorBackHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private val WorkLockedPurple = Color(0xFF4338CA)
private val WorkApprovedGreen = Color(0xFF15803D)
private val WorkPendingAmber = Color(0xFFB45309)
private val WorkRejectedRed = Color(0xFFB91C1C)

private enum class WorkPhotoTargetMode {
    COMPLETE_ITEM,
    EVIDENCE_FOR_NEW_REQUEST,
}

/**
 * Locked Pre-Departure Work Done, Dashboard-Priced Additional Work Orders, and
 * Photo-Gated Work Completion UI section.
 *
 * Key invariants enforced in UI:
 * - Pre-Departure Baseline tasks are READ-ONLY after Pre-Site Checklist lock (no edit/delete/price fields).
 * - Additional Work Done order form has NO price/unit_rate field (pricing is Dashboard-only upon approval).
 * - The ONLY way a technician can mark any task Completed is by capturing or selecting a completion photo.
 */
@Composable
fun WorkDoneOrdersSection(
    job: JobCard,
    preDepartureLocked: Boolean,
    workDoneOrders: List<JobWorkDoneItem>,
    allowPhotoCompletion: Boolean = true,
    onRequestAdditionalWorkOrder: (
        title: String,
        description: String,
        category: String,
        qty: Double,
        evidencePhotoId: String?,
        evidencePhotoUri: String?,
    ) -> Unit,
    onCompleteWorkDoneWithPhoto: (
        workItemId: String,
        completionPhotoId: String,
        completionPhotoLocalUri: String,
    ) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showRequestForm by remember { mutableStateOf(false) }
    PurveyorBackHandler(isBackEnabled = showRequestForm) { showRequestForm = false }
    var reqTitle by remember { mutableStateOf("") }
    var reqDesc by remember { mutableStateOf("") }
    var reqCategory by remember { mutableStateOf("Corrective") }
    var reqQtyText by remember { mutableStateOf("1") }
    var reqEvidencePhotoId by remember { mutableStateOf<String?>(null) }
    var reqEvidencePhotoUri by remember { mutableStateOf<String?>(null) }

    var pendingPhotoMode by remember { mutableStateOf(WorkPhotoTargetMode.COMPLETE_ITEM) }
    var pendingWorkItemId by remember { mutableStateOf<String?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    var photoStatusNote by remember { mutableStateOf<String?>(null) }

    fun deliverCapturedPhoto(localPath: String) {
        val photoId = "wd-photo-${UUID.randomUUID().toString().take(8)}"
        when (pendingPhotoMode) {
            WorkPhotoTargetMode.COMPLETE_ITEM -> {
                val targetId = pendingWorkItemId ?: return
                pendingWorkItemId = null
                onCompleteWorkDoneWithPhoto(targetId, photoId, localPath)
                photoStatusNote = "Completion photo attached ($photoId)."
            }
            WorkPhotoTargetMode.EVIDENCE_FOR_NEW_REQUEST -> {
                reqEvidencePhotoId = photoId
                reqEvidencePhotoUri = localPath
                photoStatusNote = "Fault evidence photo attached ($photoId)."
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            scope.launch {
                val compressed = withContext(Dispatchers.IO) {
                    BackendMediaClient.compressImageFileInPlace(file)
                }
                deliverCapturedPhoto(compressed)
            }
        } else {
            photoStatusNote = "Camera capture cancelled — completion requires a photo."
        }
    }

    fun launchWorkCamera() {
        runCatching {
            val captureTarget = BackendMediaClient.createCameraCaptureTarget(
                context = context,
                assetId = job.assetId.ifBlank { job.jobCardNo },
            )
            pendingCameraFile = captureTarget.first
            takePictureLauncher.launch(captureTarget.second)
        }.onFailure { err ->
            photoStatusNote = "Camera error: ${err.message}"
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchWorkCamera()
        } else {
            photoStatusNote = "Camera permission denied — use Gallery to attach completion photo."
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        val dest = File(
                            BackendMediaClient.photoCacheDir(context),
                            "wd_gal_${System.currentTimeMillis()}.jpg",
                        )
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { out -> input.copyTo(out) }
                        }
                        if (dest.exists() && dest.length() > 0L) {
                            BackendMediaClient.compressImageFileInPlace(dest)
                        } else {
                            uri.toString()
                        }
                    }.getOrElse { uri.toString() }
                }
                deliverCapturedPhoto(copied)
            }
        }
    }

    fun triggerCameraFor(mode: WorkPhotoTargetMode, workItemId: String? = null) {
        pendingPhotoMode = mode
        pendingWorkItemId = workItemId
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            launchWorkCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun triggerGalleryFor(mode: WorkPhotoTargetMode, workItemId: String? = null) {
        pendingPhotoMode = mode
        pendingWorkItemId = workItemId
        galleryPickerLauncher.launch("image/*")
    }

    val baselineItems = workDoneOrders.filter { it.originType == WorkDoneOriginType.PRE_DEPARTURE_BASELINE }
    val additionalItems = workDoneOrders.filter { it.originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER }
    val totals = WorkDoneEvaluator.computeAuthoritativeTotals(workDoneOrders)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Pre-Departure Baseline Work Done (Read-Only Scope & Dashboard Price)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(
                1.dp,
                if (preDepartureLocked) WorkLockedPurple.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Work Done Scope (Photo-Gated)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Completed: ${totals.completedCount}/${totals.totalCount} photo-verified",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Surface(
                        color = if (preDepartureLocked) WorkLockedPurple.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = if (preDepartureLocked) "LOCKED READ-ONLY" else "PRE-DEPARTURE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (preDepartureLocked) WorkLockedPurple else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                if (!photoStatusNote.isNullOrBlank()) {
                    Text(
                        text = photoStatusNote!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = WorkApprovedGreen,
                    )
                }

                if (baselineItems.isEmpty() && job.workDoneItems.isEmpty()) {
                    Text(
                        text = "No baseline Work Done tasks configured on Dashboard yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (baselineItems.isEmpty()) {
                    // Pre-lock preview of Dashboard-staged planned tasks before Pre-Site Checklist confirmation
                    job.workDoneItems.forEach { w ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = w.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Qty ${w.qty} • ${w.coverageReason.wireName} • Locks on Pre-Site Confirm",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    baselineItems.forEach { item ->
                        WorkDoneOrderRowCard(
                            item = item,
                            allowPhotoCompletion = allowPhotoCompletion,
                            onCompleteWithCamera = { triggerCameraFor(WorkPhotoTargetMode.COMPLETE_ITEM, item.workItemId) },
                            onCompleteWithGallery = { triggerGalleryFor(WorkPhotoTargetMode.COMPLETE_ITEM, item.workItemId) },
                        )
                    }
                }
            }
        }

        // 2. Additional Work Done Orders (Dashboard Approval & Pricing — NO Price Input on Mobile!)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Additional Work Done Orders",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Pricing is set exclusively on the Dashboard upon Admin/Supervisor approval.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = { showRequestForm = !showRequestForm },
                    ) {
                        Text(if (showRequestForm) "Close" else "+ Request")
                    }
                }

                if (showRequestForm) {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = reqTitle,
                        onValueChange = { reqTitle = it },
                        label = { Text("Additional Work Title *") },
                        placeholder = { Text("e.g., Replace corroded pressure switch") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = reqDesc,
                        onValueChange = { reqDesc = it },
                        label = { Text("Fault / Scope Description") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = reqCategory,
                            onValueChange = { reqCategory = it },
                            label = { Text("Category") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = reqQtyText,
                            onValueChange = { reqQtyText = it },
                            label = { Text("Qty") },
                            modifier = Modifier.weight(0.6f),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                    }

                    // Optional fault/evidence photo for Dashboard reviewer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { triggerCameraFor(WorkPhotoTargetMode.EVIDENCE_FOR_NEW_REQUEST) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Camera Fault Photo")
                        }
                        OutlinedButton(
                            onClick = { triggerGalleryFor(WorkPhotoTargetMode.EVIDENCE_FOR_NEW_REQUEST) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Gallery Photo")
                        }
                    }
                    if (!reqEvidencePhotoId.isNullOrBlank()) {
                        Text(
                            text = "Evidence photo attached: $reqEvidencePhotoId",
                            style = MaterialTheme.typography.labelSmall,
                            color = WorkApprovedGreen,
                        )
                    }

                    Button(
                        onClick = {
                            val qty = reqQtyText.toDoubleOrNull()?.coerceAtLeast(0.01) ?: 1.0
                            onRequestAdditionalWorkOrder(
                                reqTitle,
                                reqDesc,
                                reqCategory,
                                qty,
                                reqEvidencePhotoId,
                                reqEvidencePhotoUri,
                            )
                            reqTitle = ""
                            reqDesc = ""
                            reqQtyText = "1"
                            reqEvidencePhotoId = null
                            reqEvidencePhotoUri = null
                            showRequestForm = false
                        },
                        enabled = reqTitle.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Submit for Dashboard Approval & Pricing")
                    }
                }

                if (additionalItems.isEmpty()) {
                    Text(
                        text = "No additional on-site work orders requested.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    additionalItems.forEach { item ->
                        WorkDoneOrderRowCard(
                            item = item,
                            allowPhotoCompletion = allowPhotoCompletion,
                            onCompleteWithCamera = { triggerCameraFor(WorkPhotoTargetMode.COMPLETE_ITEM, item.workItemId) },
                            onCompleteWithGallery = { triggerGalleryFor(WorkPhotoTargetMode.COMPLETE_ITEM, item.workItemId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkDoneOrderRowCard(
    item: JobWorkDoneItem,
    allowPhotoCompletion: Boolean,
    onCompleteWithCamera: () -> Unit,
    onCompleteWithGallery: () -> Unit,
) {
    val isCompleted = item.completionStatus == WorkDoneCompletionStatus.COMPLETED
    val statusColor = when {
        isCompleted -> WorkApprovedGreen
        item.approvalStatus == WorkDoneApprovalStatus.REJECTED -> WorkRejectedRed
        item.approvalStatus == WorkDoneApprovalStatus.PENDING_APPROVAL -> WorkPendingAmber
        else -> WorkLockedPurple
    }
    val statusLabel = when {
        isCompleted -> "Completed with Photo ✓"
        item.originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER -> item.approvalStatus.displayLabel
        else -> "Locked • Pending Photo"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.25f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (item.description.isNotBlank() && item.description != item.title) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val scopeSummary = when {
                item.approvalStatus == WorkDoneApprovalStatus.PENDING_APPROVAL ->
                    "Qty ${item.qty} • ${item.coverageType.wireName} • Awaiting Dashboard Approval"
                item.approvalStatus == WorkDoneApprovalStatus.REJECTED ->
                    "Qty ${item.qty} • ${item.coverageType.wireName} • Rejected"
                else ->
                    "Qty ${item.qty} • ${item.coverageType.wireName} • Approved Scope"
            }
            Text(
                text = scopeSummary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!item.rejectionReason.isNullOrBlank()) {
                Text(
                    text = "Rejection Note: ${item.rejectionReason}",
                    style = MaterialTheme.typography.labelSmall,
                    color = WorkRejectedRed,
                )
            }

            if (isCompleted) {
                Text(
                    text = "✓ After-Work Photo Verified (${item.completionPhotoId ?: "attached"}) • Read-Only",
                    style = MaterialTheme.typography.labelSmall,
                    color = WorkApprovedGreen,
                    fontWeight = FontWeight.Medium,
                )
            } else if (allowPhotoCompletion) {
                Spacer(Modifier.height(2.dp))
                val canComplete = item.canTechnicianCompleteWithPhoto
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onCompleteWithCamera,
                        enabled = canComplete,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = WorkApprovedGreen),
                    ) {
                        Text("Complete w/ Camera")
                    }
                    OutlinedButton(
                        onClick = onCompleteWithGallery,
                        enabled = canComplete,
                        modifier = Modifier.weight(0.9f),
                    ) {
                        Text("Complete w/ Gallery")
                    }
                }
                if (!canComplete) {
                    Text(
                        text = if (item.approvalStatus == WorkDoneApprovalStatus.REJECTED) {
                            "Rejected on Dashboard — cannot be completed."
                        } else {
                            "Photo completion unlocks once Dashboard Admin approves this work order."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = WorkPendingAmber,
                    )
                }
            }
        }
    }
}
