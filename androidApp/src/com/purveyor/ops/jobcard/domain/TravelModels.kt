package com.purveyor.ops.jobcard.domain

import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.security.GeofenceCalculator
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

enum class GeoSyncStatus(val wireName: String, val displayLabel: String) {
    PENDING_SYNC("PENDING_SYNC", "Pending Site Sync"),
    MATCHED("MATCHED", "Site Geo Sync: Matched"),
    OUT_OF_RANGE("OUT_OF_RANGE", "Outside Site Geofence"),
    MOCK_FLAGGED("MOCK_FLAGGED", "Mock Location Flagged"),
    ADMIN_OVERRIDE("ADMIN_OVERRIDE", "Supervisor Override Approved"),
    ;

    val unlocksWorkStart: Boolean
        get() = this == MATCHED || this == ADMIN_OVERRIDE

    companion object {
        fun fromWireName(value: String?): GeoSyncStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: PENDING_SYNC
    }
}

enum class TransportRangeStatus(val wireName: String, val displayLabel: String) {
    WITHIN_RANGE("WITHIN_RANGE", "Within Approved Range"),
    BELOW_MIN("BELOW_MIN", "Below Approved Min"),
    ABOVE_MAX_FLAGGED("ABOVE_MAX_FLAGGED", "Above Approved Max (Flagged)"),
    ;

    companion object {
        fun fromWireName(value: String?): TransportRangeStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: WITHIN_RANGE
    }
}

enum class ReceiptCategory(val wireName: String, val label: String) {
    FUEL("Fuel", "Fuel"),
    FARE("Fare", "Matatu / Bus / Boda"),
    TOLL("Toll", "Toll"),
    PARKING("Parking", "Parking"),
    OTHER("Other", "Other"),
    ;

    companion object {
        fun fromWireName(value: String?): ReceiptCategory =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: OTHER
    }
}

enum class ReceiptUploadStatus(val wireName: String, val displayLabel: String) {
    QUEUED("Queued", "Queued Offline"),
    UPLOADING("Uploading", "Uploading"),
    SYNCED("Synced", "Synced"),
    FAILED("Failed", "Retry Pending"),
    ;

    companion object {
        fun fromWireName(value: String?): ReceiptUploadStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: QUEUED
    }
}

data class TransportReceiptItem(
    val receiptId: String,
    val idempotencyKey: String,
    val travelId: String,
    val jobCardId: String,
    val amount: Double,
    val currency: String = "KES",
    val categoryLabel: ReceiptCategory = ReceiptCategory.OTHER,
    val note: String = "",
    val localPhotoUri: String? = null,
    val compressedPhotoUri: String? = null,
    val remotePhotoUrl: String? = null,
    val thumbnailUrl: String? = null,
    val capturedAtDeviceIsoUtc: String,
    val serverReceivedAtIsoUtc: String? = null,
    val uploadStatus: ReceiptUploadStatus = ReceiptUploadStatus.QUEUED,
)

data class TravelSession(
    val travelId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val assetId: String? = null,
    val channelId: String,
    val technicianId: String,
    val technicianName: String,
    val departedAtDeviceIsoUtc: String? = null,
    val departedMonotonicMs: Long? = null,
    val departedLat: Double? = null,
    val departedLng: Double? = null,
    val departedServerAtIsoUtc: String? = null,
    val arrivedAtDeviceIsoUtc: String? = null,
    val arrivedMonotonicMs: Long? = null,
    val arrivedLat: Double? = null,
    val arrivedLng: Double? = null,
    val arrivedAccuracyM: Double? = null,
    val arrivedServerAtIsoUtc: String? = null,
    val travelDurationMs: Long = 0L,
    val siteLat: Double? = null,
    val siteLng: Double? = null,
    val geofenceRadiusM: Double = 200.0,
    val distanceToSiteM: Double? = null,
    val isMockLocation: Boolean = false,
    val geoSyncStatus: GeoSyncStatus = GeoSyncStatus.PENDING_SYNC,
    val geoOverrideReason: String? = null,
    val geoOverrideBy: String? = null,
    val workStartUnlocked: Boolean = false,
    val receipts: List<TransportReceiptItem> = emptyList(),
    val totalReceiptsAmount: Double = 0.0,
    val transportMinAmount: Double? = null,
    val transportMaxAmount: Double? = null,
    val transportRangeStatus: TransportRangeStatus = TransportRangeStatus.WITHIN_RANGE,
    val isSynced: Boolean = false,
) {
    val hasDeparted: Boolean
        get() = !departedAtDeviceIsoUtc.isNullOrBlank() || !departedServerAtIsoUtc.isNullOrBlank()

    val hasArrived: Boolean
        get() = !arrivedAtDeviceIsoUtc.isNullOrBlank() || !arrivedServerAtIsoUtc.isNullOrBlank()

    val isTimerRunning: Boolean
        get() = hasDeparted && !hasArrived
}

