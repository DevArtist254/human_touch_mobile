package com.purveyor.ops.inventory.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.purveyor.ops.inventory.domain.AttachmentUploadStatus
import com.purveyor.ops.inventory.domain.AttachmentVisibility
import com.purveyor.ops.inventory.domain.InventoryDecisionAction
import com.purveyor.ops.inventory.domain.InventoryFulfillmentMode
import com.purveyor.ops.inventory.domain.InventoryLineDecision
import com.purveyor.ops.inventory.domain.InventoryPartRequest
import com.purveyor.ops.inventory.domain.InventoryRequestStatus
import com.purveyor.ops.inventory.domain.InventoryRequestUrgency
import com.purveyor.ops.inventory.domain.JobAttachment
import com.purveyor.ops.inventory.domain.PhotoTag
import com.purveyor.ops.jobcard.domain.CoverageReason
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.ui.PurveyorBrandColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val InventoryAccent = PurveyorBrandColors.CyanDark
private val ApprovedGreen = PurveyorBrandColors.EmeraldDark
private val WarningAmber = PurveyorBrandColors.Amber
private val InternalOpsRed = PurveyorBrandColors.Crimson

/**
 * Multi-photo capture/attach composer sheet supporting tags, caption, automatic offline
 * compression queueing, and role-enforced visibility (`Shared_Asset_Thread` vs `Internal_Ops_Only`).
 */
