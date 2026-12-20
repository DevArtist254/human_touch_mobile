package com.purveyor.ops.jobcard.domain

import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.security.GeofenceCalculator
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.round

enum class PartOrderOriginType(val wireName: String, val displayLabel: String) {
    PRE_DEPARTURE_BASELINE("PRE_DEPARTURE_BASELINE", "Pre-Departure Baseline"),
    ADDITIONAL_REQUESTED("ADDITIONAL_REQUESTED", "Additional Request"),
    ;

    companion object {
        fun fromWireName(raw: String?): PartOrderOriginType =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: PRE_DEPARTURE_BASELINE
    }
}

enum class PartOrderLockState(val wireName: String, val displayLabel: String) {
    DRAFT("DRAFT", "Editable Draft"),
    LOCKED_READ_ONLY("LOCKED_READ_ONLY", "Locked Read-Only"),
    ;

    val isLocked: Boolean get() = this == LOCKED_READ_ONLY

    companion object {
        fun fromWireName(raw: String?): PartOrderLockState =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: DRAFT
    }
}

enum class PartApprovalStatus(val wireName: String, val displayLabel: String) {
    NOT_REQUIRED("NOT_REQUIRED", "Baseline"),
    PENDING_APPROVAL("PENDING_APPROVAL", "Pending Approval"),
    APPROVED("APPROVED", "Approved"),
    REJECTED("REJECTED", "Rejected"),
    ;

    companion object {
        fun fromWireName(raw: String?): PartApprovalStatus =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: NOT_REQUIRED
    }
}

enum class DeliveryTimerStatus(val wireName: String, val displayLabel: String) {
    PENDING_APPROVAL("PENDING_APPROVAL", "Pending Approval"),
    RUNNING_TO_SITE("RUNNING_TO_SITE", "In Transit to Site"),
    ARRIVED_AT_SITE("ARRIVED_AT_SITE", "Arrived at Site"),
    CANCELLED("CANCELLED", "Cancelled"),
    ;

    companion object {
        fun fromWireName(raw: String?): DeliveryTimerStatus =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: PENDING_APPROVAL
    }
}

enum class DeliveryPricingMode(val wireName: String, val displayLabel: String) {
    PER_HOUR("PER_HOUR", "Per Hour"),
    FLAT_PLUS_PER_HOUR("FLAT_PLUS_PER_HOUR", "Flat + Per Hour"),
    FIXED_FEE("FIXED_FEE", "Fixed Fee"),
    ;

    companion object {
        fun fromWireName(raw: String?): DeliveryPricingMode =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: PER_HOUR
    }
}

data class JobPartOrderItem(
    val partOrderLineId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val assetId: String? = null,
    val originType: PartOrderOriginType = PartOrderOriginType.PRE_DEPARTURE_BASELINE,
    val lockState: PartOrderLockState = PartOrderLockState.DRAFT,
    val approvalStatus: PartApprovalStatus = PartApprovalStatus.NOT_REQUIRED,
    val erpnextItemCode: String,
    val itemName: String,
    val qty: Double,
    val orderedQty: Double = qty,
    val uom: String = "Nos",
    val erpUnitPrice: Double = 0.0,
    val dashboardUnitPrice: Double = erpUnitPrice,
    val isBillable: Boolean = true,
    val coverageType: CoverageReason = CoverageReason.BILLABLE,
    val lineSubtotal: Double = 0.0,
    val photoAttachmentId: String? = null,
    val createdAtDeviceIsoUtc: String = "",
    val approvedById: String? = null,
    val approvedAtServerIsoUtc: String? = null,
    val rejectionReason: String? = null,
    val isSynced: Boolean = false,
) {
    val shortfallQty: Double
        get() = round((orderedQty - qty).coerceAtLeast(0.0) * 1000.0) / 1000.0

    val hasShortfall: Boolean
        get() = shortfallQty > 0.0001

    val isReadOnlyLocked: Boolean
        get() = lockState == PartOrderLockState.LOCKED_READ_ONLY ||
            approvalStatus == PartApprovalStatus.APPROVED

    val isApprovedBillableAdditional: Boolean
        get() = originType == PartOrderOriginType.ADDITIONAL_REQUESTED &&
            approvalStatus == PartApprovalStatus.APPROVED &&
            isBillable &&
            coverageType == CoverageReason.BILLABLE

    val isApprovedCoveredAdditional: Boolean
        get() = originType == PartOrderOriginType.ADDITIONAL_REQUESTED &&
            approvalStatus == PartApprovalStatus.APPROVED &&
            (!isBillable || coverageType != CoverageReason.BILLABLE)
}

