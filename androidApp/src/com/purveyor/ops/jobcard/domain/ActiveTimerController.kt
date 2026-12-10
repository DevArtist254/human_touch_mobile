package com.purveyor.ops.jobcard.domain

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import com.purveyor.ops.time.JobTimerPhase
import com.purveyor.ops.time.MonotonicJobTimer
import com.purveyor.ops.time.TimeAuthorityClock
import com.purveyor.ops.time.TimerCheckpoint
import com.purveyor.ops.time.TimerSnapshot

data class PersistedJobTimerState(
    val jobCardId: String,
    val phase: JobTimerPhase,
    val accumulatedActiveMs: Long,
    val accumulatedBreakMs: Long,
    val phaseStartedMonotonicMs: Long?,
    val startedAtIsoUtc: String?,
    val pausedAtIsoUtc: String?,
    val resumedAtIsoUtc: String?,
    val adjustmentReason: String? = null,
    val manualActiveAdjustmentMs: Long = 0L,
)

interface TimerPersistenceBridge {
    fun saveTimerState(state: PersistedJobTimerState)
    fun loadTimerState(jobCardId: String): PersistedJobTimerState?
    fun clearTimerState(jobCardId: String)
}

interface OngoingTimerNotifier {
    fun showRunning(jobCardNo: String, phase: JobTimerPhase, activeMs: Long, breakMs: Long)
    fun dismiss()
}

object NoOpTimerNotifier : OngoingTimerNotifier {
    override fun showRunning(jobCardNo: String, phase: JobTimerPhase, activeMs: Long, breakMs: Long) = Unit
    override fun dismiss() = Unit
}

/**
 * Displays an ongoing notification while a Job Card Active/Break timer is running so the
 * technician always sees live job timing when switching apps or locking the screen.
 */
class AndroidOngoingTimerNotifier(
    private val context: Context,
) : OngoingTimerNotifier {
    companion object {
        private const val CHANNEL_ID = "purveyor_active_job_timer"
        private const val NOTIFICATION_ID = 4102
    }

    private val notificationManager =
        context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Job Card Timer",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows live Active/Break elapsed work duration for the active Purveyor Job Card"
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun showRunning(jobCardNo: String, phase: JobTimerPhase, activeMs: Long, breakMs: Long) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val statusLabel = if (phase == JobTimerPhase.ACTIVE) "ACTIVE WORK" else "ON BREAK"
        val body = "Active: ${formatDurationHms(activeMs)} | Break: ${formatDurationHms(breakMs)}"
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Job $jobCardNo • $statusLabel")
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        postNotificationSafely(notification)
    }

    @android.annotation.SuppressLint("MissingPermission", "NotificationPermission")
    private fun postNotificationSafely(notification: android.app.Notification) {
        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS runtime permission not granted; timer continues safely in persistence
        }
    }

    override fun dismiss() {
        notificationManager.cancel(NOTIFICATION_ID)
    }
}

/**
 * Coordinates the monotonic [MonotonicJobTimer], local checkpoint persistence (surviving
 * backgrounding and process death), ongoing notifications, and audited `Adjust / Note Time`.
 */
