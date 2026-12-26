"""Job Card service, billing engine, audit stamping, and ERPNext Stock Entry + Draft Sales Invoice handoff."""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid
from pydantic import BaseModel, Field, field_validator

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
    PRE_CHECKLIST = "Pre_Checklist"
    EN_ROUTE = "En_Route"
    ARRIVED = "Arrived"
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


# Authoritative ERPNext Consumables & Parts base prices in KES (floor prices for dashboard adjustments)
DEFAULT_ERPNEXT_CONSUMABLE_CATALOG: list[dict[str, Any]] = [
    {"erpnext_item_code": "PART-PP-5M", "item_name": "5-Micron PP Sediment Cartridge (20\")", "uom": "Nos", "erp_unit_price": 1800.0},
    {"erpnext_item_code": "PART-GAC-20", "item_name": "Activated Carbon Block Cartridge (20\")", "uom": "Nos", "erp_unit_price": 3200.0},
    {"erpnext_item_code": "PART-MEM-4040", "item_name": "RO Membrane 4040 High-Rejection", "uom": "Nos", "erp_unit_price": 28500.0},
    {"erpnext_item_code": "PART-UV-55W", "item_name": "UV-C Sterilizer Lamp 55W", "uom": "Nos", "erp_unit_price": 6500.0},
    {"erpnext_item_code": "CHEM-ANTISCALE-20L", "item_name": "RO Antiscalant Chemical (20L Jerrycan)", "uom": "Can", "erp_unit_price": 14500.0},
    {"erpnext_item_code": "CHEM-CHLORINE-25KG", "item_name": "Calcium Hypochlorite 65% (25kg Drum)", "uom": "Drum", "erp_unit_price": 16800.0},
    {"erpnext_item_code": "PART-SOLENOID-24V", "item_name": "SS304 Solenoid Valve 24V", "uom": "Nos", "erp_unit_price": 5400.0},
    {"erpnext_item_code": "PART-SEAL-MILK", "item_name": "Food-Grade Milk ATM Dispense Valve Seal", "uom": "Nos", "erp_unit_price": 2400.0},
    {"erpnext_item_code": "PART-RESIN-25L", "item_name": "Cation Softener Resin (25L Bag)", "uom": "Bag", "erp_unit_price": 19500.0},
]


def get_erpnext_consumable_price_map() -> dict[str, float]:
    return {item["erpnext_item_code"]: float(item["erp_unit_price"]) for item in DEFAULT_ERPNEXT_CONSUMABLE_CATALOG}


class ChecklistItemPayload(BaseModel):
    id: str
    label: str
    category: str = "General"
    required: bool = True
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
    work_item_rate: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True
    coverage_reason: CoverageReason = CoverageReason.BILLABLE
    line_total: Optional[float] = None
    linked_filter_unit_id: Optional[str] = None
    linked_component_code: Optional[str] = None
    linked_prompt_id: Optional[str] = None
    out_of_bom_override: bool = False
    out_of_bom_reason: Optional[str] = None


class PartUsedItemPayload(BaseModel):
    erpnext_item_code: str
    item_name: str
    qty: float = Field(..., gt=0.0)
    uom: str = "Nos"
    unit_rate: float = Field(default=0.0, ge=0.0)
    erp_unit_price: Optional[float] = Field(default=None, ge=0.0)
    dashboard_unit_price: Optional[float] = Field(default=None, ge=0.0)
    upward_adjustment_amount: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True
    coverage_reason: CoverageReason = CoverageReason.BILLABLE
    line_total: Optional[float] = None
    resets_filter_unit_id: Optional[str] = None
    out_of_bom_override: bool = False
    out_of_bom_reason: Optional[str] = None


class BillingConfigPayload(BaseModel):
    currency: str = Field(default="KES", min_length=3, max_length=8)
    technician_count: int = Field(default=1, ge=1)
    technician_multiplier: float = Field(default=1.0, gt=0.0)
    hourly_labor_rate: float = Field(default=3500.0, ge=0.0)
    include_break_in_billing: bool = False
    break_billing_approval_note: Optional[str] = None
    transport_mode: TransportBillingMode = TransportBillingMode.ZONE_FLAT
    zone_flat_rate: float = Field(default=0.0, ge=0.0)
    distance_km: float = Field(default=0.0, ge=0.0)
    rate_per_km: float = Field(default=0.0, ge=0.0)
    actual_receipt_cost: float = Field(default=0.0, ge=0.0)
    transport_min_amount: Optional[float] = Field(default=None, ge=0.0)
    transport_max_amount: Optional[float] = Field(default=None, ge=0.0)
    transport_billed_amount: Optional[float] = Field(default=None, ge=0.0)
    transport_zone_ref: str = ""
    transport_admin_override: bool = False
    transport_override_reason: Optional[str] = None
    shared_trip_note: str = ""
    source_warehouse: str = "Main Depot - PURV"


class CostBreakdownPayload(BaseModel):
    currency: str = "KES"
    active_hours: float
    break_hours: float
    billable_hours: float
    technician_count: int
    technician_multiplier: float = 1.0
    hourly_labor_rate: float
    time_on_site_total: float
    transport_mode: TransportBillingMode
    transport_min_amount: Optional[float] = None
    transport_max_amount: Optional[float] = None
    transport_override_applied: bool = False
    transport_total: float
    work_done_billable_total: float
    work_done_covered_total: float
    parts_billable_total: float
    parts_covered_total: float
    additional_parts_billable_total: float = 0.0
    additional_parts_covered_total: float = 0.0
    delivery_billable_amount: float = 0.0
    consumables_erp_base_total: float = 0.0
    consumables_upward_adjustment_total: float = 0.0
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
    asset_id: Optional[str] = None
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
    pre_checklist_recommendation: str = ""
    post_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    post_checklist_recommendation: str = ""
    timer_sessions: list[TimerSessionPayload] = Field(default_factory=list)
    before_telemetry: TelemetrySnapshotPayload = Field(default_factory=TelemetrySnapshotPayload)
    after_telemetry: TelemetrySnapshotPayload = Field(default_factory=TelemetrySnapshotPayload)
    work_done_items: list[WorkDoneItemPayload] = Field(default_factory=list)
    linked_prompt_ids: list[str] = Field(default_factory=list)
    parts_used: list[PartUsedItemPayload] = Field(default_factory=list)
    billing_config: BillingConfigPayload = Field(default_factory=BillingConfigPayload)
    technician_signoff: Optional[TechnicianSignoffPayload] = None
    client_signoff: Optional[ClientSignoffPayload] = None
    location: Optional[LocationSample] = None
    idempotency_key: str
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class DashboardDispatchJobCardRequest(BaseModel):
    id: Optional[str] = None
    job_card_no: Optional[str] = None
    asset_id: Optional[str] = None
    client_name: str = Field(..., min_length=1)
    erpnext_customer_id: str = Field(default="CUST-GENERAL")
    site_name: str = ""
    site_location: str = Field(..., min_length=1)
    system_type: str = "RO Plant"
    job_type: str = "Quarterly Preventive Service"
    urgency: str = "Normal"
    assigned_technician: str = Field(..., min_length=1)
    assigned_technicians: list[str] = Field(default_factory=list)
    scheduled_at: Optional[datetime] = None
    pre_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    pre_checklist_recommendation: str = ""
    post_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    post_checklist_recommendation: str = ""
    work_done_items: list[WorkDoneItemPayload] = Field(default_factory=list)
    linked_prompt_ids: list[str] = Field(default_factory=list)
    parts_used: list[PartUsedItemPayload] = Field(default_factory=list)
    billing_config: BillingConfigPayload = Field(default_factory=BillingConfigPayload)
    estimated_active_hours: float = Field(default=0.0, ge=0.0)
    idempotency_key: Optional[str] = None

    @field_validator("scheduled_at", mode="before")
    @classmethod
    def _coerce_scheduled_at(cls, value: Any) -> Any:
        if value is None or isinstance(value, datetime):
            return value
        if isinstance(value, str):
            trimmed = value.strip()
            if not trimmed:
                return None
            try:
                return datetime.fromisoformat(trimmed.replace("Z", "+00:00"))
            except ValueError:
                # Legacy human display labels (e.g. "Today, 10:00 EAT") fall back to server UTC now
                return None
        return value