data class AdditionalPartDeliveryTimer(
    val deliveryTimerId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val partOrderLineId: String,
    val assetId: String? = null,
    val channelId: String = "",
    val timerStatus: DeliveryTimerStatus = DeliveryTimerStatus.RUNNING_TO_SITE,
    val startedAtDeviceIsoUtc: String = "",
    val startedMonotonicMs: Long = 0L,
    val startedAtServerIsoUtc: String? = null,
    val arrivedAtDeviceIsoUtc: String? = null,
    val arrivedMonotonicMs: Long? = null,
    val arrivedAtServerIsoUtc: String? = null,
    val elapsedDeliveryMs: Long = 0L,
    val siteLat: Double? = null,
    val siteLng: Double? = null,
    val geofenceRadiusM: Double = 200.0,
    val arrivalLat: Double? = null,
    val arrivalLng: Double? = null,
    val arrivalAccuracyM: Double? = null,
    val distanceToSiteM: Double? = null,
    val isMockLocation: Boolean = false,
    val siteGeoMatched: Boolean = false,
    val geoOverrideReason: String? = null,
    val geoOverrideBy: String? = null,
    val receivedByName: String? = null,
    val receivedByRoleOrId: String? = null,
    val deliveryPricingMode: DeliveryPricingMode = DeliveryPricingMode.PER_HOUR,
    val deliveryRate: Double = 1500.0,
    val deliveryBaseFee: Double = 0.0,
    val deliveryBillableAmount: Double = 0.0,
    val isSynced: Boolean = false,
)

data class DeliveryStopGateEvaluation(
    val canStop: Boolean,
    val siteGeoMatched: Boolean,
    val distanceToSiteM: Double?,
    val isMockLocation: Boolean,
    val adminOverrideApplied: Boolean,
    val blockingReason: String? = null,
)

data class PartOrderSummarySnapshot(
    val preDepartureLocked: Boolean = false,
    val items: List<JobPartOrderItem> = emptyList(),
    val deliveryTimers: List<AdditionalPartDeliveryTimer> = emptyList(),
)

object PartOrderEvaluator {

    private const val MS_PER_HOUR = 3_600_000.0

    fun roundMoney(value: Double): Double = round(value * 100.0) / 100.0

    fun computeLineSubtotal(
        qty: Double,
        erpUnitPrice: Double,
        dashboardUnitPrice: Double,
        isBillable: Boolean,
        coverageType: CoverageReason,
        itemCode: String = "",
    ): Double {
        val validation = BillingCalculator.validateConsumablePrice(
            erpUnitPrice = erpUnitPrice,
            dashboardUnitPrice = dashboardUnitPrice,
            itemCode = itemCode,
        )
        require(validation.isValid) {
            validation.errorMessage ?: "Dashboard unit price cannot be lower than ERPNext price"
        }
        val effectiveBillable = isBillable && coverageType == CoverageReason.BILLABLE
        return if (effectiveBillable) {
            roundMoney(qty.coerceAtLeast(0.0) * validation.dashboardUnitPrice)
        } else {
            0.0
        }
    }

    fun computeDeliveryBillableAmount(
        elapsedMs: Long,
        pricingMode: DeliveryPricingMode,
        deliveryRate: Double,
        deliveryBaseFee: Double = 0.0,
    ): Double {
        val safeMs = max(0L, elapsedMs)
        val hours = safeMs / MS_PER_HOUR
        val rate = max(0.0, deliveryRate)
        val base = max(0.0, deliveryBaseFee)
        return when (pricingMode) {
            DeliveryPricingMode.FIXED_FEE -> roundMoney(if (rate > 0.0) rate else base)
            DeliveryPricingMode.FLAT_PLUS_PER_HOUR -> roundMoney(base + hours * rate)
            DeliveryPricingMode.PER_HOUR -> roundMoney(hours * rate)
        }
    }

    fun computeLiveDeliveryElapsedMs(
        timer: AdditionalPartDeliveryTimer,
        currentMonotonicMs: Long,
    ): Long {
        if (timer.timerStatus == DeliveryTimerStatus.ARRIVED_AT_SITE) {
            return max(0L, timer.elapsedDeliveryMs)
        }
        if (timer.timerStatus != DeliveryTimerStatus.RUNNING_TO_SITE) {
            return 0L
        }
        if (currentMonotonicMs >= timer.startedMonotonicMs && timer.startedMonotonicMs > 0L) {
            return max(0L, currentMonotonicMs - timer.startedMonotonicMs)
        }
        return max(0L, timer.elapsedDeliveryMs)
    }

