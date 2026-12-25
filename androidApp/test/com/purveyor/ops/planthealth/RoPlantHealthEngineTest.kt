package com.purveyor.ops.planthealth

import com.purveyor.ops.lifecycle.domain.VolumeCaptureReading
import com.purveyor.ops.operator.OperatorChecklistEntry
import com.purveyor.ops.operator.SeededOperatorChecklistProvider
import com.purveyor.ops.planthealth.data.InMemoryPlantHealthStore
import com.purveyor.ops.planthealth.data.PlantHealthRepository
import com.purveyor.ops.planthealth.data.RoAlertSeverity
import com.purveyor.ops.planthealth.data.RoPlantAlertEvaluator
import com.purveyor.ops.planthealth.data.RoPlantHealthReportExporter
import com.purveyor.ops.planthealth.domain.ConsumableHealthStatus
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.MajorServiceType
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.RoConsumableCategory
import com.purveyor.ops.planthealth.domain.RoPlantDemoSeed
import com.purveyor.ops.planthealth.domain.RoPlantHealthEngine
import com.purveyor.ops.planthealth.domain.ShiftCode
import com.purveyor.ops.planthealth.domain.ShiftReadingInput
import com.purveyor.ops.planthealth.ui.DosingPumpState
import com.purveyor.ops.planthealth.ui.PlantHealthViewModel
import com.purveyor.ops.planthealth.ui.RoInstrumentSpecs
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.IsoUtcTime
import com.purveyor.ops.time.TimeAuthorityClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class RoPlantHealthEngineTest {

    @Test
    fun shiftReadingMatchesExcelFormulasExactly() {
        val firstShift = RoPlantHealthEngine.evaluateShiftReading(
            assetId = "RO-1000-001",
            input = ShiftReadingInput(
                dateIso = "2026-12-16",
                shift = ShiftCode.AM,
                filterInletBar = 2.5,
                filterOutletBar = 2.2,
                roInletBar = 10.2,
                roRejectBar = 9.7,
                productLph = 1000.0,
                rejectLph = 750.0,
                feedConductivityUsCm = 650.0,
                productConductivityUsCm = 13.0,
                tempC = 25.0,
                chemicalPct = 65.0,
                hardnessMgL = 2.0,
                chlorineMgL = null,
                leaksDetected = false,
                operatorName = "Operator A",
            ),
        )
        assertEquals(0.30, firstShift.filterDeltaPBar, 0.001)
        assertEquals(0.50, firstShift.roDeltaPBar, 0.001)
        assertEquals(57.1, firstShift.recoveryPct, 0.05)
        assertEquals(98.0, firstShift.rejectionPct, 0.05)
        assertTrue(firstShift.validationWarnings.isEmpty())

        val lastShift = RoPlantHealthEngine.evaluateShiftReading(
            assetId = "RO-1000-001",
            input = ShiftReadingInput(
                dateIso = "2026-12-22",
                shift = ShiftCode.PM,
                filterInletBar = 2.5,
                filterOutletBar = 2.2,
                roInletBar = 10.2,
                roRejectBar = 9.7,
                productLph = 961.0,
                rejectLph = 750.0,
                feedConductivityUsCm = 663.0,
                productConductivityUsCm = 14.3,
                tempC = 25.0,
                chemicalPct = 52.0,
                hardnessMgL = 2.0,
                chlorineMgL = null,
                leaksDetected = false,
                operatorName = "Operator B",
            ),
        )
        assertEquals(56.2, lastShift.recoveryPct, 0.05)
        assertEquals(97.8, lastShift.rejectionPct, 0.05)
    }

    @Test
    fun conditionBasedPmTasksAreNeverOverdueSolelyByCalendarDate() {
        val repo = PlantHealthRepository(InMemoryPlantHealthStore())
        val snapshot = repo.getDashboardSnapshot(
            assetId = "RO-1000-001",
            reviewDateIso = "2026-12-22",
        )

        val byCode = snapshot.pmTasks.associateBy { it.code }
        assertEquals(18, snapshot.pmTasks.size)
        assertEquals(PmTaskStatus.EACH_SHIFT, byCode["PM-01"]?.status)
        assertEquals(PmTaskStatus.SCHEDULED, byCode["PM-04"]?.status)
        assertEquals(PmTaskStatus.OVERDUE, byCode["PM-11"]?.status)
        assertEquals(PmTaskStatus.OVERDUE, byCode["PM-14"]?.status)
        assertEquals(2, snapshot.overduePmCount)

        // Condition-based tasks: Review required or Monitor, NEVER Overdue
        assertEquals(PmTaskStatus.REVIEW_REQUIRED, byCode["PM-16"]?.status)
        assertEquals(PmTaskStatus.REVIEW_REQUIRED, byCode["PM-17"]?.status)
        assertEquals(PmTaskStatus.MONITOR, byCode["PM-18"]?.status)
        assertTrue(snapshot.pmTasks.none { it.code in setOf("PM-10", "PM-16", "PM-17", "PM-18") && it.status == PmTaskStatus.OVERDUE })
    }

    @Test
    fun demoDashboardTracksAll8ConsumablesWithUrgentAndReorderCounts() {
        val repo = PlantHealthRepository(InMemoryPlantHealthStore())
        val snapshot = repo.getDashboardSnapshot("RO-1000-001", reviewDateIso = "2026-12-22")

        assertEquals(8, snapshot.consumablesTrackedCount)
        assertEquals(985.0, snapshot.currentProductionLph, 0.1)
        assertEquals(98.5, snapshot.productionPctOfRated, 0.1)
        assertEquals(2, snapshot.urgentAttentionCount)
        assertEquals(2, snapshot.reorderRequiredCount)

        val cartridge = snapshot.consumables.first { it.category == RoConsumableCategory.CARTRIDGE_FILTERS }
        assertEquals(ConsumableHealthStatus.REPLACE_SOON, cartridge.status)

        val antiscalant = snapshot.consumables.first { it.category == RoConsumableCategory.ANTISCALANT }
        assertEquals(ConsumableHealthStatus.REORDER, antiscalant.status)

        val salt = snapshot.consumables.first { it.category == RoConsumableCategory.REGENERATION_SALT }
        assertEquals(ConsumableHealthStatus.REORDER, salt.status)
    }

    @Test
    fun completingCartridgeReplacementResetsDeltaPAndHealth() {
        val repo = PlantHealthRepository(InMemoryPlantHealthStore())
        val before = repo.getDashboardSnapshot("RO-1000-001", reviewDateIso = "2026-12-22")
        val pendingCartridge = before.serviceHistory.firstOrNull {
            it.serviceType == MajorServiceType.CARTRIDGE_REPLACEMENT &&
                it.status == MajorServiceStatus.ASSESSMENT_PENDING
        }
        assertNotNull(pendingCartridge)

        val after = repo.recordOrVerifyMajorService(
            assetId = "RO-1000-001",
            existingServiceId = pendingCartridge!!.serviceId,
            dateIso = "2026-12-23",
            serviceType = MajorServiceType.CARTRIDGE_REPLACEMENT,
            status = MajorServiceStatus.COMPLETED,
            triggerReason = "Differential reached 0.85 bar",
            beforeMetric = "0.85 bar",
            afterMetric = "0.20 bar",
            afterMetricNumeric = 0.20,
            partsMaterials = "5 cartridges",
            technicianName = "Technician A",
            verificationNotes = "Clean differential confirmed",
            updatedAtIsoUtc = "2026-12-23T09:00:00.000Z",
            reviewDateIso = "2026-12-23",
        )

        assertFalse(after.isSimulatedBaseline)
        val cartridge = after.consumables.first { it.category == RoConsumableCategory.CARTRIDGE_FILTERS }
        assertEquals(ConsumableHealthStatus.HEALTHY, cartridge.status)
        assertEquals(100, cartridge.healthPercent)
        val pm16 = after.pmTasks.first { it.code == "PM-16" }
        assertEquals(PmTaskStatus.MONITOR, pm16.status)
    }

    @Test
    fun chlorineBreakthroughAndSensorFaultTriggerValidationWarnings() {
        val shift = RoPlantHealthEngine.evaluateShiftReading(
            assetId = "RO-1000-001",
            input = ShiftReadingInput(
                dateIso = "2026-12-23",
                shift = ShiftCode.AM,
                filterInletBar = 2.0,
                filterOutletBar = 2.4, // sensor inversion!
                roInletBar = 10.2,
                roRejectBar = 9.7,
                productLph = 950.0,
                rejectLph = 750.0,
                feedConductivityUsCm = 650.0,
                productConductivityUsCm = 15.0,
                tempC = 25.0,
                chemicalPct = 20.0,
                hardnessMgL = 7.5,
                chlorineMgL = 0.25,
                leaksDetected = true,
                operatorName = "Operator A",
            ),
        )
        assertTrue(shift.validationWarnings.any { it.contains("Sensor fault", ignoreCase = true) })
        assertTrue(shift.validationWarnings.any { it.contains("chlorine", ignoreCase = true) })
        assertTrue(shift.validationWarnings.any { it.contains("hardness", ignoreCase = true) })
        assertTrue(shift.validationWarnings.any { it.contains("leak", ignoreCase = true) })

        val seedShifts = RoPlantDemoSeed.defaultShiftReadings("RO-1000-001")
        val dailyBurn = RoPlantHealthEngine.estimateDailyChemicalUsageLiters(
            history = seedShifts,
            tankCapacityLiters = 50.0,
            fallbackDailyLiters = 2.0,
        )
        assertEquals(1.0, dailyBurn, 0.05) // 1%/shift = 2%/day of 50L = 1.0 L/day
    }

    @Test
    fun offlineXlsxReportExportsThreeSheetsWithLiveExcelFormulas() {
        val repo = PlantHealthRepository(InMemoryPlantHealthStore())
        val snapshot = repo.getDashboardSnapshot("RO-1000-001", reviewDateIso = "2026-12-22")

        val bytes = RoPlantHealthReportExporter.exportXlsxBytes(snapshot)
        assertTrue(bytes.size > 1000)

        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        assertTrue(entries.containsKey("[Content_Types].xml"))
        assertTrue(entries.containsKey("xl/workbook.xml"))
        assertTrue(entries.containsKey("xl/styles.xml"))
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"))
        assertTrue(entries.containsKey("xl/worksheets/sheet2.xml"))
        assertTrue(entries.containsKey("xl/worksheets/sheet3.xml"))

        val sheet1 = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet1.contains("1000 LPH RO | Preventive maintenance"))
        assertTrue(sheet1.contains("COUNTIF("))
        assertTrue(sheet1.contains("PM-01"))
        assertTrue(sheet1.contains("PM-18"))

        val sheet2 = entries.getValue("xl/worksheets/sheet2.xml")
        assertTrue(sheet2.contains("1000 LPH RO | Shift readings"))
        assertTrue(sheet2.contains("C5-D5"))
        assertTrue(sheet2.contains("G5/(G5+H5)"))
        assertTrue(sheet2.contains("1-(J5/I5)"))

        val sheet3 = entries.getValue("xl/worksheets/sheet3.xml")
        assertTrue(sheet3.contains("1000 LPH RO | Major service history"))
        assertTrue(sheet3.contains("Cartridge replacement"))
        assertTrue(sheet3.contains("Membrane CIP"))
    }

    @Test
    fun operatorChecklistSubmissionUpdatesRoHealthPmTasksAndActiveAlerts() {
        val store = InMemoryPlantHealthStore()
        val repo = PlantHealthRepository(store)
        val bundle = SeededOperatorChecklistProvider.defaultForAsset("RO-1000-001")

        val entries = bundle.checklistItems.map { item ->
            when {
                item.itemId.endsWith("-chem") -> OperatorChecklistEntry(item.itemId, checked = true, tankLevelPct = 16.0)
                item.itemId.endsWith("-salt") -> OperatorChecklistEntry(item.itemId, checked = true, numericValue = 12.0)
                item.itemId.endsWith("-hardness") -> OperatorChecklistEntry(item.itemId, checked = true, numericValue = 7.5)
                item.itemId.endsWith("-chlorine") -> OperatorChecklistEntry(item.itemId, checked = true, numericValue = 0.15)
                item.itemId.endsWith("-dp") -> OperatorChecklistEntry(item.itemId, checked = true, numericValue = 0.90)
                item.itemId.endsWith("-head") -> OperatorChecklistEntry(item.itemId, checked = true, notes = "Runxin head OK")
                else -> OperatorChecklistEntry(item.itemId, checked = true)
            }
        }

        val (pmCodes, snapshot) = repo.applyOperatorChecklistSubmission(
            assetId = "RO-1000-001",
            items = bundle.checklistItems,
            entries = entries,
            updatedAtIsoUtc = "2026-12-23T08:00:00Z",
            reviewDateIso = "2026-12-23",
        )

        assertTrue(pmCodes.containsAll(listOf("PM-05", "PM-06", "PM-07", "PM-08", "PM-09", "PM-10", "PM-16")))
        assertEquals(1, repo.pendingSyncCount("RO-1000-001"))

        val alerts = RoPlantAlertEvaluator.evaluate(snapshot)
        assertTrue(alerts.any { it.severity == RoAlertSeverity.CRITICAL })
        assertTrue(alerts.any { it.title.contains("Cartridge", ignoreCase = true) })
        assertTrue(alerts.any { it.title.contains("Antiscalant", ignoreCase = true) })
        assertTrue(alerts.any { it.title.contains("overdue", ignoreCase = true) })
    }

    @Test
    fun meterCaptureStampsPm02PrefillsShiftProductLphAndChecksMeterDraftItem() {
        val store = InMemoryPlantHealthStore()
        val repo = PlantHealthRepository(store)
        val fixedEpoch = IsoUtcTime.parseToEpochMs("2026-12-23T09:15:00Z")
        val clock = TimeAuthorityClock(
            clockSource = object : ClockSource {
                override fun wallClockEpochMs(): Long = fixedEpoch
                override fun elapsedRealtimeMs(): Long = 50_000L
            },
        )
        val vm = PlantHealthViewModel(
            repository = repo,
            clock = clock,
            initialAssetId = "RO-1000-001",
        )
        vm.loadAsset("RO-1000-001", isTechnicianMode = false, actorName = "Operator Jane")

        val reading = VolumeCaptureReading(
            readingId = "read-101",
            idempotencyKey = "idem-read-101",
            assetId = "RO-1000-001",
            photoUri = "content://meter/101",
            confirmedVolumeM3 = 1482.5,
            capturedAtDeviceIsoUtc = "2026-12-23T09:15:00Z",
            monotonicElapsedMs = 50_000L,
            deltaVolumeM3 = 12.4,
            derivedFlowRateM3h = 0.96,
        )

        vm.onMeterReadingCaptured(reading)

        val ui = vm.uiState.value
        assertEquals("960", ui.shiftForm.productLph)
        val summary = ui.lastMeterCaptureSummary
        assertNotNull(summary)
        assertTrue(summary!!.contains("1482.50 m³"))
        assertTrue(summary.contains("960 LPH"))

        val pm02 = ui.snapshot?.pmTasks?.firstOrNull { it.code == "PM-02" }
        assertNotNull(pm02)
        assertEquals("2026-12-23", pm02!!.lastCompletedDateIso)
        assertTrue(pm02.observation.contains("1482.50 m³"))

        val meterDraft = ui.checklistDraftEntries["RO-1000-001-meter"]
        assertNotNull(meterDraft)
        assertTrue(meterDraft!!.checked)
    }

    @Test
    fun operatorRoleGuardsBlockTechnicianActionsWhileQueuingRealServiceRequests() {
        val store = InMemoryPlantHealthStore()
        val repo = PlantHealthRepository(store)
        val fixedEpoch = IsoUtcTime.parseToEpochMs("2026-12-23T10:00:00Z")
        val clock = TimeAuthorityClock(
            clockSource = object : ClockSource {
                override fun wallClockEpochMs(): Long = fixedEpoch
                override fun elapsedRealtimeMs(): Long = 60_000L
            },
        )
        val vm = PlantHealthViewModel(
            repository = repo,
            clock = clock,
            initialAssetId = "RO-1000-001",
        )
        vm.loadAsset("RO-1000-001", isTechnicianMode = false, actorName = "Operator Jane")

        val pm11Before = vm.uiState.value.snapshot?.pmTasks?.first { it.code == "PM-11" }?.lastCompletedDateIso
        vm.completePmTask("PM-11", "Tried to inspect pump as operator")
        val pm11After = vm.uiState.value.snapshot?.pmTasks?.first { it.code == "PM-11" }?.lastCompletedDateIso
        assertEquals(pm11Before, pm11After)
        assertTrue(vm.uiState.value.errorBanner?.contains("Technician", ignoreCase = true) == true)

        val serviceCountBefore = vm.uiState.value.snapshot?.serviceHistory?.size ?: 0
        vm.saveMajorService(
            existingRecord = null,
            serviceType = MajorServiceType.CARTRIDGE_REPLACEMENT,
            status = MajorServiceStatus.COMPLETED,
            triggerReason = "Operator attempt",
            beforeMetric = "0.85 bar",
            afterMetric = "0.2 bar",
            afterMetricNumericText = "0.2",
            partsMaterials = "5 cartridges",
            verificationNotes = "Attempted by operator",
        )
        assertEquals(serviceCountBefore, vm.uiState.value.snapshot?.serviceHistory?.size)
        assertTrue(vm.uiState.value.errorBanner?.contains("Technician", ignoreCase = true) == true)

        // Real backend service-requests queued for reorder & technician assistance
        vm.requestConsumableReorder(RoConsumableCategory.REGENERATION_SALT)
        vm.requestTechnicianAssistance(
            title = "PM-11 Inspection Needed",
            detail = "Dosing pump overdue on RO-1000-001",
            urgency = "High",
        )

        // Flagging a water leak in Checks also queues a Critical BREAKDOWN service request & stamps PM-04
        vm.updateChecklistLeakFlag(true)
        vm.updateChecklistNotes("Seepage at HP pump discharge flange")
        val bundle = SeededOperatorChecklistProvider.defaultForAsset("RO-1000-001")
        val updatedCodes = vm.applyOperatorChecklistSubmission(
            items = bundle.checklistItems,
            entries = listOf(OperatorChecklistEntry(bundle.checklistItems.first().itemId, checked = true)),
        )
        assertTrue("PM-04" in updatedCodes)

        val queued = store.listPendingMutations("RO-1000-001")
        val serviceReqs = queued.filter { it.endpointPath == "/api/ops/assets/RO-1000-001/service-requests" }
        assertEquals(3, serviceReqs.size)
        assertTrue(serviceReqs.any { it.payloadJson.contains("CONSUMABLE_REFILL") })
        assertTrue(serviceReqs.any { it.payloadJson.contains("TECHNICAL_ASSISTANCE") })
        assertTrue(serviceReqs.any { it.payloadJson.contains("BREAKDOWN") && it.payloadJson.contains("Seepage") })
    }

    @Test
    fun shiftWizardDosingPumpFaultQueuesBreakdownAndFlowSpecsMatchCapacity() {
        val store = InMemoryPlantHealthStore()
        val repo = PlantHealthRepository(store)
        val fixedEpoch = IsoUtcTime.parseToEpochMs("2026-12-23T11:30:00Z")
        val clock = TimeAuthorityClock(
            clockSource = object : ClockSource {
                override fun wallClockEpochMs(): Long = fixedEpoch
                override fun elapsedRealtimeMs(): Long = 70_000L
            },
        )
        val vm = PlantHealthViewModel(
            repository = repo,
            clock = clock,
            initialAssetId = "RO-1000-001",
        )
        vm.loadAsset("RO-1000-001", isTechnicianMode = false, actorName = "Operator Jane")
        vm.updateShiftForm {
            it.copy(
                chemicalType = "Antiscalant",
                chemicalPct = "35",
                dosingPumpState = DosingPumpState.FAULT,
            )
        }
        vm.submitShiftReading()

        val mutations = store.listPendingMutations("RO-1000-001")
        assertTrue(
            mutations.any {
                it.endpointPath == "/api/ops/assets/RO-1000-001/service-requests" &&
                    it.payloadJson.contains("BREAKDOWN") &&
                    it.payloadJson.contains("PM-11")
            },
        )

        assertEquals(5f, RoInstrumentSpecs.flowSpecForRatedLph(1000.0).capacityGpm, 0.01f)
        assertEquals(10f, RoInstrumentSpecs.flowSpecForRatedLph(2000.0).capacityGpm, 0.01f)
        assertEquals(20f, RoInstrumentSpecs.flowSpecForRatedLph(4000.0).capacityGpm, 0.01f)
    }
}