class UpdateChecklistsRequest(BaseModel):
    pre_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    post_checklist: list[ChecklistItemPayload] = Field(default_factory=list)
    pre_checklist_recommendation: Optional[str] = None
    post_checklist_recommendation: Optional[str] = None


class UpdateBillingRulesRequest(BaseModel):
    billing_config: BillingConfigPayload
    work_done_items: Optional[list[WorkDoneItemPayload]] = None
    parts_used: Optional[list[PartUsedItemPayload]] = None


class AssignJobCardRequest(BaseModel):
    assigned_technician: str = Field(..., min_length=1)
    assigned_technicians: list[str] = Field(default_factory=list)


class ResetJobCardsRequest(BaseModel):
    """Resets target Job Cards (or all existing Job Cards when job_card_ids is empty) back to Assigned."""

    job_card_ids: list[str] = Field(default_factory=list)
    clear_work_done_and_parts: bool = True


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
    *,
    is_admin: bool = False,
    erp_price_catalog: Optional[dict[str, float]] = None,
    additional_parts_billable_total: float = 0.0,
    additional_parts_covered_total: float = 0.0,
    delivery_billable_amount: float = 0.0,
    authoritative_work_done_override: Optional[tuple[float, float]] = None,
) -> tuple[CostBreakdownPayload, list[dict[str, Any]], list[dict[str, Any]]]:
    """Authoritative billing calculation for Time on Site, Transport (with range enforcement),
    Work Done, and Consumables/Parts (ERPNext base + upward-only Dashboard adjustment)."""
    total_active_ms = sum(s.active_ms for s in timer_sessions)
    total_break_ms = sum(s.break_ms for s in timer_sessions)

    active_hours = round(total_active_ms / 3_600_000.0, 4)
    break_hours = round(total_break_ms / 3_600_000.0, 4)
    billable_hours = (
        round((total_active_ms + total_break_ms) / 3_600_000.0, 4)
        if billing_config.include_break_in_billing
        else active_hours
    )
    multiplier = float(billing_config.technician_multiplier or 1.0)
    time_total = round(
        billable_hours * billing_config.technician_count * multiplier * billing_config.hourly_labor_rate,
        2,
    )

    if billing_config.transport_billed_amount is not None:
        transport_total = round(billing_config.transport_billed_amount, 2)
    elif billing_config.transport_mode == TransportBillingMode.ZONE_FLAT:
        transport_total = round(billing_config.zone_flat_rate, 2)
    elif billing_config.transport_mode == TransportBillingMode.DISTANCE:
        transport_total = round(billing_config.distance_km * billing_config.rate_per_km, 2)
    else:
        transport_total = round(billing_config.actual_receipt_cost, 2)

    # Enforce transport range [transport_min_amount, transport_max_amount]
    t_min = billing_config.transport_min_amount
    t_max = billing_config.transport_max_amount
    transport_override_applied = False
    if t_min is not None and t_max is not None:
        if t_min > t_max:
            raise AuthServiceError(
                422,
                "INVALID_TRANSPORT_RANGE",
                f"transport_min_amount ({t_min:.2f}) cannot exceed transport_max_amount ({t_max:.2f})",
                details={"transport_min_amount": t_min, "transport_max_amount": t_max},
            )
        if transport_total < t_min - 1e-6 or transport_total > t_max + 1e-6:
            if billing_config.transport_admin_override and is_admin:
                transport_override_applied = True
            else:
                raise AuthServiceError(
                    422,
                    "TRANSPORT_OUT_OF_RANGE",
                    f"Transport amount ({billing_config.currency} {transport_total:,.2f}) is outside allowed range "
                    f"[{t_min:,.2f}, {t_max:,.2f}] and requires explicit Admin override",
                    details={
                        "transport_billed_amount": transport_total,
                        "transport_min_amount": t_min,
                        "transport_max_amount": t_max,
                    },
                )

    work_billable = 0.0
    work_covered = 0.0
    normalized_work: list[dict[str, Any]] = []
    for item in work_done_items:
        effective_rate = item.work_item_rate if item.work_item_rate is not None else item.unit_rate
        gross = round(item.qty * effective_rate, 2)
        effectively_billable = item.is_billable and item.coverage_reason == CoverageReason.BILLABLE
        line_total = gross if effectively_billable else 0.0
        if effectively_billable:
            work_billable += gross
        else:
            work_covered += gross
        dumped = item.model_dump(mode="json")
        dumped["unit_rate"] = effective_rate
        dumped["work_item_rate"] = effective_rate
        dumped["is_billable"] = effectively_billable
        dumped["line_total"] = line_total
        normalized_work.append(dumped)

    parts_billable = 0.0
    parts_covered = 0.0
    consumables_erp_base_total = 0.0
    consumables_upward_adj_total = 0.0
    normalized_parts: list[dict[str, Any]] = []
    catalog = erp_price_catalog if erp_price_catalog is not None else get_erpnext_consumable_price_map()
    for part in parts_used:
        catalog_price = catalog.get(part.erpnext_item_code)
        has_explicit_erp_floor = part.erp_unit_price is not None or (
            catalog_price is not None and part.dashboard_unit_price is not None
        )
        erp_price = (
            float(part.erp_unit_price)
            if part.erp_unit_price is not None
            else (float(catalog_price) if catalog_price is not None and part.dashboard_unit_price is not None else float(part.unit_rate))
        )
        dashboard_price = (
            float(part.dashboard_unit_price)
            if part.dashboard_unit_price is not None
            else float(part.unit_rate if part.unit_rate > 0 or not has_explicit_erp_floor else erp_price)
        )
        if has_explicit_erp_floor and dashboard_price < erp_price - 1e-6:
            raise AuthServiceError(
                422,
                "CONSUMABLE_PRICE_BELOW_ERP",
                f"Dashboard price ({billing_config.currency} {dashboard_price:,.2f}) for {part.erpnext_item_code} "
                f"cannot be lower than ERPNext unit price ({billing_config.currency} {erp_price:,.2f})",
                details={
                    "erpnext_item_code": part.erpnext_item_code,
                    "erp_unit_price": erp_price,
                    "dashboard_unit_price": dashboard_price,
                },
            )
        upward_adj = round(max(0.0, dashboard_price - erp_price), 2)
        gross = round(part.qty * dashboard_price, 2)
        effectively_billable = part.is_billable and part.coverage_reason == CoverageReason.BILLABLE
        line_total = gross if effectively_billable else 0.0
        if effectively_billable:
            parts_billable += gross
            consumables_erp_base_total += round(part.qty * erp_price, 2)
            consumables_upward_adj_total += round(part.qty * upward_adj, 2)
        else:
            parts_covered += gross
        dumped = part.model_dump(mode="json")
        dumped["erp_unit_price"] = round(erp_price, 2)
        dumped["dashboard_unit_price"] = round(dashboard_price, 2)
        dumped["upward_adjustment_amount"] = upward_adj
        dumped["unit_rate"] = round(dashboard_price, 2)
        dumped["is_billable"] = effectively_billable
        dumped["line_total"] = line_total
        normalized_parts.append(dumped)

    if authoritative_work_done_override is not None:
        work_billable = round(max(0.0, float(authoritative_work_done_override[0])), 2)
        work_covered = round(max(0.0, float(authoritative_work_done_override[1])), 2)
    else:
        work_billable = round(work_billable, 2)
        work_covered = round(work_covered, 2)
    parts_billable = round(parts_billable, 2)
    parts_covered = round(parts_covered, 2)
    consumables_erp_base_total = round(consumables_erp_base_total, 2)
    consumables_upward_adj_total = round(consumables_upward_adj_total, 2)
    add_parts_billable = round(max(0.0, float(additional_parts_billable_total)), 2)
    add_parts_covered = round(max(0.0, float(additional_parts_covered_total)), 2)
    delivery_fee = round(max(0.0, float(delivery_billable_amount)), 2)
    grand_total = round(
        time_total + transport_total + work_billable + parts_billable + add_parts_billable + delivery_fee,
        2,
    )

    breakdown = CostBreakdownPayload(
        currency=billing_config.currency or "KES",
        active_hours=active_hours,
        break_hours=break_hours,
        billable_hours=billable_hours,
        technician_count=billing_config.technician_count,
        technician_multiplier=multiplier,
        hourly_labor_rate=billing_config.hourly_labor_rate,
        time_on_site_total=time_total,
        transport_mode=billing_config.transport_mode,
        transport_min_amount=t_min,
        transport_max_amount=t_max,
        transport_override_applied=transport_override_applied,
        transport_total=transport_total,
        work_done_billable_total=work_billable,
        work_done_covered_total=work_covered,
        parts_billable_total=parts_billable,
        parts_covered_total=parts_covered,
        additional_parts_billable_total=add_parts_billable,
        additional_parts_covered_total=add_parts_covered,
        delivery_billable_amount=delivery_fee,
        consumables_erp_base_total=consumables_erp_base_total,
        consumables_upward_adjustment_total=consumables_upward_adj_total,
        grand_total=grand_total,
    )
    return breakdown, normalized_work, normalized_parts


