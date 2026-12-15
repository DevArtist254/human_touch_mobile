package com.purveyor.ops.lifecycle.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview as CameraXPreview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.MechanicalMeterDials
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.VolumeCapturePreview
import com.purveyor.ops.lifecycle.domain.VolumeInputUnit
import com.purveyor.ops.ui.PurveyorBackHandler
import java.io.File
import java.security.MessageDigest
import java.util.Locale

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
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraOpen by remember { mutableStateOf(false) }

    // Pressing Back while the CameraX viewfinder is open closes the viewfinder first
    PurveyorBackHandler(isBackEnabled = cameraOpen) {
        cameraOpen = false
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (granted) cameraOpen = true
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
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Asset: ${state.assetId} • ${if (state.pendingSyncCount == 0) "Online · Synced" else "Pending Uploads: ${state.pendingSyncCount}"}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (onBack != null) {
                OutlinedButton(onClick = onBack) { Text("← Back") }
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        state.statusMessage?.let { msg ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Filter Stage Selector
        if (state.filterUnits.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.filterUnits.forEach { unit ->
                    FilterChip(
                        selected = state.selectedFilterUnitId == unit.unitId,
                        onClick = { viewModel.selectFilterUnit(unit.unitId) },
                        label = { Text("${unit.unitId} (${fmt2(unit.cumulativeVolumeM3)} m³)") },
                    )
                }
            }
        }

        // 1. CameraX Meter Capture Card (Locks Timestamp Immediately at Shutter Press)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Step 1: Capture Meter Photo (Locks Timestamp)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MeterType.entries.forEach { type ->
                        FilterChip(
                            selected = state.meterType == type,
                            onClick = { viewModel.updateMeterType(type) },
                            label = { Text(type.label) },
                        )
                    }
                }

                if (cameraOpen && hasCameraPermission) {
                    CameraXMeterCaptureView(
                        onPhotoCaptured = { filePath, sha256 ->
                            cameraOpen = false
                            viewModel.lockShutterCapture(
                                photoUri = filePath,
                                photoSha256 = sha256,
                            )
                        },
                        onCancel = { cameraOpen = false },
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (hasCameraPermission) {
                                    cameraOpen = true
                                } else {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text("Open CameraX Meter View")
                        }
                        OutlinedButton(
                            onClick = {
                                // Emulator/field fallback capture locking real monotonic + server-calibrated timestamp
                                val suggested = state.previousReading?.confirmedVolumeM3?.plus(12.5)
                                viewModel.lockShutterCapture(
                                    photoUri = "content://purveyor/meters/${state.assetId}_${System.currentTimeMillis()}.jpg",
                                    photoSha256 = sha256Hex("meter-${state.assetId}-${System.currentTimeMillis()}"),
                                    ocrSuggestedVolumeM3 = suggested,
                                    ocrConfidence = if (suggested != null) 0.89 else null,
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text("Test Photo + OCR")
                        }
                    }
                }
            }
        }

        // 2. Side-by-Side Photo Preview + Mandatory Human Volume Confirmation Card
        state.shutterLock?.let { lock ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Step 2: Verify Photo & Confirm Volume (m³)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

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
                        Column(
                            modifier = Modifier.weight(0.55f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("LOCKED SHUTTER EVIDENCE", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text("Captured: ${lock.capturedAtDeviceIsoUtc}", style = MaterialTheme.typography.bodySmall)
                            Text("Monotonic: ${lock.monotonicElapsedMs} ms", style = MaterialTheme.typography.bodySmall)
                            Text("SHA-256: ${lock.photoSha256.take(12)}…", style = MaterialTheme.typography.bodySmall)
                            lock.ocrSuggestedVolumeM3?.let { ocr ->
                                Text(
                                    text = "OCR Suggestion: ${fmt4(ocr)} m³ (${((lock.ocrConfidence ?: 0.0) * 100).toInt()}%) — verify every digit!",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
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
                            Text("Red Dials", style = MaterialTheme.typography.labelMedium)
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
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { viewModel.confirmAndSaveCapture(accessToken, deviceId, autoSync = true) },
                            enabled = state.humanConfirmedDigits,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Confirm & Update Filter RUL")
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
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Save for Review")
                            }
                        }
                    }
                }
            }
        }

        // 3. Triggered Threshold Alerts
        if (state.triggeredAlerts.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("ASSET CHANNEL ALERTS TRIGGERED", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    state.triggeredAlerts.forEach { a ->
                        Text("• [${a.severity}] ${a.title}: ${a.message}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // 4. Filter Media Units Lifecycle, Backwash & RUL Dashboard
        state.filterUnits.forEach { unit ->
            FilterMediaLifecycleCard(unit = unit)
        }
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
                shape = RoundedCornerShape(6.dp),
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
        shape = RoundedCornerShape(8.dp),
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
        shape = RoundedCornerShape(8.dp),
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
private fun FilterMediaLifecycleCard(unit: FilterMediaLifecycleState) {
    val bg = when (unit.lifecycleStatus) {
        FilterLifecycleStatus.CRITICAL_REPLACE -> MaterialTheme.colorScheme.errorContainer
        FilterLifecycleStatus.MAINTENANCE_SOON, FilterLifecycleStatus.BACKWASH_DUE ->
            MaterialTheme.colorScheme.tertiaryContainer
        FilterLifecycleStatus.HEALTHY -> MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = bg),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${unit.unitName} (${unit.unitId})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(unit.lifecycleStatus.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
            Text(
                text = "Cumulative Treated: ${fmt2(unit.cumulativeVolumeM3)} / ${fmt2(unit.ratedCapacityM3)} m³ • BV: ${fmt2(unit.bedVolumesTreated)}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "Derived Flow: ${unit.latestFlowRateM3h?.let { "${fmt3(it)} m³/h" } ?: "-"} " +
                    "(Flow Loss: ${fmt2(unit.flowLossPct)}%) • Throughput: ${unit.dailyThroughputM3Day?.let { "${fmt2(it)} m³/day" } ?: "-"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "RUL Remaining: ${fmt2(unit.rulRemainingM3)} m³ " +
                    "(~${unit.rulEstimatedDays?.let { "${fmt2(it)} days" } ?: "N/A"}) • Risk: ${fmt2(unit.predictiveRiskScore)}/100",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Since Backwash: ${fmt2(unit.volumeSinceBackwashM3)} / ${fmt2(unit.backwashVolumeThresholdM3)} m³ " +
                    if (unit.backwashRequired) "⚠ BACKWASH REQUIRED" else "✓ OK",
                style = MaterialTheme.typography.bodySmall,
            )
        }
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