    fun evaluateDeliveryArrivalGate(
        fix: GeoFix,
        siteLat: Double?,
        siteLng: Double?,
        geofenceRadiusM: Double = 200.0,
        adminGeoOverride: Boolean = false,
        geoOverrideReason: String? = null,
    ): DeliveryStopGateEvaluation {
        val validOverride = adminGeoOverride && !geoOverrideReason.isNullOrBlank() && geoOverrideReason.trim().length >= 5
        if (fix.isFromMockProvider) {
            val dist = if (siteLat != null && siteLng != null) {
                round(GeofenceCalculator.haversineMeters(fix.lat, fix.lng, siteLat, siteLng) * 10.0) / 10.0
            } else {
                null
            }
            return if (validOverride) {
                DeliveryStopGateEvaluation(
                    canStop = true,
                    siteGeoMatched = true,
                    distanceToSiteM = dist,
                    isMockLocation = true,
                    adminOverrideApplied = true,
                )
            } else {
                DeliveryStopGateEvaluation(
                    canStop = false,
                    siteGeoMatched = false,
                    distanceToSiteM = dist,
                    isMockLocation = true,
                    adminOverrideApplied = false,
                    blockingReason = "Cannot stop Part Delivery Timer: mock/spoofed GPS location detected.",
                )
            }
        }

        if (siteLat == null || siteLng == null) {
            return DeliveryStopGateEvaluation(
                canStop = true,
                siteGeoMatched = true,
                distanceToSiteM = 0.0,
                isMockLocation = false,
                adminOverrideApplied = false,
            )
        }

        val check = GeofenceCalculator.evaluate(
            fix = fix,
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusMeters = geofenceRadiusM,
        )
        val dist = round(check.distanceMeters * 10.0) / 10.0
        if (check.withinGeofence) {
            return DeliveryStopGateEvaluation(
                canStop = true,
                siteGeoMatched = true,
                distanceToSiteM = dist,
                isMockLocation = false,
                adminOverrideApplied = false,
            )
        }
        if (validOverride) {
            return DeliveryStopGateEvaluation(
                canStop = true,
                siteGeoMatched = true,
                distanceToSiteM = dist,
                isMockLocation = false,
                adminOverrideApplied = true,
            )
        }
        val reason = if (check.accuracyExceeded) {
            "Cannot stop Part Delivery Timer: GPS accuracy (${fix.accuracyMeters.toInt()}m) exceeds maximum allowed."
        } else {
            "Cannot stop Part Delivery Timer: ${dist.toInt()}m from site (must be within ${geofenceRadiusM.toInt()}m geofence)."
        }
        return DeliveryStopGateEvaluation(
            canStop = false,
            siteGeoMatched = false,
            distanceToSiteM = dist,
            isMockLocation = false,
            adminOverrideApplied = false,
            blockingReason = reason,
        )
    }

    fun formatDurationHms(durationMs: Long): String = TravelExpenseEvaluator.formatDurationHms(durationMs)
}

object PartOrderJsonMapper {

    fun itemToJson(item: JobPartOrderItem): JSONObject = JSONObject()
        .put("part_order_line_id", item.partOrderLineId)
        .put("idempotency_key", item.idempotencyKey)
        .put("job_card_id", item.jobCardId)
        .put("asset_id", item.assetId ?: JSONObject.NULL)
        .put("origin_type", item.originType.wireName)
        .put("lock_state", item.lockState.wireName)
        .put("approval_status", item.approvalStatus.wireName)
        .put("erpnext_item_code", item.erpnextItemCode)
        .put("item_name", item.itemName)
        .put("ordered_qty", item.orderedQty)
        .put("qty", item.qty)
        .put("uom", item.uom)
        .put("erp_unit_price", item.erpUnitPrice)
        .put("dashboard_unit_price", item.dashboardUnitPrice)
        .put("is_billable", item.isBillable)
        .put("coverage_type", item.coverageType.wireName)
        .put("line_subtotal", item.lineSubtotal)
        .put("photo_attachment_id", item.photoAttachmentId ?: JSONObject.NULL)
        .put("created_at_device", item.createdAtDeviceIsoUtc)
        .put("approved_by_id", item.approvedById ?: JSONObject.NULL)
        .put("approved_at_server", item.approvedAtServerIsoUtc ?: JSONObject.NULL)
        .put("rejection_reason", item.rejectionReason ?: JSONObject.NULL)
        .put("is_synced", item.isSynced)

