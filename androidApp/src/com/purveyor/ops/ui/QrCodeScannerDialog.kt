package com.purveyor.ops.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * Decoded Purveyor machine sticker QR payload.
 */
data class ParsedMachineQr(
    val assetId: String?,
    val qrTokenId: String?,
    val rawValue: String,
)

/**
 * Pure JVM-safe parser for Purveyor machine sticker QR payloads.
 *
 * Supported formats:
 * 1. Pipe-delimited sticker payload: `ASSET_ID|QR_TOKEN_ID`
 * 2. Deep-link or web URL: `purveyor://qr?asset=RO-PLANT-01&token=qr_abc123`
 *    or `https://dashboard.devartist.art/qr?asset_id=...&qr_token_id=...`
 * 3. JSON object: `{"asset_id":"RO-PLANT-01","qr_token_id":"qr_abc123"}`
 * 4. Raw opaque token: `qr_abc123...` or `qr-ro-plant-01`
 */
object MachineQrPayloadParser {
    private val TOKEN_PATTERN = Regex("^qr[_-][A-Za-z0-9_-]{3,}$", RegexOption.IGNORE_CASE)

    fun parse(raw: String): ParsedMachineQr? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // 1. JSON payload
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val parsed = runCatching {
                val json = JSONObject(trimmed)
                val asset = firstNonBlank(
                    json.optString("asset_id"),
                    json.optString("assetId"),
                    json.optString("asset"),
                )
                val token = firstNonBlank(
                    json.optString("qr_token_id"),
                    json.optString("qrTokenId"),
                    json.optString("qr_token"),
                    json.optString("token"),
                )
                if (asset != null || token != null) {
                    ParsedMachineQr(assetId = asset, qrTokenId = token, rawValue = trimmed)
                } else {
                    null
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // 2. URI / deep link payload (purveyor://qr?asset=...&token=... or https://...?asset_id=...&qr_token_id=...)
        if (trimmed.contains("://")) {
            val parsed = runCatching {
                val uri = URI(trimmed)
                val params = parseQueryParams(uri.rawQuery.orEmpty())
                val asset = firstNonBlank(
                    params["asset_id"],
                    params["assetId"],
                    params["asset"],
                )
                val token = firstNonBlank(
                    params["qr_token_id"],
                    params["qrTokenId"],
                    params["qr_token"],
                    params["token"],
                )
                if (asset != null || token != null) {
                    ParsedMachineQr(assetId = asset, qrTokenId = token, rawValue = trimmed)
                } else {
                    null
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // 3. Pipe-delimited machine sticker: ASSET_ID|QR_TOKEN_ID
        if (trimmed.contains("|")) {
            val parts = trimmed.split("|", limit = 2)
            val asset = parts.getOrNull(0)?.trim()?.takeIf { it.isNotBlank() }
            val token = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            if (asset != null && token != null) {
                return ParsedMachineQr(assetId = asset, qrTokenId = token, rawValue = trimmed)
            }
        }

        // 4. Bare Purveyor QR token (qr_... or qr-...)
        if (TOKEN_PATTERN.matches(trimmed)) {
            return ParsedMachineQr(assetId = null, qrTokenId = trimmed, rawValue = trimmed)
        }

        return null
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = decodeUrlComponent(pair.substring(0, idx)).trim()
            val value = decodeUrlComponent(pair.substring(idx + 1)).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeUrlComponent(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun firstNonBlank(vararg candidates: String?): String? =
        candidates.firstOrNull { !it.isNullOrBlank() && !it.equals("null", ignoreCase = true) }?.trim()
}

/**
 * Full-screen CameraX + ML Kit QR Code Scanner modal for Purveyor machine stickers.
 *
 * Uses [LifecycleCameraController] and [MlKitAnalyzer] with `Barcode.FORMAT_QR_CODE`
 * to decode stickers cleanly on the main thread and release camera/ML resources on dispose.
 */
@Composable
fun QrCodeScannerDialog(
    onDismiss: () -> Unit,
    onQrScanned: (ParsedMachineQr) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var scannedOnce by remember { mutableStateOf(false) }
    var invalidQrHint by remember { mutableStateOf<String?>(null) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        permissionRequested = true
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !permissionRequested) {
            permissionRequested = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (hasCameraPermission) {
                val cameraController = remember(context) {
                    LifecycleCameraController(context).apply {
                        cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                    }
                }
                val barcodeScanner = remember {
                    val options = BarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                        .build()
                    BarcodeScanning.getClient(options)
                }

                DisposableEffect(lifecycleOwner, cameraController, barcodeScanner) {
                    val mainExecutor = ContextCompat.getMainExecutor(context)
                    val analyzer = MlKitAnalyzer(
                        listOf(barcodeScanner),
                        ImageAnalysis.COORDINATE_SYSTEM_ORIGINAL,
                        mainExecutor,
                    ) { result ->
                        if (scannedOnce) return@MlKitAnalyzer
                        val barcodes = result.getValue(barcodeScanner) ?: return@MlKitAnalyzer
                        for (barcode in barcodes) {
                            val raw = barcode.rawValue ?: continue
                            val parsed = MachineQrPayloadParser.parse(raw)
                            if (parsed != null) {
                                scannedOnce = true
                                invalidQrHint = null
                                onQrScanned(parsed)
                                return@MlKitAnalyzer
                            } else {
                                invalidQrHint = "QR detected, but it is not a Purveyor machine sticker."
                            }
                        }
                    }
                    cameraController.setImageAnalysisAnalyzer(mainExecutor, analyzer)
                    cameraController.bindToLifecycle(lifecycleOwner)

                    onDispose {
                        runCatching { cameraController.clearImageAnalysisAnalyzer() }
                        runCatching { cameraController.unbind() }
                        runCatching { barcodeScanner.close() }
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            controller = cameraController
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // Dark scrim with transparent rounded viewfinder cutout + Cyan corner brackets
                QrScannerViewfinderOverlay(
                    modifier = Modifier.fillMaxSize(),
                )

                // Top header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Scan Machine QR Sticker",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Align the Purveyor sticker inside the frame",
                            color = Color.White.copy(alpha = 0.82f),
                            fontSize = 12.5.sp,
                        )
                    }
                    Surface(
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Close QR scanner"
                            }
                            .clickable(role = Role.Button, onClick = onDismiss),
                    ) {
                        Text(
                            text = "Close",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                // Bottom controls: hint banner + torch toggle
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    invalidQrHint?.let { hint ->
                        Surface(
                            color = PurveyorBrandColors.Crimson.copy(alpha = 0.92f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = hint,
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    Surface(
                        color = if (torchEnabled) PurveyorBrandColors.Cyan else Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .semantics(mergeDescendants = true) {
                                contentDescription = if (torchEnabled) "Turn flashlight off" else "Turn flashlight on"
                            }
                            .clickable(role = Role.Button) {
                                val next = !torchEnabled
                                torchEnabled = next
                                runCatching { cameraController.enableTorch(next) }
                            },
                    ) {
                        Text(
                            text = if (torchEnabled) "Flashlight: ON" else "Flashlight: OFF",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
            } else {
                // Camera permission required fallback
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Camera Permission Required",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Allow camera access so Purveyor can scan the QR sticker mounted on your water treatment machine.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    Button(
                        onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.buttonColors(containerColor = PurveyorBrandColors.Cyan),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Grant Camera Permission", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Enter QR ID Manually", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun QrScannerViewfinderOverlay(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
        },
    ) {
        val boxSize = (size.minDimension * 0.68f).coerceAtMost(300.dp.toPx())
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f
        val cornerRadius = 10.dp.toPx()

        // Semi-transparent overlay
        drawRect(color = Color.Black.copy(alpha = 0.55f))

        // Clear viewfinder cutout
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            blendMode = BlendMode.Clear,
        )

        // Subtle inner guide outline
        drawRoundRect(
            color = Color.White.copy(alpha = 0.35f),
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            style = Stroke(width = 1.5.dp.toPx()),
        )

        // Cyan corner brackets
        val bracketLen = 30.dp.toPx()
        val strokeWidth = 4.dp.toPx()
        val cyan = PurveyorBrandColors.Cyan

        // Top-left
        drawLine(cyan, Offset(left, top + bracketLen), Offset(left, top), strokeWidth, StrokeCap.Round)
        drawLine(cyan, Offset(left, top), Offset(left + bracketLen, top), strokeWidth, StrokeCap.Round)
        // Top-right
        drawLine(cyan, Offset(left + boxSize - bracketLen, top), Offset(left + boxSize, top), strokeWidth, StrokeCap.Round)
        drawLine(cyan, Offset(left + boxSize, top), Offset(left + boxSize, top + bracketLen), strokeWidth, StrokeCap.Round)
        // Bottom-left
        drawLine(cyan, Offset(left, top + boxSize - bracketLen), Offset(left, top + boxSize), strokeWidth, StrokeCap.Round)
        drawLine(cyan, Offset(left, top + boxSize), Offset(left + bracketLen, top + boxSize), strokeWidth, StrokeCap.Round)
        // Bottom-right
        drawLine(cyan, Offset(left + boxSize - bracketLen, top + boxSize), Offset(left + boxSize, top + boxSize), strokeWidth, StrokeCap.Round)
        drawLine(cyan, Offset(left + boxSize, top + boxSize - bracketLen), Offset(left + boxSize, top + boxSize), strokeWidth, StrokeCap.Round)
    }
}
