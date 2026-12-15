package com.purveyor.ops.calendar.domain

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class CalendarViewMode(val label: String) {
    MONTH("Month"),
    WEEK("Week"),
}

enum class CalendarFilterCategory(val wireName: String, val label: String) {
    ALL("ALL", "All"),
    TECH_WORK("TECH_WORK", "Tech Work"),
    OPERATOR_LOGS("OPERATOR_LOGS", "Operator Logs"),
    ALERTS_FOLLOWUPS("ALERTS_FOLLOWUPS", "Alerts & Calls"),
}

enum class CalendarEventCategory(val wireName: String, val badgeLabel: String) {
    TECH_JOB_CARD("TECH_JOB_CARD", "TECH"),
    OPERATOR_VOLUME_CAPTURE("OPERATOR_VOLUME_CAPTURE", "OPERATOR"),
    BACKWASH_RECORD("BACKWASH_RECORD", "OPERATOR"),
    AUTO_HEAD_CHECK("AUTO_HEAD_CHECK", "OPERATOR"),
    ADMIN_PROMPT_OR_CALL("ADMIN_PROMPT_OR_CALL", "ALERT/CALL"),
    ;

    companion object {
        fun fromWireName(value: String): CalendarEventCategory =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: TECH_JOB_CARD
    }
}

enum class CalendarSyncFlag(val wireName: String, val label: String) {
    VERIFIED("Verified", "Verified"),
    OFFLINE_SYNCED("Offline_Synced", "Offline Synced"),
    CLOCK_SKEW_FLAGGED("Clock_Skew_Flagged", "Clock Skew"),
    GEO_MISMATCH_FLAGGED("Geo_Mismatch_Flagged", "Geo Mismatch"),
    ;

    companion object {
        fun fromWireName(value: String): CalendarSyncFlag =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: VERIFIED
    }
}

enum class CalendarViewerRole(val wireName: String, val canViewBilling: Boolean, val isSingleAssetScoped: Boolean) {
    ADMIN("Admin", canViewBilling = true, isSingleAssetScoped = false),
    TECHNICIAN("Technician", canViewBilling = false, isSingleAssetScoped = false),
    OPERATOR("Operator", canViewBilling = false, isSingleAssetScoped = true),
    CLIENT_SIGNER("Client_Signer", canViewBilling = false, isSingleAssetScoped = true),
}

data class CalendarDaySummary(
    val dateIso: String, // YYYY-MM-DD
    val techJobsCompletedCount: Int = 0,
    val techJobsScheduledCount: Int = 0,
    val totalTechActiveHours: Double = 0.0,
    val operatorVolumeLogsCount: Int = 0,
    val totalDeltaVolumeM3: Double = 0.0,
    val backwashEventsCount: Int = 0,
    val autoHeadChecksCompleted: Int = 0,
    val alertsAndCallsDueCount: Int = 0,
    val complianceGapFlag: Boolean = false,
) {
    val hasTechActivity: Boolean
        get() = techJobsCompletedCount > 0 || techJobsScheduledCount > 0

    val hasOperatorActivity: Boolean
        get() = operatorVolumeLogsCount > 0 || backwashEventsCount > 0 || autoHeadChecksCompleted > 0

    val hasAlertsOrComplianceGap: Boolean
        get() = alertsAndCallsDueCount > 0 || complianceGapFlag
}

data class CalendarEventItem(
    val eventId: String,
    val dateIso: String, // YYYY-MM-DD
    val eventCategory: CalendarEventCategory,
    val assetId: String,
    val assetName: String,
    val siteName: String,
    val systemType: String,
    val actorName: String,
    val actorRole: String,
    val occurredAtIsoUtc: String,
    val serverReceivedAtIsoUtc: String? = null,
    val syncFlag: CalendarSyncFlag = CalendarSyncFlag.VERIFIED,
    val title: String,
    val summaryMetrics: String,
    val thumbnailUrl: String? = null,
    val linkedRecordId: String,
    val billableTotal: Double? = null,
)

