"""Job Card service, billing engine, audit stamping, and ERPNext Stock Entry + Draft Sales Invoice handoff."""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid
from pydantic import BaseModel, Field

from frappe.frappe_sync import FrappeSyncAdapter
from .config import AuthConfig
from .database import PurveyorDatabase, from_iso
from .geo import evaluate_geofence
from .models import AuditActionType, LocationSample, SubjectType, VerificationStatus
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc, evaluate_clock_skew


class JobCardStatus(str, Enum):
    ASSIGNED = "Assigned"
    ACCEPTED = "Accepted"
    EN_ROUTE = "En_Route"
    ARRIVED = "Arrived"
    PRE_CHECKLIST = "Pre_Checklist"
    IN_PROGRESS = "In_Progress"
    POST_CHECKLIST = "Post_Checklist"
    SIGN_OFF = "Sign_Off"
    COMPLETED = "Completed"
    PENDING_CLIENT_SIGN_OFF = "Pending_Client_Sign_Off"


class CoverageReason(str, Enum):
    BILLABLE = "Billable"
    WARRANTY = "Warranty"
    AMC = "AMC"
    GOODWILL = "Goodwill"


class TransportBillingMode(str, Enum):
    ZONE_FLAT = "ZONE_FLAT"
    DISTANCE = "DISTANCE"
    ACTUAL_RECEIPT = "ACTUAL_RECEIPT"


class TravelMilestonePayload(BaseModel):
    id: str
    milestone_type: str  # Departed, Waypoint, Rest_Request, Site_Arrival
    label: str = ""
    lat: float
    lng: float
    accuracy_m: float = 15.0
    is_mock_location: bool = False
    recorded_at: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    transport_cost: float = 0.0
    receipt_note: str = ""
    receipt_photo_uri: Optional[str] = None


class ChecklistItemPayload(BaseModel):
    id: str
    label: str
    category: str = "General"
    checked: bool = False
    note: str = ""


class TimerSessionPayload(BaseModel):
    started_at: Optional[datetime] = None
    paused_at: Optional[datetime] = None
    resumed_at: Optional[datetime] = None
    submitted_at: Optional[datetime] = None
    active_ms: int = Field(default=0, ge=0)
    break_ms: int = Field(default=0, ge=0)
    monotonic_elapsed_ms: int = Field(default=0, ge=0)
    adjustment_reason: Optional[str] = None


class TelemetrySnapshotPayload(BaseModel):
    pressure_bar: Optional[float] = None
    flow_lph: Optional[float] = None
    conductivity_us_cm: Optional[float] = None
    tds_ppm: Optional[float] = None
    turbidity_ntu: Optional[float] = None
    photo_uri: Optional[str] = None
    extra_params: dict[str, Any] = Field(default_factory=dict)


class WorkDoneItemPayload(BaseModel):
    id: str
    description: str
    category: str = "Preventive"
    service_item_code: str = "SVC-GEN"
    qty: float = Field(default=1.0, gt=0.0)
    unit_rate: float = Field(default=0.0, ge=0.0)
    is_billable: bool = True
    coverage_reason: CoverageReason = CoverageReason.BILLABLE
    line_total: Optional[float] = None
    linked_filter_unit_id: Optional[str] = None


class PartUsedItemPayload(BaseModel):
    erpnext_item_code: str
    item_name: str
    qty: float = Field(..., gt=0.0)
    uom: str = "Nos"
    unit_rate: float = Field(default=0.0, ge=0.0)
    is_billable: bool = True
    coverage_reason: CoverageReason = CoverageReason.BILLABLE
    line_total: Optional[float] = None
    resets_filter_unit_id: Optional[str] = None


class BillingConfigPayload(BaseModel):
    technician_count: int = Field(default=1, ge=1)
    hourly_labor_rate: float = Field(default=120.0, ge=0.0)
    include_break_in_billing: bool = False
    break_billing_approval_note: Optional[str] = None
    transport_mode: TransportBillingMode = TransportBillingMode.ZONE_FLAT
    zone_flat_rate: float = Field(default=0.0, ge=0.0)
    distance_km: float = Field(default=0.0, ge=0.0)
    rate_per_km: float = Field(default=0.0, ge=0.0)
    actual_receipt_cost: float = Field(default=0.0, ge=0.0)
    shared_trip_note: str = ""
    source_warehouse: str = "Main Depot - PURV"


