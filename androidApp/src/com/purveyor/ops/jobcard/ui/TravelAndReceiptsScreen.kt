package com.purveyor.ops.jobcard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.purveyor.ops.jobcard.domain.GeoSyncStatus
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.ReceiptCategory
import com.purveyor.ops.jobcard.domain.ReceiptUploadStatus
import com.purveyor.ops.jobcard.domain.StartWorkGateStatus
import com.purveyor.ops.jobcard.domain.TransportRangeStatus
import com.purveyor.ops.jobcard.domain.TransportReceiptItem
import com.purveyor.ops.jobcard.domain.TravelExpenseEvaluator
import com.purveyor.ops.jobcard.domain.TravelMilestoneType
import com.purveyor.ops.jobcard.domain.TravelSession
import com.purveyor.ops.network.BackendMediaClient
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.security.LocationResult
import com.purveyor.ops.security.LocationTracker
import com.purveyor.ops.ui.PurveyorBackHandler
import com.purveyor.ops.ui.PurveyorBrandColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val GateGreenBg = PurveyorBrandColors.MintCard
private val GateGreenFg = PurveyorBrandColors.EmeraldDark
private val GateAmberBg = PurveyorBrandColors.AmberSoft
private val GateAmberFg = PurveyorBrandColors.AmberInk
private val GateRedBg = PurveyorBrandColors.CrimsonSoft
private val GateRedFg = PurveyorBrandColors.Crimson

@Composable
fun StartWorkGateBanner(
    gate: StartWorkGateStatus,
    modifier: Modifier = Modifier,
) {
    val bg: Color
    val fg: Color
    val border: Color
    when {
        gate.workStartUnlocked -> {
            bg = GateGreenBg
            fg = GateGreenFg
            border = PurveyorBrandColors.Emerald.copy(alpha = 0.55f)
        }
        gate.geoSyncStatus == GeoSyncStatus.MOCK_FLAGGED -> {
            bg = GateRedBg
            fg = GateRedFg
            border = PurveyorBrandColors.Crimson.copy(alpha = 0.5f)
        }
        else -> {
            bg = GateAmberBg
            fg = GateAmberFg
            border = PurveyorBrandColors.Amber.copy(alpha = 0.5f)
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (gate.workStartUnlocked) {
                    "Start-Work Gate: UNLOCKED ✓"
                } else {
                    "Start-Work Gate: LOCKED"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = fg,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GateStatusChip(
                    label = gate.departedBadge,
                    satisfied = gate.departed,
                )
                GateStatusChip(
                    label = if (gate.arrived && gate.workStartUnlocked) "Arrived ✓" else "Arrival Pending",
                    satisfied = gate.arrived && gate.workStartUnlocked,
                )
            }
            Text(
                text = gate.geoBadge,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = fg,
            )
            if (!gate.workStartUnlocked && !gate.blockingReason.isNullOrBlank()) {
                Text(
                    text = gate.blockingReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = fg,
                )
            }
        }
    }
}