data class StartWorkGateStatus(
    val departed: Boolean,
    val arrived: Boolean,
    val geoSyncStatus: GeoSyncStatus,
    val distanceToSiteM: Double?,
    val geofenceRadiusM: Double,
    val workStartUnlocked: Boolean,
    val blockingReason: String?,
) {
    val departedBadge: String
        get() = if (departed) "Departed ✓" else "Departure Pending"

    val geoBadge: String
        get() = when (geoSyncStatus) {
            GeoSyncStatus.MATCHED -> "Site Geo Sync: Matched ✓"
            GeoSyncStatus.ADMIN_OVERRIDE -> "Site Geo Sync: Admin Override ✓"
            GeoSyncStatus.MOCK_FLAGGED -> "Mock Location Flagged — Disable Spoofing"
            GeoSyncStatus.OUT_OF_RANGE -> {
                val dist = distanceToSiteM?.toInt()
                if (dist != null) {
                    "${dist}m from site — move closer to sync (≤ ${geofenceRadiusM.toInt()}m)"
                } else {
                    "Outside site geofence (≤ ${geofenceRadiusM.toInt()}m)"
                }
            }
            GeoSyncStatus.PENDING_SYNC -> if (departed) "En route — sync GPS on site arrival" else "Pending departure & site sync"
        }
}

data class ArrivalGeofenceEvaluation(
    val geoSyncStatus: GeoSyncStatus,
    val distanceToSiteM: Double?,
    val workStartUnlocked: Boolean,
    val detailMessage: String,
)

object TravelExpenseEvaluator {

    fun roundMoney(amount: Double): Double = round(max(0.0, amount) * 100.0) / 100.0

    fun sumReceipts(receipts: List<TransportReceiptItem>): Double =
        roundMoney(receipts.sumOf { max(0.0, it.amount) })

    fun evaluateTransportRange(
        totalAmount: Double,
        minAmount: Double?,
        maxAmount: Double?,
    ): TransportRangeStatus {
        val rounded = roundMoney(totalAmount)
        if (maxAmount != null && rounded > maxAmount + 1e-6) {
            return TransportRangeStatus.ABOVE_MAX_FLAGGED
        }
        if (minAmount != null && rounded < minAmount - 1e-6) {
            return TransportRangeStatus.BELOW_MIN
        }
        return TransportRangeStatus.WITHIN_RANGE
    }

