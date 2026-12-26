package com.purveyor.ops.jobcard.domain

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.round

enum class WorkDoneOriginType(val wireName: String, val displayLabel: String) {
    PRE_DEPARTURE_BASELINE("PRE_DEPARTURE_BASELINE", "Pre-Departure Baseline"),
    ADDITIONAL_WORK_ORDER("ADDITIONAL_WORK_ORDER", "Additional Work Order"),
    ;

    companion object {
        fun fromWireName(raw: String?): WorkDoneOriginType =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: PRE_DEPARTURE_BASELINE
    }
}

enum class WorkDoneLockState(val wireName: String, val displayLabel: String) {
    DRAFT("DRAFT", "Editable Draft"),
    LOCKED_READ_ONLY("LOCKED_READ_ONLY", "Locked Read-Only"),
    ;

    val isLocked: Boolean get() = this == LOCKED_READ_ONLY

    companion object {
        fun fromWireName(raw: String?): WorkDoneLockState =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: DRAFT
    }
}

enum class WorkDoneApprovalStatus(val wireName: String, val displayLabel: String) {
    NOT_REQUIRED("NOT_REQUIRED", "Baseline"),
    PENDING_APPROVAL("PENDING_APPROVAL", "Pending Dashboard Pricing"),
    APPROVED("APPROVED", "Approved & Priced"),
    REJECTED("REJECTED", "Rejected"),
    ;

    companion object {
        fun fromWireName(raw: String?): WorkDoneApprovalStatus =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: NOT_REQUIRED
    }
}

enum class WorkDoneCompletionStatus(val wireName: String, val displayLabel: String) {
    PENDING("PENDING", "Pending Photo Completion"),
    COMPLETED("COMPLETED", "Completed with Photo"),
    ;