@Composable
private fun GateStatusChip(
    label: String,
    satisfied: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (satisfied) PurveyorBrandColors.EmeraldDark else PurveyorBrandColors.Charcoal,
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TravelAndReceiptsScreen(
    job: JobCard,
    session: TravelSession?,
    liveTravelElapsedMs: Long,
    gate: StartWorkGateStatus,
    pendingTravelSyncCount: Int,
    accessToken: String?,
    deviceId: String?,
    onDepartForSite: (note: String, fixOverride: GeoFix?) -> Unit,
    onMarkArrivedAndSyncGeo: (fixOverride: GeoFix?) -> Unit,
    onRequestSupervisorGeoOverride: (reason: String, approvedBy: String, fixOverride: GeoFix?) -> Unit,
    onAddOrUpdateReceipt: (
        amount: Double,
        category: ReceiptCategory,
        note: String,
        localPhotoUri: String?,
        compressedPhotoUri: String?,
        receiptIdOverride: String?,
    ) -> Unit,
    onRemoveReceipt: (receiptId: String) -> Unit,
    onLogWaypointOrRest: (TravelMilestoneType, String) -> Unit,
    onStartOnSiteWork: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val locationTracker = remember(context) { LocationTracker(context.applicationContext) }

    var departureNote by remember { mutableStateOf("") }
    var geoBusy by remember { mutableStateOf(false) }
    var geoStatusMessage by remember { mutableStateOf<String?>(null) }
    var pendingGeoAction by remember { mutableStateOf<String?>(null) }

    // Supervisor override state
    var showOverrideForm by remember { mutableStateOf(false) }
    var overrideReason by remember { mutableStateOf("") }
    var overrideApprovedBy by remember { mutableStateOf("Operations Supervisor") }

    // Receipt composer state
    var showReceiptComposer by remember { mutableStateOf(false) }
    var editingReceiptId by remember { mutableStateOf<String?>(null) }
    var receiptAmountInput by remember { mutableStateOf("") }
    var receiptCategory by remember { mutableStateOf(ReceiptCategory.FUEL) }
    var receiptNoteInput by remember { mutableStateOf("") }
    var receiptLocalUri by remember { mutableStateOf<String?>(null) }
    var receiptCompressedUri by remember { mutableStateOf<String?>(null) }
    var receiptFormError by remember { mutableStateOf<String?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    var receiptPhotoStatus by remember { mutableStateOf<String?>(null) }

    // Single unified Back handler closes inline receipt composer or override form before stepping back
    PurveyorBackHandler(isBackEnabled = showReceiptComposer || showOverrideForm) {
        if (showReceiptComposer) {
            showReceiptComposer = false
            editingReceiptId = null
            receiptFormError = null
        } else if (showOverrideForm) {
            showOverrideForm = false
        }
    }

    fun executeLocationAction(action: String) {
        scope.launch {
            geoBusy = true
            geoStatusMessage = "Fetching high-accuracy GPS fix…"
            val result = withContext(Dispatchers.IO) { locationTracker.getCurrentFix() }
            geoBusy = false
            when (result) {
                is LocationResult.Success -> {
                    geoStatusMessage = "GPS Fix: ${String.format(Locale.US, "%.5f, %.5f", result.fix.lat, result.fix.lng)} (±${result.fix.accuracyMeters.toInt()}m)"
                    when (action) {
                        "DEPART" -> {
                            onDepartForSite(departureNote.trim(), result.fix)
                            departureNote = ""
                        }
                        "ARRIVE" -> onMarkArrivedAndSyncGeo(result.fix)
                        "OVERRIDE" -> {
                            onRequestSupervisorGeoOverride(
                                overrideReason.trim(),
                                overrideApprovedBy.trim(),
                                result.fix,
                            )
                            showOverrideForm = false
                            overrideReason = ""
                        }
                    }
                }
                is LocationResult.PermissionDenied -> {
                    geoStatusMessage = "Location permission denied. Enable GPS to verify site geofence."
                    if (action == "DEPART") {
                        onDepartForSite(departureNote.trim(), null)
                        departureNote = ""
                    } else if (action == "OVERRIDE") {
                        onRequestSupervisorGeoOverride(overrideReason.trim(), overrideApprovedBy.trim(), null)
                        showOverrideForm = false
                        overrideReason = ""
                    }
                }
                is LocationResult.Unavailable -> {
                    geoStatusMessage = "GPS unavailable: ${result.reason}"
                    if (action == "DEPART") {
                        onDepartForSite(departureNote.trim(), null)
                        departureNote = ""
                    } else if (action == "OVERRIDE") {
                        onRequestSupervisorGeoOverride(overrideReason.trim(), overrideApprovedBy.trim(), null)
                        showOverrideForm = false
                        overrideReason = ""
                    }
                }
            }
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { perms ->
        val granted = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val queued = pendingGeoAction
        pendingGeoAction = null
        if (queued != null) {
            if (granted) {
                executeLocationAction(queued)
            } else {
                geoStatusMessage = "Location permission is required for Site Geolocation Sync."
                if (queued == "DEPART") {
                    onDepartForSite(departureNote.trim(), null)
                    departureNote = ""
                }
            }
        }
    }

    fun requestGpsAndRun(action: String) {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasFine || hasCoarse) {
            executeLocationAction(action)
        } else {
            pendingGeoAction = action
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    // Camera capture + FileProvider launcher for transport receipts
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            scope.launch {
                val compressedPath = withContext(Dispatchers.IO) {
                    BackendMediaClient.compressImageFileInPlace(file)
                }
                receiptLocalUri = file.absolutePath
                receiptCompressedUri = compressedPath
                receiptPhotoStatus = "Receipt photo captured (${file.name})"
            }
        } else {
            receiptPhotoStatus = "Camera capture cancelled."
        }
    }

    fun launchReceiptCamera() {
        runCatching {
            val (file, contentUri) = BackendMediaClient.createCameraCaptureTarget(
                context = context,
                assetId = job.assetId.ifBlank { job.jobCardNo },
            )
            pendingCameraFile = file
            takePictureLauncher.launch(contentUri)
        }.onFailure { err ->
            receiptPhotoStatus = "Camera error: ${err.message}"
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchReceiptCamera()
        } else {
            receiptPhotoStatus = "Camera permission denied — choose a photo from Gallery instead."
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
                            "rcpt_gal_${System.currentTimeMillis()}.jpg",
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
                receiptLocalUri = uri.toString()
                receiptCompressedUri = copied
                receiptPhotoStatus = "Receipt photo attached from gallery"
            }
        }
    }

    // 1. Start-Work Gate Banner (always visible at top)
    StartWorkGateBanner(gate = gate)

    // 2. Departure & Arrival Live Timer Card
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Departure & Arrival Timer",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "Channel: ${job.channelHandle} • Site: ${job.siteName.ifBlank { job.siteLocation }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
                if (pendingTravelSyncCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = GateAmberBg,
                        border = BorderStroke(1.dp, PurveyorBrandColors.Amber.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = "Queued: $pendingTravelSyncCount",
                            color = GateAmberFg,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            ClientSiteAssetIdentityBlock(job)

            // Large live monotonic timer display (dark telemetry strip matching Meter tab)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF0E141B),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = when {
                            session?.hasArrived == true && session.workStartUnlocked -> "TOTAL TRAVEL DURATION"
                            session?.isTimerRunning == true -> "EN ROUTE — DEPARTURE TIMER RUNNING"
                            else -> "DEPARTURE TIMER (READY)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (session?.hasArrived == true && session.workStartUnlocked) {
                            PurveyorBrandColors.Emerald
                        } else {
                            PurveyorBrandColors.Cyan
                        },
                    )
                    Text(
                        text = TravelExpenseEvaluator.formatDurationHms(liveTravelElapsedMs),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    val siteCoordText = if (job.siteLat != null && job.siteLng != null) {
                        val distInfo = session?.distanceToSiteM?.let { " • Current distance: ${it.toInt()}m" }.orEmpty()
                        "Site Geofence: ≤ ${job.geofenceRadiusM.toInt()}m$distInfo"
                    } else {
                        "Site GPS check active (mock-location protected)"
                    }
                    Text(
                        text = siteCoordText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    if (!geoStatusMessage.isNullOrBlank()) {
                        Text(
                            text = geoStatusMessage!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = PurveyorBrandColors.Cyan,
                        )
                    }
                }
            }

            if (session == null || !session.hasDeparted) {
                OutlinedTextField(
                    value = departureNote,
                    onValueChange = { departureNote = it },
                    label = { Text("Departure Note (Optional — e.g. Route / Vehicle)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { requestGpsAndRun("DEPART") },
                    enabled = !geoBusy,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Emerald,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (geoBusy) "Acquiring GPS…" else "Depart for Site (Start Timer)",
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { requestGpsAndRun("ARRIVE") },
                        enabled = !geoBusy,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (gate.workStartUnlocked) PurveyorBrandColors.Cyan else PurveyorBrandColors.Emerald,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            when {
                                geoBusy -> "Syncing GPS…"
                                gate.workStartUnlocked -> "Re-Sync Site Location"
                                else -> "Mark Arrived / Sync Site Location"
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                // Quick transit / rest buttons while en route
                if (!gate.workStartUnlocked) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onLogWaypointOrRest(TravelMilestoneType.WAYPOINT, "Transit Waypoint") },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                            modifier = Modifier.weight(1f),
                        ) { Text("Log Waypoint", color = PurveyorBrandColors.Ink) }
                        OutlinedButton(
                            onClick = { onLogWaypointOrRest(TravelMilestoneType.REST_REQUEST, "Safety Rest Stop") },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                            modifier = Modifier.weight(1f),
                        ) { Text("Rest Stop", color = PurveyorBrandColors.Ink) }
                    }
                }
            }

            // Supervisor Geo-Override escalation when GPS is blocked / out-of-range
            if (session?.hasDeparted == true && !gate.workStartUnlocked) {
                HorizontalDivider(color = PurveyorBrandColors.NeutralBorder)
                TextButton(
                    onClick = { showOverrideForm = !showOverrideForm },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (showOverrideForm) {
                            "Hide Supervisor Geo-Override Escalation"
                        } else {
                            "GPS Blocked at Site? Request Supervisor Geo-Override"
                        },
                        color = PurveyorBrandColors.AmberInk,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (showOverrideForm) {
                    OutlinedTextField(
                        value = overrideApprovedBy,
                        onValueChange = { overrideApprovedBy = it },
                        label = { Text("Approving Supervisor / Admin") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = overrideReason,
                        onValueChange = { overrideReason = it },
                        label = { Text("Escalation Reason (e.g. Indoor basement plant room, no GPS lock)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { requestGpsAndRun("OVERRIDE") },
                        enabled = !geoBusy && overrideReason.trim().length >= 5,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Amber,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Log Documented Geo-Override & Unlock", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // 3. Transport Receipts & Amounts List Card
    val receipts = session?.receipts ?: emptyList()
    val totalAmount = session?.totalReceiptsAmount ?: TravelExpenseEvaluator.sumReceipts(receipts)
    val tMin = session?.transportMinAmount ?: job.billingConfig.transportMinAmount
    val tMax = session?.transportMaxAmount ?: job.billingConfig.transportMaxAmount
    val rangeStatus = session?.transportRangeStatus
        ?: TravelExpenseEvaluator.evaluateTransportRange(totalAmount, tMin, tMax)

    val rangeBg: Color
    val rangeFg: Color
    val rangeBorder: Color
    when (rangeStatus) {
        TransportRangeStatus.WITHIN_RANGE -> {
            rangeBg = GateGreenBg
            rangeFg = GateGreenFg
            rangeBorder = PurveyorBrandColors.Emerald.copy(alpha = 0.5f)
        }
        TransportRangeStatus.BELOW_MIN -> {
            rangeBg = GateAmberBg
            rangeFg = GateAmberFg
            rangeBorder = PurveyorBrandColors.Amber.copy(alpha = 0.45f)
        }
        TransportRangeStatus.ABOVE_MAX_FLAGGED -> {
            rangeBg = GateRedBg
            rangeFg = GateRedFg
            rangeBorder = PurveyorBrandColors.Crimson.copy(alpha = 0.45f)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Transport Receipts & Amounts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "${receipts.size} receipt(s) • Posts TRANSPORT_COST_UPDATE to ${job.channelHandle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Muted,
                    )
                }
                Button(
                    onClick = {
                        editingReceiptId = null
                        receiptAmountInput = ""
                        receiptCategory = ReceiptCategory.FUEL
                        receiptNoteInput = ""
                        receiptLocalUri = null
                        receiptCompressedUri = null
                        receiptPhotoStatus = null
                        receiptFormError = null
                        showReceiptComposer = !showReceiptComposer
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PurveyorBrandColors.Cyan,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(
                        if (showReceiptComposer && editingReceiptId == null) "Close" else "+ Add Receipt",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Live Total + Approved Range validation pill
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = rangeBg,
                border = BorderStroke(1.dp, rangeBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Total Receipts",
                            style = MaterialTheme.typography.labelLarge,
                            color = rangeFg,
                        )
                        Text(
                            text = "KES ${String.format(Locale.US, "%,.2f", totalAmount)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = rangeFg,
                        )
                    }
                    val boundsText = if (tMin != null || tMax != null) {
                        "Approved range: KES ${String.format(Locale.US, "%,.0f", tMin ?: 0.0)} – KES ${String.format(Locale.US, "%,.0f", tMax ?: 0.0)} • ${rangeStatus.displayLabel}"
                    } else {
                        "Range check: ${rangeStatus.displayLabel}"
                    }
                    Text(
                        text = boundsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = rangeFg,
                    )
                }
            }

            // Inline Add / Edit Receipt Composer
            if (showReceiptComposer) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.SoftCardSurface,
                    border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (editingReceiptId != null) "Edit Transport Receipt" else "New Transport Receipt",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Ink,
                        )
                        OutlinedTextField(
                            value = receiptAmountInput,
                            onValueChange = {
                                receiptAmountInput = it
                                receiptFormError = null
                            },
                            label = { Text("Receipt Amount (KES) *") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Category", style = MaterialTheme.typography.labelMedium, color = PurveyorBrandColors.Ink)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ReceiptCategory.entries.forEach { cat ->
                                FilterChip(
                                    selected = receiptCategory == cat,
                                    onClick = { receiptCategory = cat },
                                    label = { Text(cat.label) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = receiptNoteInput,
                            onValueChange = { receiptNoteInput = it },
                            label = { Text("Note / Vendor (e.g. Fuel station, Matatu/Boda stage, Toll gate)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        launchReceiptCamera()
                                    } else {
                                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, PurveyorBrandColors.Cyan),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Camera Photo", color = PurveyorBrandColors.CyanDark)
                            }
                            OutlinedButton(
                                onClick = { galleryPickerLauncher.launch("image/*") },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Gallery / File", color = PurveyorBrandColors.Ink)
                            }
                        }

                        if (!receiptPhotoStatus.isNullOrBlank()) {
                            Text(
                                text = receiptPhotoStatus!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = PurveyorBrandColors.CyanDark,
                            )
                        }
                        if (!receiptFormError.isNullOrBlank()) {
                            Text(
                                text = receiptFormError!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = PurveyorBrandColors.Crimson,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    showReceiptComposer = false
                                    editingReceiptId = null
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
                                modifier = Modifier.weight(1f),
                            ) { Text("Cancel", color = PurveyorBrandColors.Ink) }
                            Button(
                                onClick = {
                                    val parsed = receiptAmountInput.trim().toDoubleOrNull()
                                    if (parsed == null || parsed <= 0.0) {
                                        receiptFormError = "Enter a valid amount greater than 0 KES."
                                        return@Button
                                    }
                                    onAddOrUpdateReceipt(
                                        parsed,
                                        receiptCategory,
                                        receiptNoteInput.trim(),
                                        receiptLocalUri,
                                        receiptCompressedUri,
                                        editingReceiptId,
                                    )
                                    showReceiptComposer = false
                                    editingReceiptId = null
                                    receiptAmountInput = ""
                                    receiptNoteInput = ""
                                    receiptLocalUri = null
                                    receiptCompressedUri = null
                                    receiptPhotoStatus = null
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PurveyorBrandColors.Emerald,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    if (editingReceiptId != null) "Update Receipt" else "Save Receipt",
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }

            // Itemized Receipt List
            if (receipts.isEmpty()) {
                Text(
                    text = "No transport receipts added yet. Tap '+ Add Receipt' to attach fuel, fare, toll, or parking receipts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PurveyorBrandColors.Muted,
                )
            } else {
                receipts.forEach { item ->
                    ReceiptItemRow(
                        item = item,
                        accessToken = accessToken,
                        deviceId = deviceId,
                        onEdit = {
                            editingReceiptId = item.receiptId
                            receiptAmountInput = String.format(Locale.US, "%.2f", item.amount)
                            receiptCategory = item.categoryLabel
                            receiptNoteInput = item.note
                            receiptLocalUri = item.localPhotoUri
                            receiptCompressedUri = item.compressedPhotoUri
                            receiptPhotoStatus = if (!item.localPhotoUri.isNullOrBlank() || !item.remotePhotoUrl.isNullOrBlank()) {
                                "Existing receipt photo attached"
                            } else {
                                null
                            }
                            showReceiptComposer = true
                        },
                        onDelete = { onRemoveReceipt(item.receiptId) },
                    )
                }
            }
        }
    }

    // 4. Gated Start On-Site Work CTA (after Pre-Site Checklist + Site Arrival Geo Sync)
    Button(
        onClick = onStartOnSiteWork,
        enabled = gate.workStartUnlocked,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = PurveyorBrandColors.Emerald,
            contentColor = Color.White,
            disabledContainerColor = PurveyorBrandColors.SoftCardSurface,
            disabledContentColor = PurveyorBrandColors.Muted,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            if (gate.workStartUnlocked) {
                "Start On-Site Work →"
            } else {
                "Start Work Locked — Depart & Sync Site Geolocation First"
            },
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ReceiptItemRow(
    item: TransportReceiptItem,
    accessToken: String?,
    deviceId: String?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var previewBitmap by remember(item.receiptId, item.localPhotoUri, item.compressedPhotoUri, item.remotePhotoUrl) {
        mutableStateOf<Bitmap?>(null)
    }
    LaunchedEffect(item.receiptId, item.localPhotoUri, item.compressedPhotoUri, item.remotePhotoUrl) {
        val hasPhoto = !item.localPhotoUri.isNullOrBlank() ||
            !item.compressedPhotoUri.isNullOrBlank() ||
            !item.remotePhotoUrl.isNullOrBlank()
        if (hasPhoto) {
            val loaded = withContext(Dispatchers.IO) {
                BackendMediaClient.loadPhotoBitmap(
                    remoteUrl = item.remotePhotoUrl,
                    localUri = item.localPhotoUri,
                    compressedUri = item.compressedPhotoUri,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                    maxDimension = 480,
                )
            }
            previewBitmap = loaded.first
        }
    }

    val statusColor = when (item.uploadStatus) {
        ReceiptUploadStatus.SYNCED -> GateGreenFg
        ReceiptUploadStatus.FAILED -> GateRedFg
        else -> GateAmberFg
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SoftCardSurface,
        border = BorderStroke(1.dp, PurveyorBrandColors.NeutralBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap!!.asImageBitmap(),
                    contentDescription = "Receipt photo for ${item.categoryLabel.label}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = item.categoryLabel.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                    Text(
                        text = "${item.currency} ${String.format(Locale.US, "%,.2f", item.amount)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Ink,
                    )
                }
                if (item.note.isNotBlank()) {
                    Text(
                        text = item.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = PurveyorBrandColors.Charcoal,
                    )
                }
                Text(
                    text = "${item.uploadStatus.displayLabel}${if (!item.localPhotoUri.isNullOrBlank() || !item.remotePhotoUrl.isNullOrBlank()) " • Photo attached" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onEdit) {
                    Text("Edit", color = PurveyorBrandColors.CyanDark, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onDelete) {
                    Text("Remove", color = PurveyorBrandColors.Crimson)
                }
            }
        }
    }
}
