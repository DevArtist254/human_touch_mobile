package com.purveyor.ops.jobcard.domain

import org.json.JSONArray
import org.json.JSONObject

enum class JobCardStatus(val wireName: String, val displayLabel: String) {
    ASSIGNED("Assigned", "Assigned"),
    ACCEPTED("Accepted", "Accepted"),
    PRE_CHECKLIST("Pre_Checklist", "Pre-Site Checklist"),
    EN_ROUTE("En_Route", "En Route"),
    ARRIVED("Arrived", "Arrived"),
    IN_PROGRESS("In_Progress", "In Progress"),
    POST_CHECKLIST("Post_Checklist", "Post-Site Checklist"),
    SIGN_OFF("Sign_Off", "Billing & Sign-Off"),
    COMPLETED("Completed", "Completed"),
    PENDING_CLIENT_SIGN_OFF("Pending_Client_Sign_Off", "Pending Client Sign-Off");

    companion object {
        fun fromWireName(value: String): JobCardStatus =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: ASSIGNED
    }
}

enum class JobType(val wireName: String) {
    QUARTERLY_PREVENTIVE("Quarterly Preventive Service"),
    COMPLAINS_FAULTS("Complains/Faults"),
    INSTALLATION_COMMISSIONING("Installation/Commissioning"),
    OTHER("Other");

    companion object {
        fun fromWireName(value: String): JobType =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: OTHER
    }
}

enum class JobUrgency(val wireName: String) {
    LOW("Low"),
    NORMAL("Normal"),
    HIGH("High"),
    CRITICAL("Critical");

    companion object {
        fun fromWireName(value: String): JobUrgency =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: NORMAL
    }
}

enum class CoverageReason(val wireName: String) {
    BILLABLE("Billable"),
    WARRANTY("Warranty"),
    AMC("AMC"),
    GOODWILL("Goodwill");

    companion object {
        fun fromWireName(value: String): CoverageReason =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: BILLABLE
    }
}

enum class TransportBillingMode(val wireName: String, val label: String) {
    ZONE_FLAT("ZONE_FLAT", "Zone Flat Rate"),
    DISTANCE("DISTANCE", "Distance (km × rate)"),
    ACTUAL_RECEIPT("ACTUAL_RECEIPT", "Actual Receipt"),
}

enum class TravelMilestoneType(val wireName: String, val label: String) {
    DEPARTED("Departed", "Departed"),
    WAYPOINT("Waypoint", "Place / Waypoint"),
    REST_REQUEST("Rest_Request", "Rest Request"),
    SITE_ARRIVAL("Site_Arrival", "Site Arrival"),
}

data class TravelMilestone(
    val id: String,
    val type: TravelMilestoneType,
    val label: String,
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float,
    val isMockLocation: Boolean = false,
    val recordedAtIsoUtc: String,
    val monotonicElapsedMs: Long,
    val transportCost: Double = 0.0,
    val receiptNote: String = "",
    val receiptPhotoUri: String? = null,
)

data class ChecklistItem(
    val id: String,
    val label: String,
    val category: String,
    val required: Boolean = true,
    val checked: Boolean = false,
    val note: String = "",
)

data class TimerSessionRecord(
    val startedAtIsoUtc: String? = null,
    val pausedAtIsoUtc: String? = null,
    val resumedAtIsoUtc: String? = null,
    val submittedAtIsoUtc: String? = null,
    val activeMs: Long = 0L,
    val breakMs: Long = 0L,
    val monotonicElapsedMs: Long = 0L,
    val adjustmentReason: String? = null,
)

data class TelemetryReading(
    val pressureBar: Double? = null,
    val flowLph: Double? = null,
    val conductivityUsCm: Double? = null,
    val tdsPpm: Double? = null,
    val turbidityNtu: Double? = null,
    val photoUri: String? = null,
    val extraParams: Map<String, String> = emptyMap(),
)

