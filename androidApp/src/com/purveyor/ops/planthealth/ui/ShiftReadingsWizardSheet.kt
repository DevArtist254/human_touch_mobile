package com.purveyor.ops.planthealth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.RoCalendarDate
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.domain.ShiftReadingRecord
import com.purveyor.ops.ui.PurveyorBrandColors
import com.purveyor.ops.ui.PurveyorTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Teal Shift Readings Hero Card (Screen 1) displayed at the top of Health / Shift Log.
 * Shows live Filter ΔP, RO ΔP, Recovery %, Rejection %, and Feed Pressure with AM/PM toggle,
 * plus 1-tap launch into the 7-step visual instrument wizard ("Update Readings") or "Shift Logs".
 */
@Composable
fun ShiftReadingsHeroCard(
    form: ShiftEntryFormState,
    livePreview: ShiftReadingRecord?,
    onSelectShift: (ShiftCode) -> Unit,
    onOpenWizard: () -> Unit,
    onOpenShiftLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = InstrumentPalette.TealHero,
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "1000 LPH RO ·\nShift Readings",
                        color = Color.White,
                        fontSize = 22.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        text = "Enter shift telemetry to auto-calculate Filter ΔP, Recovery %, Rejection %, and RUL.",
                        color = Color(0xFF0A2430),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                ShiftAmPmToggle(
                    selected = form.shift,
                    onSelect = onSelectShift,
                    onTealSurface = true,
                )
            }

            // Combined Dark Telemetry Bar + White Action Strip
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ShiftTelemetryDarkStrip(
                        form = form,
                        livePreview = livePreview,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Update Readings",
                            color = Color.Black,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenWizard)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        Text(
                            text = "Shift Logs",
                            color = Color.Black,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenShiftLogs)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShiftTelemetryDarkStrip(
    form: ShiftEntryFormState,
    livePreview: ShiftReadingRecord?,
) {
    val filterDp = livePreview?.filterDeltaPBar ?: run {
        val fIn = form.filterInletBar.toDoubleOrNull() ?: 0.0
        val fOut = form.filterOutletBar.toDoubleOrNull() ?: 0.0
        (fIn - fOut).coerceAtLeast(0.0)
    }
    val roDp = livePreview?.roDeltaPBar ?: run {
        val rIn = form.roInletBar.toDoubleOrNull() ?: 0.0
        val rOut = form.roRejectBar.toDoubleOrNull() ?: 0.0
        (rIn - rOut).coerceAtLeast(0.0)
    }
    val recovery = livePreview?.recoveryPct ?: 0.0
    val rejection = livePreview?.rejectionPct ?: 0.0
    val feedPressure = form.filterInletBar.toDoubleOrNull() ?: 0.0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0E141B))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TelemetryCell("Filter ΔP", String.format(Locale.US, "%.1f bar", filterDp))
        TelemetryCell("RO ΔP", String.format(Locale.US, "%.1f bar", roDp))
        TelemetryCell("Recovery", String.format(Locale.US, "%.1f%%", recovery))
        TelemetryCell("Rejection", String.format(Locale.US, "%.1f%%", rejection))
        TelemetryCell("Feed Pressure", String.format(Locale.US, "%.1f bar", feedPressure))
    }
}