    fun evaluateArrivalGeofence(
        fix: GeoFix,
        siteLat: Double?,
        siteLng: Double?,
        geofenceRadiusM: Double = 200.0,
    ): ArrivalGeofenceEvaluation {
        if (fix.isFromMockProvider) {
            val dist = if (siteLat != null && siteLng != null) {
                GeofenceCalculator.haversineMeters(fix.lat, fix.lng, siteLat, siteLng)
            } else {
                null
            }
            return ArrivalGeofenceEvaluation(
                geoSyncStatus = GeoSyncStatus.MOCK_FLAGGED,
                distanceToSiteM = dist,
                workStartUnlocked = false,
                detailMessage = "Mock / spoofed GPS location detected. Disable mock location apps and re-sync.",
            )
        }

        if (siteLat == null || siteLng == null) {
            return ArrivalGeofenceEvaluation(
                geoSyncStatus = GeoSyncStatus.MATCHED,
                distanceToSiteM = 0.0,
                workStartUnlocked = true,
                detailMessage = "Site arrival GPS verified (±${fix.accuracyMeters.toInt()}m).",
            )
        }

        val check = GeofenceCalculator.evaluate(
            fix = fix,
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusMeters = geofenceRadiusM,
        )
        return if (check.withinGeofence) {
            ArrivalGeofenceEvaluation(
                geoSyncStatus = GeoSyncStatus.MATCHED,
                distanceToSiteM = round(check.distanceMeters * 10.0) / 10.0,
                workStartUnlocked = true,
                detailMessage = "Site Geo Sync: Matched (${check.distanceMeters.toInt()}m from site, ±${fix.accuracyMeters.toInt()}m).",
            )
        } else {
            val accuracyNote = if (check.accuracyExceeded) {
                " GPS accuracy (${fix.accuracyMeters.toInt()}m) is too low; move outdoors for a clearer fix."
            } else {
                ""
            }
            ArrivalGeofenceEvaluation(
                geoSyncStatus = GeoSyncStatus.OUT_OF_RANGE,
                distanceToSiteM = round(check.distanceMeters * 10.0) / 10.0,
                workStartUnlocked = false,
                detailMessage = "${check.distanceMeters.toInt()}m from site — move closer to sync (≤ ${geofenceRadiusM.toInt()}m).$accuracyNote",
            )
        }
    }

    fun evaluateStartWorkGate(
        session: TravelSession?,
        siteGeofenceRadiusM: Double = 200.0,
    ): StartWorkGateStatus {
        val radius = session?.geofenceRadiusM ?: siteGeofenceRadiusM
        if (session == null || !session.hasDeparted) {
            return StartWorkGateStatus(
                departed = false,
                arrived = false,
                geoSyncStatus = GeoSyncStatus.PENDING_SYNC,
                distanceToSiteM = session?.distanceToSiteM,
                geofenceRadiusM = radius,
                workStartUnlocked = false,
                blockingReason = "Tap 'Depart for Site' before traveling and starting on-site work.",
            )
        }
        if (session.geoSyncStatus == GeoSyncStatus.ADMIN_OVERRIDE) {
            return StartWorkGateStatus(
                departed = true,
                arrived = true,
                geoSyncStatus = GeoSyncStatus.ADMIN_OVERRIDE,
                distanceToSiteM = session.distanceToSiteM,
                geofenceRadiusM = radius,
                workStartUnlocked = true,
                blockingReason = null,
            )
        }
        if (!session.hasArrived) {
            return StartWorkGateStatus(
                departed = true,
                arrived = false,
                geoSyncStatus = session.geoSyncStatus,
                distanceToSiteM = session.distanceToSiteM,
                geofenceRadiusM = radius,
                workStartUnlocked = false,
                blockingReason = when (session.geoSyncStatus) {
                    GeoSyncStatus.MOCK_FLAGGED ->
                        "Mock location detected — disable mock location and re-sync at site."
                    GeoSyncStatus.OUT_OF_RANGE -> {
                        val d = session.distanceToSiteM?.toInt()
                        if (d != null) {
                            "${d}m from site — move closer to sync (within ${radius.toInt()}m) or request supervisor override."
                        } else {
                            "Outside site geofence (within ${radius.toInt()}m) — move closer to sync."
                        }
                    }
                    else -> "Mark Arrived and sync site geolocation before starting on-site work."
                },
            )
        }
        val unlocked = session.workStartUnlocked && session.geoSyncStatus.unlocksWorkStart
        val reason = if (unlocked) {
            null
        } else {
            when (session.geoSyncStatus) {
                GeoSyncStatus.MOCK_FLAGGED ->
                    "Mock location detected — disable mock location and re-sync at site."
                GeoSyncStatus.OUT_OF_RANGE -> {
                    val d = session.distanceToSiteM?.toInt()
                    if (d != null) "${d}m from site — move closer to sync (within ${radius.toInt()}m)."
                    else "Outside site geofence — move closer to sync."
                }
                else -> "Site geolocation sync is pending — tap 'Mark Arrived / Sync Site Location'."
            }
        }
        return StartWorkGateStatus(
            departed = true,
            arrived = true,
            geoSyncStatus = session.geoSyncStatus,
            distanceToSiteM = session.distanceToSiteM,
            geofenceRadiusM = radius,
            workStartUnlocked = unlocked,
            blockingReason = reason,
        )
    }