class ActiveTimerController(
    private val jobCardId: String,
    private val jobCardNo: String,
    private val clock: TimeAuthorityClock,
    private val persistence: TimerPersistenceBridge,
    private val notifier: OngoingTimerNotifier = NoOpTimerNotifier,
) {
    private var startedAtIsoUtc: String? = null
    private var pausedAtIsoUtc: String? = null
    private var resumedAtIsoUtc: String? = null
    private var adjustmentReason: String? = null
    private var manualActiveAdjustmentMs: Long = 0L

    private val timer: MonotonicJobTimer

    init {
        val restored = persistence.loadTimerState(jobCardId)
        if (restored != null) {
            startedAtIsoUtc = restored.startedAtIsoUtc
            pausedAtIsoUtc = restored.pausedAtIsoUtc
            resumedAtIsoUtc = restored.resumedAtIsoUtc
            adjustmentReason = restored.adjustmentReason
            manualActiveAdjustmentMs = restored.manualActiveAdjustmentMs
            timer = MonotonicJobTimer(
                clock = clock,
                initialCheckpoint = TimerCheckpoint(
                    phase = restored.phase,
                    accumulatedActiveMs = restored.accumulatedActiveMs,
                    accumulatedBreakMs = restored.accumulatedBreakMs,
                    phaseStartedMonotonicMs = restored.phaseStartedMonotonicMs,
                ),
            )
        } else {
            timer = MonotonicJobTimer(clock)
        }
    }

    fun startOrResume(): TimerSnapshot {
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        if (startedAtIsoUtc == null) {
            startedAtIsoUtc = nowIso
        } else {
            resumedAtIsoUtc = nowIso
        }
        val snap = timer.startOrResumeActive()
        persistAndNotify(snap)
        return adjustedSnapshot(snap)
    }

    fun pauseForBreak(): TimerSnapshot {
        pausedAtIsoUtc = clock.estimatedServerTimestampIsoUtc()
        val snap = timer.startBreak()
        persistAndNotify(snap)
        return adjustedSnapshot(snap)
    }

    /**
     * Audited manual time adjustment requiring a non-blank reason note.
     */
    fun adjustTimeWithReason(deltaActiveMs: Long, reason: String): TimerSnapshot {
        require(reason.isNotBlank()) { "An audit reason note is required when adjusting job time" }
        manualActiveAdjustmentMs += deltaActiveMs
        adjustmentReason = if (adjustmentReason.isNullOrBlank()) {
            reason.trim()
        } else {
            "$adjustmentReason; ${reason.trim()}"
        }
        val snap = timer.currentSnapshot()
        persistAndNotify(snap)
        return adjustedSnapshot(snap)
    }

    fun currentSnapshot(): TimerSnapshot = adjustedSnapshot(timer.currentSnapshot())

    fun currentAdjustmentReason(): String? = adjustmentReason

    fun submit(): TimerSessionRecord {
        val snap = timer.stop()
        val adjusted = adjustedSnapshot(snap)
        val record = TimerSessionRecord(
            startedAtIsoUtc = startedAtIsoUtc,
            pausedAtIsoUtc = pausedAtIsoUtc,
            resumedAtIsoUtc = resumedAtIsoUtc,
            submittedAtIsoUtc = clock.estimatedServerTimestampIsoUtc(),
            activeMs = adjusted.activeDurationMs,
            breakMs = adjusted.breakDurationMs,
            monotonicElapsedMs = adjusted.currentMonotonicMs,
            adjustmentReason = adjustmentReason,
        )
        persistence.clearTimerState(jobCardId)
        notifier.dismiss()
        return record
    }

    private fun adjustedSnapshot(raw: TimerSnapshot): TimerSnapshot = raw.copy(
        activeDurationMs = (raw.activeDurationMs + manualActiveAdjustmentMs).coerceAtLeast(0L),
    )

    private fun persistAndNotify(rawSnap: TimerSnapshot) {
        val cp = timer.checkpoint()
        persistence.saveTimerState(
            PersistedJobTimerState(
                jobCardId = jobCardId,
                phase = cp.phase,
                accumulatedActiveMs = cp.accumulatedActiveMs,
                accumulatedBreakMs = cp.accumulatedBreakMs,
                phaseStartedMonotonicMs = cp.phaseStartedMonotonicMs,
                startedAtIsoUtc = startedAtIsoUtc,
                pausedAtIsoUtc = pausedAtIsoUtc,
                resumedAtIsoUtc = resumedAtIsoUtc,
                adjustmentReason = adjustmentReason,
                manualActiveAdjustmentMs = manualActiveAdjustmentMs,
            ),
        )
        val adj = adjustedSnapshot(rawSnap)
        if (cp.phase == JobTimerPhase.ACTIVE || cp.phase == JobTimerPhase.BREAK) {
            notifier.showRunning(jobCardNo, cp.phase, adj.activeDurationMs, adj.breakDurationMs)
        } else {
            notifier.dismiss()
        }
    }
}

fun formatDurationHms(durationMs: Long): String {
    val totalSeconds = (durationMs.coerceAtLeast(0L)) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}