data class WorkDoneItem(
    val id: String,
    val description: String,
    val category: String,
    val serviceItemCode: String,
    val qty: Double = 1.0,
    val unitRate: Double = 0.0,
    val isBillable: Boolean = true,
    val coverageReason: CoverageReason = CoverageReason.BILLABLE,
    val lineTotal: Double = 0.0,
    val linkedFilterUnitId: String? = null,
    val linkedPromptId: String? = null,
)

data class PartUsedItem(
    val erpnextItemCode: String,
    val itemName: String,
    val qty: Double,
    val uom: String = "Nos",
    val unitRate: Double,
    val isBillable: Boolean = true,
    val coverageReason: CoverageReason = CoverageReason.BILLABLE,
    val lineTotal: Double = 0.0,
    val resetsFilterUnitId: String? = null,
    val erpUnitPrice: Double = unitRate,
    val dashboardUnitPrice: Double = unitRate,
    val upwardAdjustmentAmount: Double = (dashboardUnitPrice - erpUnitPrice).coerceAtLeast(0.0),
)

data class BillingConfig(
    val currency: String = "KES",
    val technicianCount: Int = 1,
    val hourlyLaborRate: Double = 3500.0,
    val includeBreakInBilling: Boolean = false,
    val breakBillingApprovalNote: String? = null,
    val transportMode: TransportBillingMode = TransportBillingMode.ZONE_FLAT,
    val zoneFlatRate: Double = 2500.0,
    val distanceKm: Double = 0.0,
    val ratePerKm: Double = 80.0,
    val actualReceiptCost: Double = 0.0,
    val sharedTripNote: String = "",
    val sourceWarehouse: String = "Main Depot - PURV",
    val technicianMultiplier: Double = 1.0,
    val transportMinAmount: Double? = null,
    val transportMaxAmount: Double? = null,
    val transportBilledAmount: Double? = null,
    val transportZoneRef: String = "",
    val transportAdminOverride: Boolean = false,
    val transportOverrideReason: String? = null,
)

data class CostBreakdown(
    val currency: String = "KES",
    val activeHours: Double = 0.0,
    val breakHours: Double = 0.0,
    val billableHours: Double = 0.0,
    val technicianCount: Int = 1,
    val hourlyLaborRate: Double = 0.0,
    val timeOnSiteTotal: Double = 0.0,
    val transportMode: TransportBillingMode = TransportBillingMode.ZONE_FLAT,
    val transportTotal: Double = 0.0,
    val workDoneBillableTotal: Double = 0.0,
    val workDoneCoveredTotal: Double = 0.0,
    val partsBillableTotal: Double = 0.0,
    val partsCoveredTotal: Double = 0.0,
    val additionalPartsBillableTotal: Double = 0.0,
    val additionalPartsCoveredTotal: Double = 0.0,
    val deliveryBillableAmount: Double = 0.0,
    val grandTotal: Double = 0.0,
    val technicianMultiplier: Double = 1.0,
    val transportMinAmount: Double? = null,
    val transportMaxAmount: Double? = null,
    val transportOutOfRange: Boolean = false,
    val transportOverrideApplied: Boolean = false,
    val consumablesErpBaseTotal: Double = 0.0,
    val consumablesUpwardAdjustmentTotal: Double = 0.0,
)

data class TechnicianSignoff(
    val technicianName: String,
    val signedAtIsoUtc: String,
    val signatureHash: String,
)

data class ClientSignoff(
    val clientName: String,
    val company: String,
    val positionTitle: String,
    val signedAtIsoUtc: String,
    val signatureHash: String,
)

data class FilterMediaUnit(
    val unitId: String,
    val unitName: String,
    val mediaType: String,
    val serviceIntervalDays: Int,
    val cyclesSinceReset: Int,
)

data class AssetDataSheetDocument(
    val datasheetId: String,
    val title: String,
    val filename: String,
    val contentType: String,
    val fileSizeBytes: Int = 0,
    val contentUrl: String,
)

data class AssetDataSheet(
    val assetId: String,
    val assetName: String,
    val systemType: String,
    val serialNumber: String,
    val capacitySpec: String,
    val lastServiceSummary: String,
    val previousTelemetry: TelemetryReading,
    val filterUnits: List<FilterMediaUnit>,
    val specSheetUrl: String? = null,
    val datasheets: List<AssetDataSheetDocument> = emptyList(),
)