@Composable
fun JobPhotoAttachmentSheet(
    viewModel: InventoryAndAttachmentsViewModel,
    assetId: String,
    jobCardId: String?,
    accessToken: String? = null,
    deviceId: String? = null,
    onDismiss: () -> Unit,
    onPhotosAttached: (List<JobAttachment>) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    var pickerMessage by remember { mutableStateOf<String?>(null) }
    var isProcessingMedia by remember { mutableStateOf(false) }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { saved ->
        val capturedFile = pendingCameraFile
        pendingCameraFile = null
        if (saved && capturedFile != null && capturedFile.exists() && capturedFile.length() > 0L) {
            isProcessingMedia = true
            pickerMessage = "Compressing captured photo..."
            scope.launch {
                val finalPath = withContext(Dispatchers.IO) {
                    BackendMediaClient.compressImageFileInPlace(capturedFile)
                }
                viewModel.addDraftPhotoUri(finalPath)
                pickerMessage = null
                isProcessingMedia = false
            }
        } else {
            capturedFile?.delete()
            if (!saved) {
                pickerMessage = null
            } else {
                pickerMessage = "Camera did not save a photo. Please try again."
            }
        }
    }

    fun launchSystemCamera() {
        runCatching {
            val (file, contentUri) = BackendMediaClient.createCameraCaptureTarget(context, assetId)
            pendingCameraFile = file
            pickerMessage = null
            takePictureLauncher.launch(contentUri)
        }.onFailure { err ->
            pendingCameraFile?.delete()
            pendingCameraFile = null
            pickerMessage = "Unable to open camera: ${err.message ?: "No camera app available"}"
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchSystemCamera()
        } else {
            pickerMessage = "Camera permission is required to capture a photo."
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        isProcessingMedia = true
        pickerMessage = "Preparing ${uris.size} gallery photo(s)..."
        scope.launch {
            val savedPaths = withContext(Dispatchers.IO) {
                uris.mapNotNull { pickedUri ->
                    BackendMediaClient.copyAndCompressGalleryUri(
                        context = context,
                        sourceUri = pickedUri,
                        assetId = assetId,
                    )
                }
            }
            savedPaths.forEach { viewModel.addDraftPhotoUri(it) }
            pickerMessage = if (savedPaths.isEmpty()) {
                "Could not read selected gallery image(s)."
            } else {
                null
            }
            isProcessingMedia = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(16.dp),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Attach Job Photos",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = "Asset $assetId" + (jobCardId?.let { " • Job $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Real Android Camera & Gallery triggers
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !isProcessingMedia,
                        onClick = {
                            val hasCamPerm = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.CAMERA,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasCamPerm) {
                                launchSystemCamera()
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Cyan,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Camera Capture", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        enabled = !isProcessingMedia,
                        onClick = {
                            runCatching {
                                pickerMessage = null
                                galleryPickerLauncher.launch("image/*")
                            }.onFailure { err ->
                                pickerMessage = "Unable to open gallery: ${err.message ?: "No picker found"}"
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("+ Add Gallery", color = PurveyorBrandColors.Ink)
                    }
                }

                pickerMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isProcessingMedia) InventoryAccent else InternalOpsRed,
                    )
                }

                if (state.draftPhotoUris.isNotEmpty()) {
                    Text(
                        text = "Selected Photos (${state.draftPhotoUris.size}) — compressed & ready to upload:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state.draftPhotoUris.forEach { uri ->
                        var thumbBitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
                        LaunchedEffect(uri) {
                            thumbBitmap = withContext(Dispatchers.IO) {
                                BackendMediaClient.loadPhotoBitmap(
                                    remoteUrl = null,
                                    localUri = uri,
                                    context = context,
                                    maxDimension = 320,
                                ).first
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                val bmp = thumbBitmap
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Draft photo preview",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Text("IMG", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Text(
                                text = uri.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { viewModel.removeDraftPhotoUri(uri) }) {
                                Text("Remove")
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Tap Camera Capture or + Add Gallery to select one or more photos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text("Photo Tag", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PhotoTag.entries.forEach { tag ->
                        FilterChip(
                            selected = state.selectedPhotoTag == tag,
                            onClick = { viewModel.selectPhotoTag(tag) },
                            label = { Text(tag.label) },
                        )
                    }
                }

                if (!state.viewerRole.isSingleAssetScoped) {
                    Text("Visibility", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AttachmentVisibility.entries.forEach { vis ->
                            FilterChip(
                                selected = state.selectedVisibility == vis,
                                onClick = { viewModel.selectVisibility(vis) },
                                label = { Text(vis.label) },
                            )
                        }
                    }
                    if (state.selectedVisibility == AttachmentVisibility.INTERNAL_OPS_ONLY) {
                        Text(
                            text = "Hidden from QR-scoped Operators & Client Signers (visible to Tech / Admin / Inventory only).",
                            style = MaterialTheme.typography.labelSmall,
                            color = InternalOpsRed,
                        )
                    }
                }

                OutlinedTextField(
                    value = state.photoCaption,
                    onValueChange = { viewModel.updatePhotoCaption(it) },
                    label = { Text("Caption (e.g., Cracked pressure housing or hardware receipt)") },
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    enabled = state.draftPhotoUris.isNotEmpty() && !isProcessingMedia,
                    onClick = {
                        val queued = viewModel.submitDraftPhotos(
                            assetId = assetId,
                            jobCardId = jobCardId,
                            accessToken = accessToken,
                            deviceId = deviceId,
                            autoSync = true,
                        )
                        onPhotosAttached(queued)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Emerald,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (isProcessingMedia) "Processing Photo..." else "Attach & Queue Upload",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/**
 * Full-screen pinch-to-zoom & pan image inspection viewer shared across Asset Chat,
 * Job Card Photo Gallery, and the Inventory Manager queue.
 */
@Composable
fun ZoomableImageViewerDialog(
    attachment: JobAttachment,
    accessToken: String? = null,
    deviceId: String? = null,
    isVideoOverride: Boolean = false,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isVideo = remember(attachment.attachmentId, attachment.remoteUrl, attachment.localFileUri, isVideoOverride) {
        isVideoOverride || BackendMediaClient.isVideoFileOrUrl(
            uriOrPath = attachment.localFileUri ?: attachment.remoteUrl ?: attachment.thumbnailUrl,
            attachmentId = attachment.attachmentId,
        )
    }
    var scale by remember(attachment.attachmentId) { mutableFloatStateOf(1f) }
    var offset by remember(attachment.attachmentId) { mutableStateOf(Offset.Zero) }
    var loadedBitmap by remember(attachment.attachmentId, attachment.remoteUrl) { mutableStateOf<Bitmap?>(null) }
    var playableVideoFile by remember(attachment.attachmentId, attachment.remoteUrl) { mutableStateOf<File?>(null) }
    var isLoadingRemote by remember(attachment.attachmentId, attachment.remoteUrl) { mutableStateOf(true) }
    var loadSourceLabel by remember(attachment.attachmentId, attachment.remoteUrl) {
        mutableStateOf(if (isVideo) "Loading video clip..." else "Loading from backend volume...")
    }

    LaunchedEffect(attachment.attachmentId, attachment.remoteUrl, attachment.localFileUri, accessToken) {
        isLoadingRemote = true
        if (isVideo) {
            val videoFile = withContext(Dispatchers.IO) {
                BackendMediaClient.resolvePlayableVideoFile(
                    remoteUrl = attachment.remoteUrl ?: attachment.thumbnailUrl,
                    attachmentId = attachment.attachmentId,
                    localUri = attachment.localFileUri,
                    compressedUri = attachment.compressedFileUri,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                )
            }
            playableVideoFile = videoFile
            loadSourceLabel = if (videoFile != null) {
                "Video Clip (${(videoFile.length() / 1024L).coerceAtLeast(1L)} KB)"
            } else {
                attachment.remoteUrl ?: attachment.localFileUri ?: "Video clip unavailable"
            }
        } else {
            val resolved = withContext(Dispatchers.IO) {
                BackendMediaClient.loadPhotoBitmap(
                    remoteUrl = attachment.remoteUrl ?: attachment.thumbnailUrl,
                    attachmentId = attachment.attachmentId,
                    localUri = attachment.localFileUri,
                    compressedUri = attachment.compressedFileUri,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                    maxDimension = 2000,
                )
            }
            loadedBitmap = resolved.first
            loadSourceLabel = resolved.second
        }
        isLoadingRemote = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0E141B),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${attachment.photoTag.label}${if (isVideo) " Video" else ""} • ${attachment.assetId}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = if (isVideo) {
                                "${attachment.visibility.label} • ${attachment.uploadStatus.label} • 30s Work Done Clip"
                            } else {
                                "${attachment.visibility.label} • ${attachment.uploadStatus.label} • Zoom ${String.format(Locale.US, "%.1fx", scale)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFB0BEC5),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!isVideo) {
                            OutlinedButton(
                                onClick = {
                                    scale = 1f
                                    offset = Offset.Zero
                                },
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)),
                            ) {
                                Text("Reset", color = Color.White)
                            }
                        }
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PurveyorBrandColors.Cyan,
                                contentColor = Color.White,
                            ),
                        ) { Text("Close") }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1A2430), RoundedCornerShape(10.dp))
                        .then(
                            if (isVideo) {
                                Modifier
                            } else {
                                Modifier
                                    .pointerInput(attachment.attachmentId) {
                                        detectTransformGestures { _, pan, zoom, _ ->
                                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                            scale = nextScale
                                            offset = if (nextScale > 1f) {
                                                Offset(offset.x + pan.x, offset.y + pan.y)
                                            } else {
                                                Offset.Zero
                                            }
                                        }
                                    }
                                    .pointerInput(attachment.attachmentId) {
                                        detectTapGestures(
                                            onDoubleTap = {
                                                if (scale > 1.2f) {
                                                    scale = 1f
                                                    offset = Offset.Zero
                                                } else {
                                                    scale = 2.5f
                                                }
                                            },
                                        )
                                    }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = loadedBitmap
                    val videoFile = playableVideoFile
                    if (isLoadingRemote) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(color = PurveyorBrandColors.Cyan)
                            Text(
                                text = if (isVideo) "Loading video clip from backend volume..." else "Loading photo from backend volume...",
                                color = Color(0xFFB0BEC5),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else if (isVideo && videoFile != null) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    val controller = MediaController(ctx)
                                    controller.setAnchorView(this)
                                    setMediaController(controller)
                                    setVideoPath(videoFile.absolutePath)
                                    setOnPreparedListener { mp ->
                                        mp.isLooping = false
                                        start()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = attachment.caption.ifBlank { attachment.photoTag.label },
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp)
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y,
                                ),
                        )
                    } else {
                        Surface(
                            modifier = Modifier
                                .padding(24.dp)
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y,
                                ),
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E293B),
                            border = BorderStroke(1.dp, PurveyorBrandColors.Cyan.copy(alpha = 0.45f)),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "[ ${attachment.photoTag.label.uppercase(Locale.US)} ${if (isVideo) "VIDEO" else "PHOTO"} ]",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = PurveyorBrandColors.Cyan,
                                )
                                Text(
                                    text = attachment.caption.ifBlank { "No caption" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White,
                                )
                                Text(
                                    text = loadSourceLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF90A4AE),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (isVideo) {
                                        "Video clip will play once synced."
                                    } else {
                                        "Size: ${attachment.fileSizeBytes} B • Pinch or double-tap to zoom"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFB0BEC5),
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "${attachment.caption.ifBlank { attachment.photoTag.label }} • $loadSourceLabel • By ${attachment.uploadedById} (${attachment.uploadedByRole})",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB0BEC5),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Parts / Inventory request sheet launched from a Job Card or Job Card chat thread.
 * Supports searching the local Room ERPNext item catalog, adding custom unlisted items,
 * selecting urgency/fulfillment mode, and attaching reference photos of damaged parts.
 */
@Composable
fun RequestInventorySheet(
    viewModel: InventoryAndAttachmentsViewModel,
    jobCardId: String,
    assetId: String,
    accessToken: String? = null,
    deviceId: String? = null,
    onDismiss: () -> Unit,
    onRequestSubmitted: (InventoryPartRequest) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    var customItemName by remember { mutableStateOf("") }
    var customItemUom by remember { mutableStateOf("Nos") }
    var showInlinePhotoSheet by remember { mutableStateOf(false) }

    val jobPhotos = state.attachments.filter { it.assetId == assetId }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(14.dp),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Canvas,
            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Request Parts from Inventory",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = "Job $jobCardId • Asset $assetId",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Muted,
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Search local ERPNext catalog
                OutlinedTextField(
                    value = state.catalogQuery,
                    onValueChange = { viewModel.updateCatalogQuery(it) },
                    label = { Text("Search ERPNext Parts Catalog (e.g., Membrane, Sand, Brass)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.catalogResults.take(5).forEach { item ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.SoftCardSurface,
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.itemName,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = PurveyorBrandColors.Ink,
                                    )
                                    Text(
                                        "${item.itemCode} • Stock hint: ${item.stockQtyHint.toInt()} ${item.uom}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PurveyorBrandColors.Muted,
                                    )
                                }
                                Button(
                                    onClick = { viewModel.addCatalogItemToDraft(item) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.Cyan,
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Text("+ Add", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)

                // Custom / Unlisted Item fallback
                Text(
                    "Add Custom / Unlisted Item",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = PurveyorBrandColors.Ink,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = customItemName,
                        onValueChange = { customItemName = it },
                        label = { Text("Custom part description") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = customItemUom,
                        onValueChange = { customItemUom = it },
                        label = { Text("UOM") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(0.24f),
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (customItemName.isNotBlank()) {
                            viewModel.addCustomUnlistedItemToDraft(customItemName, 1.0, customItemUom)
                            customItemName = ""
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                ) {
                    Text("+ Add Custom Unlisted Line", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                }

                if (state.draftRequestLines.isNotEmpty()) {
                    HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                    Text(
                        text = "Requested Items (${state.draftRequestLines.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    state.draftRequestLines.forEach { line ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.Canvas,
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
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
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(line.itemName, fontWeight = FontWeight.SemiBold, color = PurveyorBrandColors.Ink)
                                        Text(
                                            text = if (line.isCustomUnlistedItem) "Custom / Unlisted" else (line.erpnextItemCode ?: ""),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = PurveyorBrandColors.Muted,
                                        )
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedButton(onClick = { viewModel.updateDraftLineQty(line.lineId, -1.0) }) { Text("-") }
                                        Text("${line.requestedQty.toInt()} ${line.uom}", fontWeight = FontWeight.Bold, color = PurveyorBrandColors.Ink)
                                        OutlinedButton(onClick = { viewModel.updateDraftLineQty(line.lineId, 1.0) }) { Text("+") }
                                    }
                                }
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    CoverageReason.entries.forEach { cov ->
                                        FilterChip(
                                            selected = line.coverageHint == cov,
                                            onClick = { viewModel.updateDraftLineCoverage(line.lineId, cov) },
                                            label = { Text(cov.wireName) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Text("Urgency", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InventoryRequestUrgency.entries.forEach { urg ->
                        FilterChip(
                            selected = state.draftUrgency == urg,
                            onClick = { viewModel.selectDraftUrgency(urg) },
                            label = { Text(urg.label) },
                        )
                    }
                }

                Text("Fulfillment", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InventoryFulfillmentMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.draftFulfillmentMode == mode,
                            onClick = { viewModel.selectDraftFulfillmentMode(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Reference Photos (${state.draftReferencePhotoIds.size})", style = MaterialTheme.typography.labelMedium)
                    OutlinedButton(onClick = {
                        viewModel.selectPhotoTag(PhotoTag.PART_NEEDED)
                        showInlinePhotoSheet = true
                    }) {
                        Text("Attach Photo of Part")
                    }
                }
                if (jobPhotos.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        jobPhotos.forEach { att ->
                            FilterChip(
                                selected = att.attachmentId in state.draftReferencePhotoIds,
                                onClick = { viewModel.toggleReferencePhotoId(att.attachmentId) },
                                label = { Text("${att.photoTag.label}: ${att.caption.ifBlank { att.attachmentId.takeLast(6) }}") },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = state.draftRequestNotes,
                    onValueChange = { viewModel.updateDraftRequestNotes(it) },
                    label = { Text("Notes for Inventory Manager (e.g., Plant bypassed, urgent dispatch)") },
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = {
                        val created = viewModel.submitInventoryRequest(
                            jobCardId = jobCardId,
                            assetId = assetId,
                            accessToken = accessToken,
                            deviceId = deviceId,
                            autoSync = true,
                        )
                        if (created != null) {
                            onRequestSubmitted(created)
                            onDismiss()
                        }
                    },
                    enabled = state.draftRequestLines.isNotEmpty(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Emerald,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Send Request to Inventory Manager", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showInlinePhotoSheet) {
        JobPhotoAttachmentSheet(
            viewModel = viewModel,
            assetId = assetId,
            jobCardId = jobCardId,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { showInlinePhotoSheet = false },
            onPhotosAttached = { attached ->
                attached.forEach { viewModel.toggleReferencePhotoId(it.attachmentId) }
            },
        )
    }
}

/**
 * Actionable Inventory Manager / Admin Queue for reviewing, partially approving, substituting,
 * dispatching, or rejecting technician part requests and syncing ERPNext Material Requests.
 */
@Composable
fun InventoryManagerQueueScreen(
    viewModel: InventoryAndAttachmentsViewModel,
    accessToken: String? = null,
    deviceId: String? = null,
    onOpenJobCard: (String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Cyan,
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Inventory Manager Queue",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = "${state.inventoryRequests.size} request(s) • ERPNext Material Request Sync",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.88f),
                        )
                    }
                    Surface(
                        onClick = { viewModel.syncPendingAsync(accessToken, deviceId) },
                        shape = RoundedCornerShape(999.dp),
                        color = Color.White,
                    ) {
                        Text(
                            text = if (state.pendingSyncCount > 0) "Sync (${state.pendingSyncCount})" else "Sync",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.CyanInk,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
                state.statusBanner?.let { banner ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF0E141B).copy(alpha = 0.25f),
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        if (state.inventoryRequests.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.SoftCardSurface,
                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
            ) {
                Text(
                    text = "No parts requests yet. Technicians can request parts from any Job Card or Job Card chat thread.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PurveyorBrandColors.Muted,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            state.inventoryRequests.forEach { req ->
                InventoryRequestReviewCard(
                    request = req,
                    attachments = state.attachments,
                    onZoomAttachment = { viewModel.openZoomViewer(it) },
                    onOpenJobCard = { onOpenJobCard(req.jobCardId) },
                    onReviewAction = { action, notes, warehouse, lineDecisions ->
                        viewModel.reviewInventoryRequest(
                            requestId = req.requestId,
                            action = action,
                            reviewNotes = notes,
                            warehouse = warehouse,
                            lineDecisions = lineDecisions,
                        )
                    },
                )
            }
        }
    }

    state.zoomedAttachment?.let { att ->
        ZoomableImageViewerDialog(
            attachment = att,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { viewModel.closeZoomViewer() },
        )
    }
}

@Composable
private fun InventoryRequestReviewCard(
    request: InventoryPartRequest,
    attachments: List<JobAttachment>,
    onZoomAttachment: (JobAttachment) -> Unit,
    onOpenJobCard: () -> Unit,
    onReviewAction: (
        action: InventoryDecisionAction,
        notes: String,
        warehouse: String,
        lineDecisions: List<InventoryLineDecision>,
    ) -> Unit,
) {
    var reviewNotes by remember(request.requestId) { mutableStateOf(request.reviewNotes) }
    var warehouse by remember(request.requestId) { mutableStateOf("Main Depot - PURV") }
    val approvedQtyOverrides = remember(request.requestId) {
        mutableStateMapOf<String, String>().apply {
            request.lines.forEach { line ->
                this[line.lineId] = (line.approvedQty ?: line.requestedQty).toInt().toString()
            }
        }
    }
    val subCodeOverrides = remember(request.requestId) {
        mutableStateMapOf<String, String>().apply {
            request.lines.forEach { line ->
                this[line.lineId] = line.substitutedItemCode.orEmpty()
            }
        }
    }

    val statusColor: Color
    val statusBg: Color
    when (request.status) {
        InventoryRequestStatus.APPROVED,
        InventoryRequestStatus.READY_FOR_PICKUP,
        InventoryRequestStatus.DISPATCHED,
        InventoryRequestStatus.FULFILLED_ON_JOB,
        -> {
            statusColor = ApprovedGreen
            statusBg = PurveyorBrandColors.MintCard
        }
        InventoryRequestStatus.REJECTED -> {
            statusColor = InternalOpsRed
            statusBg = PurveyorBrandColors.CrimsonSoft
        }
        else -> {
            statusColor = PurveyorBrandColors.AmberInk
            statusBg = PurveyorBrandColors.AmberSoft
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${request.requestId} • ${request.jobCardId}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "Asset ${request.assetId} • By ${request.requestedByName} • ${request.urgency.label} • ${request.fulfillmentMode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
                Surface(color = statusBg, shape = RoundedCornerShape(999.dp)) {
                    Text(
                        text = request.status.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            request.erpnextMaterialRequestId?.let { mrId ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.MintCard,
                ) {
                    Text(
                        text = "ERPNext Material Request: $mrId",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ApprovedGreen,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            if (request.notes.isNotBlank()) {
                Text("Tech Notes: ${request.notes}", style = MaterialTheme.typography.bodySmall, color = PurveyorBrandColors.Charcoal)
            }

            // Reference photos (tap to zoom)
            val linkedPhotos = attachments.filter { it.attachmentId in request.referencePhotoIds }
            if (linkedPhotos.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    linkedPhotos.forEach { photo ->
                        OutlinedButton(
                            onClick = { onZoomAttachment(photo) },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                        ) {
                            Text("Photo: ${photo.photoTag.label}", color = PurveyorBrandColors.CyanDark)
                        }
                    }
                }
            }

            // Editable line approvals / substitutions
            request.lines.forEach { line ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.SoftCardSurface,
                    border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${line.itemName} (Req: ${line.requestedQty.toInt()} ${line.uom})",
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyMedium,
                            color = PurveyorBrandColors.Ink,
                        )
                        Text(
                            text = "Code: ${line.erpnextItemCode ?: "Custom Unlisted"} • Coverage: ${line.coverageHint.wireName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Muted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = approvedQtyOverrides[line.lineId].orEmpty(),
                                onValueChange = { approvedQtyOverrides[line.lineId] = it },
                                label = { Text("Appr Qty") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier.weight(0.38f),
                            )
                            OutlinedTextField(
                                value = subCodeOverrides[line.lineId].orEmpty(),
                                onValueChange = { subCodeOverrides[line.lineId] = it },
                                label = { Text("Sub ERPNext Code") },
                                singleLine = true,
                                modifier = Modifier.weight(0.62f),
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = warehouse,
                onValueChange = { warehouse = it },
                label = { Text("Dispatch / Pickup Warehouse") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = reviewNotes,
                onValueChange = { reviewNotes = it },
                label = { Text("Inventory Manager Note / Pickup Instructions") },
                modifier = Modifier.fillMaxWidth(),
            )

            val buildDecisions = {
                request.lines.map { line ->
                    val qty = approvedQtyOverrides[line.lineId]?.toDoubleOrNull() ?: line.requestedQty
                    val subCode = subCodeOverrides[line.lineId]?.takeIf { it.isNotBlank() }
                    InventoryLineDecision(
                        lineId = line.lineId,
                        approvedQty = qty.coerceAtLeast(0.0),
                        warehouse = warehouse,
                        substitutedItemCode = subCode,
                        substitutionNote = if (subCode != null) "Substituted with $subCode" else "",
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = {
                        onReviewAction(InventoryDecisionAction.APPROVE, reviewNotes, warehouse, buildDecisions())
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Emerald,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Approve & Create MR", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        onReviewAction(InventoryDecisionAction.PARTIALLY_APPROVE, reviewNotes, warehouse, buildDecisions())
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                ) {
                    Text("Partial / Substitute", color = PurveyorBrandColors.CyanDark)
                }
                OutlinedButton(
                    onClick = {
                        onReviewAction(InventoryDecisionAction.DISPATCHED, reviewNotes, warehouse, buildDecisions())
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                ) {
                    Text("Mark Dispatched", color = PurveyorBrandColors.CyanDark)
                }
                OutlinedButton(
                    onClick = {
                        onReviewAction(InventoryDecisionAction.REJECT, reviewNotes, warehouse, emptyList())
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PurveyorBrandColors.Crimson),
                ) {
                    Text("Reject", color = PurveyorBrandColors.Crimson)
                }
                TextButton(onClick = onOpenJobCard) {
                    Text("Open Job", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Compact, high-utility Job Card panel displaying:
 * 1. Indexed Job Card Photo Gallery (tap any photo to open `ZoomableImageViewerDialog`).
 * 2. One-tap carry-over of approved Inventory Manager parts into Job Card `Parts Used` + "Request Parts" trigger.
 */
@Composable
fun JobCardInventoryAndGallerySection(
    viewModel: InventoryAndAttachmentsViewModel,
    jobCardId: String,
    assetId: String,
    accessToken: String? = null,
    deviceId: String? = null,
    onImportApprovedParts: (List<com.purveyor.ops.jobcard.domain.PartUsedItem>) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    var showPhotoSheet by remember { mutableStateOf(false) }
    var showRequestSheet by remember { mutableStateOf(false) }

    val jobAttachments = state.attachments.filter { it.jobCardId == jobCardId || it.assetId == assetId }
    val approvedParts = viewModel.approvedPartsForJobCard(jobCardId)
    val jobRequests = state.inventoryRequests.filter { it.jobCardId == jobCardId }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Job Photos & Parts Requests",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { showPhotoSheet = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                    ) { Text("+ Photo", color = PurveyorBrandColors.Ink) }
                    Button(
                        onClick = { showRequestSheet = true },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Cyan,
                            contentColor = Color.White,
                        ),
                    ) { Text("Request Parts", fontWeight = FontWeight.SemiBold) }
                }
            }

            if (jobAttachments.isNotEmpty()) {
                Text(
                    text = "Indexed Gallery (${jobAttachments.size}) — tap to zoom",
                    style = MaterialTheme.typography.labelSmall,
                    color = PurveyorBrandColors.Muted,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val galleryContext = LocalContext.current
                    jobAttachments.forEach { att ->
                        var thumbBmp by remember(att.attachmentId, att.remoteUrl, att.localFileUri) {
                            mutableStateOf<Bitmap?>(null)
                        }
                        LaunchedEffect(att.attachmentId, att.remoteUrl, att.localFileUri, accessToken) {
                            thumbBmp = withContext(Dispatchers.IO) {
                                BackendMediaClient.loadPhotoBitmap(
                                    remoteUrl = att.remoteUrl ?: att.thumbnailUrl,
                                    attachmentId = att.attachmentId,
                                    localUri = att.localFileUri,
                                    compressedUri = att.compressedFileUri,
                                    accessToken = accessToken,
                                    deviceId = deviceId,
                                    context = galleryContext,
                                    maxDimension = 400,
                                ).first
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .width(148.dp)
                                .clickable { viewModel.openZoomViewer(att) },
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.SoftCardSurface,
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(84.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF101822)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val bmp = thumbBmp
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = att.caption.ifBlank { att.photoTag.label },
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Text(
                                            att.photoTag.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFB0BEC5),
                                        )
                                    }
                                }
                                Text(
                                    att.photoTag.label,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = PurveyorBrandColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    att.caption.ifBlank { att.attachmentId.takeLast(8) },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PurveyorBrandColors.Charcoal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (att.visibility == AttachmentVisibility.INTERNAL_OPS_ONLY) {
                                        "Internal Ops Only • ${att.uploadStatus.label}"
                                    } else {
                                        att.uploadStatus.label
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (att.uploadStatus == AttachmentUploadStatus.SYNCED) ApprovedGreen else WarningAmber,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (jobRequests.isNotEmpty()) {
                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                Text(
                    text = "Inventory Requests for this Job (${jobRequests.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = PurveyorBrandColors.Ink,
                )
                jobRequests.forEach { req ->
                    Text(
                        text = "• ${req.requestId}: ${req.status.label}" +
                            (req.erpnextMaterialRequestId?.let { " ($it)" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                }
            }

            if (approvedParts.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = { onImportApprovedParts(approvedParts) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Emerald,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Import ${approvedParts.size} Approved Part(s) to Billing", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showPhotoSheet) {
        JobPhotoAttachmentSheet(
            viewModel = viewModel,
            assetId = assetId,
            jobCardId = jobCardId,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { showPhotoSheet = false },
        )
    }

    if (showRequestSheet) {
        RequestInventorySheet(
            viewModel = viewModel,
            jobCardId = jobCardId,
            assetId = assetId,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { showRequestSheet = false },
        )
    }

    state.zoomedAttachment?.let { att ->
        ZoomableImageViewerDialog(
            attachment = att,
            accessToken = accessToken,
            deviceId = deviceId,
            onDismiss = { viewModel.closeZoomViewer() },
        )
    }
}
