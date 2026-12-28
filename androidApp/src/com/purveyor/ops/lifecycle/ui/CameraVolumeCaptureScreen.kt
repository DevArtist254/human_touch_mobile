package com.purveyor.ops.lifecycle.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview as CameraXPreview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.MechanicalMeterDials
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.VolumeCapturePreview
import com.purveyor.ops.lifecycle.domain.VolumeInputUnit
import com.purveyor.ops.planthealth.ui.PlantHealthViewModel
import com.purveyor.ops.planthealth.ui.RoFlowRotameter
import com.purveyor.ops.planthealth.ui.RoInstrumentSpecs
import com.purveyor.ops.planthealth.ui.ShiftLogsHistoryDialog
import com.purveyor.ops.planthealth.ui.ShiftReadingsHeroCard
import com.purveyor.ops.planthealth.ui.ShiftReadingsWizardDialog
import com.purveyor.ops.ui.PurveyorBackHandler
import com.purveyor.ops.ui.PurveyorBrandColors
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToLong

/**
 * CameraX Meter Volume (m³) Capture & Mandatory Human Confirmation Screen,
 * integrated with live ΔV / Δt / Implied Flow Rate preview, Rollover Guard,
 * and Filter Media Unit Lifecycle / RUL dashboard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraVolumeCaptureScreen(
    viewModel: VolumeCaptureViewModel,
    accessToken: String?,
    deviceId: String?,
    onBack: (() -> Unit)? = null,
    plantHealthViewModel: PlantHealthViewModel? = null,
    openShiftWizardTrigger: Int = 0,
    openShiftLogsTrigger: Int = 0,
) {
    val state by viewModel.uiState.collectAsState()
    val plantState = plantHealthViewModel?.uiState?.collectAsState()?.value
    val context = LocalContext.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraOpen by remember { mutableStateOf(false) }
    var showCaptureModal by remember { mutableStateOf(false) }
    var showShiftWizard by remember { mutableStateOf(false) }
    var showShiftLogs by remember { mutableStateOf(false) }

    LaunchedEffect(openShiftWizardTrigger) {
        if (openShiftWizardTrigger > 0 && plantHealthViewModel != null) {
            showShiftWizard = true
        }
    }
    LaunchedEffect(openShiftLogsTrigger) {
        if (openShiftLogsTrigger > 0 && plantHealthViewModel != null) {
            showShiftLogs = true
        }
    }

    // Pressing Back while the CameraX viewfinder is open closes the viewfinder first
    PurveyorBackHandler(isBackEnabled = cameraOpen) {
        cameraOpen = false
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            showCaptureModal = true
            cameraOpen = true
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Camera Volume (m³) & Filter RUL",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = PurveyorBrandColors.Ink,
                )
                Text(
                    text = "Asset: ${state.assetId} · ${if (state.pendingSyncCount == 0) "Online · Synced" else "Pending Uploads: ${state.pendingSyncCount}"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = PurveyorBrandColors.Muted,
                )
            }
            if (onBack != null) {
                OutlinedButton(onClick = onBack) { Text("← Back") }
            }
        }

        // Shift Readings Hero Card (Teal) directly inside Meter tab
        if (plantHealthViewModel != null && plantState != null) {
            ShiftReadingsHeroCard(
                form = plantState.shiftForm,
                livePreview = plantState.liveShiftPreview,
                onSelectShift = { shift -> plantHealthViewModel.updateShiftForm { it.copy(shift = shift) } },
                onOpenWizard = { showShiftWizard = true },
                onOpenShiftLogs = { showShiftLogs = true },
            )
            plantState.errorBanner?.let { err ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.CrimsonSoft,
                ) {
                    Text(
                        text = err,
                        color = PurveyorBrandColors.Crimson,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            plantState.statusBanner?.let { msg ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.MintCard,
                ) {
                    Text(
                        text = msg,
                        color = PurveyorBrandColors.EmeraldDark,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        if (state.pendingSyncCount > 0) {
            OutlinedButton(
                onClick = { viewModel.flushOfflineQueueAsync(accessToken, deviceId) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Sync ${state.pendingSyncCount} Pending Meter Reading(s)")
            }
        }

        state.errorMessage?.let { err ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.CrimsonSoft,
            ) {
                Text(
                    text = err,
                    color = PurveyorBrandColors.Crimson,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Soft ice-blue sync summary banner matching the clean Meter theme
        val syncSummaryText = state.statusMessage
            ?: "Synced ${state.filterUnits.size} filter unit(s) & ${state.recentReadings.size} meter capture(s) from backend."
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.CyanSoftContainer,
        ) {
            Text(
                text = syncSummaryText,
                color = PurveyorBrandColors.CyanInk,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }

        // Clean Stacked Filter Unit Selector Pills (Selected = Emerald Green, Unselected = Crisp White)
        if (state.filterUnits.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.filterUnits.forEach { unit ->
                    val isSelected = state.selectedFilterUnitId == unit.unitId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { viewModel.selectFilterUnit(unit.unitId) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) PurveyorBrandColors.Emerald else Color.White,
                        border = if (isSelected) null else BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                    ) {
                        Text(
                            text = "${unit.unitId} (${fmt2(unit.cumulativeVolumeM3)} m³)",
                            color = if (isSelected) Color(0xFF0A2E17) else PurveyorBrandColors.Ink,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        // Selected Filter Vessel Detail Card with embedded Emerald Capture CTA
        val activeFilterUnit = state.filterUnits.firstOrNull { it.unitId == state.selectedFilterUnitId }
            ?: state.filterUnits.firstOrNull()
        if (activeFilterUnit != null) {
            FilterMediaLifecycleCard(
                unit = activeFilterUnit,
                onCaptureMeterClick = {
                    cameraOpen = false
                    showCaptureModal = true
                },
            )
        } else {
            Button(
                onClick = {
                    cameraOpen = false
                    showCaptureModal = true
                },
                colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = "Capture Meter Photo (Locks Timestamp)",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // 2. Side-by-Side Photo Preview + Mandatory Human Volume Confirmation Card
        state.shutterLock?.let { lock ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                border = BorderStroke(1.5.dp, PurveyorBrandColors.Cyan),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Step 2: Verify Photo & Confirm Volume (m³)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )

                    // Side-by-side layout: Captured Photo Evidence + Locked Timestamp & OCR Banner
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        CapturedMeterPhotoThumbnail(
                            photoUri = lock.photoUri,
                            modifier = Modifier
                                .weight(0.45f)
                                .height(130.dp),
                        )
                        Surface(
                            modifier = Modifier.weight(0.55f),
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.CyanSoftContainer,
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "LOCKED SHUTTER EVIDENCE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = PurveyorBrandColors.CyanDark,
                                )
                                Text(
                                    text = "Captured: ${lock.capturedAtDeviceIsoUtc}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PurveyorBrandColors.CyanInk,
                                )
                                Text(
                                    text = "Monotonic: ${lock.monotonicElapsedMs} ms",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PurveyorBrandColors.CyanInk,
                                )
                                Text(
                                    text = "SHA-256: ${lock.photoSha256.take(12)}…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PurveyorBrandColors.CyanInk,
                                )
                                lock.ocrSuggestedVolumeM3?.let { ocr ->
                                    Text(
                                        text = "OCR Suggestion: ${fmt4(ocr)} m³ (${((lock.ocrConfidence ?: 0.0) * 100).toInt()}%) — verify every digit!",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = PurveyorBrandColors.EmeraldDark,
                                    )
                                }
                            }
                        }
                    }

                    // Unit switcher (m³ vs L) & Mechanical Red Fractional Dials Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VolumeInputUnit.entries.forEach { u ->
                                FilterChip(
                                    selected = !state.useMechanicalDials && state.inputUnit == u,
                                    onClick = { viewModel.updateInputUnit(u) },
                                    label = { Text(u.wireName) },
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Red Dials",
                                style = MaterialTheme.typography.labelMedium,
                                color = PurveyorBrandColors.Ink,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Switch(
                                checked = state.useMechanicalDials,
                                onCheckedChange = viewModel::toggleMechanicalDials,
                            )
                        }
                    }

                    if (state.useMechanicalDials) {
                        MechanicalDialsInputSection(
                            dials = state.mechanicalDials,
                            onChange = viewModel::updateMechanicalDials,
                        )
                    } else {
                        OutlinedTextField(
                            value = state.volumeInputText,
                            onValueChange = viewModel::updateVolumeInputText,
                            label = { Text("Confirmed Meter Reading (${state.inputUnit.label})") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Optional Turbidity & TSS inputs for Performance & Solids Loading Models
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = state.turbidityInputText,
                            onValueChange = viewModel::updateTurbidityInput,
                            label = { Text("Turbidity (NTU)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.tssInputText,
                            onValueChange = viewModel::updateTssInput,
                            label = { Text("Influent TSS (mg/L)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Live Comparison Preview: Previous (m³), ΔV (m³), Elapsed Time, Implied Q (m³/h)
                    state.livePreview?.let { preview ->
                        LiveDeltaFlowPreviewCard(
                            preview = preview,
                            isMeterRollover = state.isMeterRolloverOrReset,
                            onToggleRollover = viewModel::setMeterRolloverOrReset,
                        )
                    }

                    // Mandatory Human Verification Checkbox
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                    ) {
                        Checkbox(
                            checked = state.humanConfirmedDigits,
                            onCheckedChange = viewModel::setHumanConfirmedDigits,
                        )
                        Text(
                            text = "I verified the main register digits and red fractional dials directly from the captured meter photo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { viewModel.confirmAndSaveCapture(accessToken, deviceId, autoSync = true) },
                            enabled = state.humanConfirmedDigits,
                            colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            Text("Confirm & Update Filter RUL", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        if (state.livePreview?.needsRolloverOrDigitCheck == true) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.confirmAndSaveCapture(
                                        accessToken = accessToken,
                                        deviceId = deviceId,
                                        allowFlaggedSubmission = true,
                                        autoSync = true,
                                    )
                                },
                                enabled = state.humanConfirmedDigits,
                                border = BorderStroke(1.dp, PurveyorBrandColors.Crimson),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp),
                            ) {
                                Text("Save for Review", color = PurveyorBrandColors.Crimson, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // 3. Triggered Threshold Alerts
        if (state.triggeredAlerts.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = PurveyorBrandColors.CrimsonSoft,
                border = BorderStroke(1.dp, PurveyorBrandColors.Crimson.copy(alpha = 0.45f)),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "ASSET CHANNEL ALERTS TRIGGERED",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Crimson,
                    )
                    state.triggeredAlerts.forEach { a ->
                        Text(
                            text = "• [${a.severity}] ${a.title}: ${a.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = PurveyorBrandColors.Ink,
                        )
                    }
                }
            }
        }
    }

    // Step 1: Translucent Cyan Meter Photo Capture Overlay (with animated Water Meter / Flow Gauge)
    if (showCaptureModal) {
        val currentMeterVolumeM3 = state.filterUnits
            .firstOrNull { it.unitId == state.selectedFilterUnitId }
            ?.cumulativeVolumeM3
            ?: state.previousReading?.confirmedVolumeM3
            ?: 0.0
        MeterPhotoCaptureDialog(
            selectedMeterType = state.meterType,
            currentVolumeM3 = currentMeterVolumeM3,
            cameraOpen = cameraOpen && hasCameraPermission,
            onSelectMeterType = viewModel::updateMeterType,
            onOpenCameraX = {
                if (hasCameraPermission) {
                    cameraOpen = true
                } else {
                    permissionLauncher.launch(Manifest.permission.CAMERA)
                }
            },
            onPhotoCaptured = { filePath, sha256 ->
                cameraOpen = false
                showCaptureModal = false
                viewModel.lockShutterCapture(
                    photoUri = filePath,
                    photoSha256 = sha256,
                )
            },
            onCancelCamera = { cameraOpen = false },
            onTestPhotoOcr = {
                val suggested = state.previousReading?.confirmedVolumeM3?.plus(12.5)
                cameraOpen = false
                showCaptureModal = false
                viewModel.lockShutterCapture(
                    photoUri = "content://purveyor/meters/${state.assetId}_${System.currentTimeMillis()}.jpg",
                    photoSha256 = sha256Hex("meter-${state.assetId}-${System.currentTimeMillis()}"),
                    ocrSuggestedVolumeM3 = suggested,
                    ocrConfidence = if (suggested != null) 0.89 else null,
                )
            },
            onDismiss = {
                cameraOpen = false
                showCaptureModal = false
            },
        )
    }

    // Visual 7-Step Shift Readings Instrument Wizard & Shift Logs History Dialogs
    if (showShiftWizard && plantHealthViewModel != null && plantState != null) {
        ShiftReadingsWizardDialog(
            form = plantState.shiftForm,
            livePreview = plantState.liveShiftPreview,
            snapshot = plantState.snapshot,
            onUpdateForm = plantHealthViewModel::updateShiftForm,
            onSave = plantHealthViewModel::submitShiftReading,
            onDismiss = { showShiftWizard = false },
        )
    }
    if (showShiftLogs && plantHealthViewModel != null && plantState != null) {
        ShiftLogsHistoryDialog(
            assetId = plantState.assetId,
            history = plantState.snapshot?.shiftReadings.orEmpty(),
            onOpenUpdateWizard = { showShiftWizard = true },
            onDismiss = { showShiftLogs = false },
        )
    }
}

@Composable
private fun CameraXMeterCaptureView(
    onPhotoCaptured: (filePath: String, sha256: String) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    var captureError by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(Color.Black, RoundedCornerShape(10.dp)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx)
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener(
                        {
                            runCatching {
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = CameraXPreview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageCapture,
                                )
                            }.onFailure { err ->
                                captureError = "Camera bind error: ${err.message}"
                            }
                        },
                        ContextCompat.getMainExecutor(ctx),
                    )
                    previewView
                },
            )
            Surface(
                color = Color(0x99000000),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(8.dp),
            ) {
                Text(
                    text = "Align water meter register & red dials inside frame",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        captureError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    val outFile = createMeterPhotoFile(context)
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
                    imageCapture.takePicture(
                        outputOptions,
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                val digest = runCatching { sha256File(outFile) }
                                    .getOrDefault(sha256Hex(outFile.absolutePath))
                                onPhotoCaptured(outFile.absolutePath, digest)
                            }

                            override fun onError(exception: ImageCaptureException) {
                                captureError = "Photo capture failed: ${exception.message}"
                            }
                        },
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
            ) {
                Text("Capture Meter Photo")
            }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(0.5f)) {
                Text("Cancel")
            }
        }
    }
}

@Composable
private fun CapturedMeterPhotoThumbnail(photoUri: String, modifier: Modifier = Modifier) {
    val bitmap = remember(photoUri) {
        val file = File(photoUri)
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Captured water meter evidence photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "Meter Photo Locked\n${photoUri.substringAfterLast('/')}",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun MechanicalDialsInputSection(
    dials: MechanicalMeterDials,
    onChange: (MechanicalMeterDials) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Mechanical Register + Red Fractional Pointers = ${fmt4(dials.toCubicMeters())} m³",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
        OutlinedTextField(
            value = dials.mainRegisterM3.toString(),
            onValueChange = { onChange(dials.copy(mainRegisterM3 = it.toIntOrNull()?.coerceAtLeast(0) ?: 0)) },
            label = { Text("Black Digits (Whole m³)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = dials.dialX01.toString(),
                onValueChange = { onChange(dials.copy(dialX01 = (it.toIntOrNull() ?: 0).coerceIn(0, 9))) },
                label = { Text("×0.1") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = dials.dialX001.toString(),
                onValueChange = { onChange(dials.copy(dialX001 = (it.toIntOrNull() ?: 0).coerceIn(0, 9))) },
                label = { Text("×0.01") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = dials.dialX0001.toString(),
                onValueChange = { onChange(dials.copy(dialX0001 = (it.toIntOrNull() ?: 0).coerceIn(0, 9))) },
                label = { Text("×0.001") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = dials.dialX00001.toString(),
                onValueChange = { onChange(dials.copy(dialX00001 = (it.toIntOrNull() ?: 0).coerceIn(0, 9))) },
                label = { Text("×0.0001") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LiveDeltaFlowPreviewCard(
    preview: VolumeCapturePreview,
    isMeterRollover: Boolean,
    onToggleRollover: (Boolean) -> Unit,
) {
    val warningColor = if (preview.needsRolloverOrDigitCheck || preview.isHighFlowSpike || preview.isNearZeroElapsedTime) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = warningColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("LIVE COMPARISON PREVIEW", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(
                text = "Previous Reading: ${preview.previousVolumeM3?.let { "${fmt4(it)} m³" } ?: "None (Baseline)"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Δ Volume: ${preview.deltaVolumeM3?.let { "${fmt4(it)} m³" } ?: "Baseline"}  •  " +
                    "Elapsed: ${preview.elapsedHours?.let { "${fmt2(it)} h" } ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Implied Flow Rate (Q_avg): ${preview.impliedFlowRateM3h?.let { "${fmt3(it)} m³/h" } ?: "-"}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            if (preview.needsRolloverOrDigitCheck || isMeterRollover) {
                HorizontalDivider()
                Text(
                    text = "Reading is lower than previous meter value. Confirm if the meter rolled over/was replaced, or re-check digits.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isMeterRollover, onCheckedChange = onToggleRollover)
                    Text("Meter Replaced / Rolled Over to 0", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun FilterMediaLifecycleCard(
    unit: FilterMediaLifecycleState,
    onCaptureMeterClick: (() -> Unit)? = null,
) {
    val bg = when (unit.lifecycleStatus) {
        FilterLifecycleStatus.CRITICAL_REPLACE -> PurveyorBrandColors.CrimsonSoft
        FilterLifecycleStatus.MAINTENANCE_SOON, FilterLifecycleStatus.BACKWASH_DUE -> Color(0xFFFFF8E6)
        FilterLifecycleStatus.HEALTHY -> PurveyorBrandColors.SoftCardSurface
    }
    val titleColor = when (unit.lifecycleStatus) {
        FilterLifecycleStatus.CRITICAL_REPLACE -> PurveyorBrandColors.Crimson
        FilterLifecycleStatus.MAINTENANCE_SOON, FilterLifecycleStatus.BACKWASH_DUE -> Color(0xFFB45309)
        FilterLifecycleStatus.HEALTHY -> PurveyorBrandColors.Emerald
    }
    val statusColor = when (unit.lifecycleStatus) {
        FilterLifecycleStatus.CRITICAL_REPLACE -> PurveyorBrandColors.Crimson
        FilterLifecycleStatus.MAINTENANCE_SOON, FilterLifecycleStatus.BACKWASH_DUE -> Color(0xFFD97706)
        FilterLifecycleStatus.HEALTHY -> PurveyorBrandColors.EmeraldDark
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = bg,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "${unit.unitName}\n(${unit.unitId})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = unit.lifecycleStatus.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                )
            }
            Text(
                text = "Cumulative Treated: ${fmt2(unit.cumulativeVolumeM3)} / ${fmt2(unit.ratedCapacityM3)} m³ · BV: ${fmt2(unit.bedVolumesTreated)}",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Charcoal,
            )
            Text(
                text = "Derived Flow: ${unit.latestFlowRateM3h?.let { "${fmt3(it)} m³/h" } ?: "-"} " +
                    "(Flow Loss: ${fmt2(unit.flowLossPct)}%) · Throughput: ${unit.dailyThroughputM3Day?.let { "${fmt2(it)} m³/day" } ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Charcoal,
            )
            Text(
                text = "RUL Remaining: ${fmt2(unit.rulRemainingM3)} m³ " +
                    "(~${unit.rulEstimatedDays?.let { "${fmt2(it)} days" } ?: "N/A"}) · Risk: ${fmt2(unit.predictiveRiskScore)}/100",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = PurveyorBrandColors.Ink,
            )
            Text(
                text = "Since Backwash: ${fmt2(unit.volumeSinceBackwashM3)} / ${fmt2(unit.backwashVolumeThresholdM3)} m³ " +
                    if (unit.backwashRequired) "⚠ BACKWASH REQUIRED" else "✓ OK",
                style = MaterialTheme.typography.bodySmall,
                color = PurveyorBrandColors.Charcoal,
            )
            if (onCaptureMeterClick != null) {
                Button(
                    onClick = onCaptureMeterClick,
                    colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Emerald),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(46.dp),
                ) {
                    Text(
                        text = "Capture Meter Photo (Locks Timestamp)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeterPhotoCaptureDialog(
    selectedMeterType: MeterType,
    currentVolumeM3: Double,
    cameraOpen: Boolean,
    onSelectMeterType: (MeterType) -> Unit,
    onOpenCameraX: () -> Unit,
    onPhotoCaptured: (filePath: String, sha256: String) -> Unit,
    onCancelCamera: () -> Unit,
    onTestPhotoOcr: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Floating white X close button top-right above the Cyan card
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(20.dp)) {
                            val stroke = 2.4.dp.toPx()
                            drawLine(
                                color = Color.White,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = Color.White,
                                start = Offset(size.width, 0f),
                                end = Offset(0f, size.height),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }

                // Bright Cyan Step 1 Card matching the Meter Capture modal design
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF1BB3CE),
                    shadowElevation = 10.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Step 1: Capture Meter Photo (Locks Timestamp)",
                            color = Color(0xFF0A2430),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )

                        // Meter Type Selector Pills (Selected = Solid White, Unselected = Outlined White)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MeterType.entries.forEach { type ->
                                val isSelected = selectedMeterType == type
                                Surface(
                                    color = if (isSelected) Color.White else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp),
                                    border = if (isSelected) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.9f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSelectMeterType(type) },
                                ) {
                                    Text(
                                        text = type.label,
                                        color = if (isSelected) Color(0xFF0A2430) else Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }

                        if (cameraOpen) {
                            CameraXMeterCaptureView(
                                onPhotoCaptured = onPhotoCaptured,
                                onCancel = onCancelCamera,
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, bottom = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Left: Animated Instrument Preview from animation assets/water_meter & flow_meters
                                Box(
                                    modifier = Modifier.weight(1.08f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when (selectedMeterType) {
                                        MeterType.MECHANICAL_REGISTER_M3 -> WaterMeterDialVisual(
                                            volumeM3 = currentVolumeM3,
                                            isDigital = false,
                                            modifier = Modifier.size(168.dp),
                                        )
                                        MeterType.DIGITAL_TOTALIZER_M3 -> WaterMeterDialVisual(
                                            volumeM3 = currentVolumeM3,
                                            isDigital = true,
                                            modifier = Modifier.size(168.dp),
                                        )
                                        MeterType.FLOW_GAUGE -> RoFlowRotameter(
                                            flowGpm = 4.4f,
                                            spec = RoInstrumentSpecs.FLOW_5_GPM,
                                            label = "Flow",
                                            height = 166.dp,
                                        )
                                    }
                                }

                                // Right: Open CameraX Meter View + Test Photo + OCR
                                Column(
                                    modifier = Modifier.weight(0.92f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(onClick = onOpenCameraX)
                                            .semantics(mergeDescendants = true) {}
                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Open CameraX\nMeter View",
                                            color = Color.White,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            lineHeight = 18.sp,
                                            textAlign = TextAlign.Center,
                                        )
                                    }

                                    Surface(
                                        color = Color.Transparent,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, Color.White),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(onClick = onTestPhotoOcr)
                                            .semantics(mergeDescendants = true) {},
                                    ) {
                                        Text(
                                            text = "Test Photo +\nOCR",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            lineHeight = 17.sp,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        )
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

/**
 * Animated KMEI-style Water Meter dial modeled directly on `animation assets/water_meter/`
 * (`base/meter.svg`, `config/meter.json`, `layers/flow_rotor.svg`):
 * - Brass inlet/outlet flanges, blue outer ring, crisp white dial face
 * - 5 black integer + 3 crimson fractional register drums (or backlit digital LCD mode)
 * - Smoothly rotating 6-blade crimson flow rotor + bottom flow direction arrow
 */