data class AssetBomComponent(
    val erpnextItemCode: String,
    val itemName: String,
    val qty: Double = 1.0,
    val uom: String = "Nos",
    val valuationRate: Double = 0.0,
    val erpUnitPrice: Double = 0.0,
    val isFilterConsumable: Boolean = false,
    val technologyType: String? = null,
    val spawnedFilterUnitId: String? = null,
)

data class AssetWorkTemplate(
    val templateId: String,
    val title: String,
    val category: String = "Service",
    val serviceItemCode: String = "SVC-WORK",
    val linkedComponentCode: String? = null,
    val linkedComponentName: String? = null,
    val linkedFilterUnitId: String? = null,
    val defaultQty: Double = 1.0,
    val suggestedRateKes: Double = 4500.0,
    val isBomMatched: Boolean = true,
)

data class JobCard(
    val id: String,
    val jobCardNo: String,
    val assetId: String,
    val assetName: String,
    val systemType: String,
    val clientName: String,
    val erpnextCustomerId: String,
    val siteName: String,
    val siteLocation: String,
    val siteImageUrl: String? = null,
    val scheduledTimeLabel: String,
    val etaLabel: String = "45 mins",
    val jobType: JobType,
    val urgency: JobUrgency,
    val status: JobCardStatus,
    val previousContextNote: String = "",
    val assetPhotoLabel: String = "Asset Photo Cached",
    val dataSheet: AssetDataSheet? = null,
    val travelMilestones: List<TravelMilestone> = emptyList(),
    val preChecklist: List<ChecklistItem> = SystemChecklistTemplates.preSiteChecklistFor(systemType),
    val preChecklistApproved: Boolean = false,
    val preChecklistRecommendation: String = "",
    val postChecklist: List<ChecklistItem> = SystemChecklistTemplates.postSiteChecklistFor(systemType),
    val postChecklistApproved: Boolean = false,
    val postChecklistRecommendation: String = "",
    val timerSessions: List<TimerSessionRecord> = emptyList(),
    val beforeTelemetry: TelemetryReading = TelemetryReading(),
    val afterTelemetry: TelemetryReading = TelemetryReading(),
    val workDoneItems: List<WorkDoneItem> = emptyList(),
    val partsUsed: List<PartUsedItem> = emptyList(),
    val billingConfig: BillingConfig = BillingConfig(),
    val costBreakdown: CostBreakdown = CostBreakdown(),
    val technicianSignoff: TechnicianSignoff? = null,
    val clientSignoff: ClientSignoff? = null,
    val idempotencyKey: String,
    val deviceTimestampIsoUtc: String? = null,
    val monotonicElapsedMs: Long? = null,
    val serverReceivedAtIsoUtc: String? = null,
    val isSynced: Boolean = false,
    val channelId: String = if (assetId.isNotBlank()) "asset-$assetId" else "job-$jobCardNo",
    val channelScope: String = if (assetId.isNotBlank()) "ASSET" else "JOB_CARD",
    val assignedTechnicians: List<String> = emptyList(),
    val siteLat: Double? = null,
    val siteLng: Double? = null,
    val geofenceRadiusM: Double = 200.0,
    val travelSession: TravelSession? = null,
    val preDeparturePartsLocked: Boolean = false,
    val partOrderItems: List<JobPartOrderItem> = emptyList(),
    val deliveryTimers: List<AdditionalPartDeliveryTimer> = emptyList(),
    val preDepartureWorkDoneLocked: Boolean = false,
    val workDoneOrders: List<JobWorkDoneItem> = emptyList(),
    val assetBomComponents: List<AssetBomComponent> = emptyList(),
    val assetWorkTemplates: List<AssetWorkTemplate> = emptyList(),
) {
    val hasAsset: Boolean
        get() = assetId.isNotBlank()

    val channelHandle: String
        get() = if (channelId.startsWith("#")) channelId else "#$channelId"
}

