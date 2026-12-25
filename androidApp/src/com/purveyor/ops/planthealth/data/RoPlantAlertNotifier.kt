package com.purveyor.ops.planthealth.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.purveyor.ops.planthealth.domain.ConsumableHealthStatus
import com.purveyor.ops.planthealth.domain.PlantHealthDashboardSnapshot
import com.purveyor.ops.planthealth.domain.PlantHealthSubTab
import com.purveyor.ops.planthealth.domain.PmTaskStatus
import java.util.concurrent.ConcurrentHashMap

enum class RoAlertSeverity {
    CRITICAL,
    WARNING,
}

data class RoActiveAlert(
    val id: String,
    val severity: RoAlertSeverity,
    val title: String,
    val detail: String,
    val targetSubTab: PlantHealthSubTab,
)

/**
 * Pure Kotlin evaluator extracting actionable operator & technician alerts from an
 * RO Plant Health snapshot (safety/validation warnings, urgent consumables, overdue & review PMs).
 */
object RoPlantAlertEvaluator {

    fun evaluate(snapshot: PlantHealthDashboardSnapshot): List<RoActiveAlert> {
        val alerts = mutableListOf<RoActiveAlert>()

        // 1. Critical shift / validation warnings (chlorine, hardness, sensor fault, water leak)
        snapshot.validationWarnings.forEachIndexed { index, warning ->
            val lc = warning.lowercase()
            val severity = if (
                "chlorine" in lc || "sensor fault" in lc || "leak" in lc || "hardness" in lc
            ) {
                RoAlertSeverity.CRITICAL
            } else {
                RoAlertSeverity.WARNING
            }
            val title = when {
                "chlorine" in lc -> "Chlorine breakthrough before RO"
                "hardness" in lc -> "Softener hardness above limit"
                "sensor fault" in lc -> "Pressure gauge sensor fault"
                "leak" in lc -> "Water leak flagged (PM-04)"
                else -> "RO shift reading alert"
            }
            alerts += RoActiveAlert(
                id = "warn-${snapshot.assetId}-$index",
                severity = severity,
                title = title,
                detail = warning,
                targetSubTab = PlantHealthSubTab.SHIFT_LOG,
            )
        }

        // 2. Urgent consumables & reorder thresholds
        snapshot.consumables
            .filter { it.status == ConsumableHealthStatus.REPLACE_SOON || it.status == ConsumableHealthStatus.REORDER }
            .forEach { card ->
                val severity = if (card.status == ConsumableHealthStatus.REPLACE_SOON || card.healthPercent <= 15) {
                    RoAlertSeverity.CRITICAL
                } else {
                    RoAlertSeverity.WARNING
                }
                alerts += RoActiveAlert(
                    id = "cons-${snapshot.assetId}-${card.category.name}",
                    severity = severity,
                    title = "${card.title}: ${card.status.label}",
                    detail = "${card.currentReadingLabel} · ${card.remainingLabel}",
                    targetSubTab = PlantHealthSubTab.HEALTH,
                )
            }

        // 3. Overdue calendar PM tasks (weekly / monthly)
        val overdueTasks = snapshot.pmTasks.filter { it.status == PmTaskStatus.OVERDUE }
        if (overdueTasks.isNotEmpty()) {
            val codes = overdueTasks.joinToString(", ") { it.code }
            alerts += RoActiveAlert(
                id = "pm-overdue-${snapshot.assetId}-$codes",
                severity = RoAlertSeverity.CRITICAL,
                title = "${overdueTasks.size} overdue PM task(s)",
                detail = overdueTasks.take(3).joinToString(" · ") { "${it.code} ${it.activity}" },
                targetSubTab = PlantHealthSubTab.PM_TASKS,
            )
        }

        // 4. Condition-based PM tasks awaiting review (PM-10, PM-16, PM-17)
        val reviewTasks = snapshot.pmTasks.filter { it.status == PmTaskStatus.REVIEW_REQUIRED }
        if (reviewTasks.isNotEmpty()) {
            val codes = reviewTasks.joinToString(", ") { it.code }
            alerts += RoActiveAlert(
                id = "pm-review-${snapshot.assetId}-$codes",
                severity = RoAlertSeverity.WARNING,
                title = "${reviewTasks.size} condition review(s) required",
                detail = reviewTasks.take(3).joinToString(" · ") { "${it.code} ${it.activity}" },
                targetSubTab = PlantHealthSubTab.PM_TASKS,
            )
        }

        return alerts
    }
}

/**
 * Posts local Android notifications for critical RO Plant Health alerts (works 100% offline),
 * safely checking `POST_NOTIFICATIONS` on Android 13+ and deduplicating repeated signatures.
 */
object RoPlantAlertNotifier {

    private const val CHANNEL_ID = "purveyor_ro_plant_alerts"
    private const val CHANNEL_NAME = "RO Plant Health & Operator Alerts"
    private val lastNotifiedSignatureByAsset = ConcurrentHashMap<String, String>()

    fun notifyIfCritical(context: Context, snapshot: PlantHealthDashboardSnapshot) {
        if (snapshot.isSimulatedBaseline) return

        val alerts = RoPlantAlertEvaluator.evaluate(snapshot)
        val critical = alerts.filter { it.severity == RoAlertSeverity.CRITICAL }
        if (critical.isEmpty()) return

        val signature = "${snapshot.reviewDateIso}::" + critical.joinToString("|") { "${it.title}:${it.detail}" }
        val previous = lastNotifiedSignatureByAsset[snapshot.assetId]
        if (previous == signature) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Critical RO plant alarms, chemical reorders, and overdue preventive maintenance."
            }
            manager.createNotificationChannel(channel)
        }

        val headline = if (critical.size == 1) {
            "${snapshot.assetId}: ${critical.first().title}"
        } else {
            "${snapshot.assetId}: ${critical.size} critical RO plant alerts"
        }
        val body = critical.take(3).joinToString("\n") { "• ${it.title} — ${it.detail}" }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(headline)
            .setContentText(critical.first().detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val notificationId = 4100 + (snapshot.assetId.hashCode() and 0x0FFF)
        manager.notify(notificationId, notification)
        lastNotifiedSignatureByAsset[snapshot.assetId] = signature
    }
}