class CostBreakdownPayload(BaseModel):
    active_hours: float
    break_hours: float
    billable_hours: float
    technician_count: int
    hourly_labor_rate: float
    time_on_site_total: float
    transport_mode: TransportBillingMode
    transport_total: float
    work_done_billable_total: float
    work_done_covered_total: float
    parts_billable_total: float
    parts_covered_total: float
    grand_total: float


class TechnicianSignoffPayload(BaseModel):
    technician_name: str
    signed_at: datetime
    signature_hash: str


class ClientSignoffPayload(BaseModel):
    client_name: str
    company: str
    position_title: str = ""
    signed_at: datetime
    signature_hash: str


class JobCardSubmissionRequest(BaseModel):
    id: Optional[str] = None
    job_card_no: str
    asset_id: str
    client_name: str
    erpnext_customer_id: str
    site_name: str = ""
    site_location: str
    system_type: str = "RO Plant"
    job_type: str = "Quarterly Preventive Service"
    urgency: str = "Normal"
    status: JobCardStatus = JobCardStatus.COMPLETED
    travel_milestones: list[TravelMilestonePayload] = Field(default_factory=list)
    pre_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    post_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    timer_sessions: list[TimerSessionPayload] = Field(default_factory=list)
    before_telemetry: TelemetrySnapshotPayload = Field(default_factory=TelemetrySnapshotPayload)
    after_telemetry: TelemetrySnapshotPayload = Field(default_factory=TelemetrySnapshotPayload)
    work_done_items: list[WorkDoneItemPayload] = Field(default_factory=list)
    parts_used: list[PartUsedItemPayload] = Field(default_factory=list)
    billing_config: BillingConfigPayload = Field(default_factory=BillingConfigPayload)
    technician_signoff: Optional[TechnicianSignoffPayload] = None
    client_signoff: Optional[ClientSignoffPayload] = None
    location: Optional[LocationSample] = None
    idempotency_key: str
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class ApproveJobCardRequest(BaseModel):
    client_signoff: Optional[ClientSignoffPayload] = None
    source_warehouse: str = "Main Depot - PURV"


class FilterUnitCreateRequest(BaseModel):
    unit_id: str
    unit_name: str
    media_type: str = "Filter Cartridge"
    service_interval_days: int = 90
    cycles_since_reset: int = 0
    rated_capacity_m3: float = Field(default=1000.0, gt=0.0)
    backwash_volume_threshold_m3: float = Field(default=120.0, gt=0.0)
    bed_volume_m3: float = Field(default=0.25, gt=0.0)
    nominal_flow_rate_m3h: float = Field(default=2.0, gt=0.0)
    max_turbidity_ntu: float = Field(default=1.0, gt=0.0)
    technology_type: str = "Sand_Multimedia"
    head_type: str = "MANUAL"
    auto_head_recommended_schedule: Optional[str] = None
    auto_head_configured_schedule: Optional[str] = None
    auto_head_last_checked_at: Optional[datetime] = None
    auto_head_check_interval_days: int = Field(default=14, ge=1)
    max_delta_p_bar: float = Field(default=1.5, gt=0.0)
    replacement_part_item_code: str = "PART-FILTER-MEDIA"