/**
 * Enforces the Purveyor Job Card workflow state machine:
 * Assigned -> Accepted -> Pre_Checklist -> En_Route -> Arrived -> In_Progress ->
 * Post_Checklist -> Sign_Off -> Completed / Pending_Client_Sign_Off.
 */
object JobCardStateMachine {
    private val allowedTransitions: Map<JobCardStatus, Set<JobCardStatus>> = mapOf(
        JobCardStatus.ASSIGNED to setOf(JobCardStatus.ACCEPTED),
        JobCardStatus.ACCEPTED to setOf(JobCardStatus.PRE_CHECKLIST),
        JobCardStatus.PRE_CHECKLIST to setOf(JobCardStatus.EN_ROUTE, JobCardStatus.ARRIVED),
        JobCardStatus.EN_ROUTE to setOf(JobCardStatus.ARRIVED),
        JobCardStatus.ARRIVED to setOf(JobCardStatus.IN_PROGRESS),
        JobCardStatus.IN_PROGRESS to setOf(JobCardStatus.POST_CHECKLIST),
        JobCardStatus.POST_CHECKLIST to setOf(JobCardStatus.SIGN_OFF),
        JobCardStatus.SIGN_OFF to setOf(JobCardStatus.COMPLETED, JobCardStatus.PENDING_CLIENT_SIGN_OFF),
        JobCardStatus.PENDING_CLIENT_SIGN_OFF to setOf(JobCardStatus.COMPLETED),
        JobCardStatus.COMPLETED to emptySet(),
    )

    fun canTransition(from: JobCardStatus, to: JobCardStatus): Boolean =
        allowedTransitions[from]?.contains(to) == true

    fun canApprovePreChecklist(items: List<ChecklistItem>): Boolean =
        items.filter { it.required }.all { it.checked }

    fun canApprovePostChecklist(items: List<ChecklistItem>): Boolean =
        items.filter { it.required }.all { it.checked }

    fun transition(jobCard: JobCard, target: JobCardStatus): JobCard {
        require(canTransition(jobCard.status, target)) {
            "Invalid Job Card transition: ${jobCard.status.wireName} -> ${target.wireName}"
        }
        if (target == JobCardStatus.PRE_CHECKLIST || target == JobCardStatus.IN_PROGRESS) {
            require(canApprovePreChecklist(jobCard.preChecklist)) {
                "All required Pre-Site Checklist items must be approved before departing or starting work"
            }
        }
        if (target == JobCardStatus.SIGN_OFF) {
            require(canApprovePostChecklist(jobCard.postChecklist)) {
                "All required Post-Site Checklist items must be approved before Sign-Off"
            }
        }
        return jobCard.copy(
            status = target,
            preChecklistApproved = jobCard.preChecklistApproved || target == JobCardStatus.PRE_CHECKLIST || target == JobCardStatus.IN_PROGRESS,
        )
    }

    /**
     * Authoritative domain Start-Work Gate transition (`transitionToInProgress`).
     * Blocks moving to [JobCardStatus.IN_PROGRESS] unless:
     * 1. Required Pre-Site Checklist items are complete (done before departure), AND
     * 2. Departure & arrival have been recorded, AND
     * 3. Current site geolocation has synced & matched (`MATCHED` or `ADMIN_OVERRIDE`).
     */
    fun transitionToInProgress(
        jobCard: JobCard,
        travelSession: TravelSession? = jobCard.travelSession,
    ): JobCard {
        val gate = TravelExpenseEvaluator.evaluateStartWorkGate(
            session = travelSession,
            siteGeofenceRadiusM = jobCard.geofenceRadiusM,
        )
        check(gate.workStartUnlocked) {
            gate.blockingReason ?: "Start-Work Gate blocked: confirm arrival and site geolocation match first."
        }
        require(canApprovePreChecklist(jobCard.preChecklist)) {
            "All required Pre-Site Checklist items must be approved before starting work"
        }
        val normalized = if (jobCard.status == JobCardStatus.PRE_CHECKLIST || jobCard.status == JobCardStatus.EN_ROUTE) {
            jobCard.copy(status = JobCardStatus.ARRIVED, preChecklistApproved = true)
        } else {
            jobCard
        }
        require(canTransition(normalized.status, JobCardStatus.IN_PROGRESS) || normalized.status == JobCardStatus.IN_PROGRESS) {
            "Invalid Job Card transition to In_Progress from ${jobCard.status.wireName}"
        }
        return normalized.copy(
            status = JobCardStatus.IN_PROGRESS,
            preChecklistApproved = true,
            travelSession = travelSession ?: normalized.travelSession,
        )
    }
}