    fun itemFromJson(obj: JSONObject, isSyncedDefault: Boolean = true): JobPartOrderItem {
        val erp = obj.optDouble("erp_unit_price", 0.0).takeIf { !it.isNaN() } ?: 0.0
        val dash = obj.optDouble("dashboard_unit_price", erp).takeIf { !it.isNaN() } ?: erp
        val qty = obj.optDouble("qty", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0
        val orderedQty = if (obj.has("ordered_qty") && !obj.isNull("ordered_qty")) {
            obj.optDouble("ordered_qty", qty).takeIf { !it.isNaN() && it >= 0.0 } ?: qty
        } else {
            qty
        }
        val cov = CoverageReason.fromWireName(obj.optString("coverage_type", "Billable"))
        val billable = obj.optBoolean("is_billable", true) && cov == CoverageReason.BILLABLE
        val subtotal = obj.optDouble("line_subtotal", if (billable) qty * dash else 0.0)
            .takeIf { !it.isNaN() } ?: 0.0
        return JobPartOrderItem(
            partOrderLineId = obj.optString("part_order_line_id"),
            idempotencyKey = obj.optString("idempotency_key"),
            jobCardId = obj.optString("job_card_id"),
            assetId = obj.optString("asset_id").takeIf { it.isNotBlank() && it != "null" },
            originType = PartOrderOriginType.fromWireName(obj.optString("origin_type")),
            lockState = PartOrderLockState.fromWireName(obj.optString("lock_state")),
            approvalStatus = PartApprovalStatus.fromWireName(obj.optString("approval_status")),
            erpnextItemCode = obj.optString("erpnext_item_code"),
            itemName = obj.optString("item_name"),
            qty = qty,
            orderedQty = orderedQty,
            uom = obj.optString("uom", "Nos").ifBlank { "Nos" },
            erpUnitPrice = erp,
            dashboardUnitPrice = dash,
            isBillable = billable,
            coverageType = cov,
            lineSubtotal = PartOrderEvaluator.roundMoney(subtotal),
            photoAttachmentId = obj.optString("photo_attachment_id").takeIf { it.isNotBlank() && it != "null" },
            createdAtDeviceIsoUtc = obj.optString("created_at_device", ""),
            approvedById = obj.optString("approved_by_id").takeIf { it.isNotBlank() && it != "null" },
            approvedAtServerIsoUtc = obj.optString("approved_at_server").takeIf { it.isNotBlank() && it != "null" },
            rejectionReason = obj.optString("rejection_reason").takeIf { it.isNotBlank() && it != "null" },
            isSynced = obj.optBoolean("is_synced", isSyncedDefault),
        )
    }

    fun timerToJson(timer: AdditionalPartDeliveryTimer): JSONObject = JSONObject()
        .put("delivery_timer_id", timer.deliveryTimerId)
        .put("idempotency_key", timer.idempotencyKey)
        .put("job_card_id", timer.jobCardId)
        .put("part_order_line_id", timer.partOrderLineId)
        .put("asset_id", timer.assetId ?: JSONObject.NULL)
        .put("channel_id", timer.channelId)
        .put("timer_status", timer.timerStatus.wireName)
        .put("started_at_device", timer.startedAtDeviceIsoUtc)
        .put("started_monotonic_ms", timer.startedMonotonicMs)
        .put("started_at_server", timer.startedAtServerIsoUtc ?: JSONObject.NULL)
        .put("arrived_at_device", timer.arrivedAtDeviceIsoUtc ?: JSONObject.NULL)
        .put("arrived_monotonic_ms", timer.arrivedMonotonicMs ?: JSONObject.NULL)
        .put("arrived_at_server", timer.arrivedAtServerIsoUtc ?: JSONObject.NULL)
        .put("elapsed_delivery_ms", timer.elapsedDeliveryMs)
        .put("site_lat", timer.siteLat ?: JSONObject.NULL)
        .put("site_lng", timer.siteLng ?: JSONObject.NULL)
        .put("geofence_radius_m", timer.geofenceRadiusM)
        .put("arrival_lat", timer.arrivalLat ?: JSONObject.NULL)
        .put("arrival_lng", timer.arrivalLng ?: JSONObject.NULL)
        .put("arrival_accuracy_m", timer.arrivalAccuracyM ?: JSONObject.NULL)
        .put("distance_to_site_m", timer.distanceToSiteM ?: JSONObject.NULL)
        .put("is_mock_location", timer.isMockLocation)
        .put("site_geo_matched", timer.siteGeoMatched)
        .put("geo_override_reason", timer.geoOverrideReason ?: JSONObject.NULL)
        .put("geo_override_by", timer.geoOverrideBy ?: JSONObject.NULL)
        .put("received_by_name", timer.receivedByName ?: JSONObject.NULL)
        .put("received_by_role_or_id", timer.receivedByRoleOrId ?: JSONObject.NULL)
        .put("delivery_pricing_mode", timer.deliveryPricingMode.wireName)
        .put("delivery_rate", timer.deliveryRate)
        .put("delivery_base_fee", timer.deliveryBaseFee)
        .put("delivery_billable_amount", timer.deliveryBillableAmount)
        .put("is_synced", timer.isSynced)

    fun timerFromJson(obj: JSONObject, isSyncedDefault: Boolean = true): AdditionalPartDeliveryTimer {
        fun optDoubleOrNull(k: String): Double? =
            if (obj.has(k) && !obj.isNull(k)) obj.optDouble(k).takeIf { !it.isNaN() } else null
        fun optLongOrNull(k: String): Long? =
            if (obj.has(k) && !obj.isNull(k)) obj.optLong(k) else null
        fun optStrOrNull(k: String): String? =
            obj.optString(k).takeIf { it.isNotBlank() && it != "null" }

        return AdditionalPartDeliveryTimer(
            deliveryTimerId = obj.optString("delivery_timer_id"),
            idempotencyKey = obj.optString("idempotency_key"),
            jobCardId = obj.optString("job_card_id"),
            partOrderLineId = obj.optString("part_order_line_id"),
            assetId = optStrOrNull("asset_id"),
            channelId = obj.optString("channel_id", ""),
            timerStatus = DeliveryTimerStatus.fromWireName(obj.optString("timer_status")),
            startedAtDeviceIsoUtc = obj.optString("started_at_device", ""),
            startedMonotonicMs = obj.optLong("started_monotonic_ms", 0L),
            startedAtServerIsoUtc = optStrOrNull("started_at_server"),
            arrivedAtDeviceIsoUtc = optStrOrNull("arrived_at_device"),
            arrivedMonotonicMs = optLongOrNull("arrived_monotonic_ms"),
            arrivedAtServerIsoUtc = optStrOrNull("arrived_at_server"),
            elapsedDeliveryMs = obj.optLong("elapsed_delivery_ms", 0L),
            siteLat = optDoubleOrNull("site_lat"),
            siteLng = optDoubleOrNull("site_lng"),
            geofenceRadiusM = optDoubleOrNull("geofence_radius_m") ?: 200.0,
            arrivalLat = optDoubleOrNull("arrival_lat"),
            arrivalLng = optDoubleOrNull("arrival_lng"),
            arrivalAccuracyM = optDoubleOrNull("arrival_accuracy_m"),
            distanceToSiteM = optDoubleOrNull("distance_to_site_m"),
            isMockLocation = obj.optBoolean("is_mock_location", false),
            siteGeoMatched = obj.optBoolean("site_geo_matched", false),
            geoOverrideReason = optStrOrNull("geo_override_reason"),
            geoOverrideBy = optStrOrNull("geo_override_by"),
            receivedByName = optStrOrNull("received_by_name"),
            receivedByRoleOrId = optStrOrNull("received_by_role_or_id"),
            deliveryPricingMode = DeliveryPricingMode.fromWireName(obj.optString("delivery_pricing_mode")),
            deliveryRate = optDoubleOrNull("delivery_rate") ?: 1500.0,
            deliveryBaseFee = optDoubleOrNull("delivery_base_fee") ?: 0.0,
            deliveryBillableAmount = optDoubleOrNull("delivery_billable_amount") ?: 0.0,
            isSynced = obj.optBoolean("is_synced", isSyncedDefault),
        )
    }

    fun summaryFromJson(obj: JSONObject?): PartOrderSummarySnapshot {
        if (obj == null) return PartOrderSummarySnapshot()
        val locked = obj.optBoolean("pre_departure_locked", false)
        val itemsArr = obj.optJSONArray("part_order_items") ?: JSONArray()
        val timersArr = obj.optJSONArray("delivery_timers") ?: JSONArray()
        val items = buildList {
            for (i in 0 until itemsArr.length()) {
                itemsArr.optJSONObject(i)?.let { add(itemFromJson(it, isSyncedDefault = true)) }
            }
        }
        val timers = buildList {
            for (i in 0 until timersArr.length()) {
                timersArr.optJSONObject(i)?.let { add(timerFromJson(it, isSyncedDefault = true)) }
            }
        }
        return PartOrderSummarySnapshot(
            preDepartureLocked = locked,
            items = items,
            deliveryTimers = timers,
        )
    }
}