    fun computeLiveTravelDurationMs(
        session: TravelSession?,
        currentMonotonicMs: Long,
    ): Long {
        if (session == null) return 0L
        if (session.hasArrived) return max(0L, session.travelDurationMs)
        val depMono = session.departedMonotonicMs ?: return max(0L, session.travelDurationMs)
        return if (currentMonotonicMs >= depMono) {
            currentMonotonicMs - depMono
        } else {
            max(0L, session.travelDurationMs)
        }
    }

    fun formatDurationHms(durationMs: Long): String {
        val totalSeconds = max(0L, durationMs) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }
}

object TravelJsonMapper {
    fun receiptToJson(item: TransportReceiptItem): JSONObject = JSONObject().apply {
        put("receipt_id", item.receiptId)
        put("idempotency_key", item.idempotencyKey)
        put("travel_id", item.travelId)
        put("job_card_id", item.jobCardId)
        put("amount", item.amount)
        put("currency", item.currency)
        put("category_label", item.categoryLabel.wireName)
        put("note", item.note)
        put("local_photo_uri", item.localPhotoUri ?: JSONObject.NULL)
        put("compressed_photo_uri", item.compressedPhotoUri ?: JSONObject.NULL)
        put("remote_photo_url", item.remotePhotoUrl ?: JSONObject.NULL)
        put("thumbnail_url", item.thumbnailUrl ?: JSONObject.NULL)
        put("captured_at_device", item.capturedAtDeviceIsoUtc)
        put("server_received_at", item.serverReceivedAtIsoUtc ?: JSONObject.NULL)
        put("upload_status", item.uploadStatus.wireName)
    }

    fun receiptFromJson(obj: JSONObject): TransportReceiptItem = TransportReceiptItem(
        receiptId = obj.optString("receipt_id", ""),
        idempotencyKey = obj.optString("idempotency_key", ""),
        travelId = obj.optString("travel_id", ""),
        jobCardId = obj.optString("job_card_id", ""),
        amount = obj.optDouble("amount", 0.0),
        currency = obj.optString("currency", "KES"),
        categoryLabel = ReceiptCategory.fromWireName(obj.optString("category_label")),
        note = obj.optString("note", ""),
        localPhotoUri = obj.optNullableString("local_photo_uri"),
        compressedPhotoUri = obj.optNullableString("compressed_photo_uri"),
        remotePhotoUrl = obj.optNullableString("remote_photo_url"),
        thumbnailUrl = obj.optNullableString("thumbnail_url"),
        capturedAtDeviceIsoUtc = obj.optString("captured_at_device", ""),
        serverReceivedAtIsoUtc = obj.optNullableString("server_received_at"),
        uploadStatus = ReceiptUploadStatus.fromWireName(obj.optString("upload_status")),
    )

    fun sessionToJson(session: TravelSession): JSONObject = JSONObject().apply {
        put("travel_id", session.travelId)
        put("idempotency_key", session.idempotencyKey)
        put("job_card_id", session.jobCardId)
        put("asset_id", session.assetId ?: JSONObject.NULL)
        put("channel_id", session.channelId)
        put("technician_id", session.technicianId)
        put("technician_name", session.technicianName)
        put("departed_at_device", session.departedAtDeviceIsoUtc ?: JSONObject.NULL)
        put("departed_monotonic_ms", session.departedMonotonicMs ?: JSONObject.NULL)
        put("departed_lat", session.departedLat ?: JSONObject.NULL)
        put("departed_lng", session.departedLng ?: JSONObject.NULL)
        put("departed_server_at", session.departedServerAtIsoUtc ?: JSONObject.NULL)
        put("arrived_at_device", session.arrivedAtDeviceIsoUtc ?: JSONObject.NULL)
        put("arrived_monotonic_ms", session.arrivedMonotonicMs ?: JSONObject.NULL)
        put("arrived_lat", session.arrivedLat ?: JSONObject.NULL)
        put("arrived_lng", session.arrivedLng ?: JSONObject.NULL)
        put("arrived_accuracy_m", session.arrivedAccuracyM ?: JSONObject.NULL)
        put("arrived_server_at", session.arrivedServerAtIsoUtc ?: JSONObject.NULL)
        put("travel_duration_ms", session.travelDurationMs)
        put("site_lat", session.siteLat ?: JSONObject.NULL)
        put("site_lng", session.siteLng ?: JSONObject.NULL)
        put("geofence_radius_m", session.geofenceRadiusM)
        put("distance_to_site_m", session.distanceToSiteM ?: JSONObject.NULL)
        put("is_mock_location", session.isMockLocation)
        put("geo_sync_status", session.geoSyncStatus.wireName)
        put("geo_override_reason", session.geoOverrideReason ?: JSONObject.NULL)
        put("geo_override_by", session.geoOverrideBy ?: JSONObject.NULL)
        put("work_start_unlocked", session.workStartUnlocked)
        put("total_receipts_amount", session.totalReceiptsAmount)
        put("transport_min_amount", session.transportMinAmount ?: JSONObject.NULL)
        put("transport_max_amount", session.transportMaxAmount ?: JSONObject.NULL)
        put("transport_range_status", session.transportRangeStatus.wireName)
        put("is_synced", session.isSynced)
        put(
            "receipts",
            JSONArray().apply {
                session.receipts.forEach { put(receiptToJson(it)) }
            },
        )
    }