data class CalendarOverviewSnapshot(
    val startDateIso: String,
    val endDateIso: String,
    val viewerRole: CalendarViewerRole,
    val scopedAssetId: String?,
    val daySummaries: List<CalendarDaySummary>,
    val eventsByDate: Map<String, List<CalendarEventItem>>,
)

/**
 * API 24-safe UTC date utility (avoids java.time dependency on minSdk 24).
 */
object CalendarDateUtils {
    private val UTC: TimeZone = TimeZone.getTimeZone("UTC")
    private val MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    fun formatEpochToDateIso(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = UTC }
        return sdf.format(Date(epochMs))
    }

    fun extractDateIso(isoTimestamp: String?): String? {
        if (isoTimestamp.isNullOrBlank() || isoTimestamp.length < 10) return null
        val prefix = isoTimestamp.substring(0, 10)
        return if (prefix.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) prefix else null
    }

    fun parseYearMonthDay(dateIso: String): Triple<Int, Int, Int> {
        val parts = dateIso.substring(0, 10).split("-")
        return Triple(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
    }

    fun buildDateIso(year: Int, month1To12: Int, dayOfMonth: Int): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, month1To12, dayOfMonth)

    fun monthTitle(dateIso: String): String {
        val (y, m, _) = parseYearMonthDay(dateIso)
        return "${MONTH_NAMES[(m - 1).coerceIn(0, 11)]} $y"
    }

    fun shiftDays(dateIso: String, deltaDays: Int): String {
        val cal = calendarForDate(dateIso)
        cal.add(Calendar.DAY_OF_MONTH, deltaDays)
        return formatCalendar(cal)
    }

    fun shiftMonths(dateIso: String, deltaMonths: Int): String {
        val cal = calendarForDate(dateIso)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.add(Calendar.MONTH, deltaMonths)
        return formatCalendar(cal)
    }

    fun datesInRange(startDateIso: String, endDateIso: String): List<String> {
        val result = mutableListOf<String>()
        var cur = startDateIso
        var guard = 0
        while (cur <= endDateIso && guard < 120) {
            result.add(cur)
            cur = shiftDays(cur, 1)
            guard++
        }
        return result
    }

    /**
     * Returns 7 consecutive YYYY-MM-DD dates (Sun..Sat) containing [dateIso].
     */
    fun weekDatesContaining(dateIso: String): List<String> {
        val cal = calendarForDate(dateIso)
        val dow = cal.get(Calendar.DAY_OF_WEEK) // Sunday = 1
        cal.add(Calendar.DAY_OF_MONTH, -(dow - Calendar.SUNDAY))
        return List(7) {
            val formatted = formatCalendar(cal)
            cal.add(Calendar.DAY_OF_MONTH, 1)
            formatted
        }
    }

    /**
     * Returns padded calendar cells (null for leading/trailing blanks) for the month of [dateIso].
     */
    fun monthGridCells(dateIso: String): List<String?> {
        val (year, month, _) = parseYearMonthDay(dateIso)
        val cal = calendarForDate(buildDateIso(year, month, 1))
        val firstDayOffset = cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY // 0..6
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val cells = mutableListOf<String?>()
        repeat(firstDayOffset) { cells.add(null) }
        for (day in 1..daysInMonth) {
            cells.add(buildDateIso(year, month, day))
        }
        while (cells.size % 7 != 0) {
            cells.add(null)
        }
        return cells
    }

    fun monthBounds(dateIso: String): Pair<String, String> {
        val (year, month, _) = parseYearMonthDay(dateIso)
        val cal = calendarForDate(buildDateIso(year, month, 1))
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        return buildDateIso(year, month, 1) to buildDateIso(year, month, maxDay)
    }

    private fun calendarForDate(dateIso: String): Calendar {
        val (year, month, day) = parseYearMonthDay(dateIso)
        return Calendar.getInstance(UTC).apply {
            clear()
            set(year, month - 1, day, 0, 0, 0)
        }
    }

    private fun formatCalendar(cal: Calendar): String =
        buildDateIso(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
}
