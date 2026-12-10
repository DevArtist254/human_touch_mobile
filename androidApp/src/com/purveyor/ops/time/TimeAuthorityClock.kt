package com.purveyor.ops.time

import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Abstraction over system wall clock and monotonic elapsedRealtime clock for deterministic testing.
 */
interface ClockSource {
    fun wallClockEpochMs(): Long
    fun elapsedRealtimeMs(): Long
}

object AndroidClockSource : ClockSource {
    override fun wallClockEpochMs(): Long = System.currentTimeMillis()
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

data class TimestampEnvelope(
    val deviceTimestampIsoUtc: String,
    val monotonicElapsedMs: Long,
    val estimatedServerTimeIsoUtc: String,
    val serverTimeOffsetMs: Long,
    val localClockSkewWarning: Boolean,
)

/**
 * API-24 safe ISO-8601 UTC formatting and parsing utilities.
 */
object IsoUtcTime {
    private val utcZone: TimeZone = TimeZone.getTimeZone("UTC")

    fun formatEpochMs(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = utcZone
        return fmt.format(Date(epochMs))
    }

    fun parseToEpochMs(isoString: String): Long {
        val trimmed = isoString.trim()
        val normalized = when {
            trimmed.endsWith("+00:00") -> trimmed.removeSuffix("+00:00") + "Z"
            trimmed.endsWith("-00:00") -> trimmed.removeSuffix("-00:00") + "Z"
            else -> trimmed
        }
        // Normalize fractional seconds to exactly 3 digits if present (e.g. microseconds from Python)
        val dotIndex = normalized.indexOf('.')
        val candidate = if (dotIndex != -1 && normalized.endsWith("Z")) {
            val base = normalized.substring(0, dotIndex)
            val frac = normalized.substring(dotIndex + 1, normalized.length - 1)
            val millis = frac.padEnd(3, '0').take(3)
            "$base.${millis}Z"
        } else {
            normalized
        }

        val patterns = if (candidate.contains('.')) {
            listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        } else {
            listOf("yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ssXXX")
        }

        for (pattern in patterns) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                fmt.timeZone = utcZone
                val parsed = fmt.parse(candidate)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // try next pattern
            }
        }
        throw IllegalArgumentException("Unable to parse ISO-8601 UTC timestamp: $isoString")
    }
}

/**
 * Server-synced + monotonic time helper for Purveyor field operations.
 *
 * - Anchors server time against monotonic `elapsedRealtime()` whenever a server timestamp is
 *   received, so subsequent manual phone-clock tampering is immediately detectable.
 * - Attaches `deviceTimestamp` (ISO-8601 UTC) and `monotonicElapsedMs` to every queued event.
 */
class TimeAuthorityClock(
    private val clockSource: ClockSource = AndroidClockSource,
    private val skewWarningThresholdSeconds: Double = 300.0,
) {
    @Volatile
    private var syncedServerEpochMs: Long? = null

    @Volatile
    private var syncedMonotonicAnchorMs: Long? = null

    @Volatile
    var serverTimeOffsetMs: Long = 0L
        private set

    val isSyncedWithServer: Boolean
        get() = syncedServerEpochMs != null

    /**
     * Records a server-authoritative UTC timestamp (from `/time/authority` or `server_issued_at`
     * / `server_received_at` response fields).
     */
    @Synchronized
    fun syncFromServerEpochMs(serverEpochMs: Long) {
        val wallNow = clockSource.wallClockEpochMs()
        val monoNow = clockSource.elapsedRealtimeMs()
        syncedServerEpochMs = serverEpochMs
        syncedMonotonicAnchorMs = monoNow
        serverTimeOffsetMs = serverEpochMs - wallNow
    }

    fun syncFromServerIsoUtc(serverIsoUtc: String) {
        syncFromServerEpochMs(IsoUtcTime.parseToEpochMs(serverIsoUtc))
    }

    /**
     * Returns the best estimate of current authoritative server UTC epoch milliseconds.
     * Uses monotonic delta from the last server sync anchor, so changing the phone's wall clock
     * cannot spoof the estimated server time.
     */
    fun estimatedServerEpochMs(): Long {
        val anchorServer = syncedServerEpochMs
        val anchorMono = syncedMonotonicAnchorMs
        if (anchorServer != null && anchorMono != null) {
            val elapsedSinceSync = clockSource.elapsedRealtimeMs() - anchorMono
            if (elapsedSinceSync >= 0L) {
                return anchorServer + elapsedSinceSync
            }
        }
        return clockSource.wallClockEpochMs() + serverTimeOffsetMs
    }

    fun monotonicElapsedMs(): Long = clockSource.elapsedRealtimeMs()

    fun currentDeviceTimestampIsoUtc(): String =
        IsoUtcTime.formatEpochMs(clockSource.wallClockEpochMs())

    fun estimatedServerTimestampIsoUtc(): String =
        IsoUtcTime.formatEpochMs(estimatedServerEpochMs())

    /**
     * Detects drift between the device wall clock and our monotonic server-time anchor.
     */
    fun detectLocalClockSkewSeconds(): Double {
        if (!isSyncedWithServer) return 0.0
        val diffMs = abs(estimatedServerEpochMs() - clockSource.wallClockEpochMs())
        return diffMs / 1000.0
    }

    fun captureEnvelope(): TimestampEnvelope {
        val skewSec = detectLocalClockSkewSeconds()
        return TimestampEnvelope(
            deviceTimestampIsoUtc = currentDeviceTimestampIsoUtc(),
            monotonicElapsedMs = monotonicElapsedMs(),
            estimatedServerTimeIsoUtc = estimatedServerTimestampIsoUtc(),
            serverTimeOffsetMs = serverTimeOffsetMs,
            localClockSkewWarning = skewSec > skewWarningThresholdSeconds,
        )
    }
}