    companion object {
        fun fromWireName(raw: String?): WorkDoneCompletionStatus =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

/**
 * Authoritative Work Done item supporting:
 * 1. Pre-Departure Baseline items configured on Dashboard & locked read-only upon Pre-Site Checklist confirmation.
 * 2. Additional on-site work orders requested by technician WITHOUT price (priced & approved exclusively on Dashboard).
 * 3. Photo-gated completion (`completionPhotoId` required) — the ONLY mutation allowed for technicians on approved/baseline work.
 */
data class JobWorkDoneItem(
    val workItemId: String,
    val idempotencyKey: String,
    val jobCardId: String,
    val assetId: String? = null,
    val channelId: String = "",
    val originType: WorkDoneOriginType = WorkDoneOriginType.PRE_DEPARTURE_BASELINE,
    val lockState: WorkDoneLockState = WorkDoneLockState.DRAFT,
    val approvalStatus: WorkDoneApprovalStatus = WorkDoneApprovalStatus.NOT_REQUIRED,
    val title: String,
    val description: String = "",
    val category: String = "Preventive",
    val serviceItemCode: String = "SVC-GEN",
    val qty: Double = 1.0,
    val unitRate: Double? = null,
    val lineTotal: Double = 0.0,
    val isBillable: Boolean = true,
    val coverageType: CoverageReason = CoverageReason.BILLABLE,
    val requestedByTechId: String? = null,
    val requestedByName: String? = null,
    val requestedAtDeviceIsoUtc: String = "",
    val requestEvidencePhotoId: String? = null,
    val requestEvidencePhotoUri: String? = null,
    val approvedById: String? = null,
    val approvedAtServerIsoUtc: String? = null,
    val rejectionReason: String? = null,
    val completionStatus: WorkDoneCompletionStatus = WorkDoneCompletionStatus.PENDING,
    val completionPhotoId: String? = null,
    val completionPhotoLocalUri: String? = null,
    val completionPhotoRemoteUrl: String? = null,
    val completedByTechId: String? = null,
    val completedByName: String? = null,
    val completedAtDeviceIsoUtc: String? = null,
    val completedMonotonicMs: Long? = null,
    val completedAtServerIsoUtc: String? = null,
    val linkedPromptId: String? = null,
    val linkedFilterUnitId: String? = null,
    val isSynced: Boolean = false,
) {
    val isReadOnlyLocked: Boolean
        get() = lockState == WorkDoneLockState.LOCKED_READ_ONLY ||
            approvalStatus == WorkDoneApprovalStatus.APPROVED

    val isCompleted: Boolean
        get() = completionStatus == WorkDoneCompletionStatus.COMPLETED

    val canTechnicianCompleteWithPhoto: Boolean
        get() = !isCompleted && (
            originType == WorkDoneOriginType.PRE_DEPARTURE_BASELINE ||
                approvalStatus == WorkDoneApprovalStatus.APPROVED
            )

    val isEligibleForBilling: Boolean
        get() {
            if (!isCompleted) return false
            if (originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER &&
                approvalStatus != WorkDoneApprovalStatus.APPROVED
            ) {
                return false
            }
            return true
        }
}

data class AuthoritativeWorkDoneTotals(
    val workDoneBillableTotal: Double = 0.0,
    val workDoneCoveredTotal: Double = 0.0,
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val pendingApprovalCount: Int = 0,
)

data class WorkDoneSummarySnapshot(
    val jobCardId: String,
    val preDepartureWorkDoneLocked: Boolean,
    val items: List<JobWorkDoneItem>,
    val totals: AuthoritativeWorkDoneTotals,
)

object WorkDoneEvaluator {
    fun round2(value: Double): Double = round(value * 100.0) / 100.0

    fun computeLineTotal(qty: Double, unitRate: Double?): Double {
        if (unitRate == null) return 0.0
        return round2(qty.coerceAtLeast(0.0) * unitRate.coerceAtLeast(0.0))
    }

    /**
     * Authoritative Work Done billing totals:
     * - Only `COMPLETED` baseline items and `APPROVED` + `COMPLETED` additional work orders count.
     * - `Billable` items roll into `workDoneBillableTotal`.
     * - `Warranty` / `AMC` / `Goodwill` or `isBillable = false` roll into `workDoneCoveredTotal`.
     * - `PENDING_APPROVAL`, `REJECTED`, and uncompleted (`PENDING`) items contribute 0.0 KES.
     */
    fun computeAuthoritativeTotals(items: List<JobWorkDoneItem>): AuthoritativeWorkDoneTotals {
        var billable = 0.0
        var covered = 0.0
        var completedCount = 0
        var pendingApprovalCount = 0

        for (item in items) {
            if (item.originType == WorkDoneOriginType.ADDITIONAL_WORK_ORDER &&
                item.approvalStatus == WorkDoneApprovalStatus.PENDING_APPROVAL
            ) {
                pendingApprovalCount += 1
            }
            if (!item.isEligibleForBilling) continue
            completedCount += 1
            val gross = if (item.lineTotal > 0.0) {
                round2(item.lineTotal)
            } else {
                computeLineTotal(item.qty, item.unitRate)
            }
            val effectivelyBillable = item.isBillable && item.coverageType == CoverageReason.BILLABLE
            if (effectivelyBillable) {
                billable += gross
            } else {
                covered += gross
            }
        }
        return AuthoritativeWorkDoneTotals(
            workDoneBillableTotal = round2(billable),
            workDoneCoveredTotal = round2(covered),
            completedCount = completedCount,
            totalCount = items.size,
            pendingApprovalCount = pendingApprovalCount,
        )
    }
}

object WorkDoneJsonMapper {
    fun itemToJson(item: JobWorkDoneItem): JSONObject = JSONObject().apply {
        put("work_item_id", item.workItemId)
        put("idempotency_key", item.idempotencyKey)
        put("job_card_id", item.jobCardId)
        put("asset_id", item.assetId)
        put("channel_id", item.channelId)
        put("origin_type", item.originType.wireName)
        put("lock_state", item.lockState.wireName)
        put("approval_status", item.approvalStatus.wireName)
        put("title", item.title)
        put("description", item.description)
        put("category", item.category)
        put("service_item_code", item.serviceItemCode)
        put("qty", item.qty)
        if (item.unitRate != null) put("unit_rate", item.unitRate) else put("unit_rate", JSONObject.NULL)
        put("line_total", item.lineTotal)
        put("is_billable", item.isBillable)
        put("coverage_type", item.coverageType.wireName)
        put("requested_by_tech_id", item.requestedByTechId)
        put("requested_by_name", item.requestedByName)
        put("requested_at_device", item.requestedAtDeviceIsoUtc)
        put("request_evidence_photo_id", item.requestEvidencePhotoId)
        put("request_evidence_photo_uri", item.requestEvidencePhotoUri)
        put("approved_by_id", item.approvedById)
        put("approved_at_server", item.approvedAtServerIsoUtc)
        put("rejection_reason", item.rejectionReason)
        put("completion_status", item.completionStatus.wireName)
        put("completion_photo_id", item.completionPhotoId)
        put("completion_photo_local_uri", item.completionPhotoLocalUri)
        put("completion_photo_remote_url", item.completionPhotoRemoteUrl)
        put("completed_by_tech_id", item.completedByTechId)
        put("completed_by_name", item.completedByName)
        put("completed_at_device", item.completedAtDeviceIsoUtc)
        if (item.completedMonotonicMs != null) put("completed_monotonic_ms", item.completedMonotonicMs)
        put("completed_at_server", item.completedAtServerIsoUtc)
        put("linked_prompt_id", item.linkedPromptId)
        put("linked_filter_unit_id", item.linkedFilterUnitId)
    }

    fun itemFromJson(obj: JSONObject, isSynced: Boolean = true): JobWorkDoneItem {
        val qty = obj.optDouble("qty", 1.0).coerceAtLeast(0.01)
        val unitRate = if (obj.has("unit_rate") && !obj.isNull("unit_rate")) {
            obj.optDouble("unit_rate", 0.0)
        } else {
            null
        }
        val lineTotal = if (obj.has("line_total") && !obj.isNull("line_total")) {
            obj.optDouble("line_total", 0.0)
        } else {
            WorkDoneEvaluator.computeLineTotal(qty, unitRate)
        }
        return JobWorkDoneItem(
            workItemId = obj.optString("work_item_id"),
            idempotencyKey = obj.optString("idempotency_key"),
            jobCardId = obj.optString("job_card_id"),
            assetId = obj.optString("asset_id").takeIf { it.isNotBlank() && it != "null" },
            channelId = obj.optString("channel_id"),
            originType = WorkDoneOriginType.fromWireName(obj.optString("origin_type")),
            lockState = WorkDoneLockState.fromWireName(obj.optString("lock_state")),
            approvalStatus = WorkDoneApprovalStatus.fromWireName(obj.optString("approval_status")),
            title = obj.optString("title").ifBlank { obj.optString("description", "Work Done Task") },
            description = obj.optString("description"),
            category = obj.optString("category", "Preventive"),
            serviceItemCode = obj.optString("service_item_code", "SVC-GEN"),
            qty = qty,
            unitRate = unitRate,
            lineTotal = lineTotal,
            isBillable = obj.optBoolean("is_billable", true),
            coverageType = CoverageReason.fromWireName(obj.optString("coverage_type", "Billable")),
            requestedByTechId = obj.optString("requested_by_tech_id").takeIf { it.isNotBlank() && it != "null" },
            requestedByName = obj.optString("requested_by_name").takeIf { it.isNotBlank() && it != "null" },
            requestedAtDeviceIsoUtc = obj.optString("requested_at_device"),
            requestEvidencePhotoId = obj.optString("request_evidence_photo_id").takeIf { it.isNotBlank() && it != "null" },
            requestEvidencePhotoUri = obj.optString("request_evidence_photo_uri").takeIf { it.isNotBlank() && it != "null" },
            approvedById = obj.optString("approved_by_id").takeIf { it.isNotBlank() && it != "null" },
            approvedAtServerIsoUtc = obj.optString("approved_at_server").takeIf { it.isNotBlank() && it != "null" },
            rejectionReason = obj.optString("rejection_reason").takeIf { it.isNotBlank() && it != "null" },
            completionStatus = WorkDoneCompletionStatus.fromWireName(obj.optString("completion_status")),
            completionPhotoId = obj.optString("completion_photo_id").takeIf { it.isNotBlank() && it != "null" },
            completionPhotoLocalUri = obj.optString("completion_photo_local_uri").takeIf { it.isNotBlank() && it != "null" },
            completionPhotoRemoteUrl = obj.optString("completion_photo_remote_url").takeIf { it.isNotBlank() && it != "null" },
            completedByTechId = obj.optString("completed_by_tech_id").takeIf { it.isNotBlank() && it != "null" },
            completedByName = obj.optString("completed_by_name").takeIf { it.isNotBlank() && it != "null" },
            completedAtDeviceIsoUtc = obj.optString("completed_at_device").takeIf { it.isNotBlank() && it != "null" },
            completedMonotonicMs = if (obj.has("completed_monotonic_ms") && !obj.isNull("completed_monotonic_ms")) {
                obj.optLong("completed_monotonic_ms")
            } else {
                null
            },
            completedAtServerIsoUtc = obj.optString("completed_at_server").takeIf { it.isNotBlank() && it != "null" },
            linkedPromptId = obj.optString("linked_prompt_id").takeIf { it.isNotBlank() && it != "null" },
            linkedFilterUnitId = obj.optString("linked_filter_unit_id").takeIf { it.isNotBlank() && it != "null" },
            isSynced = isSynced,
        )
    }

    fun summaryFromJson(obj: JSONObject): WorkDoneSummarySnapshot {
        val rawItems = obj.optJSONArray("work_done_items") ?: JSONArray()
        val items = buildList {
            for (i in 0 until rawItems.length()) {
                val entry = rawItems.optJSONObject(i) ?: continue
                add(itemFromJson(entry, isSynced = true))
            }
        }
        return WorkDoneSummarySnapshot(
            jobCardId = obj.optString("job_card_id"),
            preDepartureWorkDoneLocked = obj.optBoolean(
                "pre_departure_work_done_locked",
                obj.optBoolean("pre_departure_locked", false),
            ),
            items = items,
            totals = WorkDoneEvaluator.computeAuthoritativeTotals(items),
        )
    }
}
