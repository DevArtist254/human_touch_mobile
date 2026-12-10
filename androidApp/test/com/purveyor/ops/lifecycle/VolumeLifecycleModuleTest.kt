package com.purveyor.ops.lifecycle

import com.purveyor.ops.lifecycle.data.InMemoryVolumeLifecycleStore
import com.purveyor.ops.lifecycle.data.OkHttpVolumeCaptureApiTransport
import com.purveyor.ops.lifecycle.data.VolumeLifecycleRepository
import com.purveyor.ops.lifecycle.data.VolumeSyncScheduler
import com.purveyor.ops.lifecycle.domain.FilterLifecycleEngine
import com.purveyor.ops.lifecycle.domain.FilterLifecycleStatus
import com.purveyor.ops.lifecycle.domain.FilterMediaLifecycleState
import com.purveyor.ops.lifecycle.domain.MechanicalMeterDials
import com.purveyor.ops.lifecycle.domain.MeterType
import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.lifecycle.domain.VolumeInputUnit
import com.purveyor.ops.lifecycle.domain.VolumeUnitConverter
import com.purveyor.ops.lifecycle.domain.VolumeVerificationFlag
import com.purveyor.ops.lifecycle.ui.VolumeCaptureViewModel
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.TimeAuthorityClock
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VolumeLifecycleModuleTest {

    private class FakeClockSource(
        var wallMs: Long = 1_770_000_000_000L, // 2026-02-02T... UTC
        var monoMs: Long = 100_000L,
    ) : ClockSource {
        override fun wallClockEpochMs(): Long = wallMs
        override fun elapsedRealtimeMs(): Long = monoMs
        fun buildClock(): TimeAuthorityClock = TimeAuthorityClock(clockSource = this)

        fun advanceHours(hours: Double) {
            val ms = (hours * 3_600_000.0).toLong()
            wallMs += ms
            monoMs += ms
        }
    }

    private class RecordingSyncScheduler : VolumeSyncScheduler {
        var scheduleCalls: Int = 0
            private set
        var lastBaseUrl: String? = null
            private set

        override fun scheduleSync(baseUrl: String, accessToken: String?, deviceId: String?) {
            scheduleCalls++
            lastBaseUrl = baseUrl
        }
    }

    @Test
    fun unitConversionConvertsLitersAndMechanicalFractionalDialsToCubicMeters() {
        assertEquals(1.5, VolumeUnitConverter.litersToCubicMeters(1500.0))
        assertEquals(0.25, VolumeUnitConverter.litersToCubicMeters(250.0))
        assertEquals(0.0042, VolumeUnitConverter.litersToCubicMeters(4.2))
        assertEquals(1.25, VolumeUnitConverter.normalizeToM3(1250.0, VolumeInputUnit.LITERS))
        assertEquals(12.3456, VolumeUnitConverter.normalizeToM3(12.3456, VolumeInputUnit.M3))

        val dials = MechanicalMeterDials(
            mainRegisterM3 = 12,
            dialX01 = 0,
            dialX001 = 0,
            dialX0001 = 4,
            dialX00001 = 2,
        )
        assertEquals(12.0042, dials.toCubicMeters())

        val fullDials = MechanicalMeterDials(
            mainRegisterM3 = 104,
            dialX01 = 5,
            dialX001 = 6,
            dialX0001 = 7,
            dialX00001 = 8,
        )
        assertEquals(104.5678, fullDials.toCubicMeters())
    }

    @Test
    fun consecutiveCapturesComputeDeltaVFlowRateLoadingBackwashAndRulDays() {
        val unit = FilterMediaLifecycleState(
            unitId = "FU-RO-TEST",
            assetId = "ASSET-RO-99",
            unitName = "Sand Media Vessel",
            mediaType = "Quartz Sand",
            cumulativeVolumeM3 = 0.0,
            volumeSinceBackwashM3 = 0.0,
            ratedCapacityM3 = 200.0,
            backwashVolumeThresholdM3 = 60.0,
            bedVolumeM3 = 0.5,
            nominalFlowRateM3h = 2.0,
            maxTurbidityNtu = 1.0,
        )

        val baseline = VolumeCaptureReading(
            readingId = "vol-1",
            idempotencyKey = "idem-1",
            assetId = "ASSET-RO-99",
            filterUnitId = "FU-RO-TEST",
            meterType = MeterType.MECHANICAL_REGISTER_M3,
            photoUri = "content://purveyor/meters/cap1.jpg",
            photoSha256 = "sha-cap1",
            confirmedVolumeM3 = 100.0,
            capturedAtDeviceIsoUtc = "2026-12-01T08:00:00.000Z",
            monotonicElapsedMs = 1_000L,
            verificationFlag = VolumeVerificationFlag.VERIFIED,
            deviceId = "DEV-TECH-01",
        )

        val preview = FilterLifecycleEngine.previewCapture(
            confirmedVolumeM3 = 172.0,
            capturedAtDeviceIsoUtc = "2026-12-03T08:00:00.000Z", // +48 hours
            monotonicElapsedMs = 1_000L + 48L * 3_600_000L,
            previousReading = baseline,
            isMeterRolloverOrReset = false,
            nominalFlowRateM3h = unit.nominalFlowRateM3h,
            currentDeviceId = "DEV-TECH-01",
        )

        assertEquals(72.0, preview.deltaVolumeM3)
        assertEquals(48.0, preview.elapsedHours)
        assertEquals(1.5, preview.impliedFlowRateM3h)
        assertEquals(VolumeVerificationFlag.VERIFIED, preview.verificationFlag)
        assertFalse(preview.needsRolloverOrDigitCheck)

        val secondReading = VolumeCaptureReading(
            readingId = "vol-2",
            idempotencyKey = "idem-2",
            assetId = "ASSET-RO-99",
            filterUnitId = "FU-RO-TEST",
            meterType = MeterType.MECHANICAL_REGISTER_M3,
            photoUri = "content://purveyor/meters/cap2.jpg",
            photoSha256 = "sha-cap2",
            confirmedVolumeM3 = 172.0,
            capturedAtDeviceIsoUtc = "2026-12-03T08:00:00.000Z",
            monotonicElapsedMs = 1_000L + 48L * 3_600_000L,
            previousReadingId = preview.previousReadingId,
            previousVolumeM3 = preview.previousVolumeM3,
            deltaVolumeM3 = preview.deltaVolumeM3,
            elapsedHoursSincePrev = preview.elapsedHours,
            derivedFlowRateM3h = preview.impliedFlowRateM3h,
            verificationFlag = preview.verificationFlag,
            turbidityNtu = 1.4,
            influentTssMgL = 25.0,
            influentTocMgL = 10.0,
            influentIronMgL = 2.0,
            influentTdsPpm = 500.0,
            effluentTdsPpm = 100.0,
            deviceId = "DEV-TECH-01",
        )

        val update = FilterLifecycleEngine.applyReadingToFilterUnit(
            unit = unit,
            reading = secondReading,
            previousVerifiedHistory = listOf(baseline),
        )

        val updated = update.updatedUnit
        assertEquals(72.0, updated.cumulativeVolumeM3)
        assertEquals(72.0, updated.volumeSinceBackwashM3)
        assertEquals(1.5, updated.latestFlowRateM3h)
        assertEquals(25.0, updated.flowLossPct)
        assertEquals(144.0, updated.bedVolumesTreated)
        assertEquals(1.8, updated.solidsLoadingKg)
        assertEquals(0.72, updated.adsorptionLoadingKg)
        assertEquals(0.144, updated.ironLoadingKg)
        assertEquals(28.8, updated.contaminantRemovedKg)
        assertTrue(updated.backwashRequired)
        assertEquals(128.0, updated.rulRemainingM3)
        assertEquals(36.0, updated.dailyThroughputM3Day)
        assertEquals(3.56, updated.rulEstimatedDays)
        assertEquals(FilterLifecycleStatus.CRITICAL_REPLACE, updated.lifecycleStatus)

        val alertTypes = update.alerts.map { it.alertType }.toSet()
        assertTrue("BACKWASH_TRIGGER" in alertTypes)
        assertTrue("HYDRAULIC_FLOW_LOSS" in alertTypes)
        assertTrue("TURBIDITY_EXCEEDANCE" in alertTypes)
        assertTrue("RUL_CRITICAL" in alertTypes)
    }

    @Test
    fun negativeDeltaGuardRolloverHumanConfirmationAndMonotonicClockFallback() {
        val store = InMemoryVolumeLifecycleStore()
        store.saveFilterUnit(
            FilterMediaLifecycleState(
                unitId = "FU-GUARD-01",
                assetId = "ASSET-GUARD",
                unitName = "GAC Cartridge",
                mediaType = "Carbon",
                cumulativeVolumeM3 = 50.0,
                volumeSinceBackwashM3 = 10.0,
                ratedCapacityM3 = 300.0,
                backwashVolumeThresholdM3 = 80.0,
                bedVolumeM3 = 0.2,
                nominalFlowRateM3h = 2.0,
            ),
        )

        val clockSource = FakeClockSource()
        val repo = VolumeLifecycleRepository(store = store)
        val vm = VolumeCaptureViewModel(
            repository = repo,
            clock = clockSource.buildClock(),
            initialAssetId = "ASSET-GUARD",
            currentDeviceId = "DEV-GUARD-1",
        )

        // 1. Blocked if no shutter photo lock
        vm.updateVolumeInputText("100.0")
        vm.setHumanConfirmedDigits(true)
        assertNull(vm.confirmAndSaveCapture())
        assertTrue(vm.uiState.value.errorMessage?.contains("photo", ignoreCase = true) == true)

        // 2. Lock shutter photo with OCR suggestion -> must still require explicit human confirmation
        vm.lockShutterCapture(
            photoUri = "content://purveyor/meters/base.jpg",
            photoSha256 = "sha-base",
            ocrSuggestedVolumeM3 = 100.0,
            ocrConfidence = 0.94,
        )
        assertFalse(vm.uiState.value.humanConfirmedDigits)
        assertNull(vm.confirmAndSaveCapture())
        assertTrue(vm.uiState.value.errorMessage?.contains("Confirm", ignoreCase = true) == true)

        // 3. Human confirms baseline 100.0 m³
        vm.setHumanConfirmedDigits(true)
        val baseline = vm.confirmAndSaveCapture()
        assertNotNull(baseline)
        assertEquals(100.0, baseline.confirmedVolumeM3)
        assertEquals(VolumeVerificationFlag.VERIFIED, baseline.verificationFlag)

        // 4. Advance 4h and enter lower reading 5.0 m³ -> blocked unless rollover confirmed or flagged
        clockSource.advanceHours(4.0)
        vm.lockShutterCapture(
            photoUri = "content://purveyor/meters/low.jpg",
            photoSha256 = "sha-low",
        )
        vm.updateVolumeInputText("5.0")
        vm.setHumanConfirmedDigits(true)
        assertTrue(vm.uiState.value.livePreview?.needsRolloverOrDigitCheck == true)
        assertNull(vm.confirmAndSaveCapture(allowFlaggedSubmission = false))
        assertTrue(vm.uiState.value.errorMessage?.contains("Meter Replaced / Rolled Over") == true)

        // 5. Flagged submission saves as NEEDS_REVIEW without corrupting cumulative volume
        val flagged = vm.confirmAndSaveCapture(allowFlaggedSubmission = true)
        assertNotNull(flagged)
        assertEquals(VolumeVerificationFlag.NEEDS_REVIEW, flagged.verificationFlag)
        assertTrue("NEGATIVE_DELTA_REVIEW" in flagged.anomalyFlags)
        assertEquals(50.0, store.getFilterUnit("FU-GUARD-01")?.cumulativeVolumeM3)
        assertEquals(baseline.readingId, store.getLatestVerifiedReading("ASSET-GUARD", "FU-GUARD-01")?.readingId)

        // 6. Rollover flag confirmed -> saves cleanly with deltaV = confirmedVolumeM3 (5.0 m³)
        vm.lockShutterCapture(
            photoUri = "content://purveyor/meters/rollover.jpg",
            photoSha256 = "sha-rollover",
        )
        vm.updateVolumeInputText("5.0")
        vm.setMeterRolloverOrReset(true)
        vm.setHumanConfirmedDigits(true)
        val rollover = vm.confirmAndSaveCapture()
        assertNotNull(rollover)
        assertEquals(VolumeVerificationFlag.VERIFIED, rollover.verificationFlag)
        assertEquals(5.0, rollover.deltaVolumeM3)
        assertEquals(4.0, rollover.elapsedHoursSincePrev)
        assertEquals(1.25, rollover.derivedFlowRateM3h)
        assertEquals(55.0, store.getFilterUnit("FU-GUARD-01")?.cumulativeVolumeM3)

        // 7. Wall-clock tampered backwards on same device -> falls back to monotonic elapsed time
        clockSource.wallMs -= 2L * 3_600_000L // user rolled phone clock back 2h
        clockSource.monoMs += 4L * 3_600_000L // real monotonic time advanced 4h
        vm.lockShutterCapture(
            photoUri = "content://purveyor/meters/skew.jpg",
            photoSha256 = "sha-skew",
        )
        vm.updateVolumeInputText("11.0") // +6.0 m³ over 4.0 monotonic hours = 1.5 m³/h
        val skewPreview = vm.uiState.value.livePreview
        assertNotNull(skewPreview)
        assertEquals(6.0, skewPreview.deltaVolumeM3)
        assertEquals(4.0, skewPreview.elapsedHours)
        assertEquals(1.5, skewPreview.impliedFlowRateM3h)
        assertEquals(VolumeVerificationFlag.VERIFIED, skewPreview.verificationFlag)

        // 8. Near-zero Δt and High-Flow Spike anomaly guards
        val nearZeroPreview = FilterLifecycleEngine.previewCapture(
            confirmedVolumeM3 = 11.2,
            capturedAtDeviceIsoUtc = rollover.capturedAtDeviceIsoUtc,
            monotonicElapsedMs = rollover.monotonicElapsedMs + 2_000L, // 2s (< 10s min)
            previousReading = rollover,
            isMeterRolloverOrReset = false,
            nominalFlowRateM3h = 2.0,
            currentDeviceId = "DEV-GUARD-1",
        )
        assertTrue(nearZeroPreview.isNearZeroElapsedTime)
        assertEquals(VolumeVerificationFlag.NEEDS_REVIEW, nearZeroPreview.verificationFlag)

        val spikePreview = FilterLifecycleEngine.previewCapture(
            confirmedVolumeM3 = 20.0, // +15 m³ in 1h = 15 m³/h > 2.5 * 2.0 nominal
            capturedAtDeviceIsoUtc = "2026-12-09T12:00:00.000Z",
            monotonicElapsedMs = rollover.monotonicElapsedMs + 3_600_000L,
            previousReading = rollover.copy(capturedAtDeviceIsoUtc = "2026-12-09T11:00:00.000Z"),
            isMeterRolloverOrReset = false,
            nominalFlowRateM3h = 2.0,
            currentDeviceId = "DEV-GUARD-1",
        )
        assertTrue(spikePreview.isHighFlowSpike)
        assertTrue("HIGH_FLOW_SPIKE" in spikePreview.anomalyFlags)
        assertEquals(VolumeVerificationFlag.NEEDS_REVIEW, spikePreview.verificationFlag)
    }

    @Test
    fun offlinePhotoAndVolumeQueueRetriesAndSyncsWithMockWebServer() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val store = InMemoryVolumeLifecycleStore()
            store.saveFilterUnit(
                FilterMediaLifecycleState(
                    unitId = "FU-SYNC-01",
                    assetId = "RO-SYNC-01",
                    unitName = "RO Feed Cartridge",
                    mediaType = "Sediment",
                    ratedCapacityM3 = 500.0,
                    backwashVolumeThresholdM3 = 100.0,
                    bedVolumeM3 = 0.25,
                    nominalFlowRateM3h = 2.0,
                ),
            )
            val scheduler = RecordingSyncScheduler()
            val transport = OkHttpVolumeCaptureApiTransport(baseUrl = baseUrl)
            val repo = VolumeLifecycleRepository(
                store = store,
                transport = transport,
                scheduler = scheduler,
                baseUrl = baseUrl,
            )
            val clockSource = FakeClockSource()
            val vm = VolumeCaptureViewModel(
                repository = repo,
                clock = clockSource.buildClock(),
                initialAssetId = "RO-SYNC-01",
                currentDeviceId = "DEV-OFFLINE-77",
            )

            // Capture reading using Liter unit mode (2,500 L -> 2.5 m³)
            vm.updateInputUnit(VolumeInputUnit.LITERS)
            vm.lockShutterCapture(
                photoUri = "content://purveyor/meters/offline_meter_1.jpg",
                photoSha256 = "sha256-offline-1",
            )
            vm.updateVolumeInputText("2500")
            vm.setHumanConfirmedDigits(true)

            val saved = vm.confirmAndSaveCapture(
                accessToken = "tok-tech-123",
                deviceId = "DEV-OFFLINE-77",
            )
            assertNotNull(saved)
            assertEquals(2.5, saved.confirmedVolumeM3)
            assertFalse(saved.isSynced)
            assertEquals(1, repo.pendingSyncCount())
            assertEquals(1, scheduler.scheduleCalls)

            // First sync attempt fails with HTTP 503 -> retained in pending queue with attemptCount = 1
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"detail":"temporarily unavailable"}"""))
            val firstAttempt = vm.flushOfflineQueueNow(
                accessToken = "tok-tech-123",
                deviceId = "DEV-OFFLINE-77",
            )
            assertEquals(0, firstAttempt.syncedCount)
            assertEquals(1, firstAttempt.failedCount)
            assertEquals(1, repo.pendingSyncCount())
            assertEquals(1, store.getPendingSyncItems().single().attemptCount)
            assertFalse(store.listReadings("RO-SYNC-01", "FU-SYNC-01").single().isSynced)

            // Second sync attempt succeeds with server_received_at + photo_remote_url
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "reading": {
                            "reading_id": "${saved.readingId}",
                            "server_received_at": "2026-12-09T18:30:00.000Z",
                            "photo_remote_url": "https://cdn.purveyor.local/meters/offline_meter_1.jpg"
                          }
                        }
                        """.trimIndent(),
                    ),
            )
            val secondAttempt = vm.flushOfflineQueueNow(
                accessToken = "tok-tech-123",
                deviceId = "DEV-OFFLINE-77",
            )
            assertEquals(1, secondAttempt.syncedCount)
            assertEquals(0, secondAttempt.failedCount)
            assertEquals(0, repo.pendingSyncCount())

            val syncedReading = store.listReadings("RO-SYNC-01", "FU-SYNC-01").single()
            assertTrue(syncedReading.isSynced)
            assertEquals("2026-12-09T18:30:00.000Z", syncedReading.serverReceivedAtIsoUtc)
            assertEquals("https://cdn.purveyor.local/meters/offline_meter_1.jpg", syncedReading.photoRemoteUrl)

            // Drain first failed request, then inspect the successful request headers & JSON payload
            server.takeRequest()
            val req = server.takeRequest()
            assertEquals("/assets/RO-SYNC-01/volume-captures", req.path)
            assertEquals(saved.idempotencyKey, req.getHeader("X-Idempotency-Key"))
            assertEquals("content://purveyor/meters/offline_meter_1.jpg", req.getHeader("X-Photo-Evidence-Uri"))
            assertEquals("Bearer tok-tech-123", req.getHeader("Authorization"))
            assertEquals("DEV-OFFLINE-77", req.getHeader("X-Device-Id"))

            val json = JSONObject(req.body.readUtf8())
            assertEquals(2.5, json.getDouble("confirmed_volume_m3"))
            assertEquals("m3", json.getString("input_unit"))
            assertEquals(saved.capturedAtDeviceIsoUtc, json.getString("captured_at_device"))
            assertEquals(saved.monotonicElapsedMs, json.getLong("monotonic_elapsed_ms"))
            assertEquals("content://purveyor/meters/offline_meter_1.jpg", json.getString("photo_uri"))
            assertTrue(json.getBoolean("is_offline_queued"))
        } finally {
            server.shutdown()
        }
    }
}
