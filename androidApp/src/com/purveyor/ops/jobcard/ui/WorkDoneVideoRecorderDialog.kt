package com.purveyor.ops.jobcard.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview as CameraXPreview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorFontFamily
import com.purveyor.ops.ui.PurveyorStandardShape
import java.io.File
import java.util.Locale

const val WORK_DONE_VIDEO_MAX_DURATION_SEC: Int = 30
const val WORK_DONE_VIDEO_MAX_DURATION_MS: Long = WORK_DONE_VIDEO_MAX_DURATION_SEC * 1_000L

/**
 * Full-screen CameraX video recorder capped at [WORK_DONE_VIDEO_MAX_DURATION_SEC] seconds (30s)
 * for Work Done completion & fault evidence clips.
 *
 * Follows CameraX lifecycle & immutability rules:
 * - Reassigns `PendingRecording` when enabling audio (`pending = pending.withAudioEnabled()`).
 * - Tracks `isRecording` strictly via `VideoRecordEvent.Start` / `Finalize` on the main executor.
 * - Enforces the 30-second cap natively via `FileOutputOptions.Builder.setDurationLimitMillis`
 *   and accepts `ERROR_DURATION_LIMIT_REACHED` as a clean clip completion.
 */
@SuppressLint("MissingPermission")
@Composable
fun WorkDoneVideoRecorderDialog(
    assetId: String,
    taskTitle: String,
    channelHint: String,
    onClipConfirmed: (localPath: String, durationSec: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by remember { mutableStateOf(false) }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasCameraPermission = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasAudioPermission = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission || !hasAudioPermission) {
            permissionRequested = true
            permissionsLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO,
                ),
            )
        }
    }

    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var isStarting by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var recordedMs by remember { mutableLongStateOf(0L) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var reviewedFile by remember { mutableStateOf<File?>(null) }
    var reviewedDurationSec by remember { mutableIntStateOf(1) }

    var videoCaptureUseCase by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeRecording?.stop() }
            activeRecording = null
            runCatching { cameraProviderRef?.unbindAll() }
        }
    }

    fun startRecording() {
        val capture = videoCaptureUseCase ?: run {
            statusMessage = "Camera is still initializing…"
            return
        }
        if (isRecording || isStarting) return

        val outputFile = BackendMediaClient.createVideoCaptureFile(
            context = context,
            assetId = assetId,
        )
        val outputOptions = FileOutputOptions.Builder(outputFile)
            .setDurationLimitMillis(WORK_DONE_VIDEO_MAX_DURATION_MS)
            .build()

        isStarting = true
        recordedMs = 0L
        statusMessage = null

        var pending = capture.output.prepareRecording(context, outputOptions)
        if (hasAudioPermission) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    isStarting = false
                    isRecording = true
                }

                is VideoRecordEvent.Status -> {
                    recordedMs = (event.recordingStats.recordedDurationNanos / 1_000_000L)
                        .coerceIn(0L, WORK_DONE_VIDEO_MAX_DURATION_MS)
                }

                is VideoRecordEvent.Finalize -> {
                    isStarting = false
                    isRecording = false
                    activeRecording = null
                    val finalMs = (event.recordingStats.recordedDurationNanos / 1_000_000L)
                        .coerceAtLeast(recordedMs)
                    val acceptableSuccess = !event.hasError() ||
                        (event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED)

                    if (acceptableSuccess && outputFile.exists() && (outputFile.length() > 0L)) {
                        reviewedFile = outputFile
                        reviewedDurationSec = ((finalMs + 500L) / 1_000L)
                            .toInt()
                            .coerceIn(1, WORK_DONE_VIDEO_MAX_DURATION_SEC)
                        statusMessage = if (event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED) {
                            "30-second limit reached — review clip below."
                        } else {
                            null
                        }
                    } else {
                        runCatching { outputFile.delete() }
                        statusMessage = "Recording failed (code ${event.error}). Please try again."
                    }
                }
            }
        }
    }

    fun stopRecording() {
        if (isRecording || isStarting) {
            runCatching { activeRecording?.stop() }
        }
    }

    Dialog(
        onDismissRequest = {
            if (isRecording) stopRecording()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0A1016),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Record Work Done Video (Max 30s)",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "$taskTitle • Auto-shares to #$channelHint",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.5.sp,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (reviewedFile == null && hasCameraPermission) {
                            OutlinedButton(
                                onClick = {
                                    if (!isRecording && !isStarting) {
                                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                            CameraSelector.LENS_FACING_FRONT
                                        } else {
                                            CameraSelector.LENS_FACING_BACK
                                        }
                                    }
                                },
                                enabled = !isRecording && !isStarting,
                                shape = PurveyorStandardShape,
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                            ) {
                                Text("Flip", color = Color.White, fontSize = 12.sp)
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (isRecording) stopRecording()
                                reviewedFile?.let { runCatching { it.delete() } }
                                onDismiss()
                            },
                            shape = PurveyorStandardShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                        ) {
                            Text("Close", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }

                // Main camera preview or recorded clip playback
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(PurveyorStandardShape)
                        .background(Color(0xFF111923)),
                ) {
                    val clip = reviewedFile
                    when {
                        !hasCameraPermission -> {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = if (permissionRequested) {
                                        "Camera permission is required to record a 30-second work clip."
                                    } else {
                                        "Requesting camera permission…"
                                    },
                                    color = Color.White,
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 13.sp,
                                )
                                Button(
                                    onClick = {
                                        permissionsLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.CAMERA,
                                                Manifest.permission.RECORD_AUDIO,
                                            ),
                                        )
                                    },
                                    shape = PurveyorStandardShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                                ) {
                                    Text("Grant Camera Permission", color = Color.White)
                                }
                            }
                        }

                        clip != null -> {
                            AndroidView(
                                factory = { ctx ->
                                    VideoView(ctx).apply {
                                        val controller = MediaController(ctx)
                                        controller.setAnchorView(this)
                                        setMediaController(controller)
                                        setVideoPath(clip.absolutePath)
                                        setOnPreparedListener { mp ->
                                            mp.isLooping = true
                                            start()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(12.dp),
                                shape = PurveyorStandardShape,
                                color = Color.Black.copy(alpha = 0.72f),
                            ) {
                                Text(
                                    text = "Preview • ${reviewedDurationSec}s MP4 (${(clip.length() / 1024L).coerceAtLeast(1L)} KB)",
                                    color = Color.White,
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }

                        else -> {
                            AndroidView(
                                factory = { ctx ->
                                    PreviewView(ctx).apply {
                                        scaleType = PreviewView.ScaleType.FILL_CENTER
                                    }
                                },
                                update = { previewView ->
                                    val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                                    cameraProviderFuture.addListener(
                                        {
                                            runCatching {
                                                val provider = cameraProviderFuture.get()
                                                cameraProviderRef = provider

                                                val preview = CameraXPreview.Builder().build().also {
                                                    it.surfaceProvider = previewView.surfaceProvider
                                                }
                                                val qualitySelector = QualitySelector.from(
                                                    Quality.SD,
                                                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                                                )
                                                val recorder = Recorder.Builder()
                                                    .setQualitySelector(qualitySelector)
                                                    .setTargetVideoEncodingBitRate(1_500_000)
                                                    .build()
                                                val capture = VideoCapture.withOutput(recorder)
                                                val selector = CameraSelector.Builder()
                                                    .requireLensFacing(lensFacing)
                                                    .build()

                                                provider.unbindAll()
                                                provider.bindToLifecycle(
                                                    lifecycleOwner,
                                                    selector,
                                                    preview,
                                                    capture,
                                                )
                                                videoCaptureUseCase = capture
                                            }.onFailure { err ->
                                                statusMessage = "Unable to start camera: ${err.message}"
                                            }
                                        },
                                        mainExecutor,
                                    )
                                },
                                modifier = Modifier.fillMaxSize(),
                            )

                            // Top live timer & audio badge overlay
                            val elapsedSec = (recordedMs / 1_000L).toInt().coerceIn(0, WORK_DONE_VIDEO_MAX_DURATION_SEC)
                            val remainingSec = (WORK_DONE_VIDEO_MAX_DURATION_SEC - elapsedSec).coerceAtLeast(0)
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(12.dp),
                                shape = PurveyorStandardShape,
                                color = if (isRecording) {
                                    PurveyorBrandColors.Crimson.copy(alpha = 0.90f)
                                } else {
                                    Color.Black.copy(alpha = 0.65f)
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isRecording) Color.White else PurveyorBrandColors.Crimson),
                                    )
                                    Text(
                                        text = if (isRecording) {
                                            String.format(
                                                Locale.US,
                                                "REC 00:%02d / 00:%02d  (%ds left)",
                                                elapsedSec,
                                                WORK_DONE_VIDEO_MAX_DURATION_SEC,
                                                remainingSec,
                                            )
                                        } else if (hasAudioPermission) {
                                            "Ready • Up to 30s clip with audio"
                                        } else {
                                            "Ready • Up to 30s clip (video only)"
                                        },
                                        color = Color.White,
                                        fontFamily = PurveyorFontFamily,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                    )
                                }
                            }
                        }
                    }
                }

                // 30-second countdown progress bar while recording
                val progress = (recordedMs.toFloat() / WORK_DONE_VIDEO_MAX_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { if (reviewedFile != null) 1f else progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = if (isRecording) PurveyorBrandColors.Crimson else PurveyorBrandColors.Cyan,
                    trackColor = Color.White.copy(alpha = 0.18f),
                )

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage!!,
                        color = Color(0xFFFBBF24),
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                // Bottom action controls
                val clip = reviewedFile
                if (clip != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                runCatching { clip.delete() }
                                reviewedFile = null
                                recordedMs = 0L
                                statusMessage = null
                            },
                            modifier = Modifier.weight(0.9f),
                            shape = PurveyorStandardShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)),
                        ) {
                            Text("Retake", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = {
                                onClipConfirmed(clip.absolutePath, reviewedDurationSec)
                            },
                            modifier = Modifier.weight(1.4f),
                            shape = PurveyorStandardShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PurveyorBrandColors.Emerald,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(
                                text = "Use Clip & Share to Channel",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .clip(PurveyorStandardShape)
                                .clickable(
                                    enabled = hasCameraPermission && !isStarting,
                                    role = Role.Button,
                                ) {
                                    if (isRecording) stopRecording() else startRecording()
                                },
                            shape = PurveyorStandardShape,
                            color = if (isRecording) PurveyorBrandColors.Crimson else PurveyorBrandColors.Cyan,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(if (isRecording) RoundedCornerShape(3.dp) else CircleShape)
                                        .background(Color.White),
                                )
                                Text(
                                    text = when {
                                        isStarting -> "Starting…"
                                        isRecording -> "Stop Recording"
                                        else -> "Start 30s Video Recording"
                                    },
                                    color = Color.White,
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