def compute_cost_breakdown(
    timer_sessions: list[TimerSessionPayload],
    work_done_items: list[WorkDoneItemPayload],
    parts_used: list[PartUsedItemPayload],
    billing_config: BillingConfigPayload,
) -> tuple[CostBreakdownPayload, list[dict[str, Any]], list[dict[str, Any]]]:
    """Authoritative billing calculation for Time on Site, Transport, Work Done, and Parts."""
    total_active_ms = sum(s.active_ms for s in timer_sessions)
    total_break_ms = sum(s.break_ms for s in timer_sessions)

    active_hours = round(total_active_ms / 3_600_000.0, 4)
    break_hours = round(total_break_ms / 3_600_000.0, 4)
    billable_hours = (
        round((total_active_ms + total_break_ms) / 3_600_000.0, 4)
        if billing_config.include_break_in_billing
        else active_hours
    )
    time_total = round(billable_hours * billing_config.technician_count * billing_config.hourly_labor_rate, 2)

    if billing_config.transport_mode == TransportBillingMode.ZONE_FLAT:
        transport_total = round(billing_config.zone_flat_rate, 2)
    elif billing_config.transport_mode == TransportBillingMode.DISTANCE:
        transport_total = round(billing_config.distance_km * billing_config.rate_per_km, 2)
    else:
        transport_total = round(billing_config.actual_receipt_cost, 2)

    work_billable = 0.0
    work_covered = 0.0
    normalized_work: list[dict[str, Any]] = []
    for item in work_done_items:
        gross = round(item.qty * item.unit_rate, 2)
        effectively_billable = item.is_billable and item.coverage_reason == CoverageReason.BILLABLE
        line_total = gross if effectively_billable else 0.0
        if effectively_billable:
            work_billable += gross
        else:
            work_covered += gross
        dumped = item.model_dump(mode="json")
        dumped["is_billable"] = effectively_billable
        dumped["line_total"] = line_total
        normalized_work.append(dumped)

    parts_billable = 0.0
    parts_covered = 0.0
    normalized_parts: list[dict[str, Any]] = []
    for part in parts_used:
        gross = round(part.qty * part.unit_rate, 2)
        effectively_billable = part.is_billable and part.coverage_reason == CoverageReason.BILLABLE
        line_total = gross if effectively_billable else 0.0
        if effectively_billable:
            parts_billable += gross
        else:
            parts_covered += gross
        dumped = part.model_dump(mode="json")
        dumped["is_billable"] = effectively_billable
        dumped["line_total"] = line_total
        normalized_parts.append(dumped)

    work_billable = round(work_billable, 2)
    work_covered = round(work_covered, 2)
    parts_billable = round(parts_billable, 2)
    parts_covered = round(parts_covered, 2)
    grand_total = round(time_total + transport_total + work_billable + parts_billable, 2)

    breakdown = CostBreakdownPayload(
        active_hours=active_hours,
        break_hours=break_hours,
        billable_hours=billable_hours,
        technician_count=billing_config.technician_count,
        hourly_labor_rate=billing_config.hourly_labor_rate,
        time_on_site_total=time_total,
        transport_mode=billing_config.transport_mode,
        transport_total=transport_total,
        work_done_billable_total=work_billable,
        work_done_covered_total=work_covered,
        parts_billable_total=parts_billable,
        parts_covered_total=parts_covered,
        grand_total=grand_total,
    )
    return breakdown, normalized_work, normalized_parts