    fun sessionFromJson(obj: JSONObject): TravelSession {
        val receiptsArr = obj.optJSONArray("receipts") ?: JSONArray()
        val receipts = buildList {
            for (i in 0 until receiptsArr.length()) {
                receiptsArr.optJSONObject(i)?.let { add(receiptFromJson(it)) }
            }
        }
        return TravelSession(
            travelId = obj.optString("travel_id", ""),
            idempotencyKey = obj.optString("idempotency_key", ""),
            jobCardId = obj.optString("job_card_id", ""),
            assetId = obj.optNullableString("asset_id"),
            channelId = obj.optString("channel_id", ""),
            technicianId = obj.optString("technician_id", ""),
            technicianName = obj.optString("technician_name", ""),
            departedAtDeviceIsoUtc = obj.optNullableString("departed_at_device"),
            departedMonotonicMs = obj.optNullableLong("departed_monotonic_ms"),
            departedLat = obj.optNullableDouble("departed_lat"),
            departedLng = obj.optNullableDouble("departed_lng"),
            departedServerAtIsoUtc = obj.optNullableString("departed_server_at"),
            arrivedAtDeviceIsoUtc = obj.optNullableString("arrived_at_device"),
            arrivedMonotonicMs = obj.optNullableLong("arrived_monotonic_ms"),
            arrivedLat = obj.optNullableDouble("arrived_lat"),
            arrivedLng = obj.optNullableDouble("arrived_lng"),
            arrivedAccuracyM = obj.optNullableDouble("arrived_accuracy_m"),
            arrivedServerAtIsoUtc = obj.optNullableString("arrived_server_at"),
            travelDurationMs = obj.optLong("travel_duration_ms", 0L),
            siteLat = obj.optNullableDouble("site_lat"),
            siteLng = obj.optNullableDouble("site_lng"),
            geofenceRadiusM = obj.optDouble("geofence_radius_m", 200.0).takeIf { !it.isNaN() && it > 0 } ?: 200.0,
            distanceToSiteM = obj.optNullableDouble("distance_to_site_m"),
            isMockLocation = obj.optBoolean("is_mock_location", false),
            geoSyncStatus = GeoSyncStatus.fromWireName(obj.optString("geo_sync_status")),
            geoOverrideReason = obj.optNullableString("geo_override_reason"),
            geoOverrideBy = obj.optNullableString("geo_override_by"),
            workStartUnlocked = obj.optBoolean("work_start_unlocked", false),
            receipts = receipts,
            totalReceiptsAmount = obj.optDouble("total_receipts_amount", TravelExpenseEvaluator.sumReceipts(receipts)),
            transportMinAmount = obj.optNullableDouble("transport_min_amount"),
            transportMaxAmount = obj.optNullableDouble("transport_max_amount"),
            transportRangeStatus = TransportRangeStatus.fromWireName(obj.optString("transport_range_status")),
            isSynced = obj.optBoolean("is_synced", true),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() }
    }

    private fun JSONObject.optNullableDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return runCatching { getLong(key) }.getOrNull()
    }
}
