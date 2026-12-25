package com.purveyor.ops.lifecycle.ui

import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.data.VolumeSyncOutcome
import com.purveyor.ops.lifecycle.domain.FilterLifecycleEngine
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.LifecycleThresholdAlert
import com.purveyor.ops.lifecycle.domain.MechanicalMeterDials
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.ShutterCaptureLock
import com.purveyor.ops.lifecycle.domain.VolumeCapturePreview
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeInputUnit
import com.purveyor.ops.lifecycle.domain.VolumeUnitConverter
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

data class VolumeCaptureUiState(
    val assetId: String = "RO-PLANT-01",
    val selectedFilterUnitId: String? = null,
    val meterType: MeterType = MeterType.MECHANICAL_REGISTER_M3,
    val meterSerialOrLabel: String = "MTR-RO-01-MAIN",
    val inputUnit: VolumeInputUnit = VolumeInputUnit.M3,
    val useMechanicalDials: Boolean = false,
    val mechanicalDials: MechanicalMeterDials = MechanicalMeterDials(),
    val volumeInputText: String = "",
    val turbidityInputText: String = "",
    val tssInputText: String = "",
    val humanConfirmedDigits: Boolean = false,
    val isMeterRolloverOrReset: Boolean = false,
    val shutterLock: ShutterCaptureLock? = null,
    val previousReading: VolumeCaptureReading? = null,
    val livePreview: VolumeCapturePreview? = null,
    val filterUnits: List<FilterMediaLifecycleState> = emptyList(),
    val recentReadings: List<VolumeCaptureReading> = emptyList(),
    val triggeredAlerts: List<LifecycleThresholdAlert> = emptyList(),
    val pendingSyncCount: Int = 0,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Unidirectional StateFlow controller for Camera-Captured Volume (m³) readings and
 * live Filter Lifecycle / RUL updates.
 */
class VolumeCaptureViewModel(
    private val repository: VolumeLifecycleRepository,
    private val clock: TimeAuthorityClock,
    initialAssetId: String = "RO-PLANT-01",
    private val currentDeviceId: String? = null,
    private var onReadingRecorded: ((VolumeCaptureReading) -> Unit)? = null,
) {
    fun setOnReadingRecordedListener(listener: ((VolumeCaptureReading) -> Unit)?) {
        onReadingRecorded = listener
    }
    private val _uiState = MutableStateFlow(VolumeCaptureUiState(assetId = initialAssetId))
    val uiState: StateFlow<VolumeCaptureUiState> = _uiState.asStateFlow()

    init {
        loadAsset(initialAssetId)
    }

    fun loadAsset(assetId: String) {
        val units = repository.listFilterUnits(assetId)
        val defaultUnitId = units.firstOrNull()?.unitId
        val prev = repository.getLatestVerifiedReading(assetId, defaultUnitId)
        val history = repository.listReadings(assetId, defaultUnitId)
        _uiState.update { state ->
            state.copy(
                assetId = assetId,
                selectedFilterUnitId = defaultUnitId,
                previousReading = prev,
                filterUnits = units,
                recentReadings = history,
                pendingSyncCount = repository.pendingSyncCount(),
                shutterLock = null,
                livePreview = null,
                errorMessage = null,
            )
        }
    }

    fun selectFilterUnit(unitId: String?) {
        val assetId = _uiState.value.assetId
        val prev = repository.getLatestVerifiedReading(assetId, unitId)
        val history = repository.listReadings(assetId, unitId)
        _uiState.update { state ->
            recomputePreview(
                state.copy(
                    selectedFilterUnitId = unitId,
                    previousReading = prev,
                    recentReadings = history,
                    errorMessage = null,
                ),
            )
        }
    }

    fun updateMeterType(type: MeterType) {
        _uiState.update { it.copy(meterType = type) }
    }

    fun updateInputUnit(unit: VolumeInputUnit) {
        _uiState.update { state ->
            recomputePreview(state.copy(inputUnit = unit, useMechanicalDials = false))
        }
    }

    fun toggleMechanicalDials(enabled: Boolean) {
        _uiState.update { state ->
            recomputePreview(state.copy(useMechanicalDials = enabled))
        }
    }

    fun updateMechanicalDials(dials: MechanicalMeterDials) {
        _uiState.update { state ->
            val m3 = dials.toCubicMeters()
            recomputePreview(
                state.copy(
                    mechanicalDials = dials,
                    volumeInputText = String.format(Locale.US, "%.4f", m3),
                    errorMessage = null,
                ),
            )
        }
    }

    fun updateVolumeInputText(text: String) {
        _uiState.update { state ->
            recomputePreview(state.copy(volumeInputText = text, errorMessage = null))
        }
    }

    fun updateTurbidityInput(text: String) {
        _uiState.update { it.copy(turbidityInputText = text) }
    }

    fun updateTssInput(text: String) {
        _uiState.update { it.copy(tssInputText = text) }
    }

    fun setHumanConfirmedDigits(confirmed: Boolean) {
        _uiState.update { it.copy(humanConfirmedDigits = confirmed, errorMessage = null) }
    }

    fun setMeterRolloverOrReset(isRollover: Boolean) {
        _uiState.update { state ->
            recomputePreview(state.copy(isMeterRolloverOrReset = isRollover, errorMessage = null))
        }
    }

    /**
     * Called at the exact CameraX shutter press to immediately lock device + monotonic capture
     * timestamps and photo evidence URI/hash before the user types or confirms digits.
     */
    fun lockShutterCapture(
        photoUri: String,
        photoSha256: String,
        ocrSuggestedVolumeM3: Double? = null,
        ocrConfidence: Double? = null,
    ) {
        val capturedAtIso = clock.estimatedServerTimestampIsoUtc()
        val monotonicMs = clock.monotonicElapsedMs()
        val lock = ShutterCaptureLock(
            photoUri = photoUri,
            photoSha256 = photoSha256,
            capturedAtDeviceIsoUtc = capturedAtIso,
            monotonicElapsedMs = monotonicMs,
            ocrSuggestedVolumeM3 = ocrSuggestedVolumeM3,
            ocrConfidence = ocrConfidence,
        )
        _uiState.update { state ->
            val prefilled = if (ocrSuggestedVolumeM3 != null) {
                String.format(Locale.US, "%.4f", ocrSuggestedVolumeM3)
            } else {
                state.volumeInputText
            }
            recomputePreview(
                state.copy(
                    shutterLock = lock,
                    volumeInputText = prefilled,
                    humanConfirmedDigits = false, // Always require explicit human confirmation!
                    isMeterRolloverOrReset = false,
                    statusMessage = "Photo & capture timestamp locked ($capturedAtIso). Verify digits before saving.",
                    errorMessage = null,
                ),
            )
        }
    }

    fun confirmAndSaveCapture(
        accessToken: String? = null,
        deviceId: String? = currentDeviceId,
        allowFlaggedSubmission: Boolean = false,
        autoSync: Boolean = false,
    ): VolumeCaptureReading? {
        val state = _uiState.value
        val lock = state.shutterLock
        if (lock == null) {
            _uiState.update { it.copy(errorMessage = "Capture a meter photo first to lock photo & timestamp evidence.") }
            return null
        }
        val confirmedM3 = parseConfirmedVolumeM3(state)
        if (confirmedM3 == null || confirmedM3 < 0.0) {
            _uiState.update { it.copy(errorMessage = "Enter a valid non-negative volume reading.") }
            return null
        }
        if (!state.humanConfirmedDigits) {
            _uiState.update {
                it.copy(errorMessage = "Confirm that you verified main register digits and fractional red dials against the photo.")
            }
            return null
        }

        val nominalQ = state.filterUnits
            .firstOrNull { it.unitId == state.selectedFilterUnitId }
            ?.nominalFlowRateM3h
            ?: state.filterUnits.maxOfOrNull { it.nominalFlowRateM3h }
            ?: 2.0

        val preview = FilterLifecycleEngine.previewCapture(
            confirmedVolumeM3 = confirmedM3,
            capturedAtDeviceIsoUtc = lock.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = lock.monotonicElapsedMs,
            previousReading = state.previousReading,
            isMeterRolloverOrReset = state.isMeterRolloverOrReset,
            nominalFlowRateM3h = nominalQ,
            currentDeviceId = deviceId,
        )

        if (preview.needsRolloverOrDigitCheck && !allowFlaggedSubmission) {
            _uiState.update {
                it.copy(
                    livePreview = preview,
                    errorMessage = "Reading (${String.format(Locale.US, "%.4f", confirmedM3)} m³) is lower than previous " +
                        "(${String.format(Locale.US, "%.4f", preview.previousVolumeM3 ?: 0.0)} m³). " +
                        "Select 'Meter Replaced / Rolled Over' or check digit entry.",
                )
            }
            return null
        }

        val reading = VolumeCaptureReading(
            readingId = "vol-${UUID.randomUUID().toString().take(10)}",
            idempotencyKey = "vol-${state.assetId}-${UUID.randomUUID().toString().take(12)}",
            assetId = state.assetId,
            filterUnitId = state.selectedFilterUnitId,
            meterType = state.meterType,
            meterSerialOrLabel = state.meterSerialOrLabel,
            photoUri = lock.photoUri,
            photoSha256 = lock.photoSha256,
            ocrSuggestedVolumeM3 = lock.ocrSuggestedVolumeM3,
            ocrConfidence = lock.ocrConfidence,
            confirmedVolumeM3 = confirmedM3,
            capturedAtDeviceIsoUtc = lock.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = lock.monotonicElapsedMs,
            previousReadingId = preview.previousReadingId,
            previousVolumeM3 = preview.previousVolumeM3,
            deltaVolumeM3 = preview.deltaVolumeM3,
            elapsedHoursSincePrev = preview.elapsedHours,
            derivedFlowRateM3h = preview.impliedFlowRateM3h,
            isMeterRolloverOrReset = state.isMeterRolloverOrReset,
            verificationFlag = preview.verificationFlag,
            anomalyFlags = preview.anomalyFlags,
            turbidityNtu = state.turbidityInputText.toDoubleOrNull(),
            influentTssMgL = state.tssInputText.toDoubleOrNull(),
            deviceId = deviceId,
            isSynced = false,
        )

        val results = repository.recordAndQueueCapture(
            reading = reading,
            accessToken = accessToken,
            deviceId = deviceId,
        )
        val alerts = results.flatMap { it.alerts }

        val updatedUnits = repository.listFilterUnits(state.assetId)
        val updatedPrev = repository.getLatestVerifiedReading(state.assetId, state.selectedFilterUnitId)
        val updatedHistory = repository.listReadings(state.assetId, state.selectedFilterUnitId)

        _uiState.update {
            it.copy(
                shutterLock = null,
                volumeInputText = "",
                turbidityInputText = "",
                tssInputText = "",
                humanConfirmedDigits = false,
                isMeterRolloverOrReset = false,
                livePreview = null,
                previousReading = updatedPrev,
                filterUnits = updatedUnits,
                recentReadings = updatedHistory,
                triggeredAlerts = alerts,
                pendingSyncCount = repository.pendingSyncCount(),
                statusMessage = if (autoSync && !accessToken.isNullOrBlank()) {
                    "Saved ${String.format(Locale.US, "%.4f", confirmedM3)} m³ " +
                        "(ΔV=${preview.deltaVolumeM3?.let { d -> String.format(Locale.US, "%.4f", d) } ?: "baseline"} m³) — syncing to server…"
                } else {
                    "Saved ${String.format(Locale.US, "%.4f", confirmedM3)} m³ " +
                        "(ΔV=${preview.deltaVolumeM3?.let { d -> String.format(Locale.US, "%.4f", d) } ?: "baseline"} m³) — pending sync."
                },
                errorMessage = null,
            )
        }
        if (autoSync && !accessToken.isNullOrBlank()) {
            flushOfflineQueueAsync(accessToken = accessToken, deviceId = deviceId)
        }
        onReadingRecorded?.invoke(reading)
        return reading
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun close() {
        ioScope.cancel()
    }

    fun flushOfflineQueueAsync(accessToken: String? = null, deviceId: String? = currentDeviceId) {
        _uiState.update { it.copy(statusMessage = "Syncing camera volume captures…") }
        ioScope.launch {
            flushOfflineQueueNow(accessToken = accessToken, deviceId = deviceId)
        }
    }

    fun syncFromBackendAsync(
        assetId: String = _uiState.value.assetId,
        accessToken: String? = null,
        deviceId: String? = currentDeviceId,
    ) {
        if (assetId.isBlank()) return
        ioScope.launch {
            val result = repository.syncFromBackend(
                assetId = assetId,
                accessToken = accessToken,
                deviceId = deviceId,
            )
            if (result.success) {
                loadAsset(assetId)
                if (result.filterUnits.isNotEmpty() || result.recentReadings.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            statusMessage = "Synced ${result.filterUnits.size} filter unit(s) & ${result.recentReadings.size} meter capture(s) from backend.",
                        )
                    }
                }
            }
        }
    }

    fun flushOfflineQueueNow(accessToken: String? = null, deviceId: String? = currentDeviceId): VolumeSyncOutcome {
        val outcome = repository.flushPendingSync(accessToken = accessToken, deviceId = deviceId)
        val state = _uiState.value
        _uiState.update {
            it.copy(
                recentReadings = repository.listReadings(state.assetId, state.selectedFilterUnitId),
                pendingSyncCount = repository.pendingSyncCount(),
                statusMessage = when {
                    outcome.failedCount == 0 && outcome.syncedCount > 0 ->
                        "Synced ${outcome.syncedCount} meter reading(s) & photo evidence with server."
                    outcome.failedCount == 0 ->
                        "All meter readings are up to date."
                    else ->
                        "Offline fallback: ${outcome.failedCount} reading(s) saved locally and will retry (${outcome.lastError.orEmpty()})"
                },
            )
        }
        return outcome
    }

    private fun parseConfirmedVolumeM3(state: VolumeCaptureUiState): Double? {
        if (state.useMechanicalDials) {
            return state.mechanicalDials.toCubicMeters()
        }
        val raw = state.volumeInputText.trim().toDoubleOrNull() ?: return null
        return VolumeUnitConverter.normalizeToM3(raw, state.inputUnit)
    }

    private fun recomputePreview(state: VolumeCaptureUiState): VolumeCaptureUiState {
        val lock = state.shutterLock ?: return state.copy(livePreview = null)
        val volM3 = parseConfirmedVolumeM3(state) ?: return state.copy(livePreview = null)
        val nominalQ = state.filterUnits
            .firstOrNull { it.unitId == state.selectedFilterUnitId }
            ?.nominalFlowRateM3h
            ?: 2.0
        val preview = FilterLifecycleEngine.previewCapture(
            confirmedVolumeM3 = volM3,
            capturedAtDeviceIsoUtc = lock.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = lock.monotonicElapsedMs,
            previousReading = state.previousReading,
            isMeterRolloverOrReset = state.isMeterRolloverOrReset,
            nominalFlowRateM3h = nominalQ,
            currentDeviceId = currentDeviceId,
        )
        return state.copy(livePreview = preview)
    }
}