@Composable
private fun WaterMeterDialVisual(
    volumeM3: Double,
    isDigital: Boolean,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "water_meter_rotor")
    val rotorAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "water_meter_rotor_angle",
    )

    val litres = (volumeM3.coerceAtLeast(0.001) * 1000.0).roundToLong().coerceIn(1L, 99_999_999L)
    val digitsText = String.format(Locale.US, "%08d", litres)

    Canvas(modifier = modifier) {
        val s = size.minDimension / 400f
        val ox = (size.width - 400f * s) / 2f
        val oy = (size.height - 400f * s) / 2f
        fun p(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)

        // 1. Brass inlet/outlet pipe body (meter.svg)
        drawRoundRect(
            color = Color(0xFFA98A46),
            topLeft = p(0f, 174f),
            size = Size(400f * s, 52f * s),
            cornerRadius = CornerRadius(8f * s, 8f * s),
        )
        drawRoundRect(
            color = Color(0xFF70582D),
            topLeft = p(0f, 174f),
            size = Size(400f * s, 52f * s),
            cornerRadius = CornerRadius(8f * s, 8f * s),
            style = Stroke(width = 3f * s),
        )

        // 2. Blue outer casing
        val dialCenter = p(200f, 200f)
        drawCircle(color = Color(0xFF245E9B), radius = 174f * s, center = dialCenter)
        drawCircle(
            color = Color(0xFF173B60),
            radius = 174f * s,
            center = dialCenter,
            style = Stroke(width = 6f * s),
        )

        // 3. White inner dial face
        drawCircle(color = Color(0xFFF7FAFC), radius = 150f * s, center = dialCenter)
        drawCircle(
            color = Color(0xFF9BA9B6),
            radius = 150f * s,
            center = dialCenter,
            style = Stroke(width = 5f * s),
        )

        // 4. "WATER METER" and "m³" labels
        drawIntoCanvas { canvas ->
            val titlePaint = Paint().apply {
                isAntiAlias = true
                color = 0xFF23364B.toInt()
                textSize = 22f * s
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            canvas.nativeCanvas.drawText("WATER METER", ox + 200f * s, oy + 106f * s, titlePaint)

            val unitPaint = Paint().apply {
                isAntiAlias = true
                color = 0xFF23364B.toInt()
                textSize = 19f * s
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.nativeCanvas.drawText("m³", ox + 200f * s, oy + 134f * s, unitPaint)
        }

        // 5. Register Window (Mechanical 5+3 drums vs Digital LCD)
        drawRoundRect(
            color = Color(0xFF172033),
            topLeft = p(66f, 150f),
            size = Size(268f * s, 52f * s),
            cornerRadius = CornerRadius(4f * s, 4f * s),
        )

        if (isDigital) {
            drawRoundRect(
                color = Color(0xFFCFF4E6),
                topLeft = p(74f, 157f),
                size = Size(252f * s, 38f * s),
                cornerRadius = CornerRadius(3f * s, 3f * s),
            )
            val lcdFormatted = "${digitsText.substring(0, 5)}.${digitsText.substring(5)}"
            drawIntoCanvas { canvas ->
                val lcdPaint = Paint().apply {
                    isAntiAlias = true
                    color = 0xFF0A2430.toInt()
                    textSize = 27f * s
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.MONOSPACE
                }
                canvas.nativeCanvas.drawText(lcdFormatted, ox + 200f * s, oy + 186f * s, lcdPaint)
            }
        } else {
            val digitPaint = Paint().apply {
                isAntiAlias = true
                color = android.graphics.Color.WHITE
                textSize = 26f * s
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            for (i in 0 until 8) {
                val drumX = 73f + i * 32f
                val isFraction = i >= 5
                drawRoundRect(
                    color = if (isFraction) Color(0xFFB91C1C) else Color(0xFF0F172A),
                    topLeft = p(drumX, 156f),
                    size = Size(27f * s, 40f * s),
                    cornerRadius = CornerRadius(2f * s, 2f * s),
                )
                drawRoundRect(
                    color = if (isFraction) Color(0xFFEF4444).copy(alpha = 0.55f) else Color(0xFF334155),
                    topLeft = p(drumX, 156f),
                    size = Size(27f * s, 40f * s),
                    cornerRadius = CornerRadius(2f * s, 2f * s),
                    style = Stroke(width = 1.2f * s),
                )
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(
                        digitsText[i].toString(),
                        ox + (drumX + 13.5f) * s,
                        oy + 185f * s,
                        digitPaint,
                    )
                }
            }
        }

        // 6. Spinning 6-blade crimson flow rotor (flow_rotor.svg)
        val rotorCenter = p(200f, 258f)
        drawCircle(color = Color(0xFFE2E8F0), radius = 26f * s, center = rotorCenter)
        drawCircle(
            color = Color(0xFF64748B),
            radius = 26f * s,
            center = rotorCenter,
            style = Stroke(width = 1.5f * s),
        )
        for (i in 0 until 6) {
            rotate(degrees = rotorAngle + i * 60f, pivot = rotorCenter) {
                val blade = Path().apply {
                    moveTo(ox + 200f * s, oy + 235f * s)
                    lineTo(ox + 206f * s, oy + 251f * s)
                    lineTo(ox + 200f * s, oy + 258f * s)
                    lineTo(ox + 194f * s, oy + 251f * s)
                    close()
                }
                drawPath(path = blade, color = Color(0xFFB91C1C))
            }
        }
        drawCircle(color = Color(0xFF334155), radius = 4f * s, center = rotorCenter)

        // 7. Flow direction arrow at bottom
        val arrowColor = Color(0xFF23364B)
        drawLine(
            color = arrowColor,
            start = p(160f, 315f),
            end = p(240f, 315f),
            strokeWidth = 3f * s,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = arrowColor,
            start = p(230f, 305f),
            end = p(240f, 315f),
            strokeWidth = 3f * s,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = arrowColor,
            start = p(240f, 315f),
            end = p(230f, 325f),
            strokeWidth = 3f * s,
            cap = StrokeCap.Round,
        )
    }
}

private fun createMeterPhotoFile(context: Context): File {
    val dir = File(context.cacheDir, "meter_captures").apply { mkdirs() }
    return File(dir, "meter_${System.currentTimeMillis()}.jpg")
}

private fun sha256File(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val bytes = md.digest(file.readBytes())
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun sha256Hex(input: String): String {
    val md = MessageDigest.getInstance("SHA-256")
    return md.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
}

private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", v)
private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", v)
