"""Locked Pre-Departure Part Order, Approval Delivery Timer & Job Card Billing Service.

Enforces:
1. Pre-departure baseline parts become read-only (`LOCKED_READ_ONLY`) once confirmed in
   the Pre-Site Checklist (`onPreSiteChecklistConfirmed`); direct edits/deletes are rejected (409).
2. Any additional part requested after lock is created as `ADDITIONAL_REQUESTED` with
   `approval_status = PENDING_APPROVAL` and cannot enter billing until approved by Admin/Inventory/Supervisor.
3. Approving an additional part (`onAdditionalPartApproved`) immediately starts an
   `AdditionalPartDeliveryTimer` (`RUNNING_TO_SITE`) with server + monotonic + device timestamps
   and posts an `ADDITIONAL_PART_APPROVED` card to `#asset-<asset_id>` or `#job-<job_card_no>`.
4. Stopping the delivery timer (`stopDeliveryTimerOnSiteArrival`) is strictly blocked (409)
   until site geolocation matches within geofence (accuracy-aware, non-mock) or a documented
   admin override is supplied; on arrival it computes `elapsed_delivery_ms` & `delivery_billable_amount`,
   adds approved additional parts + delivery fee to the Job Card billable total, and posts
   `ADDITIONAL_PART_ARRIVED` to the channel.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
import math
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from .chat_service import AssetChatService, ChatMessageKind
from .config import AuthConfig
from .database import PurveyorDatabase
from .geo import evaluate_geofence
from .models import AuditActionType, VerificationStatus
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class PartOrderOriginType(str, Enum):
    PRE_DEPARTURE_BASELINE = "PRE_DEPARTURE_BASELINE"
    ADDITIONAL_REQUESTED = "ADDITIONAL_REQUESTED"


class PartOrderLockState(str, Enum):
    DRAFT = "DRAFT"
    LOCKED_READ_ONLY = "LOCKED_READ_ONLY"


class PartApprovalStatus(str, Enum):
    NOT_REQUIRED = "NOT_REQUIRED"
    PENDING_APPROVAL = "PENDING_APPROVAL"
    APPROVED = "APPROVED"
    REJECTED = "REJECTED"


class PartCoverageType(str, Enum):
    BILLABLE = "Billable"
    WARRANTY = "Warranty"
    AMC = "AMC"
    GOODWILL = "Goodwill"


class DeliveryTimerStatus(str, Enum):
    PENDING_APPROVAL = "PENDING_APPROVAL"
    RUNNING_TO_SITE = "RUNNING_TO_SITE"
    ARRIVED_AT_SITE = "ARRIVED_AT_SITE"
    CANCELLED = "CANCELLED"


class DeliveryPricingMode(str, Enum):
    PER_HOUR = "PER_HOUR"
    FLAT_PLUS_PER_HOUR = "FLAT_PLUS_PER_HOUR"
    FIXED_FEE = "FIXED_FEE"


class StageBaselinePartRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    erpnext_item_code: str = Field(..., min_length=1, max_length=120)
    item_name: str = Field(..., min_length=1, max_length=200)
    qty: float = Field(..., gt=0.0)
    uom: str = Field(default="Nos", min_length=1, max_length=32)
    erp_unit_price: float = Field(default=0.0, ge=0.0)
    dashboard_unit_price: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True
    coverage_type: PartCoverageType = PartCoverageType.BILLABLE
    created_at_device: Optional[datetime] = None


class UpdatePartOrderLineRequest(BaseModel):
    item_name: Optional[str] = None
    qty: Optional[float] = Field(default=None, gt=0.0)
    uom: Optional[str] = None
    erp_unit_price: Optional[float] = Field(default=None, ge=0.0)
    dashboard_unit_price: Optional[float] = Field(default=None, ge=0.0)
    is_billable: Optional[bool] = None
    coverage_type: Optional[PartCoverageType] = None


class LockPreDeparturePartsRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    confirmed_by_name: str = Field(default="Field Technician", min_length=1, max_length=120)
    confirmed_at_device: Optional[datetime] = None
    monotonic_elapsed_ms: int = Field(default=0, ge=0)


class RequestAdditionalPartRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    erpnext_item_code: str = Field(..., min_length=1, max_length=120)
    item_name: str = Field(..., min_length=1, max_length=200)
    qty: float = Field(..., gt=0.0)
    uom: str = Field(default="Nos", min_length=1, max_length=32)
    erp_unit_price: float = Field(default=0.0, ge=0.0)
    dashboard_unit_price: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True
    coverage_type: PartCoverageType = PartCoverageType.BILLABLE
    photo_attachment_id: Optional[str] = None
    created_at_device: Optional[datetime] = None


class ApproveAdditionalPartRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    approved_by_id: str = Field(default="inventory-manager", min_length=1, max_length=120)
    approved_by_name: str = Field(default="Inventory Manager", min_length=1, max_length=120)
    dashboard_unit_price: Optional[float] = Field(default=None, ge=0.0)
    started_at_device: Optional[datetime] = None
    started_monotonic_ms: int = Field(default=0, ge=0)
    delivery_pricing_mode: DeliveryPricingMode = DeliveryPricingMode.PER_HOUR
    delivery_rate: float = Field(default=1500.0, ge=0.0)
    delivery_base_fee: float = Field(default=0.0, ge=0.0)
    site_lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    site_lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    geofence_radius_m: Optional[float] = Field(default=None, gt=0.0, le=5000.0)


class RejectAdditionalPartRequest(BaseModel):
    rejection_reason: str = Field(..., min_length=3, max_length=400)
    rejected_by_id: str = Field(default="inventory-manager", min_length=1, max_length=120)


class StopDeliveryTimerOnArrivalRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    arrived_at_device: Optional[datetime] = None
    arrived_monotonic_ms: int = Field(default=0, ge=0)
    lat: float = Field(..., ge=-90.0, le=90.0)
    lng: float = Field(..., ge=-180.0, le=180.0)
    accuracy_m: float = Field(default=10.0, ge=0.0)
    is_mock_location: bool = False
    received_by_name: str = Field(..., min_length=2, max_length=120)
    received_by_role_or_id: str = Field(default="Technician", min_length=1, max_length=120)
    admin_geo_override: bool = False
    geo_override_reason: Optional[str] = None
    geo_override_by: Optional[str] = None


def _parse_iso(value: Any, fallback: datetime) -> datetime:
    if isinstance(value, datetime):
        return ensure_utc(value)
    if isinstance(value, str) and value.strip():
        return ensure_utc(datetime.fromisoformat(value.strip().replace("Z", "+00:00")))
    return ensure_utc(fallback)


def compute_part_line_subtotal(
    qty: float,
    erp_unit_price: float,
    dashboard_unit_price: float,
    is_billable: bool,
    coverage_type: PartCoverageType,
    item_code: str,
) -> tuple[float, float, float, bool]:
    erp = round(max(0.0, float(erp_unit_price)), 2)
    dash = round(float(dashboard_unit_price), 2)
    if dash < erp - 1e-6:
        raise AuthServiceError(
            422,
            "CONSUMABLE_PRICE_BELOW_ERP",
            f"Dashboard unit price (KES {dash:,.2f}) for {item_code} cannot be lower than ERPNext price (KES {erp:,.2f})",
            details={
                "erpnext_item_code": item_code,
                "erp_unit_price": erp,
                "dashboard_unit_price": dash,
            },
        )
    effective_billable = bool(is_billable and coverage_type == PartCoverageType.BILLABLE)
    subtotal = round(float(qty) * dash, 2) if effective_billable else 0.0
    return erp, dash, subtotal, effective_billable


def compute_delivery_billable_amount(
    elapsed_ms: int,
    pricing_mode: DeliveryPricingMode,
    delivery_rate: float,
    delivery_base_fee: float = 0.0,
) -> float:
    safe_ms = max(0, int(elapsed_ms))
    hours = safe_ms / 3_600_000.0
    rate = max(0.0, float(delivery_rate))
    base = max(0.0, float(delivery_base_fee))
    if pricing_mode == DeliveryPricingMode.FIXED_FEE:
        return round(rate if rate > 0 else base, 2)
    if pricing_mode == DeliveryPricingMode.FLAT_PLUS_PER_HOUR:
        return round(base + (hours * rate), 2)
    # PER_HOUR default
    return round(hours * rate, 2)


def _format_hms(duration_ms: int) -> str:
    secs = max(0, int(duration_ms) // 1000)
    h = secs // 3600
    m = (secs % 3600) // 60
    s = secs % 60
    return f"{h:02d}:{m:02d}:{s:02d}"


class PartOrderService:
    """Manages locked pre-departure baseline parts, approved additional part requests,
    site-geo-gated delivery timers, Job Card billing recalculation & channel cards."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        config: AuthConfig,
        chat_service: Optional[AssetChatService] = None,
        realtime_hub: Any = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.config = config
        self.chat_service = chat_service
        self.realtime_hub = realtime_hub

    def _publish_realtime_part_order(
        self,
        jc: dict[str, Any],
        action: str,
        now: datetime,
    ) -> None:
        if self.realtime_hub is None:
            return
        try:
            from .realtime import RealtimeEventType

            asset_id, channel_id = self._resolve_channel_target(jc)
            raw_targets = jc.get("assigned_technicians") or (
                [jc["assigned_technician"]] if jc.get("assigned_technician") else []
            )
            targets = [str(t) for t in raw_targets if t]
            summary = self.get_summary(jc["id"])
            self.realtime_hub.publish(
                event_type=RealtimeEventType.BILLING_RULES_UPDATED,
                job_card_id=jc["id"],
                asset_id=asset_id,
                channel_id=channel_id,
                target_technicians=targets or None,
                payload={
                    "part_order_action": action,
                    "part_order_summary": summary,
                    "cost_breakdown": jc.get("cost_breakdown", {}),
                    "updated_at": now.isoformat(),
                },
                occurred_at=now,
            )
        except Exception:
            pass

    def _require_job_card(self, job_card_id: str) -> dict[str, Any]:
        jc = self.db.get_job_card_by_id(job_card_id)
        if not jc:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        return jc

    def _resolve_channel_target(self, jc: dict[str, Any]) -> tuple[Optional[str], str]:
        asset_id = (jc.get("asset_id") or "").strip() or None
        job_card_no = jc.get("job_card_no") or jc["id"]
        channel_id = str(jc.get("channel_id") or (f"asset-{asset_id}" if asset_id else f"job-{job_card_no}"))
        return asset_id, channel_id

    def _resolve_site_geofence(
        self,
        jc: dict[str, Any],
        override_lat: Optional[float] = None,
        override_lng: Optional[float] = None,
        override_radius: Optional[float] = None,
    ) -> tuple[Optional[float], Optional[float], float]:
        site_lat = override_lat
        site_lng = override_lng
        radius = override_radius or self.config.default_geofence_radius_m

        travel = self.db.get_travel_session_by_job_card(jc["id"])
        if travel:
            if site_lat is None and travel.get("site_lat") is not None:
                site_lat = float(travel["site_lat"])
            if site_lng is None and travel.get("site_lng") is not None:
                site_lng = float(travel["site_lng"])
            if override_radius is None and travel.get("geofence_radius_m"):
                radius = float(travel["geofence_radius_m"])

        asset_id = (jc.get("asset_id") or "").strip()
        if (site_lat is None or site_lng is None) and asset_id:
            qr = self.db.get_asset_qr_by_asset_id(asset_id)
            if qr:
                if site_lat is None and qr.get("site_lat") is not None:
                    site_lat = float(qr["site_lat"])
                if site_lng is None and qr.get("site_lng") is not None:
                    site_lng = float(qr["site_lng"])
                if override_radius is None and qr.get("geofence_radius_m"):
                    radius = float(qr["geofence_radius_m"])

        return site_lat, site_lng, float(radius)

    def _ensure_channel(self, jc: dict[str, Any]) -> Optional[str]:
        if self.chat_service is None:
            return None
        asset_id, _ = self._resolve_channel_target(jc)
        if asset_id:
            ch = self.chat_service.ensure_channel_for_asset(
                asset_id=asset_id,
                site_name=jc.get("site_name") or jc.get("site_location"),
                system_type=jc.get("system_type"),
            )
            return ch["channel_id"]
        members = list(jc.get("assigned_technicians") or [])
        if jc.get("assigned_technician") and jc["assigned_technician"] not in members:
            members.insert(0, jc["assigned_technician"])
        ch = self.chat_service.ensure_channel_for_job_card(
            job_card_id=jc["id"],
            job_card_no=jc.get("job_card_no") or jc["id"],
            site_name=jc.get("site_name") or jc.get("site_location") or "",
            system_type=jc.get("system_type") or "Field Service",
            assigned_members=members,
        )
        return ch["channel_id"]

    def _is_baseline_locked(self, job_card_id: str, jc: dict[str, Any]) -> bool:
        items = self.db.list_part_order_items(job_card_id)
        if any(
            i["origin_type"] == PartOrderOriginType.PRE_DEPARTURE_BASELINE.value
            and i["lock_state"] == PartOrderLockState.LOCKED_READ_ONLY.value
            for i in items
        ):
            return True
        billing_cfg = jc.get("billing_config") or {}
        if billing_cfg.get("pre_departure_parts_locked"):
            return True
        return False

    def _recalculate_job_card_billing(self, jc: dict[str, Any], now: datetime) -> dict[str, Any]:
        """Recomputes Job Card `cost_breakdown` adding approved additional parts + arrived delivery fees."""
        items = self.db.list_part_order_items(jc["id"])
        timers = self.db.list_delivery_timers(jc["id"])

        additional_billable = 0.0
        additional_covered = 0.0
        for line in items:
            if (
                line["origin_type"] == PartOrderOriginType.ADDITIONAL_REQUESTED.value
                and line["approval_status"] == PartApprovalStatus.APPROVED.value
            ):
                gross = round(float(line["qty"]) * float(line["dashboard_unit_price"]), 2)
                if line["is_billable"] and line["coverage_type"] == PartCoverageType.BILLABLE.value:
                    additional_billable += gross
                else:
                    additional_covered += gross

        delivery_fee = round(
            sum(
                float(t.get("delivery_billable_amount") or 0.0)
                for t in timers
                if t.get("timer_status") == DeliveryTimerStatus.ARRIVED_AT_SITE.value
            ),
            2,
        )
        additional_billable = round(additional_billable, 2)
        additional_covered = round(additional_covered, 2)

        cb = dict(jc.get("cost_breakdown") or {})
        time_total = float(cb.get("time_on_site_total") or 0.0)
        transport_total = float(cb.get("transport_total") or 0.0)
        work_billable = float(cb.get("work_done_billable_total") or 0.0)
        parts_billable = float(cb.get("parts_billable_total") or 0.0)
        cb["additional_parts_billable_total"] = additional_billable
        cb["additional_parts_covered_total"] = additional_covered
        cb["delivery_billable_amount"] = delivery_fee
        cb["grand_total"] = round(
            time_total + transport_total + work_billable + parts_billable + additional_billable + delivery_fee,
            2,
        )

        jc_updated = {
            **jc,
            "cost_breakdown": cb,
            "updated_at": now,
        }
        return self.db.save_job_card(jc_updated)

    def _emit_channel_card(
        self,
        *,
        jc: dict[str, Any],
        kind: ChatMessageKind,
        body_text: str,
        payload: dict[str, Any],
        idempotency_key: str,
        occurred_at: datetime,
    ) -> Optional[dict[str, Any]]:
        if self.chat_service is None:
            return None
        channel_id = self._ensure_channel(jc)
        if not channel_id:
            return None
        asset_id, _ = self._resolve_channel_target(jc)
        return self.chat_service.emit_engine_chat_card(
            idempotency_key=idempotency_key,
            channel_id=channel_id,
            asset_id=asset_id,
            job_card_id=jc["id"],
            job_card_no=jc.get("job_card_no"),
            message_kind=kind,
            body_text=body_text,
            structured_payload=payload,
            occurred_at=occurred_at,
        )

    # ------------------------------------------------------------------
    # Public API Operations
    # ------------------------------------------------------------------

    def get_summary(self, job_card_id: str) -> dict[str, Any]:
        jc = self._require_job_card(job_card_id)
        items = self.db.list_part_order_items(job_card_id)
        timers = self.db.list_delivery_timers(job_card_id)
        locked = self._is_baseline_locked(job_card_id, jc)
        return {
            "job_card_id": job_card_id,
            "pre_departure_locked": locked,
            "part_order_items": items,
            "delivery_timers": timers,
            "cost_breakdown": jc.get("cost_breakdown", {}),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def stage_baseline_part(
        self,
        *,
        job_card_id: str,
        req: StageBaselinePartRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        if self._is_baseline_locked(job_card_id, jc):
            raise AuthServiceError(
                409,
                "PART_ORDER_LOCKED_READ_ONLY",
                "Pre-departure parts are locked read-only after Pre-Site Checklist confirmation. "
                "Submit extra items as an Additional Part Order requiring approval.",
            )

        dash_raw = req.dashboard_unit_price if req.dashboard_unit_price is not None else req.erp_unit_price
        erp, dash, subtotal, billable = compute_part_line_subtotal(
            qty=req.qty,
            erp_unit_price=req.erp_unit_price,
            dashboard_unit_price=dash_raw,
            is_billable=req.is_billable,
            coverage_type=req.coverage_type,
            item_code=req.erpnext_item_code,
        )
        asset_id, _ = self._resolve_channel_target(jc)
        line_id = f"pol-{uuid.uuid4().hex[:12]}"
        record = {
            "part_order_line_id": line_id,
            "idempotency_key": req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": asset_id,
            "origin_type": PartOrderOriginType.PRE_DEPARTURE_BASELINE.value,
            "lock_state": PartOrderLockState.DRAFT.value,
            "approval_status": PartApprovalStatus.NOT_REQUIRED.value,
            "erpnext_item_code": req.erpnext_item_code.strip(),
            "item_name": req.item_name.strip(),
            "qty": float(req.qty),
            "uom": req.uom.strip(),
            "erp_unit_price": erp,
            "dashboard_unit_price": dash,
            "is_billable": billable,
            "coverage_type": req.coverage_type.value,
            "line_subtotal": subtotal,
            "photo_attachment_id": None,
            "created_at_device": ensure_utc(req.created_at_device) if req.created_at_device else now,
            "approved_by_id": None,
            "approved_at_server": None,
            "rejection_reason": None,
            "created_at": now,
            "updated_at": now,
        }
        stored, is_dup = self.db.create_part_order_item_idempotent(record)
        if not is_dup:
            self._publish_realtime_part_order(jc, "BASELINE_STAGED", now)
        return {
            "part_order_item": stored,
            "deduplicated": is_dup,
            "server_time_utc": now.isoformat(),
        }

    def update_part_order_item(
        self,
        *,
        job_card_id: str,
        part_order_line_id: str,
        req: UpdatePartOrderLineRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        item = self.db.get_part_order_item(part_order_line_id)
        if not item or item["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "PART_ORDER_LINE_NOT_FOUND", f"Part line {part_order_line_id} not found")

        if item["lock_state"] == PartOrderLockState.LOCKED_READ_ONLY.value:
            raise AuthServiceError(
                409,
                "PART_ORDER_LOCKED_READ_ONLY",
                f"Baseline part line {part_order_line_id} ({item['item_name']}) is LOCKED_READ_ONLY after Pre-Site Checklist confirmation.",
            )
        if item["approval_status"] == PartApprovalStatus.APPROVED.value:
            raise AuthServiceError(
                409,
                "ADDITIONAL_PART_ALREADY_APPROVED",
                f"Approved additional part line {part_order_line_id} cannot be edited directly.",
            )

        new_qty = float(req.qty) if req.qty is not None else float(item["qty"])
        new_erp = float(req.erp_unit_price) if req.erp_unit_price is not None else float(item["erp_unit_price"])
        new_dash = float(req.dashboard_unit_price) if req.dashboard_unit_price is not None else float(item["dashboard_unit_price"])
        new_billable = req.is_billable if req.is_billable is not None else bool(item["is_billable"])
        new_cov = req.coverage_type if req.coverage_type is not None else PartCoverageType(item["coverage_type"])

        erp, dash, subtotal, eff_billable = compute_part_line_subtotal(
            qty=new_qty,
            erp_unit_price=new_erp,
            dashboard_unit_price=new_dash,
            is_billable=new_billable,
            coverage_type=new_cov,
            item_code=item["erpnext_item_code"],
        )
        updated = self.db.update_part_order_item(
            {
                **item,
                "item_name": req.item_name.strip() if req.item_name else item["item_name"],
                "qty": new_qty,
                "uom": req.uom.strip() if req.uom else item["uom"],
                "erp_unit_price": erp,
                "dashboard_unit_price": dash,
                "is_billable": eff_billable,
                "coverage_type": new_cov.value,
                "line_subtotal": subtotal,
                "updated_at": now,
            }
        )
        self._publish_realtime_part_order(jc, "UPDATED", now)
        return {
            "part_order_item": updated,
            "server_time_utc": now.isoformat(),
        }

    def delete_part_order_item(
        self,
        *,
        job_card_id: str,
        part_order_line_id: str,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        item = self.db.get_part_order_item(part_order_line_id)
        if not item or item["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "PART_ORDER_LINE_NOT_FOUND", f"Part line {part_order_line_id} not found")

        if item["lock_state"] == PartOrderLockState.LOCKED_READ_ONLY.value:
            raise AuthServiceError(
                409,
                "PART_ORDER_LOCKED_READ_ONLY",
                f"Baseline part line {part_order_line_id} ({item['item_name']}) is LOCKED_READ_ONLY and cannot be removed.",
            )
        if item["approval_status"] == PartApprovalStatus.APPROVED.value:
            raise AuthServiceError(
                409,
                "ADDITIONAL_PART_ALREADY_APPROVED",
                f"Approved additional part line {part_order_line_id} cannot be deleted.",
            )

        deleted = self.db.delete_part_order_item(part_order_line_id)
        if deleted:
            self._publish_realtime_part_order(jc, "DELETED", now)
        return {
            "deleted": deleted,
            "part_order_line_id": part_order_line_id,
            "server_time_utc": now.isoformat(),
        }

    def confirm_pre_site_checklist_and_lock(
        self,
        *,
        job_card_id: str,
        req: LockPreDeparturePartsRequest,
    ) -> dict[str, Any]:
        """`onPreSiteChecklistConfirmed`: locks all baseline parts read-only and emits PART_ORDER_LOCKED card."""
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, _ = self._resolve_channel_target(jc)
        already_locked = self._is_baseline_locked(job_card_id, jc)

        # Bootstrap any pre-staged `parts_used` from the Job Card if not already in job_part_order_items
        existing_items = self.db.list_part_order_items(job_card_id)
        existing_codes = {i["erpnext_item_code"] for i in existing_items}
        for idx, p in enumerate(jc.get("parts_used") or []):
            code = str(p.get("erpnext_item_code") or "").strip()
            if not code or code in existing_codes:
                continue
            erp_p = float(p.get("erp_unit_price") or p.get("unit_rate") or 0.0)
            dash_p = float(p.get("dashboard_unit_price") or p.get("unit_rate") or erp_p)
            cov = PartCoverageType(p.get("coverage_reason", "Billable"))
            erp, dash, sub, billable = compute_part_line_subtotal(
                qty=float(p.get("qty") or 1.0),
                erp_unit_price=erp_p,
                dashboard_unit_price=dash_p,
                is_billable=bool(p.get("is_billable", True)),
                coverage_type=cov,
                item_code=code,
            )
            self.db.create_part_order_item_idempotent(
                {
                    "part_order_line_id": f"pol-base-{uuid.uuid4().hex[:10]}",
                    "idempotency_key": f"base-{job_card_id}-{code}-{idx}",
                    "job_card_id": job_card_id,
                    "asset_id": asset_id,
                    "origin_type": PartOrderOriginType.PRE_DEPARTURE_BASELINE.value,
                    "lock_state": PartOrderLockState.LOCKED_READ_ONLY.value,
                    "approval_status": PartApprovalStatus.NOT_REQUIRED.value,
                    "erpnext_item_code": code,
                    "item_name": str(p.get("item_name") or code),
                    "qty": float(p.get("qty") or 1.0),
                    "uom": str(p.get("uom") or "Nos"),
                    "erp_unit_price": erp,
                    "dashboard_unit_price": dash,
                    "is_billable": billable,
                    "coverage_type": cov.value,
                    "line_subtotal": sub,
                    "photo_attachment_id": None,
                    "created_at_device": now,
                    "approved_by_id": None,
                    "approved_at_server": None,
                    "rejection_reason": None,
                    "created_at": now,
                    "updated_at": now,
                }
            )
            existing_codes.add(code)

        locked_items = self.db.lock_baseline_part_order_items(job_card_id, now)
        baseline_items = [
            i for i in locked_items if i["origin_type"] == PartOrderOriginType.PRE_DEPARTURE_BASELINE.value
        ]

        # Persist lock flag inside Job Card billing_config so even 0-part jobs remain locked
        billing_cfg = dict(jc.get("billing_config") or {})
        billing_cfg["pre_departure_parts_locked"] = True
        jc["billing_config"] = billing_cfg
        if jc.get("status") in ("Assigned", "Accepted"):
            jc["status"] = "Pre_Checklist"
        jc["updated_at"] = now
        self.db.save_job_card(jc)

        confirmed_dt = ensure_utc(req.confirmed_at_device) if req.confirmed_at_device else now
        summary_lines = ", ".join(
            f"{i['item_name']} × {i['qty']:g}" for i in baseline_items[:6]
        ) or "No pre-staged baseline parts"

        chat_msg = self._emit_channel_card(
            jc=jc,
            kind=ChatMessageKind.PART_ORDER_LOCKED,
            body_text=(
                f"Pre-Departure Part Order LOCKED ({jc['job_card_no']}) by {req.confirmed_by_name} • "
                f"{len(baseline_items)} read-only baseline item(s): {summary_lines}. "
                "Any additional parts now require approval."
            ),
            payload={
                "card_title": f"Pre-Departure Parts Locked — {jc['job_card_no']}",
                "job_card_id": job_card_id,
                "job_card_no": jc["job_card_no"],
                "lock_state": PartOrderLockState.LOCKED_READ_ONLY.value,
                "baseline_count": len(baseline_items),
                "confirmed_by_name": req.confirmed_by_name,
                "visibility": "Shared_Asset_Thread",
                "quick_action": "OPEN_JOB_CARD",
                "quick_action_label": "View Locked Parts",
            },
            idempotency_key=f"part-order-locked:{req.idempotency_key}",
            occurred_at=confirmed_dt,
        )

        self._publish_realtime_part_order(
            self.db.get_job_card_by_id(job_card_id) or jc,
            "PRE_DEPARTURE_LOCKED",
            now,
        )
        return {
            "job_card_id": job_card_id,
            "pre_departure_locked": True,
            "already_locked": already_locked,
            "baseline_items": baseline_items,
            "part_order_items": locked_items,
            "chat_message": chat_msg,
            "server_time_utc": now.isoformat(),
        }

    def request_additional_part(
        self,
        *,
        job_card_id: str,
        req: RequestAdditionalPartRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, _ = self._resolve_channel_target(jc)

        dash_raw = req.dashboard_unit_price if req.dashboard_unit_price is not None else req.erp_unit_price
        erp, dash, subtotal, billable = compute_part_line_subtotal(
            qty=req.qty,
            erp_unit_price=req.erp_unit_price,
            dashboard_unit_price=dash_raw,
            is_billable=req.is_billable,
            coverage_type=req.coverage_type,
            item_code=req.erpnext_item_code,
        )

        line_id = f"pol-add-{uuid.uuid4().hex[:12]}"
        record = {
            "part_order_line_id": line_id,
            "idempotency_key": req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": asset_id,
            "origin_type": PartOrderOriginType.ADDITIONAL_REQUESTED.value,
            "lock_state": PartOrderLockState.DRAFT.value,
            "approval_status": PartApprovalStatus.PENDING_APPROVAL.value,
            "erpnext_item_code": req.erpnext_item_code.strip(),
            "item_name": req.item_name.strip(),
            "qty": float(req.qty),
            "uom": req.uom.strip(),
            "erp_unit_price": erp,
            "dashboard_unit_price": dash,
            "is_billable": billable,
            "coverage_type": req.coverage_type.value,
            "line_subtotal": subtotal,
            "photo_attachment_id": req.photo_attachment_id,
            "created_at_device": ensure_utc(req.created_at_device) if req.created_at_device else now,
            "approved_by_id": None,
            "approved_at_server": None,
            "rejection_reason": None,
            "created_at": now,
            "updated_at": now,
        }
        stored, is_dup = self.db.create_part_order_item_idempotent(record)
        if not is_dup:
            self._publish_realtime_part_order(jc, "ADDITIONAL_REQUESTED", now)
        return {
            "part_order_item": stored,
            "deduplicated": is_dup,
            "server_time_utc": now.isoformat(),
        }

    def approve_additional_part(
        self,
        *,
        job_card_id: str,
        part_order_line_id: str,
        req: ApproveAdditionalPartRequest,
    ) -> dict[str, Any]:
        """`onAdditionalPartApproved`: marks line APPROVED, starts geo-gated delivery timer, updates billing & channel."""
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        item = self.db.get_part_order_item(part_order_line_id)
        if not item or item["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "PART_ORDER_LINE_NOT_FOUND", f"Part line {part_order_line_id} not found")

        if item["origin_type"] != PartOrderOriginType.ADDITIONAL_REQUESTED.value:
            raise AuthServiceError(
                409,
                "BASELINE_PART_DOES_NOT_REQUIRE_APPROVAL",
                "Only ADDITIONAL_REQUESTED part lines go through additional part approval.",
            )

        if item["approval_status"] == PartApprovalStatus.REJECTED.value:
            raise AuthServiceError(409, "PART_ORDER_REJECTED", "Cannot approve a rejected part order line.")

        existing_timer = self.db.get_delivery_timer_by_part_line(part_order_line_id)
        if item["approval_status"] == PartApprovalStatus.APPROVED.value and existing_timer is not None:
            return {
                "part_order_item": item,
                "delivery_timer": existing_timer,
                "cost_breakdown": jc.get("cost_breakdown", {}),
                "deduplicated": True,
                "server_time_utc": now.isoformat(),
            }

        dash_raw = req.dashboard_unit_price if req.dashboard_unit_price is not None else float(item["dashboard_unit_price"])
        erp, dash, subtotal, billable = compute_part_line_subtotal(
            qty=float(item["qty"]),
            erp_unit_price=float(item["erp_unit_price"]),
            dashboard_unit_price=dash_raw,
            is_billable=bool(item["is_billable"]),
            coverage_type=PartCoverageType(item["coverage_type"]),
            item_code=item["erpnext_item_code"],
        )

        approved_item = self.db.update_part_order_item(
            {
                **item,
                "lock_state": PartOrderLockState.LOCKED_READ_ONLY.value,
                "approval_status": PartApprovalStatus.APPROVED.value,
                "erp_unit_price": erp,
                "dashboard_unit_price": dash,
                "is_billable": billable,
                "line_subtotal": subtotal,
                "approved_by_id": req.approved_by_id,
                "approved_at_server": now,
                "updated_at": now,
            }
        )

        asset_id, channel_id = self._resolve_channel_target(jc)
        site_lat, site_lng, radius_m = self._resolve_site_geofence(
            jc,
            override_lat=req.site_lat,
            override_lng=req.site_lng,
            override_radius=req.geofence_radius_m,
        )
        started_device = ensure_utc(req.started_at_device) if req.started_at_device else now

        timer_record = {
            "delivery_timer_id": f"dlv-{uuid.uuid4().hex[:12]}",
            "idempotency_key": f"dlv-timer:{req.idempotency_key}",
            "job_card_id": job_card_id,
            "part_order_line_id": part_order_line_id,
            "asset_id": asset_id,
            "channel_id": channel_id,
            "timer_status": DeliveryTimerStatus.RUNNING_TO_SITE.value,
            "started_at_device": started_device,
            "started_monotonic_ms": int(req.started_monotonic_ms),
            "started_at_server": now,
            "arrived_at_device": None,
            "arrived_monotonic_ms": None,
            "arrived_at_server": None,
            "elapsed_delivery_ms": 0,
            "site_lat": site_lat,
            "site_lng": site_lng,
            "geofence_radius_m": radius_m,
            "arrival_lat": None,
            "arrival_lng": None,
            "arrival_accuracy_m": None,
            "distance_to_site_m": None,
            "is_mock_location": False,
            "site_geo_matched": False,
            "geo_override_reason": None,
            "geo_override_by": None,
            "received_by_name": None,
            "received_by_role_or_id": None,
            "delivery_pricing_mode": req.delivery_pricing_mode.value,
            "delivery_rate": round(float(req.delivery_rate), 2),
            "delivery_base_fee": round(float(req.delivery_base_fee), 2),
            "delivery_billable_amount": 0.0,
            "created_at": now,
            "updated_at": now,
        }
        stored_timer, timer_dup = self.db.create_delivery_timer_idempotent(timer_record)
        saved_jc = self._recalculate_job_card_billing(jc, now)

        chat_msg = self._emit_channel_card(
            jc=saved_jc,
            kind=ChatMessageKind.ADDITIONAL_PART_APPROVED,
            body_text=(
                f"Additional Part APPROVED ({saved_jc['job_card_no']}): "
                f"{approved_item['item_name']} × {approved_item['qty']:g} {approved_item['uom']} "
                f"by {req.approved_by_name} • Delivery Timer RUNNING_TO_SITE (locked until site geo match)."
            ),
            payload={
                "card_title": f"Additional Part Approved & In Transit — {saved_jc['job_card_no']}",
                "job_card_id": job_card_id,
                "job_card_no": saved_jc["job_card_no"],
                "part_order_line_id": part_order_line_id,
                "delivery_timer_id": stored_timer["delivery_timer_id"],
                "erpnext_item_code": approved_item["erpnext_item_code"],
                "item_name": approved_item["item_name"],
                "qty": approved_item["qty"],
                "uom": approved_item["uom"],
                "erp_unit_price": erp,
                "dashboard_unit_price": dash,
                "line_subtotal": subtotal,
                "delivery_pricing_mode": stored_timer["delivery_pricing_mode"],
                "delivery_rate": stored_timer["delivery_rate"],
                "timer_status": DeliveryTimerStatus.RUNNING_TO_SITE.value,
                "visibility": "Shared_Asset_Thread",
                "quick_action": "OPEN_JOB_CARD",
                "quick_action_label": "Track Part Delivery",
            },
            idempotency_key=f"additional-part-approved:{req.idempotency_key}",
            occurred_at=now,
        )

        self._publish_realtime_part_order(saved_jc, "ADDITIONAL_APPROVED", now)
        return {
            "part_order_item": approved_item,
            "delivery_timer": stored_timer,
            "cost_breakdown": saved_jc.get("cost_breakdown", {}),
            "chat_message": chat_msg,
            "deduplicated": timer_dup,
            "server_time_utc": now.isoformat(),
        }

    def reject_additional_part(
        self,
        *,
        job_card_id: str,
        part_order_line_id: str,
        req: RejectAdditionalPartRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        item = self.db.get_part_order_item(part_order_line_id)
        if not item or item["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "PART_ORDER_LINE_NOT_FOUND", f"Part line {part_order_line_id} not found")
        if item["approval_status"] == PartApprovalStatus.APPROVED.value:
            raise AuthServiceError(409, "ADDITIONAL_PART_ALREADY_APPROVED", "Cannot reject an already approved part.")

        rejected = self.db.update_part_order_item(
            {
                **item,
                "approval_status": PartApprovalStatus.REJECTED.value,
                "rejection_reason": req.rejection_reason.strip(),
                "approved_by_id": req.rejected_by_id,
                "updated_at": now,
            }
        )
        saved_jc = self._recalculate_job_card_billing(jc, now)
        self._publish_realtime_part_order(saved_jc, "ADDITIONAL_REJECTED", now)
        return {
            "part_order_item": rejected,
            "cost_breakdown": saved_jc.get("cost_breakdown", {}),
            "server_time_utc": now.isoformat(),
        }

    def stop_delivery_timer_on_site_arrival(
        self,
        *,
        job_card_id: str,
        delivery_timer_id: str,
        req: StopDeliveryTimerOnArrivalRequest,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        """`stopDeliveryTimerOnSiteArrival`: blocks stopping unless site geolocation matches (or verified admin override)."""
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        timer = self.db.get_delivery_timer(delivery_timer_id)
        if not timer or timer["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "DELIVERY_TIMER_NOT_FOUND", f"Delivery timer {delivery_timer_id} not found")

        if timer["timer_status"] == DeliveryTimerStatus.ARRIVED_AT_SITE.value:
            return {
                "delivery_timer": timer,
                "cost_breakdown": jc.get("cost_breakdown", {}),
                "deduplicated": True,
                "server_time_utc": now.isoformat(),
            }

        if timer["timer_status"] != DeliveryTimerStatus.RUNNING_TO_SITE.value:
            raise AuthServiceError(
                409,
                "DELIVERY_TIMER_NOT_RUNNING",
                f"Delivery timer {delivery_timer_id} is in status {timer['timer_status']} and cannot be stopped.",
            )

        site_lat = timer.get("site_lat")
        site_lng = timer.get("site_lng")
        radius_m = float(timer.get("geofence_radius_m") or self.config.default_geofence_radius_m)
        if site_lat is None or site_lng is None:
            site_lat, site_lng, radius_m = self._resolve_site_geofence(jc)

        distance_to_site_m: Optional[float] = None
        site_geo_matched = False
        blocking_reason: Optional[str] = None
        override_applied = False

        if req.is_mock_location:
            if req.admin_geo_override and is_admin and req.geo_override_reason and len(req.geo_override_reason.strip()) >= 5:
                override_applied = True
                site_geo_matched = True
            else:
                blocking_reason = (
                    "Cannot stop Part Delivery Timer: mock/spoofed GPS location detected. "
                    "Disable mock location or supply a verified admin override."
                )
        elif site_lat is not None and site_lng is not None:
            geo_eval = evaluate_geofence(
                lat=req.lat,
                lng=req.lng,
                accuracy_m=req.accuracy_m,
                site_lat=float(site_lat),
                site_lng=float(site_lng),
                geofence_radius_m=radius_m,
                max_accuracy_m=self.config.max_gps_accuracy_m,
                is_mock_location=False,
            )
            distance_to_site_m = round(geo_eval.distance_from_site_m, 1)
            if geo_eval.within_geofence:
                site_geo_matched = True
            elif req.admin_geo_override and is_admin and req.geo_override_reason and len(req.geo_override_reason.strip()) >= 5:
                override_applied = True
                site_geo_matched = True
            else:
                if geo_eval.accuracy_exceeded:
                    blocking_reason = (
                        f"Cannot stop Part Delivery Timer: GPS accuracy ({req.accuracy_m:.0f}m) exceeds maximum "
                        f"allowed ({self.config.max_gps_accuracy_m:.0f}m). Move outdoors for a clearer fix."
                    )
                else:
                    blocking_reason = (
                        f"Cannot stop Part Delivery Timer: delivery is {distance_to_site_m:.0f}m from site "
                        f"(must be within {radius_m:.0f}m site geofence)."
                    )
        else:
            distance_to_site_m = 0.0
            site_geo_matched = True

        if not site_geo_matched:
            # Record failed stop attempt coordinates while keeping timer RUNNING_TO_SITE
            self.db.update_delivery_timer(
                {
                    **timer,
                    "site_lat": site_lat,
                    "site_lng": site_lng,
                    "geofence_radius_m": radius_m,
                    "arrival_lat": req.lat,
                    "arrival_lng": req.lng,
                    "arrival_accuracy_m": req.accuracy_m,
                    "distance_to_site_m": distance_to_site_m,
                    "is_mock_location": req.is_mock_location,
                    "site_geo_matched": False,
                    "updated_at": now,
                }
            )
            self.db.append_audit_log(
                event_id=f"geo-{uuid.uuid4().hex[:12]}",
                idempotency_key=f"delivery-stop-blocked:{delivery_timer_id}:{req.idempotency_key}",
                session_id=None,
                subject_id=req.received_by_role_or_id,
                role="Technician",
                device_id=None,
                asset_id=timer.get("asset_id"),
                action_type=AuditActionType.GEO_MISMATCH.value,
                device_timestamp=req.arrived_at_device,
                monotonic_offset_ms=req.arrived_monotonic_ms,
                server_received_at=now,
                clock_skew_seconds=None,
                lat=req.lat,
                lng=req.lng,
                accuracy_m=req.accuracy_m,
                distance_from_site_m=distance_to_site_m,
                within_geofence=False,
                is_mock_location=req.is_mock_location,
                verification_status=(
                    VerificationStatus.REJECTED.value
                    if req.is_mock_location
                    else VerificationStatus.FLAGGED_REVIEW.value
                ),
                metadata={
                    "delivery_timer_id": delivery_timer_id,
                    "job_card_id": job_card_id,
                    "blocked_stop": True,
                },
            )
            raise AuthServiceError(
                409,
                "DELIVERY_STOP_GEO_GATE_BLOCKED",
                blocking_reason or "Part Delivery Timer cannot stop until site geolocation matches.",
                details={
                    "delivery_timer_id": delivery_timer_id,
                    "timer_status": DeliveryTimerStatus.RUNNING_TO_SITE.value,
                    "distance_to_site_m": distance_to_site_m,
                    "geofence_radius_m": radius_m,
                    "is_mock_location": req.is_mock_location,
                    "site_geo_matched": False,
                },
            )

        # Compute authoritative delivery duration (monotonic delta preferred, else server delta)
        start_mono = timer.get("started_monotonic_ms")
        if start_mono is not None and req.arrived_monotonic_ms > int(start_mono):
            elapsed_ms = int(req.arrived_monotonic_ms) - int(start_mono)
        else:
            start_dt = _parse_iso(timer.get("started_at_server"), now)
            elapsed_ms = max(0, int((now - start_dt).total_seconds() * 1000))

        pricing_mode = DeliveryPricingMode(timer.get("delivery_pricing_mode", DeliveryPricingMode.PER_HOUR.value))
        delivery_fee = compute_delivery_billable_amount(
            elapsed_ms=elapsed_ms,
            pricing_mode=pricing_mode,
            delivery_rate=float(timer.get("delivery_rate") or 0.0),
            delivery_base_fee=float(timer.get("delivery_base_fee") or 0.0),
        )

        arrived_device = ensure_utc(req.arrived_at_device) if req.arrived_at_device else now
        stopped_timer = self.db.update_delivery_timer(
            {
                **timer,
                "timer_status": DeliveryTimerStatus.ARRIVED_AT_SITE.value,
                "arrived_at_device": arrived_device,
                "arrived_monotonic_ms": int(req.arrived_monotonic_ms),
                "arrived_at_server": now,
                "elapsed_delivery_ms": elapsed_ms,
                "site_lat": site_lat,
                "site_lng": site_lng,
                "geofence_radius_m": radius_m,
                "arrival_lat": req.lat,
                "arrival_lng": req.lng,
                "arrival_accuracy_m": req.accuracy_m,
                "distance_to_site_m": distance_to_site_m,
                "is_mock_location": req.is_mock_location,
                "site_geo_matched": True,
                "geo_override_reason": req.geo_override_reason.strip() if override_applied and req.geo_override_reason else None,
                "geo_override_by": (req.geo_override_by or "Admin") if override_applied else None,
                "received_by_name": req.received_by_name.strip(),
                "received_by_role_or_id": req.received_by_role_or_id.strip(),
                "delivery_billable_amount": delivery_fee,
                "updated_at": now,
            }
        )

        saved_jc = self._recalculate_job_card_billing(jc, now)
        part_line = self.db.get_part_order_item(timer["part_order_line_id"])
        part_label = f"{part_line['item_name']} × {part_line['qty']:g}" if part_line else timer["part_order_line_id"]
        hms = _format_hms(elapsed_ms)

        chat_msg = self._emit_channel_card(
            jc=saved_jc,
            kind=ChatMessageKind.ADDITIONAL_PART_ARRIVED,
            body_text=(
                f"Additional Part ARRIVED at Site ({saved_jc['job_card_no']}): {part_label} • "
                f"Received by {req.received_by_name.strip()} • Delivery time: {hms} • "
                f"Site Geo Sync: {'Admin Override ✓' if override_applied else 'Matched ✓'} "
                f"• Delivery Fee: KES {delivery_fee:,.2f}"
            ),
            payload={
                "card_title": f"Additional Part Arrived at Site — {saved_jc['job_card_no']}",
                "job_card_id": job_card_id,
                "job_card_no": saved_jc["job_card_no"],
                "part_order_line_id": timer["part_order_line_id"],
                "delivery_timer_id": delivery_timer_id,
                "part_label": part_label,
                "timer_status": DeliveryTimerStatus.ARRIVED_AT_SITE.value,
                "elapsed_delivery_ms": elapsed_ms,
                "elapsed_delivery_hms": hms,
                "distance_to_site_m": distance_to_site_m,
                "site_geo_matched": True,
                "received_by_name": req.received_by_name.strip(),
                "received_by_role_or_id": req.received_by_role_or_id.strip(),
                "delivery_pricing_mode": pricing_mode.value,
                "delivery_billable_amount": delivery_fee,
                "additional_parts_billable_total": saved_jc["cost_breakdown"].get("additional_parts_billable_total", 0.0),
                "grand_total": saved_jc["cost_breakdown"].get("grand_total", 0.0),
                "visibility": "Shared_Asset_Thread",
                "quick_action": "OPEN_JOB_CARD",
                "quick_action_label": "Review Job Card Billing",
            },
            idempotency_key=f"additional-part-arrived:{req.idempotency_key}",
            occurred_at=arrived_device,
        )

        self._publish_realtime_part_order(saved_jc, "DELIVERY_ARRIVED", now)
        return {
            "delivery_timer": stopped_timer,
            "part_order_item": part_line,
            "cost_breakdown": saved_jc.get("cost_breakdown", {}),
            "chat_message": chat_msg,
            "deduplicated": False,
            "server_time_utc": now.isoformat(),
        }