object SystemChecklistTemplates {
    fun preSiteChecklistFor(systemType: String): List<ChecklistItem> {
        val common = listOf(
            ChecklistItem("pre-ppe", "PPE & electrical lockout safety verified", "Safety"),
            ChecklistItem("pre-access", "Site access & plant-room clearance confirmed", "Access"),
            ChecklistItem("pre-tools", "Calibrated TDS meter, pressure gauges & spares ready", "Tools"),
        )
        val specific = when {
            systemType.contains("Milk", ignoreCase = true) -> listOf(
                ChecklistItem("pre-san", "Food-grade sanitizer & stainless CIP fittings ready", "System"),
                ChecklistItem("pre-chill", "Chiller tank temperature verified prior to service", "System"),
            )
            else -> listOf(
                ChecklistItem("pre-ro", "$systemType raw feed & chemical dosing tanks inspected", "System"),
            )
        }
        val customerNotice = listOf(
            ChecklistItem("pre-customer-informed", "Customer informed of departure", "Safety"),
        )
        return common + specific + customerNotice
    }

    fun postSiteChecklistFor(systemType: String): List<ChecklistItem> {
        val common = listOf(
            ChecklistItem("post-leak", "Zero leaks under full operating pressure", "Verification"),
            ChecklistItem("post-panel", "Control panel closed, alarms cleared & breakers labeled", "Safety"),
            ChecklistItem("post-clean", "Work area cleaned & spent cartridges removed", "Cleanup"),
            ChecklistItem("post-handover", "Operator briefed on restored parameters", "Handover"),
        )
        val specific = when {
            systemType.contains("Milk", ignoreCase = true) -> listOf(
                ChecklistItem("post-dispense", "Dispensing calibration & chiller set-point verified", "Milk ATM"),
            )
            else -> listOf(
                ChecklistItem("post-permeate", "Permeate TDS & recovery flow within target spec", "RO Plant"),
            )
        }
        return common + specific
    }
}

/**
 * Serializes a [JobCard] into the backend `POST /job-cards` JSON schema.
 */