enum class JobTimerPhase {
    IDLE,
    ACTIVE,
    BREAK,
}

data class TimerCheckpoint(
    val phase: JobTimerPhase,
    val accumulatedActiveMs: Long,
    val accumulatedBreakMs: Long,
    val phaseStartedMonotonicMs: Long?,
)

data class TimerSnapshot(
    val phase: JobTimerPhase,
    val activeDurationMs: Long,
    val breakDurationMs: Long,
    val currentMonotonicMs: Long,
)

/**
 * Live Active/Break field work timer driven strictly by `SystemClock.elapsedRealtime()`.
 *
 * Immune to phone wall-clock changes and restorable across Android process death via [checkpoint].
 */
class MonotonicJobTimer(
    private val clock: TimeAuthorityClock,
    initialCheckpoint: TimerCheckpoint? = null,
) {
    private var phase: JobTimerPhase = initialCheckpoint?.phase ?: JobTimerPhase.IDLE
    private var accumulatedActiveMs: Long = initialCheckpoint?.accumulatedActiveMs ?: 0L
    private var accumulatedBreakMs: Long = initialCheckpoint?.accumulatedBreakMs ?: 0L
    private var phaseStartedMonotonicMs: Long? = initialCheckpoint?.phaseStartedMonotonicMs

    @Synchronized
    fun startOrResumeActive(): TimerSnapshot {
        val nowMono = clock.monotonicElapsedMs()
        flushCurrentPhase(nowMono)
        phase = JobTimerPhase.ACTIVE
        phaseStartedMonotonicMs = nowMono
        return snapshotAt(nowMono)
    }

    @Synchronized
    fun startBreak(): TimerSnapshot {
        val nowMono = clock.monotonicElapsedMs()
        flushCurrentPhase(nowMono)
        phase = JobTimerPhase.BREAK
        phaseStartedMonotonicMs = nowMono
        return snapshotAt(nowMono)
    }

    @Synchronized
    fun stop(): TimerSnapshot {
        val nowMono = clock.monotonicElapsedMs()
        flushCurrentPhase(nowMono)
        phase = JobTimerPhase.IDLE
        phaseStartedMonotonicMs = null
        return snapshotAt(nowMono)
    }

    @Synchronized
    fun currentSnapshot(): TimerSnapshot = snapshotAt(clock.monotonicElapsedMs())

    @Synchronized
    fun checkpoint(): TimerCheckpoint = TimerCheckpoint(
        phase = phase,
        accumulatedActiveMs = accumulatedActiveMs,
        accumulatedBreakMs = accumulatedBreakMs,
        phaseStartedMonotonicMs = phaseStartedMonotonicMs,
    )

    private fun flushCurrentPhase(nowMono: Long) {
        val started = phaseStartedMonotonicMs ?: return
        val delta = (nowMono - started).coerceAtLeast(0L)
        when (phase) {
            JobTimerPhase.ACTIVE -> accumulatedActiveMs += delta
            JobTimerPhase.BREAK -> accumulatedBreakMs += delta
            JobTimerPhase.IDLE -> Unit
        }
    }

    private fun snapshotAt(nowMono: Long): TimerSnapshot {
        val liveDelta = phaseStartedMonotonicMs?.let { (nowMono - it).coerceAtLeast(0L) } ?: 0L
        val active = accumulatedActiveMs + if (phase == JobTimerPhase.ACTIVE) liveDelta else 0L
        val onBreak = accumulatedBreakMs + if (phase == JobTimerPhase.BREAK) liveDelta else 0L
        return TimerSnapshot(
            phase = phase,
            activeDurationMs = active,
            breakDurationMs = onBreak,
            currentMonotonicMs = nowMono,
        )
    }
}