@Composable
private fun TelemetryCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            color = Color(0xFF94A3B8),
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ShiftAmPmToggle(
    selected: ShiftCode,
    onSelect: (ShiftCode) -> Unit,
    onTealSurface: Boolean,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShiftCode.entries.forEach { shift ->
            val isSelected = selected == shift
            val bg = when {
                onTealSurface && isSelected -> Color.White
                onTealSurface && !isSelected -> Color.Transparent
                !onTealSurface && isSelected -> Color.White
                else -> Color.Transparent
            }
            val border = when {
                onTealSurface && isSelected -> Color.White
                onTealSurface && !isSelected -> Color(0xFF0A2430)
                !onTealSurface && isSelected -> Color(0xFF475569)
                else -> Color.Transparent
            }
            Surface(
                color = bg,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, border),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(shift) },
            ) {
                Text(
                    text = shift.label,
                    color = Color(0xFF0A2430),
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * Full-screen 7-step interactive visual Shift Readings wizard matching Screens 2–8
 * and powered by `RoInstrumentGauges` (`animation assets/` geometry).
 */
@Composable
fun ShiftReadingsWizardDialog(
    form: ShiftEntryFormState,
    livePreview: ShiftReadingRecord?,
    snapshot: PlantHealthDashboardSnapshot?,
    onUpdateForm: ((ShiftEntryFormState) -> ShiftEntryFormState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    titleOverride: String? = null,
    subtitleOverride: String? = null,
) {
    var stepIndex by remember { mutableIntStateOf(0) }
    var flowInputInGpm by remember { mutableStateOf(false) }
    val totalSteps = 7

    val flowSpec = remember(snapshot?.ratedCapacityLph) {
        RoInstrumentSpecs.flowSpecForRatedLph(snapshot?.ratedCapacityLph ?: 1000.0)
    }

    val cartridgeCard = snapshot?.consumables?.firstOrNull { it.category == RoConsumableCategory.CARTRIDGE_FILTERS }
    val membraneCard = snapshot?.consumables?.firstOrNull { it.category == RoConsumableCategory.RO_MEMBRANES }
    val chemCard = snapshot?.consumables?.firstOrNull { it.category == RoConsumableCategory.ANTISCALANT }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(InstrumentPalette.TealHero),
        ) {
            // Persistent Teal Telemetry Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = titleOverride ?: "1000 LPH RO ·\nShift Readings",
                            color = Color.White,
                            fontSize = 21.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Text(
                            text = subtitleOverride ?: "Enter shift telemetry to auto-calculate Filter ΔP, Recovery %, Rejection %, and RUL.",
                            color = Color(0xFF0A2430),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                    Text(
                        text = "✕",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.White,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ShiftTelemetryDarkStrip(form = form, livePreview = livePreview)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Updating Shift Readings",
                                color = Color.Black,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text(
                                text = "Step ${stepIndex + 1} / $totalSteps",
                                color = InstrumentPalette.TealDark,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            // White Rounded Workspace Sheet
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = Color.White,
                shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Top status row + AM/PM toggle + clickable step dots
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val hasWarnings = (livePreview?.validationWarnings?.isNotEmpty() == true) ||
                            form.dosingPumpState == DosingPumpState.FAULT
                        val statusText = when {
                            form.dosingPumpState == DosingPumpState.FAULT ->
                                "Action required — dosing pump FAULT flagged (PM-11)"
                            livePreview?.validationWarnings?.isNotEmpty() == true ->
                                livePreview.validationWarnings.first()
                            (snapshot?.urgentAttentionCount ?: 0) > 0 && stepIndex == 0 ->
                                "Action required — check stock and reorder now"
                            else -> "No Action Needed: RO Membrane"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = statusText,
                                color = if (hasWarnings || ((snapshot?.urgentAttentionCount ?: 0) > 0 && stepIndex == 0)) {
                                    InstrumentPalette.ActionRed
                                } else {
                                    InstrumentPalette.ActionGreen
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            ShiftAmPmToggle(
                                selected = form.shift,
                                onSelect = { s -> onUpdateForm { it.copy(shift = s) } },
                                onTealSurface = false,
                            )
                        }

                        // Step Dots
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (idx in 0 until totalSteps) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (idx <= stepIndex) InstrumentPalette.TealHero else Color(0xFFE2E8F0),
                                        )
                                        .clickable { stepIndex = idx },
                                )
                            }
                        }
                    }

                    // Active Step Instrument Content (Scrollable for compact phones)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (stepIndex) {
                            // Step 1: Filter Inlet & Outlet (0–10 bar gauges)
                            0 -> {
                                val fIn = form.filterInletBar.toFloatOrNull() ?: 0f
                                val fOut = form.filterOutletBar.toFloatOrNull() ?: 0f
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    RoPressureGauge(
                                        valueBar = fIn,
                                        spec = RoInstrumentSpecs.GAUGE_10_BAR,
                                        label = "Filter Inlet (bar)",
                                    )
                                    RoPressureGauge(
                                        valueBar = fOut,
                                        spec = RoInstrumentSpecs.GAUGE_10_BAR,
                                        label = "Filter Outlet (bar)",
                                    )
                                }
                                InstrumentCapsuleSlider(
                                    label = "Inlet pressure",
                                    valueText = form.filterInletBar,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(filterInletBar = v) } },
                                    numericValue = fIn,
                                    minValue = 0f,
                                    maxValue = 10f,
                                    stepDecimals = 1,
                                    placeholder = "Enter Inlet pressure",
                                )
                                InstrumentCapsuleSlider(
                                    label = "Outlet pressure",
                                    valueText = form.filterOutletBar,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(filterOutletBar = v) } },
                                    numericValue = fOut,
                                    minValue = 0f,
                                    maxValue = 10f,
                                    stepDecimals = 1,
                                    placeholder = "Enter Outlet pressure",
                                )
                            }

                            // Step 2: RO Inlet & RO Outlet (0–20 bar gauges)
                            1 -> {
                                val rIn = form.roInletBar.toFloatOrNull() ?: 0f
                                val rOut = form.roRejectBar.toFloatOrNull() ?: 0f
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    RoPressureGauge(
                                        valueBar = rIn,
                                        spec = RoInstrumentSpecs.GAUGE_20_BAR,
                                        label = "RO Inlet (bar)",
                                    )
                                    RoPressureGauge(
                                        valueBar = rOut,
                                        spec = RoInstrumentSpecs.GAUGE_20_BAR,
                                        label = "RO Outlet (bar)",
                                    )
                                }
                                InstrumentCapsuleSlider(
                                    label = "RO inlet (bar)",
                                    valueText = form.roInletBar,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(roInletBar = v) } },
                                    numericValue = rIn,
                                    minValue = 0f,
                                    maxValue = 20f,
                                    stepDecimals = 1,
                                    placeholder = "Enter RO inlet",
                                )
                                InstrumentCapsuleSlider(
                                    label = "RO Outlet (bar)",
                                    valueText = form.roRejectBar,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(roRejectBar = v) } },
                                    numericValue = rOut,
                                    minValue = 0f,
                                    maxValue = 20f,
                                    stepDecimals = 1,
                                    placeholder = "Enter RO outlet",
                                )
                            }

                            // Step 3: Product Flow & Reject Flow (Rotameters + L/h ↔ GPM toggle)
                            2 -> {
                                val prodLph = form.productLph.toFloatOrNull() ?: 0f
                                val rejLph = form.rejectLph.toFloatOrNull() ?: 0f
                                val prodGpm = (prodLph / RoInstrumentSpecs.LPH_PER_GPM).toFloat()
                                val rejGpm = (rejLph / RoInstrumentSpecs.LPH_PER_GPM).toFloat()

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Input unit: ",
                                        fontSize = 11.sp,
                                        color = Color(0xFF475569),
                                    )
                                    UnitChip(
                                        label = "L/h",
                                        selected = !flowInputInGpm,
                                        onClick = { flowInputInGpm = false },
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    UnitChip(
                                        label = "GPM",
                                        selected = flowInputInGpm,
                                        onClick = { flowInputInGpm = true },
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    RoFlowRotameter(
                                        flowGpm = prodGpm,
                                        spec = flowSpec,
                                        label = "Product flow (${String.format(Locale.US, "%.1f GPM", prodGpm)})",
                                    )
                                    RoFlowRotameter(
                                        flowGpm = rejGpm,
                                        spec = flowSpec,
                                        label = "Reject flow (${String.format(Locale.US, "%.1f GPM", rejGpm)})",
                                    )
                                }

                                if (flowInputInGpm) {
                                    InstrumentCapsuleSlider(
                                        label = "Product flow (GPM)",
                                        valueText = String.format(Locale.US, "%.2f", prodGpm),
                                        onValueTextChange = { v ->
                                            val gpmVal = v.toDoubleOrNull()
                                            if (gpmVal != null) {
                                                val lph = (gpmVal * RoInstrumentSpecs.LPH_PER_GPM).roundToInt().toString()
                                                onUpdateForm { it.copy(productLph = lph) }
                                            }
                                        },
                                        numericValue = prodGpm,
                                        minValue = 0f,
                                        maxValue = flowSpec.capacityGpm,
                                        stepDecimals = 2,
                                        placeholder = "Enter GPM",
                                    )
                                    InstrumentCapsuleSlider(
                                        label = "Reject flow (GPM)",
                                        valueText = String.format(Locale.US, "%.2f", rejGpm),
                                        onValueTextChange = { v ->
                                            val gpmVal = v.toDoubleOrNull()
                                            if (gpmVal != null) {
                                                val lph = (gpmVal * RoInstrumentSpecs.LPH_PER_GPM).roundToInt().toString()
                                                onUpdateForm { it.copy(rejectLph = lph) }
                                            }
                                        },
                                        numericValue = rejGpm,
                                        minValue = 0f,
                                        maxValue = flowSpec.capacityGpm,
                                        stepDecimals = 2,
                                        placeholder = "Enter GPM",
                                    )
                                } else {
                                    val maxLph = (flowSpec.capacityGpm * RoInstrumentSpecs.LPH_PER_GPM).toFloat()
                                    InstrumentCapsuleSlider(
                                        label = "Product flow (L/h)",
                                        valueText = form.productLph,
                                        onValueTextChange = { v -> onUpdateForm { it.copy(productLph = v) } },
                                        numericValue = prodLph,
                                        minValue = 0f,
                                        maxValue = maxLph,
                                        stepDecimals = 0,
                                        placeholder = "Enter Product Flow",
                                    )
                                    InstrumentCapsuleSlider(
                                        label = "Reject flow (L/h)",
                                        valueText = form.rejectLph,
                                        onValueTextChange = { v -> onUpdateForm { it.copy(rejectLph = v) } },
                                        numericValue = rejLph,
                                        minValue = 0f,
                                        maxValue = maxLph,
                                        stepDecimals = 0,
                                        placeholder = "Enter Reject Flow",
                                    )
                                }
                            }

                            // Step 4: Feed Conductivity Digital LED Controller
                            3 -> {
                                val feedUs = form.feedConductivityUsCm.toFloatOrNull() ?: 0f
                                RoConductivityController(
                                    displayValue = form.feedConductivityUsCm,
                                    caption = "Feed (µS/cm)",
                                    isHighAlarm = feedUs > 1500f,
                                )
                                InstrumentCapsuleSlider(
                                    label = "Feed conductivity (µS/cm)",
                                    valueText = form.feedConductivityUsCm,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(feedConductivityUsCm = v) } },
                                    numericValue = feedUs,
                                    minValue = 0f,
                                    maxValue = 2500f,
                                    stepDecimals = 0,
                                    placeholder = "Enter Feed µS/cm",
                                )
                                InstrumentCapsuleSlider(
                                    label = "Feed temperature (°C)",
                                    valueText = form.tempC,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(tempC = v) } },
                                    numericValue = form.tempC.toFloatOrNull() ?: 25f,
                                    minValue = 5f,
                                    maxValue = 45f,
                                    stepDecimals = 1,
                                    placeholder = "Enter Temp °C",
                                )
                            }

                            // Step 5: Product Conductivity Digital LED Controller
                            4 -> {
                                val prodUs = form.productConductivityUsCm.toFloatOrNull() ?: 0f
                                RoConductivityController(
                                    displayValue = form.productConductivityUsCm,
                                    caption = "Product (µS/cm)",
                                    isHighAlarm = prodUs > 30f,
                                )
                                InstrumentCapsuleSlider(
                                    label = "Product conductivity (µS/cm)",
                                    valueText = form.productConductivityUsCm,
                                    onValueTextChange = { v -> onUpdateForm { it.copy(productConductivityUsCm = v) } },
                                    numericValue = prodUs,
                                    minValue = 0f,
                                    maxValue = 100f,
                                    stepDecimals = 1,
                                    placeholder = "Enter Product µS/cm",
                                )
                            }

                            // Step 6: Chemical Tank & Dosing Pump
                            5 -> {
                                val tankPct = form.chemicalPct.toFloatOrNull() ?: 0f
                                var chemMenuExpanded by remember { mutableStateOf(false) }
                                val chemTypes = listOf("Antiscalant", "SBS (Dechlorinator)", "NaOH (pH Adjust)", "CIP Cleaner")

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoChemicalTankGauge(
                                        levelPct = tankPct,
                                        pumpState = form.dosingPumpState,
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        // Chemical Type Dropdown
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = "Chemical Type",
                                                fontSize = 11.sp,
                                                color = Color(0xFF475569),
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Box {
                                                Surface(
                                                    shape = RoundedCornerShape(10.dp),
                                                    border = BorderStroke(1.dp, Color(0xFF475569)),
                                                    color = Color.White,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { chemMenuExpanded = true },
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text(
                                                            text = form.chemicalType,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = InstrumentPalette.GaugeInk,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text("▾", fontSize = 12.sp, color = InstrumentPalette.GaugeInk)
                                                    }
                                                }
                                                DropdownMenu(
                                                    expanded = chemMenuExpanded,
                                                    onDismissRequest = { chemMenuExpanded = false },
                                                ) {
                                                    chemTypes.forEach { chem ->
                                                        DropdownMenuItem(
                                                            text = { Text(chem) },
                                                            onClick = {
                                                                onUpdateForm { it.copy(chemicalType = chem) }
                                                                chemMenuExpanded = false
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        // Available Solution (L) synced with %
                                        InlineUnderlineInputRow(
                                            label = "Available solution (L)",
                                            value = form.availableSolutionLiters,
                                            placeholder = "Litres",
                                            onValueChange = { v ->
                                                val litres = v.toDoubleOrNull()
                                                onUpdateForm { curr ->
                                                    val nextPct = if (litres != null) {
                                                        ((litres / RoInstrumentSpecs.ChemicalTank.DEFAULT_CAPACITY_LITERS) * 100.0)
                                                            .coerceIn(0.0, 100.0)
                                                            .roundToInt()
                                                            .toString()
                                                    } else {
                                                        curr.chemicalPct
                                                    }
                                                    curr.copy(availableSolutionLiters = v, chemicalPct = nextPct)
                                                }
                                            },
                                        )

                                        // Dosing Pump State selector
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = "Dosing Pump State",
                                                fontSize = 11.sp,
                                                color = Color(0xFF475569),
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                DosingPumpState.entries.forEach { stateOption ->
                                                    val isSelected = form.dosingPumpState == stateOption
                                                    val borderCol = when {
                                                        isSelected && stateOption == DosingPumpState.FAULT -> InstrumentPalette.ActionRed
                                                        isSelected -> Color(0xFF334155)
                                                        else -> Color.Transparent
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(10.dp),
                                                        border = BorderStroke(1.dp, borderCol),
                                                        color = if (isSelected && stateOption == DosingPumpState.FAULT) {
                                                            Color(0xFFFEE2E2)
                                                        } else {
                                                            Color.White
                                                        },
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .clickable {
                                                                onUpdateForm { it.copy(dosingPumpState = stateOption) }
                                                            },
                                                    ) {
                                                        Text(
                                                            text = stateOption.label,
                                                            fontSize = 11.sp,
                                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                            color = if (stateOption == DosingPumpState.FAULT && isSelected) {
                                                                InstrumentPalette.ActionRed
                                                            } else {
                                                                InstrumentPalette.GaugeInk
                                                            },
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                InstrumentCapsuleSlider(
                                    label = "Tank Level (%)",
                                    valueText = form.chemicalPct,
                                    onValueTextChange = { v ->
                                        val pct = v.toDoubleOrNull()
                                        onUpdateForm { curr ->
                                            val nextL = if (pct != null) {
                                                String.format(
                                                    Locale.US,
                                                    "%.1f",
                                                    (pct.coerceIn(0.0, 100.0) / 100.0) *
                                                        RoInstrumentSpecs.ChemicalTank.DEFAULT_CAPACITY_LITERS,
                                                )
                                            } else {
                                                curr.availableSolutionLiters
                                            }
                                            curr.copy(chemicalPct = v, availableSolutionLiters = nextL)
                                        }
                                    },
                                    numericValue = tankPct,
                                    minValue = 0f,
                                    maxValue = 100f,
                                    stepDecimals = 0,
                                    placeholder = "Enter Tank Level",
                                    fillColor = InstrumentPalette.SliderFillGreen,
                                )
                            }

                            // Step 7: Optional Values + Water Leaks + Save CTA
                            else -> {
                                Text(
                                    text = "Optional Values",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = InstrumentPalette.GaugeInk,
                                )
                                InlineUnderlineInputRow(
                                    label = "Hardness (mg/L)",
                                    value = form.hardnessMgL,
                                    placeholder = "Enter Available Value",
                                    onValueChange = { v -> onUpdateForm { it.copy(hardnessMgL = v) } },
                                )
                                InlineUnderlineInputRow(
                                    label = "Chlorine (mg/L)",
                                    value = form.chlorineMgL,
                                    placeholder = "Blank = ND",
                                    onValueChange = { v -> onUpdateForm { it.copy(chlorineMgL = v) } },
                                )
                                InlineUnderlineInputRow(
                                    label = "Cartridge ΔP (bar)",
                                    value = form.cartridgeDeltaPBar,
                                    placeholder = "Enter Available Value",
                                    onValueChange = { v -> onUpdateForm { it.copy(cartridgeDeltaPBar = v) } },
                                )
                                InlineUnderlineInputRow(
                                    label = "Salt Stock (kg)",
                                    value = form.saltAvailableKg,
                                    placeholder = "Enter Available Value",
                                    onValueChange = { v -> onUpdateForm { it.copy(saltAvailableKg = v) } },
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Water leaks detected on shift?",
                                        fontSize = 14.sp,
                                        color = InstrumentPalette.GaugeInk,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        YesNoPill(
                                            label = "Yes",
                                            selected = form.leaksDetected,
                                            danger = true,
                                            onClick = { onUpdateForm { it.copy(leaksDetected = true) } },
                                        )
                                        YesNoPill(
                                            label = "No",
                                            selected = !form.leaksDetected,
                                            danger = false,
                                            onClick = { onUpdateForm { it.copy(leaksDetected = false) } },
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                OutlinedButton(
                                    onClick = {
                                        onSave()
                                        onDismiss()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.5.dp, InstrumentPalette.ActionRed),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                ) {
                                    Text(
                                        text = "Save Shift Reading & Update Plant Health",
                                        color = InstrumentPalette.ActionRed,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }

                    // Bottom Navigation Row: Prev Reading · Center Life Margin Ring · Next Reading
                    val fDp = abs((form.filterInletBar.toDoubleOrNull() ?: 2.5) - (form.filterOutletBar.toDoubleOrNull() ?: 2.2))
                    val rDp = abs((form.roInletBar.toDoubleOrNull() ?: 10.2) - (form.roRejectBar.toDoubleOrNull() ?: 9.7))
                    val chemPctVal = (form.chemicalPct.toDoubleOrNull() ?: 60.0).coerceIn(0.0, 100.0)
                    val chemDays = ((chemPctVal / 100.0) * 50.0 / 2.0).roundToInt()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (stepIndex > 0) {
                            WizardNavButton(
                                arrow = "↩",
                                label = "Prev Reading",
                                onClick = { stepIndex = (stepIndex - 1).coerceAtLeast(0) },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }

                        Box(
                            modifier = Modifier.weight(1.3f),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (stepIndex) {
                                0 -> {
                                    val margin = ((1.0 - (fDp / 1.0)).coerceIn(0.0, 1.0) * 100.0).roundToInt()
                                    LifeMarginRing(
                                        lifeMarginPct = margin,
                                        metricTitle = "Differential pressure",
                                        metricValue = String.format(Locale.US, "%.2f bar", fDp),
                                        estimatedRemainingLabel = cartridgeCard?.remainingLabel ?: "${(margin / 8).coerceAtLeast(1)} days",
                                    )
                                }
                                1 -> {
                                    val margin = ((1.0 - (rDp / 2.5)).coerceIn(0.0, 1.0) * 100.0).roundToInt()
                                    LifeMarginRing(
                                        lifeMarginPct = margin,
                                        metricTitle = "RO Differential",
                                        metricValue = String.format(Locale.US, "%.2f bar", rDp),
                                        estimatedRemainingLabel = membraneCard?.remainingLabel ?: "120 days",
                                    )
                                }
                                2 -> {
                                    val recPct = (livePreview?.recoveryPct ?: 56.0).roundToInt()
                                    val prodGpm = (form.productLph.toDoubleOrNull() ?: 985.0) / RoInstrumentSpecs.LPH_PER_GPM
                                    LifeMarginRing(
                                        lifeMarginPct = recPct,
                                        metricTitle = "Product Flow",
                                        metricValue = String.format(Locale.US, "%.1f GPM", prodGpm),
                                        estimatedRemainingLabel = "${recPct}% recovery",
                                    )
                                }
                                3, 4 -> {
                                    val rejPct = (livePreview?.rejectionPct ?: 97.8).roundToInt()
                                    val prodUs = form.productConductivityUsCm.ifBlank { "14" }
                                    LifeMarginRing(
                                        lifeMarginPct = rejPct,
                                        metricTitle = "Salt Rejection",
                                        metricValue = "${livePreview?.rejectionPct ?: 97.8}%",
                                        estimatedRemainingLabel = "$prodUs µS/cm",
                                    )
                                }
                                else -> {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "Estimated time remaining",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = InstrumentPalette.GaugeInk,
                                            textAlign = TextAlign.Center,
                                        )
                                        Text(
                                            text = chemCard?.remainingLabel ?: "$chemDays days",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (chemDays <= 5) InstrumentPalette.ActionRed else InstrumentPalette.ActionGreen,
                                        )
                                    }
                                }
                            }
                        }

                        if (stepIndex < totalSteps - 1) {
                            WizardNavButton(
                                arrow = "↪",
                                label = "Next Reading",
                                onClick = { stepIndex = (stepIndex + 1).coerceAtMost(totalSteps - 1) },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            WizardNavButton(
                                arrow = "✓",
                                label = "Save Now",
                                onClick = {
                                    onSave()
                                    onDismiss()
                                },
                                accentColor = InstrumentPalette.ActionGreen,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardNavButton(
    arrow: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Color.Black,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = arrow,
            color = accentColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.Black,
        )
        Text(
            text = label,
            color = accentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun UnitChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) InstrumentPalette.TealHero else Color(0xFFF1F5F9),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFF334155),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun InlineUnderlineInputRow(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = Color(0xFF334155),
            modifier = Modifier.weight(1f),
        )
        Column(modifier = Modifier.width(136.dp)) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                textStyle = TextStyle(
                    color = InstrumentPalette.GaugeInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                ),
                cursorBrush = SolidColor(InstrumentPalette.TealHero),
                decorationBox = { inner ->
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        if (value.isBlank()) {
                            Text(text = placeholder, color = Color(0xFF94A3B8), fontSize = 11.sp)
                        }
                        inner()
                    }
                },
            )
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0xFF94A3B8)),
            )
        }
    }
}

@Composable
private fun YesNoPill(
    label: String,
    selected: Boolean,
    danger: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = when {
        selected && danger -> InstrumentPalette.ActionRed
        selected -> Color(0xFF334155)
        else -> Color.Transparent
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected && danger) Color(0xFFFEE2E2) else Color.White,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected && danger) InstrumentPalette.ActionRed else InstrumentPalette.GaugeInk,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/**
 * Translucent scrim overlay displaying floating white shift-log timeline cards
 * with alternating AM (Cyan) / PM (Ink) accent dividers and aligned timeline dots.
 */
@Composable
fun ShiftLogsHistoryDialog(
    assetId: String,
    history: List<ShiftReadingRecord>,
    onOpenUpdateWizard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val items = history.take(30)
    val cardHorizontalPadding = 12.dp
    val leftColumnWidth = 82.dp
    val dividerLeadingGap = 8.dp
    val dividerWidth = 2.dp
    val dotDiameter = 6.dp
    // Align timeline dot center directly under the vertical accent divider inside each card
    val dotStartOffset = cardHorizontalPadding + leftColumnWidth + dividerLeadingGap + (dividerWidth / 2) - (dotDiameter / 2)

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
                .padding(horizontal = 16.dp, vertical = 20.dp),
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
            ) {
                // Header: "Recent Shift Logs (N)" on left, crisp white X close icon top-right
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = "Recent Shift Logs (${history.size})",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        modifier = Modifier
                            .size(32.dp)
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

                Spacer(modifier = Modifier.height(6.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (items.isEmpty()) {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(10.dp),
                            shadowElevation = 6.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "No Shift Logs for $assetId",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = PurveyorBrandColors.Ink,
                                )
                                Text(
                                    text = "Record AM/PM pressures, flows, conductivity, and chemical levels to build your shift history.",
                                    fontSize = 12.sp,
                                    color = PurveyorBrandColors.Muted,
                                    textAlign = TextAlign.Center,
                                )
                                Surface(
                                    color = PurveyorBrandColors.Cyan,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            onDismiss()
                                            onOpenUpdateWizard()
                                        },
                                ) {
                                    Text(
                                        text = "Log First Shift Reading",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        items.forEachIndexed { index, entry ->
                            val isAm = entry.shift == ShiftCode.AM
                            val accentColor = if (isAm) PurveyorBrandColors.Cyan else PurveyorBrandColors.Ink
                            val detailColor = if (isAm) PurveyorBrandColors.Cyan.copy(alpha = 0.90f) else PurveyorBrandColors.Charcoal
                            val subDetailColor = if (isAm) PurveyorBrandColors.Cyan.copy(alpha = 0.80f) else PurveyorBrandColors.Muted
                            val chlorineLabel = entry.chlorineMgL?.let { "$it mg/L" } ?: "ND"

                            Surface(
                                color = Color.White,
                                shape = RoundedCornerShape(10.dp),
                                shadowElevation = 6.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min)
                                        .padding(horizontal = cardHorizontalPadding, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // Left column: Date, Shift, Operator
                                    Column(
                                        modifier = Modifier.width(leftColumnWidth),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = RoCalendarDate.formatDisplay(entry.dateIso),
                                            color = accentColor,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            lineHeight = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${entry.shift.label} Shift",
                                            color = accentColor,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            lineHeight = 13.sp,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = entry.operatorName,
                                            color = subDetailColor,
                                            fontSize = 9.5.sp,
                                            lineHeight = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(dividerLeadingGap))

                                    // Vertical accent bar (Ink for PM, Cyan for AM)
                                    Box(
                                        modifier = Modifier
                                            .width(dividerWidth)
                                            .fillMaxHeight()
                                            .background(accentColor, RoundedCornerShape(1.dp)),
                                    )

                                    Spacer(modifier = Modifier.width(10.dp))

                                    // Right column: 3 compact telemetry summary lines
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = "Product ${entry.productLph.roundToInt()} L/h · Reject ${entry.rejectLph.roundToInt()} L/h · Recovery ${entry.recoveryPct}% · Rejection ${entry.rejectionPct}%",
                                            color = accentColor,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            lineHeight = 14.5.sp,
                                        )
                                        Text(
                                            text = "Filter ΔP ${entry.filterDeltaPBar} bar · RO ${entry.roInletBar}/${entry.roRejectBar} bar · Feed ${entry.feedConductivityUsCm.roundToInt()}/Prod ${entry.productConductivityUsCm} µS/cm",
                                            color = detailColor,
                                            fontSize = 9.5.sp,
                                            lineHeight = 13.sp,
                                        )
                                        Text(
                                            text = "Chem ${entry.chemicalPct.roundToInt()}% · Hardness ${entry.hardnessMgL} mg/L · Cl₂ $chlorineLabel · Leaks ${if (entry.leaksDetected) "YES" else "No"}",
                                            color = if (entry.leaksDetected) PurveyorBrandColors.Crimson else subDetailColor,
                                            fontSize = 9.5.sp,
                                            fontWeight = if (entry.leaksDetected) FontWeight.Bold else FontWeight.Normal,
                                            lineHeight = 13.sp,
                                        )
                                    }
                                }
                            }

                            if (index < items.lastIndex) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(start = dotStartOffset)
                                            .size(dotDiameter)
                                            .background(Color.White, CircleShape),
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

@Preview(showBackground = true, widthDp = 390)
@Composable
private fun ShiftReadingsHeroCardPreview() {
    PurveyorTheme {
        Box(modifier = Modifier.padding(12.dp)) {
            ShiftReadingsHeroCard(
                form = ShiftEntryFormState(),
                livePreview = null,
                onSelectShift = {},
                onOpenWizard = {},
                onOpenShiftLogs = {},
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun RoInstrumentsShowcasePreview() {
    PurveyorTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                RoPressureGauge(
                    valueBar = 3.2f,
                    spec = RoInstrumentSpecs.GAUGE_10_BAR,
                    label = "Filter Inlet (bar)",
                )
                RoPressureGauge(
                    valueBar = 10.5f,
                    spec = RoInstrumentSpecs.GAUGE_20_BAR,
                    label = "RO Inlet (bar)",
                )
            }
            RoConductivityController(
                displayValue = "14.3",
                caption = "Product (µS/cm)",
                isHighAlarm = false,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoFlowRotameter(
                    flowGpm = 4.3f,
                    spec = RoInstrumentSpecs.FLOW_5_GPM,
                    label = "Product Flow",
                    height = 160.dp,
                )
                RoChemicalTankGauge(
                    levelPct = 48f,
                    pumpState = DosingPumpState.RUNNING,
                    height = 160.dp,
                )
            }
        }
    }
}