object JobCardJsonMapper {
    fun toSubmissionJson(jobCard: JobCard, isOfflineQueued: Boolean = false): JSONObject {
        val breakdown = BillingCalculator.calculate(
            timerSessions = jobCard.timerSessions,
            workDoneItems = jobCard.workDoneItems,
            partsUsed = jobCard.partsUsed,
            config = jobCard.billingConfig,
        )
        return JSONObject().apply {
            put("id", jobCard.id)
            put("job_card_no", jobCard.jobCardNo)
            if (jobCard.assetId.isNotBlank()) {
                put("asset_id", jobCard.assetId)
            } else {
                put("asset_id", JSONObject.NULL)
            }
            if (jobCard.channelId.isNotBlank()) put("channel_id", jobCard.channelId)
            put("channel_scope", jobCard.channelScope)
            put("assigned_technicians", JSONArray(jobCard.assignedTechnicians))
            put("client_name", jobCard.clientName)
            put("erpnext_customer_id", jobCard.erpnextCustomerId)
            put("site_name", jobCard.siteName)
            put("site_location", jobCard.siteLocation)
            put("system_type", jobCard.systemType)
            put("job_type", jobCard.jobType.wireName)
            put("urgency", jobCard.urgency.wireName)
            put("status", jobCard.status.wireName)
            put("idempotency_key", jobCard.idempotencyKey)
            put("is_offline_queued", isOfflineQueued)
            if (jobCard.deviceTimestampIsoUtc != null) put("device_timestamp", jobCard.deviceTimestampIsoUtc)
            if (jobCard.monotonicElapsedMs != null) put("monotonic_elapsed_ms", jobCard.monotonicElapsedMs)

            put("travel_milestones", JSONArray().apply {
                jobCard.travelMilestones.forEach { m ->
                    put(JSONObject().apply {
                        put("id", m.id)
                        put("milestone_type", m.type.wireName)
                        put("label", m.label)
                        put("lat", m.lat)
                        put("lng", m.lng)
                        put("accuracy_m", m.accuracyMeters.toDouble())
                        put("is_mock_location", m.isMockLocation)
                        put("recorded_at", m.recordedAtIsoUtc)
                        put("monotonic_elapsed_ms", m.monotonicElapsedMs)
                        put("transport_cost", m.transportCost)
                        put("receipt_note", m.receiptNote)
                        if (m.receiptPhotoUri != null) put("receipt_photo_uri", m.receiptPhotoUri)
                    })
                }
            })

            put("pre_checklist", checklistToJson(jobCard.preChecklist))
            put("pre_checklist_recommendation", jobCard.preChecklistRecommendation.trim())
            put("post_checklist", checklistToJson(jobCard.postChecklist))
            put("post_checklist_recommendation", jobCard.postChecklistRecommendation.trim())

            put("timer_sessions", JSONArray().apply {
                jobCard.timerSessions.forEach { s ->
                    put(JSONObject().apply {
                        if (s.startedAtIsoUtc != null) put("started_at", s.startedAtIsoUtc)
                        if (s.pausedAtIsoUtc != null) put("paused_at", s.pausedAtIsoUtc)
                        if (s.resumedAtIsoUtc != null) put("resumed_at", s.resumedAtIsoUtc)
                        if (s.submittedAtIsoUtc != null) put("submitted_at", s.submittedAtIsoUtc)
                        put("active_ms", s.activeMs)
                        put("break_ms", s.breakMs)
                        put("monotonic_elapsed_ms", s.monotonicElapsedMs)
                        if (s.adjustmentReason != null) put("adjustment_reason", s.adjustmentReason)
                    })
                }
            })

            put("before_telemetry", telemetryToJson(jobCard.beforeTelemetry))
            put("after_telemetry", telemetryToJson(jobCard.afterTelemetry))

            put("work_done_items", JSONArray().apply {
                jobCard.workDoneItems.forEach { w ->
                    put(JSONObject().apply {
                        put("id", w.id)
                        put("description", w.description)
                        put("category", w.category)
                        put("service_item_code", w.serviceItemCode)
                        put("qty", w.qty)
                        put("unit_rate", w.unitRate)
                        put("work_item_rate", w.unitRate)
                        put("is_billable", w.isBillable)
                        put("coverage_reason", w.coverageReason.wireName)
                        put("line_total", w.lineTotal)
                        if (w.linkedFilterUnitId != null) put("linked_filter_unit_id", w.linkedFilterUnitId)
                        if (w.linkedPromptId != null) put("linked_prompt_id", w.linkedPromptId)
                    })
                }
            })

            put("parts_used", JSONArray().apply {
                jobCard.partsUsed.forEach { p ->
                    put(JSONObject().apply {
                        put("erpnext_item_code", p.erpnextItemCode)
                        put("item_name", p.itemName)
                        put("qty", p.qty)
                        put("uom", p.uom)
                        put("unit_rate", p.dashboardUnitPrice)
                        put("erp_unit_price", p.erpUnitPrice)
                        put("dashboard_unit_price", p.dashboardUnitPrice)
                        put("upward_adjustment_amount", p.upwardAdjustmentAmount)
                        put("is_billable", p.isBillable)
                        put("coverage_reason", p.coverageReason.wireName)
                        put("line_total", p.lineTotal)
                        if (p.resetsFilterUnitId != null) put("resets_filter_unit_id", p.resetsFilterUnitId)
                    })
                }
            })

            put("billing_config", JSONObject().apply {
                val c = jobCard.billingConfig
                put("currency", c.currency)
                put("technician_count", c.technicianCount)
                put("technician_multiplier", c.technicianMultiplier)
                put("hourly_labor_rate", c.hourlyLaborRate)
                put("include_break_in_billing", c.includeBreakInBilling)
                if (c.breakBillingApprovalNote != null) put("break_billing_approval_note", c.breakBillingApprovalNote)
                put("transport_mode", c.transportMode.wireName)
                put("zone_flat_rate", c.zoneFlatRate)
                put("distance_km", c.distanceKm)
                put("rate_per_km", c.ratePerKm)
                put("actual_receipt_cost", c.actualReceiptCost)
                if (c.transportMinAmount != null) put("transport_min_amount", c.transportMinAmount)
                if (c.transportMaxAmount != null) put("transport_max_amount", c.transportMaxAmount)
                if (c.transportBilledAmount != null) put("transport_billed_amount", c.transportBilledAmount)
                put("transport_zone_ref", c.transportZoneRef)
                put("transport_admin_override", c.transportAdminOverride)
                if (c.transportOverrideReason != null) put("transport_override_reason", c.transportOverrideReason)
                put("shared_trip_note", c.sharedTripNote)
                put("source_warehouse", c.sourceWarehouse)
            })

            put("cost_breakdown", JSONObject().apply {
                put("currency", breakdown.currency)
                put("active_hours", breakdown.activeHours)
                put("break_hours", breakdown.breakHours)
                put("billable_hours", breakdown.billableHours)
                put("technician_multiplier", breakdown.technicianMultiplier)
                put("time_on_site_total", breakdown.timeOnSiteTotal)
                put("transport_total", breakdown.transportTotal)
                put("work_done_billable_total", breakdown.workDoneBillableTotal)
                put("parts_billable_total", breakdown.partsBillableTotal)
                put("consumables_erp_base_total", breakdown.consumablesErpBaseTotal)
                put("consumables_upward_adjustment_total", breakdown.consumablesUpwardAdjustmentTotal)
                put("grand_total", breakdown.grandTotal)
            })

            jobCard.technicianSignoff?.let { sig ->
                put("technician_signoff", JSONObject().apply {
                    put("technician_name", sig.technicianName)
                    put("signed_at", sig.signedAtIsoUtc)
                    put("signature_hash", sig.signatureHash)
                })
            }
            jobCard.clientSignoff?.let { sig ->
                put("client_signoff", JSONObject().apply {
                    put("client_name", sig.clientName)
                    put("company", sig.company)
                    put("position_title", sig.positionTitle)
                    put("signed_at", sig.signedAtIsoUtc)
                    put("signature_hash", sig.signatureHash)
                })
            }

            jobCard.travelMilestones.lastOrNull()?.let { lastLoc ->
                put("location", JSONObject().apply {
                    put("lat", lastLoc.lat)
                    put("lng", lastLoc.lng)
                    put("accuracy_m", lastLoc.accuracyMeters.toDouble())
                    put("is_mock_location", lastLoc.isMockLocation)
                })
            }
        }
    }

    private fun checklistToJson(items: List<ChecklistItem>): JSONArray = JSONArray().apply {
        items.forEach { c ->
            put(JSONObject().apply {
                put("id", c.id)
                put("label", c.label)
                put("category", c.category)
                put("required", c.required)
                put("checked", c.checked)
                put("note", c.note)
            })
        }
    }

    private fun telemetryToJson(t: TelemetryReading): JSONObject = JSONObject().apply {
        t.pressureBar?.let { put("pressure_bar", it) }
        t.flowLph?.let { put("flow_lph", it) }
        t.conductivityUsCm?.let { put("conductivity_us_cm", it) }
        t.tdsPpm?.let { put("tds_ppm", it) }
        t.turbidityNtu?.let { put("turbidity_ntu", it) }
        t.photoUri?.let { put("photo_uri", it) }
        put("extra_params", JSONObject(t.extraParams))
    }
}