class JobCardService:
    """Manages Job Card persistence, dashboard dispatch, billing rules, realtime sync,
    server-time/geo audits, and ERPNext Stock Entry & Sales Invoice creation."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        config: AuthConfig,
        frappe_sync: Optional[FrappeSyncAdapter] = None,
        chat_service: Optional[Any] = None,
        realtime_hub: Optional[Any] = None,
    ) -> None:
        self.auth_service = auth_service
        self.db = db
        self.config = config
        self.frappe_sync = frappe_sync or FrappeSyncAdapter()
        self.chat_service = chat_service
        self.realtime_hub = realtime_hub

    def _new_id(self, prefix: str) -> str:
        return f"{prefix}_{uuid.uuid4().hex[:12]}"

    def _compute_part_order_and_delivery_totals(self, job_card_id: str) -> tuple[float, float, float]:
        """Sums approved additional parts (billable vs covered) and arrived part delivery fees."""
        items = self.db.list_part_order_items(job_card_id)
        timers = self.db.list_delivery_timers(job_card_id)
        add_billable = 0.0
        add_covered = 0.0
        for line in items:
            if (
                line.get("origin_type") == "ADDITIONAL_REQUESTED"
                and line.get("approval_status") == "APPROVED"
            ):
                gross = round(float(line.get("qty") or 0.0) * float(line.get("dashboard_unit_price") or 0.0), 2)
                if line.get("is_billable") and line.get("coverage_type") == "Billable":
                    add_billable += gross
                else:
                    add_covered += gross
        delivery_fee = round(
            sum(
                float(t.get("delivery_billable_amount") or 0.0)
                for t in timers
                if t.get("timer_status") == "ARRIVED_AT_SITE"
            ),
            2,
        )
        return round(add_billable, 2), round(add_covered, 2), delivery_fee

    def _compute_authoritative_work_done_override(self, job_card_id: str) -> Optional[tuple[float, float]]:
        items = self.db.list_work_done_items(job_card_id)
        if not items:
            return None
        from .work_done_service import compute_authoritative_work_done_totals

        billable, covered, _ = compute_authoritative_work_done_totals(items)
        return billable, covered

    def _publish_realtime(
        self,
        event_type: str,
        job_card: dict[str, Any],
        extra_payload: Optional[dict[str, Any]] = None,
        now: Optional[datetime] = None,
    ) -> Optional[dict[str, Any]]:
        if self.realtime_hub is None:
            return None
        from .realtime import RealtimeEventType

        payload = {
            "job_card": job_card,
            **(extra_payload or {}),
        }
        return self.realtime_hub.publish(
            event_type=RealtimeEventType(event_type),
            job_card_id=job_card["id"],
            asset_id=job_card.get("asset_id"),
            channel_id=job_card.get("channel_id"),
            target_technicians=list(job_card.get("assigned_technicians") or [job_card["assigned_technician"]]),
            payload=payload,
            occurred_at=now,
        )

    def _ensure_channel_for_job_card(
        self,
        job_card: dict[str, Any],
    ) -> Optional[dict[str, Any]]:
        if self.chat_service is None:
            return None
        asset_id = job_card.get("asset_id")
        if asset_id:
            return self.chat_service.ensure_channel_for_asset(
                asset_id=asset_id,
                site_name=job_card.get("site_name") or job_card.get("site_location"),
                system_type=job_card.get("system_type"),
            )
        members = list(job_card.get("assigned_technicians") or [])
        if job_card.get("assigned_technician") and job_card["assigned_technician"] not in members:
            members.insert(0, job_card["assigned_technician"])
        return self.chat_service.ensure_channel_for_job_card(
            job_card_id=job_card["id"],
            job_card_no=job_card["job_card_no"],
            assigned_members=members,
            site_name=job_card.get("site_name") or job_card.get("site_location"),
            system_type=job_card.get("system_type"),
        )

    def dispatch_job_card_from_dashboard(
        self,
        req: DashboardDispatchJobCardRequest,
        dispatched_by: str = "admin",
    ) -> dict[str, Any]:
        """Creates & dispatches a Job Card from the Dashboard, routing either to
        `#asset-<asset_id>` (with a Job Card thread) or creating a standalone `#job-<job_card_no>`
        channel when `asset_id` is None, enforcing transport range & upward-only consumable pricing,
        and broadcasting `JOB_CARD_CREATED` + `JOB_CARD_ASSIGNED` in real time."""
        now = ensure_utc(self.auth_service.now())
        idem = req.idempotency_key or f"dispatch-{uuid.uuid4().hex[:12]}"
        existing = self.db.get_job_card_by_idempotency_key(idem)
        if existing:
            channel = self.db.get_chat_channel(existing["channel_id"]) if existing.get("channel_id") else None
            return {
                "job_card": existing,
                "channel": channel,
                "deduplicated": True,
                "events": [],
            }

        normalized_asset_id = req.asset_id.strip() if isinstance(req.asset_id, str) and req.asset_id.strip() else None
        job_card_id = req.id or self._new_id("jc")
        job_card_no = (
            req.job_card_no.strip()
            if req.job_card_no and req.job_card_no.strip()
            else f"JC-{now.strftime('%Y%m%d')}-{uuid.uuid4().hex[:4].upper()}"
        )
        channel_scope = "ASSET" if normalized_asset_id else "JOB_CARD"
        channel_id = f"asset-{normalized_asset_id}" if normalized_asset_id else f"job-{job_card_no}"

        assigned_techs = [t.strip() for t in req.assigned_technicians if t and t.strip()]
        primary_tech = req.assigned_technician.strip()
        if primary_tech not in assigned_techs:
            assigned_techs.insert(0, primary_tech)

        seed_timers = (
            [TimerSessionPayload(active_ms=int(round(req.estimated_active_hours * 3_600_000)))]
            if req.estimated_active_hours > 0
            else []
        )

        # Merge any linked_prompt_ids not already represented in req.work_done_items
        # using authoritative billable KES templates from admin_filter_decision.
        effective_work_items = list(req.work_done_items)
        referenced_prompt_ids: list[str] = []
        seen_prompt_ids: set[str] = set()
        for w in effective_work_items:
            pid = (w.linked_prompt_id or "").strip()
            if pid and pid not in seen_prompt_ids:
                seen_prompt_ids.add(pid)
                referenced_prompt_ids.append(pid)

        if req.linked_prompt_ids:
            from .admin_filter_decision import build_billable_work_done_template_for_prompt

            for raw_pid in req.linked_prompt_ids:
                pid = str(raw_pid or "").strip()
                if not pid or pid in seen_prompt_ids:
                    continue
                prompt_rec = self.db.get_admin_action_prompt(pid)
                if not prompt_rec:
                    continue
                seen_prompt_ids.add(pid)
                referenced_prompt_ids.append(pid)
                tmpl = build_billable_work_done_template_for_prompt(prompt_rec)
                effective_work_items.append(
                    WorkDoneItemPayload(
                        id=f"wdi-prm-{uuid.uuid4().hex[:8]}",
                        description=tmpl["title"],
                        category=tmpl["category"],
                        service_item_code=tmpl["service_item_code"],
                        qty=float(tmpl["qty"]),
                        unit_rate=float(tmpl["suggested_rate_kes"]),
                        work_item_rate=float(tmpl["suggested_rate_kes"]),
                        is_billable=bool(tmpl["is_billable"]),
                        coverage_reason=CoverageReason.BILLABLE,
                        linked_filter_unit_id=tmpl.get("linked_filter_unit_id"),
                        linked_prompt_id=pid,
                    )
                )

        bom_warnings = self._enforce_parts_asset_bom_guardrail(normalized_asset_id, req.parts_used)
        breakdown, norm_work, norm_parts = compute_cost_breakdown(
            timer_sessions=seed_timers,
            work_done_items=effective_work_items,
            parts_used=req.parts_used,
            billing_config=req.billing_config,
            is_admin=True,
        )

        record = {
            "id": job_card_id,
            "job_card_no": job_card_no,
            "asset_id": normalized_asset_id,
            "channel_id": channel_id,
            "channel_scope": channel_scope,
            "client_name": req.client_name,
            "erpnext_customer_id": req.erpnext_customer_id,
            "site_name": req.site_name or req.site_location,
            "site_location": req.site_location,
            "system_type": req.system_type,
            "job_type": req.job_type,
            "urgency": req.urgency,
            "status": JobCardStatus.ASSIGNED.value,
            "assigned_technician": primary_tech,
            "assigned_technicians": assigned_techs,
            "scheduled_at": req.scheduled_at,
            "device_id": None,
            "travel_milestones": [],
            "pre_checklist": [c.model_dump(mode="json") for c in req.pre_checklist],
            "pre_checklist_recommendation": req.pre_checklist_recommendation.strip(),
            "post_checklist": [c.model_dump(mode="json") for c in req.post_checklist],
            "post_checklist_recommendation": req.post_checklist_recommendation.strip(),
            "timer_sessions": [t.model_dump(mode="json") for t in seed_timers],
            "before_telemetry": {},
            "after_telemetry": {},
            "work_done_items": norm_work,
            "parts_used": norm_parts,
            "billing_config": req.billing_config.model_dump(mode="json"),
            "cost_breakdown": breakdown.model_dump(mode="json"),
            "technician_signoff": None,
            "client_signoff": None,
            "idempotency_key": idem,
            "device_timestamp": now,
            "monotonic_elapsed_ms": 0,
            "server_received_at": now,
            "clock_skew_seconds": 0.0,
            "clock_skew_flagged": False,
            "verification_status": VerificationStatus.VERIFIED.value,
            "updated_at": now,
        }
        saved = self.db.save_job_card(record)

        # Stage dispatched Work Done items directly into job_work_done_items (PRE_DEPARTURE_BASELINE)
        # so Step 5/7 WorkDoneOrdersSection and photo-gated alert remediation see them immediately.
        staged_work_done_items: list[dict[str, Any]] = []
        for idx, wd in enumerate(norm_work):
            desc = str(wd.get("description") or "").strip()
            if not desc:
                continue
            wd_id = str(wd.get("id") or f"wdi-disp-{job_card_id}-{idx}")
            cov_val = str(wd.get("coverage_reason") or "Billable")
            rate_val = float(wd.get("unit_rate") or 0.0)
            line_tot = float(wd.get("line_total") or 0.0)
            staged_item, _ = self.db.create_work_done_item(
                {
                    "work_item_id": wd_id,
                    "idempotency_key": f"dispatch-wd:{job_card_id}:{idx}:{wd_id}",
                    "job_card_id": job_card_id,
                    "asset_id": normalized_asset_id,
                    "channel_id": channel_id,
                    "origin_type": "PRE_DEPARTURE_BASELINE",
                    "lock_state": "DRAFT",
                    "approval_status": "NOT_REQUIRED",
                    "title": desc,
                    "description": desc,
                    "category": str(wd.get("category") or "Service"),
                    "service_item_code": str(wd.get("service_item_code") or "SVC-WORK"),
                    "qty": float(wd.get("qty") or 1.0),
                    "unit_rate": round(rate_val, 2),
                    "is_billable": bool(wd.get("is_billable", True)),
                    "coverage_type": cov_val if cov_val in {"Billable", "Warranty", "AMC", "Goodwill"} else "Billable",
                    "line_total": round(line_tot, 2),
                    "completion_status": "PENDING",
                    "linked_prompt_id": wd.get("linked_prompt_id"),
                    "linked_filter_unit_id": wd.get("linked_filter_unit_id"),
                    "created_at": now,
                    "updated_at": now,
                }
            )
            staged_work_done_items.append(staged_item)

        # Link all bundled Filter Alerts to this Job Card (status = JOB_CARD_CREATED)
        linked_prompts: list[dict[str, Any]] = []
        for pid in referenced_prompt_ids:
            updated_prm = self.db.update_admin_prompt_status(
                prompt_id=pid,
                status="JOB_CARD_CREATED",
                updated_at=now,
                linked_job_card_id=job_card_id,
                follow_up_outcome="SERVICE_APPROVED",
                clear_next_reminder=True,
                feedback_entry={
                    "timestamp": now.isoformat(),
                    "outcome": "DISPATCHED_TO_JOB_CARD",
                    "job_card_id": job_card_id,
                    "job_card_no": job_card_no,
                    "feedback": f"Bundled as billable Work Done item on Job Card {job_card_no}.",
                },
            )
            if updated_prm is not None:
                linked_prompts.append(updated_prm)

        channel = self._ensure_channel_for_job_card(saved)
        self._emit_job_card_chat_event(saved, None, None, now, suffix="dispatch")

        events: list[dict[str, Any]] = []
        ev_created = self._publish_realtime(
            "JOB_CARD_CREATED",
            saved,
            extra_payload={"channel": channel, "dispatched_by": dispatched_by},
            now=now,
        )
        if ev_created:
            events.append(ev_created)
        ev_assigned = self._publish_realtime(
            "JOB_CARD_ASSIGNED",
            saved,
            extra_payload={
                "assigned_technician": primary_tech,
                "assigned_technicians": assigned_techs,
                "channel": channel,
            },
            now=now,
        )
        if ev_assigned:
            events.append(ev_assigned)

        return {
            "job_card": saved,
            "channel": channel,
            "deduplicated": False,
            "events": events,
            "bom_warnings": bom_warnings,
            "staged_work_done_items": staged_work_done_items,
            "linked_prompts": linked_prompts,
            "server_time_utc": now.isoformat(),
        }

    def _enforce_parts_asset_bom_guardrail(
        self,
        asset_id: Optional[str],
        parts: list[PartUsedItemPayload],
    ) -> list[str]:
        """Prevents assigning consumables that do not belong to the linked Asset's BOM
        unless an explicit audited out_of_bom_override + reason is provided."""
        if not asset_id or not parts:
            return []
        from .asset_bom_guardrail import build_asset_bom_guardrail, validate_part_against_asset_bom

        guardrail = build_asset_bom_guardrail(self.db, asset_id)
        if not guardrail.get("has_bom"):
            return []

        warnings: list[str] = []
        allowed_codes = [c["erpnext_item_code"] for c in guardrail.get("components") or []]
        for part in parts:
            check = validate_part_against_asset_bom(
                self.db,
                asset_id,
                part.erpnext_item_code,
                item_name=part.item_name,
                qty=part.qty,
                guardrail=guardrail,
            )
            if not check["is_on_asset_bom"]:
                if not part.out_of_bom_override:
                    raise AuthServiceError(
                        422,
                        "BOM_ITEM_MISMATCH",
                        f"Consumable '{part.item_name}' ({part.erpnext_item_code}) is not in Asset {asset_id}'s assigned BOM. "
                        f"Select an assigned Asset BOM item or enable Out-of-BOM Override with a reason.",
                        details={
                            "asset_id": asset_id,
                            "erpnext_item_code": part.erpnext_item_code,
                            "allowed_bom_codes": allowed_codes,
                        },
                    )
                if not (part.out_of_bom_reason or "").strip():
                    raise AuthServiceError(
                        422,
                        "OUT_OF_BOM_REASON_REQUIRED",
                        f"Provide a short audit reason for adding out-of-BOM item '{part.item_name}' ({part.erpnext_item_code}) to Asset {asset_id}.",
                        details={
                            "asset_id": asset_id,
                            "erpnext_item_code": part.erpnext_item_code,
                        },
                    )
                warnings.append(
                    f"Out-of-BOM override approved for {part.erpnext_item_code} ({part.item_name}): {part.out_of_bom_reason.strip()}"
                )
            elif check["warning"]:
                warnings.append(str(check["warning"]))
        return warnings

    def update_job_card_checklists(
        self,
        job_card_id: str,
        req: UpdateChecklistsRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth_service.now())
        job_card = self.db.get_job_card_by_id(job_card_id)
        if not job_card:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        job_card["pre_checklist"] = [c.model_dump(mode="json") for c in req.pre_checklist]
        job_card["post_checklist"] = [c.model_dump(mode="json") for c in req.post_checklist]
        if req.pre_checklist_recommendation is not None:
            job_card["pre_checklist_recommendation"] = req.pre_checklist_recommendation.strip()
        if req.post_checklist_recommendation is not None:
            job_card["post_checklist_recommendation"] = req.post_checklist_recommendation.strip()
        job_card["updated_at"] = now
        saved = self.db.save_job_card(job_card)
        ev = self._publish_realtime(
            "CHECKLIST_UPDATED",
            saved,
            extra_payload={
                "pre_checklist": saved["pre_checklist"],
                "pre_checklist_recommendation": saved.get("pre_checklist_recommendation", ""),
                "post_checklist": saved["post_checklist"],
                "post_checklist_recommendation": saved.get("post_checklist_recommendation", ""),
            },
            now=now,
        )
        return {"job_card": saved, "event": ev, "server_time_utc": now.isoformat()}

    def update_job_card_billing_rules(
        self,
        job_card_id: str,
        req: UpdateBillingRulesRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth_service.now())
        job_card = self.db.get_job_card_by_id(job_card_id)
        if not job_card:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")

        timers = [TimerSessionPayload.model_validate(t) for t in job_card.get("timer_sessions", [])]
        work_items = (
            req.work_done_items
            if req.work_done_items is not None
            else [WorkDoneItemPayload.model_validate(w) for w in job_card.get("work_done_items", [])]
        )
        part_items = (
            req.parts_used
            if req.parts_used is not None
            else [PartUsedItemPayload.model_validate(p) for p in job_card.get("parts_used", [])]
        )

        bom_warnings = self._enforce_parts_asset_bom_guardrail(job_card.get("asset_id"), part_items)
        add_billable, add_covered, deliv_fee = self._compute_part_order_and_delivery_totals(job_card["id"])
        work_override = self._compute_authoritative_work_done_override(job_card["id"])
        breakdown, norm_work, norm_parts = compute_cost_breakdown(
            timer_sessions=timers,
            work_done_items=work_items,
            parts_used=part_items,
            billing_config=req.billing_config,
            is_admin=True,
            additional_parts_billable_total=add_billable,
            additional_parts_covered_total=add_covered,
            delivery_billable_amount=deliv_fee,
            authoritative_work_done_override=work_override,
        )
        job_card["billing_config"] = req.billing_config.model_dump(mode="json")
        job_card["work_done_items"] = norm_work
        job_card["parts_used"] = norm_parts
        job_card["cost_breakdown"] = breakdown.model_dump(mode="json")
        job_card["updated_at"] = now
        saved = self.db.save_job_card(job_card)
        ev = self._publish_realtime(
            "BILLING_RULES_UPDATED",
            saved,
            extra_payload={
                "billing_config": saved["billing_config"],
                "cost_breakdown": saved["cost_breakdown"],
                "work_done_items": saved["work_done_items"],
                "parts_used": saved["parts_used"],
                "bom_warnings": bom_warnings,
            },
            now=now,
        )
        return {
            "job_card": saved,
            "event": ev,
            "bom_warnings": bom_warnings,
            "server_time_utc": now.isoformat(),
        }

    def assign_job_card(
        self,
        job_card_id: str,
        req: AssignJobCardRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth_service.now())
        job_card = self.db.get_job_card_by_id(job_card_id)
        if not job_card:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        techs = [t.strip() for t in req.assigned_technicians if t and t.strip()]
        primary = req.assigned_technician.strip()
        if primary not in techs:
            techs.insert(0, primary)
        job_card["assigned_technician"] = primary
        job_card["assigned_technicians"] = techs
        job_card["updated_at"] = now
        saved = self.db.save_job_card(job_card)
        channel = self._ensure_channel_for_job_card(saved)
        ev = self._publish_realtime(
            "JOB_CARD_ASSIGNED",
            saved,
            extra_payload={
                "assigned_technician": primary,
                "assigned_technicians": techs,
                "channel": channel,
            },
            now=now,
        )
        return {"job_card": saved, "channel": channel, "event": ev, "server_time_utc": now.isoformat()}

    def reset_job_cards_to_assigned(
        self,
        req: Optional[ResetJobCardsRequest] = None,
    ) -> dict[str, Any]:
        """Resets existing Job Cards back to Assigned status, clearing travel, timers,
        checklist checks, telemetry, sign-offs, part orders, work done orders, and ERPNext docs."""
        effective = req or ResetJobCardsRequest()
        now = ensure_utc(self.auth_service.now())
        if effective.job_card_ids:
            targets = [
                jc
                for jc_id in effective.job_card_ids
                if (jc := self.db.get_job_card_by_id(jc_id)) is not None
            ]
        else:
            targets = self.db.list_job_cards()

        reset_cards: list[dict[str, Any]] = []
        cleared_counts: dict[str, dict[str, int]] = {}
        for jc in targets:
            cleared_counts[jc["id"]] = self.db.reset_job_card_related_records(jc["id"])

            pre_list = [
                {**item, "checked": False, "note": ""}
                for item in (jc.get("pre_checklist") or [])
                if isinstance(item, dict)
            ]
            post_list = [
                {**item, "checked": False, "note": ""}
                for item in (jc.get("post_checklist") or [])
                if isinstance(item, dict)
            ]

            billing_cfg = BillingConfigPayload(**(jc.get("billing_config") or {}))
            work_items = [] if effective.clear_work_done_and_parts else list(jc.get("work_done_items") or [])
            parts_used = [] if effective.clear_work_done_and_parts else list(jc.get("parts_used") or [])
            breakdown, normalized_work, normalized_parts = compute_cost_breakdown(
                timer_sessions=[],
                work_done_items=[WorkDoneItemPayload(**w) for w in work_items],
                parts_used=[PartUsedItemPayload(**p) for p in parts_used],
                billing_config=billing_cfg,
                is_admin=True,
            )

            jc["status"] = JobCardStatus.ASSIGNED.value
            jc["device_id"] = None
            jc["idempotency_key"] = f"reset-{jc['id']}-{uuid.uuid4().hex[:8]}"
            jc["device_timestamp"] = now
            jc["monotonic_elapsed_ms"] = 0
            jc["server_received_at"] = now
            jc["clock_skew_seconds"] = 0.0
            jc["clock_skew_flagged"] = False
            jc["verification_status"] = VerificationStatus.VERIFIED.value
            jc["travel_milestones"] = []
            jc["pre_checklist"] = pre_list
            jc["pre_checklist_recommendation"] = ""
            jc["post_checklist"] = post_list
            jc["post_checklist_recommendation"] = ""
            jc["timer_sessions"] = []
            jc["before_telemetry"] = {}
            jc["after_telemetry"] = {}
            jc["work_done_items"] = normalized_work
            jc["parts_used"] = normalized_parts
            jc["cost_breakdown"] = breakdown.model_dump(mode="json")
            jc["technician_signoff"] = None
            jc["client_signoff"] = None
            jc["erpnext_stock_entry_id"] = None
            jc["erpnext_sales_invoice_id"] = None
            jc["updated_at"] = now

            saved = self.db.save_job_card(jc)
            self._publish_realtime(
                "JOB_CARD_ASSIGNED",
                saved,
                extra_payload={
                    "reset_to_assigned": True,
                    "assigned_technician": saved.get("assigned_technician"),
                    "assigned_technicians": saved.get("assigned_technicians") or [],
                },
                now=now,
            )
            reset_cards.append(saved)

        return {
            "reset_count": len(reset_cards),
            "job_cards": reset_cards,
            "cleared_child_records": cleared_counts,
            "server_time_utc": now.isoformat(),
        }

    def delete_job_card(self, job_card_id: str) -> dict[str, Any]:
        """Permanently deletes a Job Card (admin-only):
        - If standalone JOB_CARD-scoped channel (`#job-<no>`), deletes the channel and all messages.
        - If shared ASSET-scoped channel (`#asset-<id>`), removes stale automated Job Card cards
          and posts a clear Engine update noting that the Job Card was deleted."""
        now = ensure_utc(self.auth_service.now())
        existing = self.db.get_job_card_by_id(job_card_id)
        if not existing:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")

        asset_id = str(existing.get("asset_id") or "").strip() or None
        channel_id = str(existing.get("channel_id") or "").strip() or None
        channel_scope = str(
            existing.get("channel_scope") or ("ASSET" if asset_id else "JOB_CARD")
        ).strip().upper()
        job_card_no = str(existing.get("job_card_no") or job_card_id)

        cleared = self.db.delete_job_card(job_card_id, channel_id=channel_id)
        deleted_channel_ids = list(cleared.get("deleted_channel_ids") or [])
        channel_deleted = channel_scope == "JOB_CARD" or bool(deleted_channel_ids)

        channel_update_message: Optional[dict[str, Any]] = None
        if channel_scope == "ASSET" and asset_id and self.chat_service is not None:
            existing_asset_channel = self.db.get_chat_channel_by_asset(asset_id) or (
                self.db.get_chat_channel(channel_id) if channel_id else None
            )
            if existing_asset_channel is not None:
                from .chat_service import ChatMessageKind

                job_type = str(existing.get("job_type") or "Field Service")
                site_label = str(existing.get("site_name") or existing.get("site_location") or "").strip()
                body = f"Job Card {job_card_no} ({job_type}) was deleted by Admin."
                if site_label:
                    body = f"{body} Site: {site_label}."
                channel_update_message = self.chat_service.emit_engine_chat_card(
                    asset_id=asset_id,
                    channel_id=existing_asset_channel["channel_id"],
                    job_card_id=None,
                    job_card_no=job_card_no,
                    message_kind=ChatMessageKind.JOB_CARD_EVENT,
                    body_text=body,
                    occurred_at=now,
                    idempotency_key=f"eng-jc-deleted-{job_card_id}",
                    site_name=site_label or None,
                    system_type=existing.get("system_type"),
                    structured_payload={
                        "card_title": f"Job Card {job_card_no} Deleted",
                        "deleted": True,
                        "deleted_job_card_id": job_card_id,
                        "job_card_no": job_card_no,
                        "channel_id": existing_asset_channel["channel_id"],
                        "channel_scope": "ASSET",
                        "status": "Deleted",
                        "job_type": job_type,
                        "site_name": site_label or None,
                        "deleted_at": now.isoformat(),
                    },
                )

        if self.realtime_hub is not None:
            from .realtime import RealtimeEventType

            raw_targets = existing.get("assigned_technicians") or (
                [existing["assigned_technician"]] if existing.get("assigned_technician") else []
            )
            targets = [str(t) for t in raw_targets if t]
            self.realtime_hub.publish(
                event_type=RealtimeEventType.JOB_CARD_DELETED,
                job_card_id=job_card_id,
                asset_id=asset_id,
                channel_id=channel_id,
                target_technicians=targets or None,
                payload={
                    "deleted": True,
                    "job_card_id": job_card_id,
                    "job_card_no": job_card_no,
                    "channel_id": channel_id,
                    "channel_scope": channel_scope,
                    "channel_deleted": channel_deleted,
                    "deleted_channel_ids": deleted_channel_ids,
                    "channel_update_message_id": (
                        channel_update_message.get("message_id")
                        if isinstance(channel_update_message, dict)
                        else None
                    ),
                    "deleted_at": now.isoformat(),
                },
                occurred_at=now,
            )
        return {
            "deleted": True,
            "job_card_id": job_card_id,
            "job_card_no": job_card_no,
            "channel_id": channel_id,
            "channel_scope": channel_scope,
            "channel_deleted": channel_deleted,
            "channel_update_message": channel_update_message,
            "cleared_child_records": cleared,
            "server_time_utc": now.isoformat(),
        }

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

        normalized_asset_id = req.asset_id.strip() if isinstance(req.asset_id, str) and req.asset_id.strip() else None
        geo_eval = None
        if req.location is not None and normalized_asset_id:
            qr = self.db.get_asset_qr_by_asset_id(normalized_asset_id)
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

        job_card_id = req.id or self._new_id("jc")
        # Preserve authoritative Dashboard-configured internal pricing when a Technician
        # submits from the zero-pricing mobile app (where non-transport rates are redacted/0).
        existing_job = self.db.get_job_card_by_id(job_card_id)
        effective_billing_config = req.billing_config.model_copy(deep=True)
        effective_work_items = [w.model_copy(deep=True) for w in req.work_done_items]
        effective_parts_used = [p.model_copy(deep=True) for p in req.parts_used]
        if existing_job:
            ex_bc = existing_job.get("billing_config") or {}
            if effective_billing_config.hourly_labor_rate <= 0.0 and float(ex_bc.get("hourly_labor_rate") or 0.0) > 0.0:
                effective_billing_config.hourly_labor_rate = float(ex_bc["hourly_labor_rate"])
                if ex_bc.get("technician_multiplier") is not None:
                    effective_billing_config.technician_multiplier = float(ex_bc["technician_multiplier"])
            if effective_billing_config.transport_min_amount is None and ex_bc.get("transport_min_amount") is not None:
                effective_billing_config.transport_min_amount = float(ex_bc["transport_min_amount"])
            if effective_billing_config.transport_max_amount is None and ex_bc.get("transport_max_amount") is not None:
                effective_billing_config.transport_max_amount = float(ex_bc["transport_max_amount"])
            if effective_billing_config.transport_billed_amount is None and ex_bc.get("transport_billed_amount") is not None:
                effective_billing_config.transport_billed_amount = float(ex_bc["transport_billed_amount"])
            if not effective_billing_config.transport_admin_override and ex_bc.get("transport_admin_override"):
                effective_billing_config.transport_admin_override = True
                effective_billing_config.transport_override_reason = ex_bc.get("transport_override_reason")
            if effective_billing_config.zone_flat_rate <= 0.0 and float(ex_bc.get("zone_flat_rate") or 0.0) > 0.0:
                effective_billing_config.zone_flat_rate = float(ex_bc["zone_flat_rate"])
            if effective_billing_config.rate_per_km <= 0.0 and float(ex_bc.get("rate_per_km") or 0.0) > 0.0:
                effective_billing_config.rate_per_km = float(ex_bc["rate_per_km"])

            ex_work_by_id = {
                str(w.get("id") or ""): w for w in (existing_job.get("work_done_items") or []) if isinstance(w, dict)
            }
            ex_work_by_desc = {
                str(w.get("description") or "").strip().lower(): w
                for w in (existing_job.get("work_done_items") or [])
                if isinstance(w, dict)
            }
            for w in effective_work_items:
                if w.unit_rate <= 0.0 and (w.work_item_rate or 0.0) <= 0.0:
                    matched = (ex_work_by_id.get(w.id) if w.id else None) or ex_work_by_desc.get(
                        w.description.strip().lower()
                    )
                    if matched:
                        if float(matched.get("unit_rate") or 0.0) > 0.0:
                            w.unit_rate = float(matched["unit_rate"])
                        if matched.get("work_item_rate") is not None and float(matched["work_item_rate"]) > 0.0:
                            w.work_item_rate = float(matched["work_item_rate"])

            ex_parts_by_code = {
                str(p.get("erpnext_item_code") or "").strip().upper(): p
                for p in (existing_job.get("parts_used") or [])
                if isinstance(p, dict)
            }
            for p in effective_parts_used:
                if p.unit_rate <= 0.0 and (p.dashboard_unit_price or 0.0) <= 0.0:
                    matched = ex_parts_by_code.get(p.erpnext_item_code.strip().upper())
                    if matched:
                        if float(matched.get("erp_unit_price") or 0.0) > 0.0:
                            p.erp_unit_price = float(matched["erp_unit_price"])
                        if float(matched.get("dashboard_unit_price") or 0.0) > 0.0:
                            p.dashboard_unit_price = float(matched["dashboard_unit_price"])
                        if float(matched.get("unit_rate") or 0.0) > 0.0:
                            p.unit_rate = float(matched["unit_rate"])

        add_billable, add_covered, deliv_fee = self._compute_part_order_and_delivery_totals(job_card_id)
        work_override = self._compute_authoritative_work_done_override(job_card_id)
        breakdown, norm_work, norm_parts = compute_cost_breakdown(
            timer_sessions=req.timer_sessions,
            work_done_items=effective_work_items,
            parts_used=effective_parts_used,
            billing_config=effective_billing_config,
            is_admin=False,
            additional_parts_billable_total=add_billable,
            additional_parts_covered_total=add_covered,
            delivery_billable_amount=deliv_fee,
            authoritative_work_done_override=work_override,
        )

        channel_scope = "ASSET" if normalized_asset_id else "JOB_CARD"
        channel_id = f"asset-{normalized_asset_id}" if normalized_asset_id else f"job-{req.job_card_no}"
        record = {
            "id": job_card_id,
            "job_card_no": req.job_card_no,
            "asset_id": normalized_asset_id,
            "channel_id": channel_id,
            "channel_scope": channel_scope,
            "client_name": req.client_name,
            "erpnext_customer_id": req.erpnext_customer_id,
            "site_name": req.site_name,
            "site_location": req.site_location,
            "system_type": req.system_type,
            "job_type": req.job_type,
            "urgency": req.urgency,
            "status": req.status.value,
            "assigned_technician": session["subject_id"],
            "assigned_technicians": [session["subject_id"]],
            "device_id": session.get("device_id"),
            "travel_milestones": [m.model_dump(mode="json") for m in req.travel_milestones],
            "pre_checklist": [c.model_dump(mode="json") for c in req.pre_checklist],
            "pre_checklist_recommendation": req.pre_checklist_recommendation.strip(),
            "post_checklist": [c.model_dump(mode="json") for c in req.post_checklist],
            "post_checklist_recommendation": req.post_checklist_recommendation.strip(),
            "timer_sessions": [t.model_dump(mode="json") for t in req.timer_sessions],
            "before_telemetry": req.before_telemetry.model_dump(mode="json"),
            "after_telemetry": req.after_telemetry.model_dump(mode="json"),
            "work_done_items": norm_work,
            "parts_used": norm_parts,
            "billing_config": effective_billing_config.model_dump(mode="json"),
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
        session: Optional[dict[str, Any]],
        job_card_id: str,
        req: ApproveJobCardRequest,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        if not is_admin:
            if session is None:
                raise AuthServiceError(401, "MISSING_BEARER_TOKEN", "Admin key or Technician session required")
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
        currency = str(cb.get("currency") or "KES")
        active_hrs = float(cb.get("active_hours") or 0.0)
        grand_total = float(cb.get("grand_total") or 0.0)
        erp_inv_id = sales_invoice.get("sales_invoice_id") if sales_invoice else job_card.get("erpnext_sales_invoice_id")
        erp_se_id = stock_entry.get("stock_entry_id") if stock_entry else job_card.get("erpnext_stock_entry_id")
        body = (
            f"Job Card {job_card['job_card_no']} [{job_card['status']}] — "
            f"{job_card['job_type']} • {active_hrs:.2f} hrs active • "
            f"{len(job_card.get('work_done_items', []))} work item(s) • "
            f"Total: {currency} {grand_total:.2f}"
        )
        self.chat_service.emit_engine_chat_card(
            asset_id=job_card.get("asset_id"),
            channel_id=job_card.get("channel_id"),
            job_card_id=job_card["id"],
            job_card_no=job_card["job_card_no"],
            assigned_members=list(job_card.get("assigned_technicians") or [job_card["assigned_technician"]]),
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
                "channel_id": job_card.get("channel_id"),
                "channel_scope": job_card.get("channel_scope", "ASSET"),
                "status": job_card["status"],
                "job_type": job_card["job_type"],
                "active_hours": active_hrs,
                "work_done_count": len(job_card.get("work_done_items", [])),
                "parts_used_count": len(job_card.get("parts_used", [])),
                "currency": currency,
                "billable_total": grand_total,
                "cost_breakdown": cb,
                "erpnext_stock_entry_id": erp_se_id,
                "erpnext_sales_invoice_id": erp_inv_id,
                "quick_action": "OPEN_JOB_CARD",
                "quick_action_label": "Open Job Card",
            },
        )

    def get_asset_data_sheet(self, session: dict[str, Any], asset_id: str) -> dict[str, Any]:
        self.auth_service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER})
        if session.get("subject_type") in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}:
            self.auth_service.enforce_asset_scope(session, asset_id)
        qr = self.db.get_asset_qr_by_asset_id(asset_id)
        build = self.db.get_asset_system_build_by_asset_id(asset_id)
        filter_units = self.db.list_filter_units(asset_id)
        previous_jobs = self.db.list_job_cards(asset_id=asset_id)
        latest_telemetry = previous_jobs[0]["after_telemetry"] if previous_jobs else {}
        public_base = (getattr(self.config, "public_base_url", "") or "").strip().rstrip("/")
        raw_sheets = self.db.list_asset_datasheets(asset_id=asset_id)
        datasheets = []
        for s in raw_sheets:
            content_path = f"/api/ops/datasheets/{s['datasheet_id']}/content"
            datasheets.append({
                **s,
                "content_path": content_path,
                "content_url": f"{public_base}{content_path}" if public_base else content_path,
            })
        build_data_sheet = dict(build["data_sheet"]) if build and build.get("data_sheet") else {}
        spec_sheet_url = build_data_sheet.get("spec_sheet_url") or (
            datasheets[0]["content_url"] if datasheets else None
        )
        if spec_sheet_url:
            build_data_sheet["spec_sheet_url"] = spec_sheet_url
        return {
            "asset_id": asset_id,
            "asset_name": build["asset_name"] if build else asset_id,
            "system_type": build["system_type"] if build else "RO_Plant",
            "site_name": (build["site_name"] if build else None) or (qr["site_name"] if qr else ""),
            "site_lat": qr["site_lat"] if qr else (build["site_lat"] if build else None),
            "site_lng": qr["site_lng"] if qr else (build["site_lng"] if build else None),
            "geofence_radius_m": qr["geofence_radius_m"] if qr else self.config.default_geofence_radius_m,
            "data_sheet": build_data_sheet,
            "spec_sheet_url": spec_sheet_url,
            "datasheets": datasheets,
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
            erp_settings = self.db.get_erpnext_settings() or {}
            configured_wh = str(erp_settings.get("default_warehouse") or "").strip()
            effective_warehouse = (
                configured_wh
                if configured_wh and (not source_warehouse or source_warehouse.strip().lower() == "main depot - purv")
                else source_warehouse
            )
            stock_entry_id = self._new_id("MAT-STE")
            stock_payload = {
                "doctype": "Stock Entry",
                "name": stock_entry_id,
                "stock_entry_type": "Material Issue",
                "purpose": "Material Issue",
                "from_warehouse": effective_warehouse,
                "posting_date": now.strftime("%Y-%m-%d"),
                "custom_job_card_no": job_card["job_card_no"],
                "custom_asset_id": job_card["asset_id"],
                "items": [
                    {
                        "item_code": p["erpnext_item_code"],
                        "item_name": p["item_name"],
                        "qty": p["qty"],
                        "uom": p.get("uom", "Nos"),
                        "s_warehouse": effective_warehouse,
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
                warehouse=effective_warehouse,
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

            structured_work_items = self.db.list_work_done_items(job_card["id"])
            if structured_work_items:
                from .work_done_service import compute_authoritative_work_done_totals

                _, _, billable_work_lines = compute_authoritative_work_done_totals(structured_work_items)
                for work in billable_work_lines:
                    if float(work.get("line_total", 0.0)) > 0:
                        invoice_items.append(
                            {
                                "item_code": work.get("service_item_code", "SVC-WORK"),
                                "item_name": work.get("title") or work.get("description") or "Service Task",
                                "qty": work["qty"],
                                "uom": "Nos",
                                "rate": work["unit_rate"],
                                "amount": work["line_total"],
                            }
                        )
            else:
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

            existing_item_codes = {str(p.get("erpnext_item_code")) for p in parts_used}
            for part in parts_used:
                if part.get("is_billable") and float(part.get("line_total", 0.0)) > 0:
                    invoice_items.append(
                        {
                            "item_code": part["erpnext_item_code"],
                            "item_name": part["item_name"],
                            "qty": part["qty"],
                            "uom": part.get("uom", "Nos"),
                            "rate": part.get("dashboard_unit_price", part["unit_rate"]),
                            "erp_unit_price": part.get("erp_unit_price", part["unit_rate"]),
                            "upward_adjustment_amount": part.get("upward_adjustment_amount", 0.0),
                            "amount": part["line_total"],
                        }
                    )

            # Include approved additional parts & arrived part delivery charges
            part_orders = self.db.list_part_order_items(job_card["id"])
            for line in part_orders:
                if (
                    line.get("origin_type") == "ADDITIONAL_REQUESTED"
                    and line.get("approval_status") == "APPROVED"
                    and line.get("is_billable")
                    and line.get("coverage_type") == "Billable"
                    and float(line.get("line_subtotal", 0.0)) > 0
                    and str(line.get("erpnext_item_code")) not in existing_item_codes
                ):
                    invoice_items.append(
                        {
                            "item_code": line["erpnext_item_code"],
                            "item_name": f"{line['item_name']} (Approved Additional Part)",
                            "qty": line["qty"],
                            "uom": line.get("uom", "Nos"),
                            "rate": line["dashboard_unit_price"],
                            "erp_unit_price": line["erp_unit_price"],
                            "upward_adjustment_amount": round(
                                max(0.0, float(line["dashboard_unit_price"]) - float(line["erp_unit_price"])), 2
                            ),
                            "amount": line["line_subtotal"],
                        }
                    )

            delivery_timers = self.db.list_delivery_timers(job_card["id"])
            for dt in delivery_timers:
                fee = float(dt.get("delivery_billable_amount") or 0.0)
                if dt.get("timer_status") == "ARRIVED_AT_SITE" and fee > 0:
                    hrs = round(float(dt.get("elapsed_delivery_ms") or 0) / 3_600_000.0, 2)
                    invoice_items.append(
                        {
                            "item_code": "SVC-PART-DELIVERY",
                            "item_name": f"Additional Part Site Delivery ({dt.get('delivery_pricing_mode', 'PER_HOUR')}, {hrs}h)",
                            "qty": 1,
                            "uom": "Trip",
                            "rate": fee,
                            "amount": fee,
                        }
                    )

            sales_invoice_id = self._new_id("ACC-SINV-DRAFT")
            items_sum = round(sum(float(i.get("amount") or 0.0) for i in invoice_items), 2)
            grand_total = max(float(breakdown.get("grand_total", 0.0)), items_sum)
            invoice_currency = str(breakdown.get("currency") or "KES")
            invoice_payload = {
                "doctype": "Sales Invoice",
                "name": sales_invoice_id,
                "docstatus": 0,  # Draft Sales Invoice
                "customer": job_card["erpnext_customer_id"],
                "currency": invoice_currency,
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
