package com.purveyor.ops.planthealth.data

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import com.purveyor.ops.planthealth.domain.MajorServiceStatus
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.PmFrequency
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import com.purveyor.ops.planthealth.domain.RoCalendarDate
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * Generates the 3-sheet 1000 LPH RO Preventive Maintenance Report locally on Android
 * (100% offline-capable, zero external dependencies):
 * - Excel `.xlsx` with live formulas (`COUNTIF`, `IF`, `Filter ΔP`, `Recovery %`, `Rejection %`)
 * - Landscape A4 `.pdf` via Android `PdfDocument`
 */
object RoPlantHealthReportExporter {

    private const val FILE_PROVIDER_AUTHORITY = "devartist.art.human_touch.fileprovider"
    private const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    private const val PDF_MIME = "application/pdf"

    fun buildReportFileName(snapshot: PlantHealthDashboardSnapshot, ext: String): String {
        val rated = snapshot.ratedCapacityLph.roundToInt()
        val safeAsset = snapshot.assetId.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').ifBlank { "RO_1000" }
        val dateStr = snapshot.reviewDateIso.take(10)
        return "RO_${rated}LPH_Preventive_Maintenance_${safeAsset}_${dateStr}.$ext"
    }

    fun exportXlsxBytes(snapshot: PlantHealthDashboardSnapshot): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", CONTENT_TYPES_XML)
            put("_rels/.rels", ROOT_RELS_XML)
            put("xl/workbook.xml", WORKBOOK_XML)
            put("xl/_rels/workbook.xml.rels", WORKBOOK_RELS_XML)
            put("xl/styles.xml", STYLES_XML)
            put("xl/worksheets/sheet1.xml", buildPmSheetXml(snapshot))
            put("xl/worksheets/sheet2.xml", buildShiftSheetXml(snapshot))
            put("xl/worksheets/sheet3.xml", buildServiceSheetXml(snapshot))
        }
        return baos.toByteArray()
    }

    fun exportXlsxFile(context: Context, snapshot: PlantHealthDashboardSnapshot): File {
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        val file = File(dir, buildReportFileName(snapshot, "xlsx"))
        file.writeBytes(exportXlsxBytes(snapshot))
        return file
    }

    fun exportPdfFile(context: Context, snapshot: PlantHealthDashboardSnapshot): File {
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        val file = File(dir, buildReportFileName(snapshot, "pdf"))

        val pdf = PdfDocument()
        try {
            val pageW = 842
            val pageH = 595
            val margin = 24f
            val contentW = pageW - (margin * 2f)
            val rated = snapshot.ratedCapacityLph.roundToInt()

            val navyPaint = Paint().apply { color = Color.rgb(22, 54, 74) }
            val infoBgPaint = Paint().apply { color = Color.rgb(232, 244, 245) }
            val tealPaint = Paint().apply { color = Color.rgb(14, 118, 130) }
            val zebraPaint = Paint().apply { color = Color.rgb(244, 248, 250) }
            val linePaint = Paint().apply { color = Color.rgb(220, 228, 235); strokeWidth = 0.7f }
            val greenBg = Paint().apply { color = Color.rgb(217, 247, 223) }
            val amberBg = Paint().apply { color = Color.rgb(253, 230, 138) }
            val redBg = Paint().apply { color = Color.rgb(254, 202, 202) }

            val titleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 13f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val infoText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                textSize = 8f
            }
            val headerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 7.4f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val cellText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(17, 24, 39)
                textSize = 7.1f
            }
            val footerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(100, 116, 139)
                textSize = 7f
            }

            fun drawHeader(canvas: android.graphics.Canvas, title: String, subtitle: String, pageNum: Int): Float {
                canvas.drawRect(margin, margin, margin + contentW, margin + 26f, navyPaint)
                canvas.drawText(title, margin + 8f, margin + 17f, titleText)
                canvas.drawRect(margin, margin + 26f, margin + contentW, margin + 44f, infoBgPaint)
                canvas.drawText(truncate(subtitle, 135), margin + 8f, margin + 38f, infoText)
                canvas.drawText(
                    "Purveyor BM Ltd | ${snapshot.assetId} | Page $pageNum of 3",
                    margin,
                    pageH - 10f,
                    footerText,
                )
                return margin + 52f
            }

            // Page 1: Preventive maintenance (PM-01..PM-18)
            val p1 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create())
            var y = drawHeader(
                p1.canvas,
                "$rated LPH RO | Preventive maintenance",
                "${snapshot.plantSubtitle} · Review: ${RoCalendarDate.formatDisplay(snapshot.reviewDateIso)} · Overdue: ${snapshot.overduePmCount} · Review required: ${snapshot.reviewRequiredPmCount} · Condition-based work is never due solely by date.",
                1,
            )
            val pmCols = listOf(
                Triple("ID", 38f, 8),
                Triple("Maintenance activity", 148f, 32),
                Triple("Frequency", 78f, 17),
                Triple("Int.", 26f, 4),
                Triple("Responsible", 62f, 12),
                Triple("Last done", 62f, 12),
                Triple("Next due", 62f, 12),
                Triple("Observation", 118f, 25),
                Triple("Action / basis", 116f, 24),
                Triple("Status", 84f, 16),
            )
            p1.canvas.drawRect(margin, y, margin + contentW, y + 18f, tealPaint)
            var cx = margin
            pmCols.forEach { (label, w, _) ->
                p1.canvas.drawText(label, cx + 3f, y + 12f, headerText)
                cx += w
            }
            y += 18f
            snapshot.pmTasks.take(22).forEachIndexed { idx, task ->
                val rh = 20f
                if (idx % 2 == 1) p1.canvas.drawRect(margin, y, margin + contentW, y + rh, zebraPaint)
                val statusX = margin + pmCols.dropLast(1).sumOf { it.second.toDouble() }.toFloat()
                val statusPaint = when (task.status) {
                    PmTaskStatus.SCHEDULED -> greenBg
                    PmTaskStatus.REVIEW_REQUIRED -> amberBg
                    PmTaskStatus.OVERDUE -> redBg
                    else -> null
                }
                statusPaint?.let { p1.canvas.drawRect(statusX, y, statusX + pmCols.last().second, y + rh, it) }

                val rowVals = listOf(
                    task.code,
                    task.activity,
                    task.frequency.label,
                    task.intervalDays?.toString().orEmpty(),
                    task.responsible.label,
                    task.lastCompletedDateIso?.let { RoCalendarDate.formatDisplay(it) }.orEmpty(),
                    task.nextDueDateIso?.let { RoCalendarDate.formatDisplay(it) }.orEmpty(),
                    task.observation,
                    task.actionBasis,
                    task.status.label,
                )
                cx = margin
                rowVals.zip(pmCols).forEach { (v, col) ->
                    p1.canvas.drawText(truncate(v, col.third), cx + 3f, y + 13f, cellText)
                    cx += col.second
                }
                p1.canvas.drawLine(margin, y + rh, margin + contentW, y + rh, linePaint)
                y += rh
            }
            pdf.finishPage(p1)

            // Page 2: Shift readings
            val p2 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 2).create())
            y = drawHeader(
                p2.canvas,
                "$rated LPH RO | Shift readings",
                "ND = not detected; Filter ΔP = inlet - outlet; Recovery % = Product / (Product + Reject); Rejection % = 1 - Product / Feed.",
                2,
            )
            val rawShCols = listOf(
                Triple("Date", 56f, 11),
                Triple("Shf", 24f, 3),
                Triple("F.In", 32f, 5),
                Triple("F.Out", 34f, 5),
                Triple("RO In", 36f, 5),
                Triple("RO Rj", 36f, 5),
                Triple("Prod", 38f, 6),
                Triple("Rej", 34f, 5),
                Triple("Feed", 38f, 6),
                Triple("Prod µS", 40f, 6),
                Triple("Tmp", 28f, 4),
                Triple("Chm%", 34f, 5),
                Triple("Hrd", 30f, 4),
                Triple("Cl2", 30f, 5),
                Triple("Lk", 24f, 3),
                Triple("Operator", 70f, 14),
                Triple("F.ΔP", 42f, 6),
                Triple("Rec %", 48f, 7),
                Triple("Rej %", 50f, 7),
            )
            val shScale = contentW / rawShCols.sumOf { it.second.toDouble() }.toFloat()
            val shCols = rawShCols.map { Triple(it.first, it.second * shScale, it.third) }
            p2.canvas.drawRect(margin, y, margin + contentW, y + 18f, tealPaint)
            cx = margin
            shCols.forEach { (label, w, _) ->
                p2.canvas.drawText(label, cx + 2f, y + 12f, headerText)
                cx += w
            }
            y += 18f
            val chronoShifts = snapshot.shiftReadings
                .sortedWith(compareBy({ it.dateIso }, { it.shift.ordinal }))
                .takeLast(22)
            chronoShifts.forEachIndexed { idx, rec ->
                val rh = 19f
                if (idx % 2 == 1) p2.canvas.drawRect(margin, y, margin + contentW, y + rh, zebraPaint)
                val vals = listOf(
                    RoCalendarDate.formatDisplay(rec.dateIso),
                    rec.shift.label,
                    String.format(Locale.US, "%.1f", rec.filterInletBar),
                    String.format(Locale.US, "%.1f", rec.filterOutletBar),
                    String.format(Locale.US, "%.1f", rec.roInletBar),
                    String.format(Locale.US, "%.1f", rec.roRejectBar),
                    rec.productLph.roundToInt().toString(),
                    rec.rejectLph.roundToInt().toString(),
                    rec.feedConductivityUsCm.roundToInt().toString(),
                    String.format(Locale.US, "%.1f", rec.productConductivityUsCm),
                    rec.tempC.roundToInt().toString(),
                    rec.chemicalPct.roundToInt().toString(),
                    rec.hardnessMgL.roundToInt().toString(),
                    rec.chlorineMgL?.let { String.format(Locale.US, "%.2f", it) } ?: "ND",
                    if (rec.leaksDetected) "Yes" else "No",
                    rec.operatorName,
                    String.format(Locale.US, "%.2f", rec.filterDeltaPBar),
                    String.format(Locale.US, "%.1f%%", rec.recoveryPct),
                    String.format(Locale.US, "%.1f%%", rec.rejectionPct),
                )
                cx = margin
                vals.zip(shCols).forEach { (v, col) ->
                    p2.canvas.drawText(truncate(v, col.third), cx + 2f, y + 12.5f, cellText)
                    cx += col.second
                }
                p2.canvas.drawLine(margin, y + rh, margin + contentW, y + rh, linePaint)
                y += rh
            }
            pdf.finishPage(p2)

            // Page 3: Major service history
            val p3 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 3).create())
            y = drawHeader(
                p3.canvas,
                "$rated LPH RO | Major service history",
                "Historical events and pending assessments. Do not replace membranes or perform CIP on a fixed calendar without condition assessment.",
                3,
            )
            val svcCols = listOf(
                Triple("Date", 66f, 12),
                Triple("Service", 120f, 24),
                Triple("Status", 90f, 19),
                Triple("Trigger / reason", 144f, 30),
                Triple("Before", 72f, 15),
                Triple("After", 72f, 15),
                Triple("Parts / materials", 104f, 22),
                Triple("Technician", 64f, 13),
                Triple("Verification", 62f, 14),
            )
            p3.canvas.drawRect(margin, y, margin + contentW, y + 18f, tealPaint)
            cx = margin
            svcCols.forEach { (label, w, _) ->
                p3.canvas.drawText(label, cx + 3f, y + 12f, headerText)
                cx += w
            }
            y += 18f
            snapshot.serviceHistory.take(20).forEachIndexed { idx, rec ->
                val rh = 22f
                if (idx % 2 == 1) p3.canvas.drawRect(margin, y, margin + contentW, y + rh, zebraPaint)
                val stX = margin + svcCols[0].second + svcCols[1].second
                val stPaint = if (rec.status == MajorServiceStatus.COMPLETED) greenBg else amberBg
                p3.canvas.drawRect(stX, y, stX + svcCols[2].second, y + rh, stPaint)
                val vals = listOf(
                    RoCalendarDate.formatDisplay(rec.dateIso),
                    rec.serviceType.label,
                    rec.status.label,
                    rec.triggerReason,
                    rec.beforeMetric,
                    rec.afterMetric,
                    rec.partsMaterials,
                    rec.technicianName,
                    rec.verificationNotes,
                )
                cx = margin
                vals.zip(svcCols).forEach { (v, col) ->
                    p3.canvas.drawText(truncate(v, col.third), cx + 3f, y + 14f, cellText)
                    cx += col.second
                }
                p3.canvas.drawLine(margin, y + rh, margin + contentW, y + rh, linePaint)
                y += rh
            }
            pdf.finishPage(p3)

            FileOutputStream(file).use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
        return file
    }

    fun shareReportFile(context: Context, file: File, isPdf: Boolean) {
        val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, file)
        val mime = if (isPdf) PDF_MIME else XLSX_MIME
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share RO Preventive Maintenance Report").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    // ---- OpenXML Helpers ----

    private fun xmlEscape(text: String): String =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun colLetter(col1: Int): String {
        var n = col1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append(('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    private fun cellRef(col1: Int, row1: Int): String = "${colLetter(col1)}$row1"

    private fun strCell(col1: Int, row1: Int, value: String, style: Int): String =
        """<c r="${cellRef(col1, row1)}" s="$style" t="inlineStr"><is><t>${xmlEscape(value)}</t></is></c>"""

    private fun numCell(col1: Int, row1: Int, value: Number, style: Int): String =
        """<c r="${cellRef(col1, row1)}" s="$style"><v>$value</v></c>"""

    private fun formulaCell(
        col1: Int,
        row1: Int,
        formula: String,
        cached: Any?,
        style: Int,
        isString: Boolean = false,
    ): String {
        val tAttr = if (isString) """ t="str"""" else ""
        val vText = cached?.toString()?.let(::xmlEscape).orEmpty()
        return """<c r="${cellRef(col1, row1)}" s="$style"$tAttr><f>${xmlEscape(formula)}</f><v>$vText</v></c>"""
    }

    private fun excelSerial(iso: String?): Int? {
        if (iso.isNullOrBlank()) return null
        return RoCalendarDate.daysBetween("1899-12-30", iso)
    }

    private fun truncate(text: String, maxChars: Int): String {
        val clean = text.trim()
        return if (clean.length <= maxChars) clean else clean.take((maxChars - 2).coerceAtLeast(1)) + ".."
    }

    private fun wrapSheet(colWidths: List<Double>, rowsXml: List<String>, merges: List<String>, freezeRows: Int): String {
        val cols = colWidths.mapIndexed { idx, w ->
            """<col min="${idx + 1}" max="${idx + 1}" width="$w" customWidth="1"/>"""
        }.joinToString("")
        val mergeBlock = if (merges.isEmpty()) {
            ""
        } else {
            """<mergeCells count="${merges.size}">${merges.joinToString("") { """<mergeCell ref="$it"/>""" }}</mergeCells>"""
        }
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetViews><sheetView workbookViewId="0"><pane ySplit="$freezeRows" topLeftCell="A${freezeRows + 1}" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>
  <sheetFormatPr defaultRowHeight="20"/>
  <cols>$cols</cols>
  <sheetData>${rowsXml.joinToString("")}</sheetData>
  $mergeBlock
  <pageSetup orientation="landscape" paperSize="9" fitToWidth="1" fitToHeight="0"/>
</worksheet>"""
    }

    private fun buildPmSheetXml(snapshot: PlantHealthDashboardSnapshot): String {
        val rated = snapshot.ratedCapacityLph.roundToInt()
        val reviewSerial = excelSerial(snapshot.reviewDateIso) ?: 0
        val lastRow = 5 + snapshot.pmTasks.size.coerceAtLeast(1)
        val note = "${snapshot.plantSubtitle} • Calendar intervals are site guidelines; shift tasks require each-shift checks. Condition-based work is never due solely by date."

        val rows = mutableListOf<String>()
        rows += """<row r="1" ht="28" customHeight="1">${strCell(1, 1, "$rated LPH RO | Preventive maintenance", 1)}${(2..11).joinToString("") { strCell(it, 1, "", 1) }}</row>"""
        rows += """<row r="2" ht="22" customHeight="1">${strCell(1, 2, note, 2)}${(2..11).joinToString("") { strCell(it, 2, "", 2) }}</row>"""
        rows += """<row r="3" ht="21" customHeight="1">${strCell(1, 3, "Review date", 3)}${numCell(2, 3, reviewSerial, 4)}${strCell(3, 3, "Overdue", 3)}${formulaCell(4, 3, """COUNTIF(K6:K$lastRow,"Overdue")""", snapshot.overduePmCount, 5)}${strCell(5, 3, "Review required", 3)}${formulaCell(6, 3, """COUNTIF(K6:K$lastRow,"Review required")""", snapshot.reviewRequiredPmCount, 5)}</row>"""
        rows += """<row r="4" ht="10" customHeight="1"/>"""

        val headers = listOf("ID", "Maintenance activity", "Frequency", "Interval (days)", "Responsible", "Last completed", "Next due", "Observation", "Action / acceptance basis", "Condition review", "Status")
        rows += """<row r="5" ht="24" customHeight="1">${headers.mapIndexed { i, h -> strCell(i + 1, 5, h, 6) }.joinToString("")}</row>"""

        snapshot.pmTasks.forEachIndexed { idx, task ->
            val r = 6 + idx
            val odd = idx % 2 == 1
            val sTxt = if (odd) 8 else 7
            val sNum = if (odd) 10 else 9
            val sDate = if (odd) 12 else 11
            val sStatus = when (task.status) {
                PmTaskStatus.SCHEDULED -> 17
                PmTaskStatus.REVIEW_REQUIRED -> 18
                PmTaskStatus.OVERDUE -> 19
                else -> sTxt
            }
            val lastSer = excelSerial(task.lastCompletedDateIso)
            val nextSer = excelSerial(task.nextDueDateIso)
            val sb = StringBuilder()
            sb.append(strCell(1, r, task.code, sTxt))
            sb.append(strCell(2, r, task.activity, sTxt))
            sb.append(strCell(3, r, task.frequency.label, sTxt))
            sb.append(if (task.intervalDays != null) numCell(4, r, task.intervalDays, sNum) else strCell(4, r, "", sNum))
            sb.append(strCell(5, r, task.responsible.label, sTxt))
            sb.append(if (lastSer != null) numCell(6, r, lastSer, sDate) else strCell(6, r, "", sDate))
            if (task.intervalDays != null && lastSer != null && task.frequency != PmFrequency.EVERY_SHIFT && task.frequency != PmFrequency.CONDITION_BASED) {
                sb.append(formulaCell(7, r, """IF(AND(D$r<>"",F$r<>""),F$r+D$r,"")""", nextSer, sDate))
            } else {
                sb.append(strCell(7, r, "", sDate))
            }
            sb.append(strCell(8, r, task.observation, sTxt))
            sb.append(strCell(9, r, task.actionBasis, sTxt))
            sb.append(strCell(10, r, if (task.conditionReviewRequired) "Review" else "Not required", sTxt))
            val statusFormula = """IF(C$r="Every shift","Each shift",IF(C$r="Condition based",IF(J$r="Review","Review required","Monitor"),IF(AND(G$r<>"",G$r<${'$'}B${'$'}3),"Overdue","Scheduled")))"""
            sb.append(formulaCell(11, r, statusFormula, task.status.label, sStatus, isString = true))
            rows += """<row r="$r" ht="22" customHeight="1">$sb</row>"""
        }

        return wrapSheet(
            listOf(9.0, 32.0, 18.0, 14.0, 14.0, 15.0, 15.0, 30.0, 32.0, 16.0, 17.0),
            rows,
            listOf("A1:K1", "A2:K2"),
            freezeRows = 5,
        )
    }

    private fun buildShiftSheetXml(snapshot: PlantHealthDashboardSnapshot): String {
        val rated = snapshot.ratedCapacityLph.roundToInt()
        val chrono = snapshot.shiftReadings.sortedWith(compareBy({ it.dateIso }, { it.shift.ordinal }))
        val note = "ND = not detected; Filter ΔP, Recovery %, and Rejection % calculated via live Excel formulas."
        val rows = mutableListOf<String>()
        rows += """<row r="1" ht="28" customHeight="1">${strCell(1, 1, "$rated LPH RO | Shift readings", 1)}${(2..19).joinToString("") { strCell(it, 1, "", 1) }}</row>"""
        rows += """<row r="2" ht="22" customHeight="1">${strCell(1, 2, note, 2)}${(2..19).joinToString("") { strCell(it, 2, "", 2) }}</row>"""
        rows += """<row r="3" ht="10" customHeight="1"/>"""

        val headers = listOf(
            "Date", "Shift", "Filter inlet bar", "Filter outlet bar", "RO inlet bar", "RO reject bar",
            "Product L/h", "Reject L/h", "Feed µS/cm", "Product µS/cm", "Temp °C", "Chemical %",
            "Hardness mg/L", "Chlorine mg/L", "Leaks", "Operator", "Filter ΔP bar", "Recovery %", "Rejection %",
        )
        rows += """<row r="4" ht="24" customHeight="1">${headers.mapIndexed { i, h -> strCell(i + 1, 4, h, 6) }.joinToString("")}</row>"""

        chrono.forEachIndexed { idx, rec ->
            val r = 5 + idx
            val odd = idx % 2 == 1
            val sTxt = if (odd) 8 else 7
            val sNum = if (odd) 10 else 9
            val sDate = if (odd) 12 else 11
            val sDec2 = if (odd) 14 else 13
            val sPct = if (odd) 16 else 15
            val dSer = excelSerial(rec.dateIso)
            val recRatio = if (rec.productLph + rec.rejectLph > 0.0) rec.productLph / (rec.productLph + rec.rejectLph) else 0.0
            val rejRatio = if (rec.feedConductivityUsCm > 0.0) 1.0 - (rec.productConductivityUsCm / rec.feedConductivityUsCm) else 0.0

            val sb = StringBuilder()
            sb.append(if (dSer != null) numCell(1, r, dSer, sDate) else strCell(1, r, rec.dateIso, sTxt))
            sb.append(strCell(2, r, rec.shift.label, sTxt))
            sb.append(numCell(3, r, rec.filterInletBar, sNum))
            sb.append(numCell(4, r, rec.filterOutletBar, sNum))
            sb.append(numCell(5, r, rec.roInletBar, sNum))
            sb.append(numCell(6, r, rec.roRejectBar, sNum))
            sb.append(numCell(7, r, rec.productLph, sNum))
            sb.append(numCell(8, r, rec.rejectLph, sNum))
            sb.append(numCell(9, r, rec.feedConductivityUsCm, sNum))
            sb.append(numCell(10, r, rec.productConductivityUsCm, sNum))
            sb.append(numCell(11, r, rec.tempC, sNum))
            sb.append(numCell(12, r, rec.chemicalPct, sNum))
            sb.append(numCell(13, r, rec.hardnessMgL, sNum))
            sb.append(if (rec.chlorineMgL == null) strCell(14, r, "ND", sTxt) else numCell(14, r, rec.chlorineMgL, sNum))
            sb.append(strCell(15, r, if (rec.leaksDetected) "Yes" else "No", sTxt))
            sb.append(strCell(16, r, rec.operatorName, sTxt))
            sb.append(formulaCell(17, r, "C$r-D$r", rec.filterDeltaPBar, sDec2))
            sb.append(formulaCell(18, r, "IF((G$r+H$r)>0,G$r/(G$r+H$r),0)", String.format(Locale.US, "%.4f", recRatio), sPct))
            sb.append(formulaCell(19, r, "IF(I$r>0,1-(J$r/I$r),0)", String.format(Locale.US, "%.4f", rejRatio), sPct))
            rows += """<row r="$r" ht="20" customHeight="1">$sb</row>"""
        }

        return wrapSheet(
            listOf(14.0, 8.0, 14.0, 14.0, 12.0, 13.0, 12.0, 11.0, 12.0, 14.0, 10.0, 12.0, 14.0, 13.0, 9.0, 16.0, 13.0, 12.0, 12.0),
            rows,
            listOf("A1:S1", "A2:S2"),
            freezeRows = 4,
        )
    }

    private fun buildServiceSheetXml(snapshot: PlantHealthDashboardSnapshot): String {
        val rated = snapshot.ratedCapacityLph.roundToInt()
        val note = "Do not replace membranes or perform CIP on a fixed calendar without condition assessment."
        val rows = mutableListOf<String>()
        rows += """<row r="1" ht="28" customHeight="1">${strCell(1, 1, "$rated LPH RO | Major service history", 1)}${(2..9).joinToString("") { strCell(it, 1, "", 1) }}</row>"""
        rows += """<row r="2" ht="22" customHeight="1">${strCell(1, 2, note, 2)}${(2..9).joinToString("") { strCell(it, 2, "", 2) }}</row>"""
        rows += """<row r="3" ht="10" customHeight="1"/>"""

        val headers = listOf("Date", "Service", "Status", "Trigger / reason", "Before", "After", "Parts / materials", "Technician", "Verification / notes")
        rows += """<row r="4" ht="24" customHeight="1">${headers.mapIndexed { i, h -> strCell(i + 1, 4, h, 6) }.joinToString("")}</row>"""

        snapshot.serviceHistory.forEachIndexed { idx, rec ->
            val r = 5 + idx
            val odd = idx % 2 == 1
            val sTxt = if (odd) 8 else 7
            val sDate = if (odd) 12 else 11
            val sStatus = if (rec.status == MajorServiceStatus.COMPLETED) 17 else 18
            val dSer = excelSerial(rec.dateIso)
            val sb = StringBuilder()
            sb.append(if (dSer != null) numCell(1, r, dSer, sDate) else strCell(1, r, rec.dateIso, sTxt))
            sb.append(strCell(2, r, rec.serviceType.label, sTxt))
            sb.append(strCell(3, r, rec.status.label, sStatus))
            sb.append(strCell(4, r, rec.triggerReason, sTxt))
            sb.append(strCell(5, r, rec.beforeMetric, sTxt))
            sb.append(strCell(6, r, rec.afterMetric, sTxt))
            sb.append(strCell(7, r, rec.partsMaterials, sTxt))
            sb.append(strCell(8, r, rec.technicianName, sTxt))
            sb.append(strCell(9, r, rec.verificationNotes, sTxt))
            rows += """<row r="$r" ht="22" customHeight="1">$sb</row>"""
        }

        return wrapSheet(
            listOf(15.0, 26.0, 20.0, 34.0, 16.0, 16.0, 26.0, 18.0, 30.0),
            rows,
            listOf("A1:I1", "A2:I2"),
            freezeRows = 4,
        )
    }

    private const val CONTENT_TYPES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet3.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""

    private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    private const val WORKBOOK_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="Preventive maintenance" sheetId="1" r:id="rId1"/>
    <sheet name="Shift readings" sheetId="2" r:id="rId2"/>
    <sheet name="Major service history" sheetId="3" r:id="rId3"/>
  </sheets>
</workbook>"""

    private const val WORKBOOK_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet3.xml"/>
  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <numFmts count="3">
    <numFmt numFmtId="164" formatCode="dd mmm yyyy"/>
    <numFmt numFmtId="165" formatCode="0.00"/>
    <numFmt numFmtId="166" formatCode="0.0%"/>
  </numFmts>
  <fonts count="7">
    <font><sz val="10"/><color rgb="FF111827"/><name val="Calibri"/></font>
    <font><b/><sz val="14"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
    <font><sz val="9.5"/><color rgb="FF1E293B"/><name val="Calibri"/></font>
    <font><b/><sz val="10"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF14532D"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF78350F"/><name val="Calibri"/></font>
    <font><sz val="10"/><color rgb="FF7F1D1D"/><name val="Calibri"/></font>
  </fonts>
  <fills count="9">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF16364A"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE8F4F5"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF0E7682"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFF4F8FA"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFD9F7DF"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFFDE68A"/><bgColor indexed="64"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFFECACA"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="2">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FFE2E8F0"/></left>
      <right style="thin"><color rgb="FFE2E8F0"/></right>
      <top style="thin"><color rgb="FFE2E8F0"/></top>
      <bottom style="thin"><color rgb="FFE2E8F0"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="20">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="2" fillId="3" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="3" fillId="4" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="5" borderId="1" xfId="0" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="5" borderId="1" xfId="0" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="165" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="165" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="166" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="166" fontId="0" fillId="5" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="4" fillId="6" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="5" fillId="7" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="6" fillId="8" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
  </cellXfs>
</styleSheet>"""
}