class JobCardService:
    """Manages Job Card persistence, server-time/geo audits, and ERPNext Stock Entry & Sales Invoice creation."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        config: AuthConfig,
        frappe_sync: Optional[FrappeSyncAdapter] = None,
        chat_service: Optional[Any] = None,
    ) -> None:
        self.auth_service = auth_service
        self.db = db
        self.config = config
        self.frappe_sync = frappe_sync or FrappeSyncAdapter()
        self.chat_service = chat_service

    def _new_id(self, prefix: str) -> str:
        return f"{prefix}_{uuid.uuid4().hex[:12]}"

    def save_or_submit_job_card(
        self,
        session: dict[str, Any],
        req: JobCardSubmissionRequest,
    ) -> dict[str, Any]:
        self.auth_service.enforce_roles(session, {SubjectType.TECHNICIAN})
        now = ensure_utc(self.auth_service.now())

        # Idempotent deduplication: retries with the same idempotency_key never duplicate records
        existing = self.db.get_job_card_by_idempotency_key(req.idempotency_key)
        if existing:
            return {
                "job_card": existing,
                "deduplicated": True,
                "stock_entry": self.db.get_erpnext_stock_entry_for_job(existing["id"]),
                "sales_invoice": self.db.get_erpnext_sales_invoice_for_job(existing["id"]),
            }

        skew = evaluate_clock_skew(
            server_received_at=now,
            device_timestamp=req.device_timestamp,
            threshold_seconds=self.config.clock_skew_threshold_seconds,
            is_offline_queued=req.is_offline_queued,
        )

        geo_eval = None
        if req.location is not None:
            qr = self.db.get_asset_qr_by_asset_id(req.asset_id)
            if qr:
                geo_eval = evaluate_geofence(
                    lat=req.location.lat,
                    lng=req.location.lng,
                    accuracy_m=req.location.accuracy_m,
                    is_mock_location=req.location.is_mock_location,
                    site_lat=qr["site_lat"],
                    site_lng=qr["site_lng"],
                    geofence_radius_m=qr["geofence_radius_m"],
                    max_accuracy_m=self.config.max_gps_accuracy_m,
                )

        geo_flagged = bool(
            (req.location is not None and req.location.is_mock_location)
            or (geo_eval is not None and not geo_eval.within_geofence)
        )
        verification_status = (
            VerificationStatus.FLAGGED_REVIEW
            if (skew.clock_skew_flagged or geo_flagged)
            else VerificationStatus.VERIFIED
        )

        breakdown, norm_work, norm_parts = compute_cost_breakdown(
            timer_sessions=req.timer_sessions,
            work_done_items=req.work_done_items,
            parts_used=req.parts_used,
            billing_config=req.billing_config,
        )

        job_card_id = req.id or self._new_id("jc")
        record = {
            "id": job_card_id,
            "job_card_no": req.job_card_no,
            "asset_id": req.asset_id,
            "client_name": req.client_name,
            "erpnext_customer_id": req.erpnext_customer_id,
            "site_name": req.site_name,
            "site_location": req.site_location,
            "system_type": req.system_type,
            "job_type": req.job_type,
            "urgency": req.urgency,
            "status": req.status.value,
            "assigned_technician": session["subject_id"],
            "device_id": session.get("device_id"),
            "travel_milestones": [m.model_dump(mode="json") for m in req.travel_milestones],
            "pre_checklist": [c.model_dump(mode="json") for c in req.pre_checklist],
            "post_checklist": [c.model_dump(mode="json") for c in req.post_checklist],
            "timer_sessions": [t.model_dump(mode="json") for t in req.timer_sessions],
            "before_telemetry": req.before_telemetry.model_dump(mode="json"),
            "after_telemetry": req.after_telemetry.model_dump(mode="json"),
            "work_done_items": norm_work,
            "parts_used": norm_parts,
            "cost_breakdown": breakdown.model_dump(mode="json"),
            "technician_signoff": req.technician_signoff.model_dump(mode="json") if req.technician_signoff else None,
            "client_signoff": req.client_signoff.model_dump(mode="json") if req.client_signoff else None,
            "idempotency_key": req.idempotency_key,
            "device_timestamp": req.device_timestamp,
            "monotonic_elapsed_ms": req.monotonic_elapsed_ms,
            "server_received_at": now,
            "clock_skew_seconds": skew.clock_skew_seconds,
            "clock_skew_flagged": skew.clock_skew_flagged,
            "verification_status": verification_status.value,
            "updated_at": now,
        }
        saved = self.db.save_job_card(record)

        # Immutable audit trail entry (never drops valid work when skewed or off-site)
        self.db.append_audit_log(
            event_id=self._new_id("aud"),
            idempotency_key=f"jc:{req.idempotency_key}",
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=req.asset_id,
            action_type=AuditActionType.JOB_CARD_SUBMIT.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=req.location.lat if req.location else None,
            lng=req.location.lng if req.location else None,
            accuracy_m=req.location.accuracy_m if req.location else None,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            is_mock_location=req.location.is_mock_location if req.location else False,
            verification_status=verification_status.value,
            metadata={"job_card_id": saved["id"], "job_card_no": saved["job_card_no"], "status": saved["status"]},
        )

        if skew.clock_skew_flagged:
            self.db.append_audit_log(
                event_id=self._new_id("skew"),
                idempotency_key=f"jc_skew:{req.idempotency_key}",
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=req.asset_id,
                action_type=AuditActionType.CLOCK_SKEW_FLAGGED.value,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                server_received_at=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                lat=req.location.lat if req.location else None,
                lng=req.location.lng if req.location else None,
                accuracy_m=req.location.accuracy_m if req.location else None,
                distance_from_site_m=None,
                within_geofence=None,
                is_mock_location=req.location.is_mock_location if req.location else False,
                verification_status=VerificationStatus.FLAGGED_REVIEW.value,
                metadata={"job_card_id": saved["id"]},
            )

        if geo_flagged and geo_eval is not None and req.location is not None:
            self.db.append_audit_log(
                event_id=self._new_id("geo"),
                idempotency_key=f"jc_geo:{req.idempotency_key}",
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=req.asset_id,
                action_type=AuditActionType.GEO_MISMATCH.value,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                server_received_at=now,
                clock_skew_seconds=None,
                lat=req.location.lat,
                lng=req.location.lng,
                accuracy_m=req.location.accuracy_m,
                distance_from_site_m=geo_eval.distance_from_site_m,
                within_geofence=geo_eval.within_geofence,
                is_mock_location=req.location.is_mock_location,
                verification_status=VerificationStatus.FLAGGED_REVIEW.value,
                metadata={"job_card_id": saved["id"], "reason": geo_eval.reason},
            )

        stock_entry = None
        sales_invoice = None
        if req.status == JobCardStatus.COMPLETED:
            saved, stock_entry, sales_invoice = self._execute_erpnext_handoff(
                job_card=saved,
                source_warehouse=req.billing_config.source_warehouse,
                now=now,
            )

        self._emit_job_card_chat_event(saved, stock_entry, sales_invoice, now, suffix="submit")

        return {
            "job_card": saved,
            "deduplicated": False,
            "stock_entry": stock_entry,
            "sales_invoice": sales_invoice,
        }

    def approve_and_handoff(
        self,
        session: dict[str, Any],
        job_card_id: str,
        req: ApproveJobCardRequest,
    ) -> dict[str, Any]:
        self.auth_service.enforce_roles(session, {SubjectType.TECHNICIAN})
        now = ensure_utc(self.auth_service.now())
        job_card = self.db.get_job_card_by_id(job_card_id)
        if not job_card:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")

        if req.client_signoff is not None:
            job_card["client_signoff"] = req.client_signoff.model_dump(mode="json")
            job_card["updated_at"] = now
            job_card = self.db.save_job_card(job_card)

        updated, stock_entry, sales_invoice = self._execute_erpnext_handoff(
            job_card=job_card,
            source_warehouse=req.source_warehouse,
            now=now,
        )
        self._emit_job_card_chat_event(updated, stock_entry, sales_invoice, now, suffix="approve")
        return {
            "job_card": updated,
            "stock_entry": stock_entry,
            "sales_invoice": sales_invoice,
        }

    def _emit_job_card_chat_event(
        self,
        job_card: dict[str, Any],
        stock_entry: Optional[dict[str, Any]],
        sales_invoice: Optional[dict[str, Any]],
        now: datetime,
        suffix: str,
    ) -> None:
        if self.chat_service is None:
            return
        from .chat_service import ChatMessageKind

        cb = job_card.get("cost_breakdown", {}) or {}
        active_hrs = float(cb.get("active_hours") or 0.0)
        grand_total = float(cb.get("grand_total") or 0.0)
        erp_inv_id = sales_invoice.get("sales_invoice_id") if sales_invoice else job_card.get("erpnext_sales_invoice_id")
        erp_se_id = stock_entry.get("stock_entry_id") if stock_entry else job_card.get("erpnext_stock_entry_id")
        body = (
            f"Job Card {job_card['job_card_no']} [{job_card['status']}] — "
            f"{job_card['job_type']} • {active_hrs:.2f} hrs active • "
            f"{len(job_card.get('work_done_items', []))} work item(s) • "
            f"Total: ${grand_total:.2f}"
        )
        self.chat_service.emit_engine_chat_card(
            asset_id=job_card["asset_id"],
            job_card_id=job_card["id"],
            message_kind=ChatMessageKind.JOB_CARD_EVENT,
            body_text=body,
            occurred_at=now,
            idempotency_key=f"eng-jc-{job_card['id']}-{job_card['status']}-{suffix}",
            site_name=job_card.get("site_name") or job_card.get("site_location"),
            system_type=job_card.get("system_type"),
            structured_payload={
                "card_title": f"Job Card {job_card['job_card_no']} ({job_card['status']})",
                "job_card_id": job_card["id"],
                "job_card_no": job_card["job_card_no"],
                "status": job_card["status"],
                "job_type": job_card["job_type"],
                "active_hours": active_hrs,
                "work_done_count": len(job_card.get("work_done_items", [])),
                "parts_used_count": len(job_card.get("parts_used", [])),
                "billable_total": grand_total,
                "cost_breakdown": cb,
                "erpnext_stock_entry_id": erp_se_id,
                "erpnext_sales_invoice_id": erp_inv_id,
                "quick_action": "OPEN_JOB_CARD",
                "quick_action_label": "Open Job Card",
            },
        )

    def get_asset_data_sheet(self, session: dict[str, Any], asset_id: str) -> dict[str, Any]:
        self.auth_service.enforce_roles(session, {SubjectType.TECHNICIAN})
        qr = self.db.get_asset_qr_by_asset_id(asset_id)
        filter_units = self.db.list_filter_units(asset_id)
        previous_jobs = self.db.list_job_cards(asset_id=asset_id)
        latest_telemetry = previous_jobs[0]["after_telemetry"] if previous_jobs else {}
        return {
            "asset_id": asset_id,
            "site_name": qr["site_name"] if qr else "",
            "site_lat": qr["site_lat"] if qr else None,
            "site_lng": qr["site_lng"] if qr else None,
            "geofence_radius_m": qr["geofence_radius_m"] if qr else self.config.default_geofence_radius_m,
            "filter_units": filter_units,
            "previous_telemetry": latest_telemetry,
            "previous_service_count": len(previous_jobs),
            "server_time_utc": ensure_utc(self.auth_service.now()).isoformat(),
        }

    def _execute_erpnext_handoff(
        self,
        job_card: dict[str, Any],
        source_warehouse: str,
        now: datetime,
    ) -> tuple[dict[str, Any], Optional[dict[str, Any]], dict[str, Any]]:
        """Idempotently creates ERPNext Stock Entry (Material Issue), resets replaced filter units,
        and generates a Draft Sales Invoice (`docstatus = 0`)."""
        # 1. Reset filter/media unit counters linked to replaced parts or work items
        unit_ids_to_reset: set[str] = set()
        for part in job_card.get("parts_used", []):
            if part.get("resets_filter_unit_id"):
                unit_ids_to_reset.add(part["resets_filter_unit_id"])
        for work in job_card.get("work_done_items", []):
            if work.get("linked_filter_unit_id"):
                unit_ids_to_reset.add(work["linked_filter_unit_id"])
        for unit_id in unit_ids_to_reset:
            self.db.reset_filter_unit(unit_id, reset_at=now, job_card_id=job_card["id"])

        # 2. Stock Entry (Material Issue) if any parts/consumables were consumed
        stock_entry = self.db.get_erpnext_stock_entry_for_job(job_card["id"])
        parts_used = job_card.get("parts_used", [])
        if stock_entry is None and parts_used:
            stock_entry_id = self._new_id("MAT-STE")
            stock_payload = {
                "doctype": "Stock Entry",
                "name": stock_entry_id,
                "stock_entry_type": "Material Issue",
                "purpose": "Material Issue",
                "posting_date": now.strftime("%Y-%m-%d"),
                "custom_job_card_no": job_card["job_card_no"],
                "custom_asset_id": job_card["asset_id"],
                "items": [
                    {
                        "item_code": p["erpnext_item_code"],
                        "item_name": p["item_name"],
                        "qty": p["qty"],
                        "uom": p.get("uom", "Nos"),
                        "s_warehouse": source_warehouse,
                        "basic_rate": p["unit_rate"],
                        "custom_resets_filter_unit_id": p.get("resets_filter_unit_id"),
                    }
                    for p in parts_used
                ],
            }
            synced = self.frappe_sync.push_doctype("Stock Entry", stock_payload)
            stock_entry = self.db.save_erpnext_stock_entry(
                stock_entry_id=stock_entry_id,
                job_card_id=job_card["id"],
                warehouse=source_warehouse,
                payload=stock_payload,
                synced=synced,
                server_created_at=now,
            )

        # 3. Draft Sales Invoice (`docstatus = 0`) containing billable Time, Transport, Work Done & Parts
        sales_invoice = self.db.get_erpnext_sales_invoice_for_job(job_card["id"])
        if sales_invoice is None:
            breakdown = job_card.get("cost_breakdown", {})
            invoice_items: list[dict[str, Any]] = []

            time_total = float(breakdown.get("time_on_site_total", 0.0))
            billable_hours = float(breakdown.get("billable_hours", 0.0))
            tech_count = int(breakdown.get("technician_count", 1))
            hourly_rate = float(breakdown.get("hourly_labor_rate", 0.0))
            if time_total > 0:
                invoice_items.append(
                    {
                        "item_code": "SVC-TIME-ONSITE",
                        "item_name": f"On-Site Service Labor ({tech_count} tech x {billable_hours}h)",
                        "qty": round(billable_hours * tech_count, 4),
                        "uom": "Hour",
                        "rate": hourly_rate,
                        "amount": time_total,
                    }
                )

            transport_total = float(breakdown.get("transport_total", 0.0))
            if transport_total > 0:
                invoice_items.append(
                    {
                        "item_code": "SVC-TRANSPORT",
                        "item_name": f"Transport to Site ({breakdown.get('transport_mode', 'ZONE_FLAT')})",
                        "qty": 1,
                        "uom": "Trip",
                        "rate": transport_total,
                        "amount": transport_total,
                    }
                )

            for work in job_card.get("work_done_items", []):
                if work.get("is_billable") and float(work.get("line_total", 0.0)) > 0:
                    invoice_items.append(
                        {
                            "item_code": work.get("service_item_code", "SVC-WORK"),
                            "item_name": work["description"],
                            "qty": work["qty"],
                            "uom": "Nos",
                            "rate": work["unit_rate"],
                            "amount": work["line_total"],
                        }
                    )

            for part in parts_used:
                if part.get("is_billable") and float(part.get("line_total", 0.0)) > 0:
                    invoice_items.append(
                        {
                            "item_code": part["erpnext_item_code"],
                            "item_name": part["item_name"],
                            "qty": part["qty"],
                            "uom": part.get("uom", "Nos"),
                            "rate": part["unit_rate"],
                            "amount": part["line_total"],
                        }
                    )

            sales_invoice_id = self._new_id("ACC-SINV-DRAFT")
            grand_total = float(breakdown.get("grand_total", 0.0))
            invoice_payload = {
                "doctype": "Sales Invoice",
                "name": sales_invoice_id,
                "docstatus": 0,  # Draft Sales Invoice
                "customer": job_card["erpnext_customer_id"],
                "posting_date": now.strftime("%Y-%m-%d"),
                "custom_job_card_no": job_card["job_card_no"],
                "custom_asset_id": job_card["asset_id"],
                "items": invoice_items,
                "grand_total": grand_total,
            }
            synced_inv = self.frappe_sync.push_doctype("Sales Invoice", invoice_payload)
            sales_invoice = self.db.save_erpnext_sales_invoice(
                sales_invoice_id=sales_invoice_id,
                job_card_id=job_card["id"],
                customer_id=job_card["erpnext_customer_id"],
                grand_total=grand_total,
                payload=invoice_payload,
                synced=synced_inv,
                server_created_at=now,
            )

        updated = self.db.update_job_card_erpnext_links(
            job_card_id=job_card["id"],
            status=JobCardStatus.COMPLETED.value,
            stock_entry_id=stock_entry["stock_entry_id"] if stock_entry else None,
            sales_invoice_id=sales_invoice["sales_invoice_id"],
            updated_at=now,
        )
        assert updated is not None
        return updated, stock_entry, sales_invoice
