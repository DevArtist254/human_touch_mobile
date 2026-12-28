"""Locked Pre-Departure Work Done, Dashboard-Priced New Work Orders & Photo-Gated Completion Service.

Enforces:
1. Pre-departure baseline Work Done items and their prices are configured exclusively on the
   Dashboard/Backend before departure. Once Pre-Site Checklist is confirmed (`onPreSiteChecklistConfirmed`),
   baseline items become `LOCKED_READ_ONLY` — neither technicians nor mobile requests can edit their
   descriptions, quantities, or prices (403/409).
2. Any additional work discovered on site must be submitted as an `ADDITIONAL_WORK_ORDER` with
   `approval_status = PENDING_APPROVAL` and `unit_rate = None` (`line_total = 0.0`). Any technician
   request attempting to pass or modify `unit_rate` or `line_total` is rejected (`403`).
3. Only `Admin` / `Supervisor` roles on the Dashboard/Backend can approve/reject an
   `ADDITIONAL_WORK_ORDER` and set `approved_unit_rate` + `coverage_type` (`Billable` | `Warranty`
   | `AMC` | `Goodwill`).
4. Photo-Gated Completion (`complete_work_done_with_photo`): the ONLY way a technician can mark
   any Work Done item as `COMPLETED` is by attaching a completion photo (`completion_photo_id`
   required, `photo_tag = "After_Work"`). Unapproved (`PENDING_APPROVAL`/`REJECTED`) or photo-less
   completion attempts are strictly rejected (`409` / `422`). Completion indexes the photo in the
   Job Card gallery (`job_attachments`), recalculates Job Card billing totals, and emits a
   `WORK_DONE_PHOTO_COMPLETED` card to `#asset-<asset_id>` or `#job-<job_card_no>`.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from .chat_service import AssetChatService, ChatMessageKind
from .config import AuthConfig
from .database import PurveyorDatabase
from .models import (
    UnifiedAdditionalRequestApprovePayload,
    UnifiedAdditionalRequestCreate,
)
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class WorkDoneOriginType(str, Enum):
    PRE_DEPARTURE_BASELINE = "PRE_DEPARTURE_BASELINE"
    ADDITIONAL_WORK_ORDER = "ADDITIONAL_WORK_ORDER"


class WorkDoneLockState(str, Enum):
    DRAFT = "DRAFT"
    LOCKED_READ_ONLY = "LOCKED_READ_ONLY"


class WorkDoneApprovalStatus(str, Enum):
    NOT_REQUIRED = "NOT_REQUIRED"
    PENDING_APPROVAL = "PENDING_APPROVAL"
    APPROVED = "APPROVED"
    REJECTED = "REJECTED"


class WorkDoneCompletionStatus(str, Enum):
    PENDING = "PENDING"
    COMPLETED = "COMPLETED"


class WorkDoneCoverageType(str, Enum):
    BILLABLE = "Billable"
    WARRANTY = "Warranty"
    AMC = "AMC"
    GOODWILL = "Goodwill"


class StageBaselineWorkDoneRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    title: str = Field(..., min_length=1, max_length=200)
    description: str = Field(default="", max_length=1000)
    category: str = Field(default="Service", min_length=1, max_length=120)
    service_item_code: str = Field(default="SVC-WORK", min_length=1, max_length=120)
    qty: float = Field(default=1.0, gt=0.0)
    unit_rate: float = Field(..., ge=0.0)
    is_billable: bool = True
    coverage_type: WorkDoneCoverageType = WorkDoneCoverageType.BILLABLE
    linked_component_code: Optional[str] = Field(default=None, max_length=120)
    linked_filter_unit_id: Optional[str] = Field(default=None, max_length=120)
    linked_prompt_id: Optional[str] = Field(default=None, max_length=120)
    out_of_bom_reason: Optional[str] = Field(default=None, max_length=400)


class UpdateWorkDoneItemRequest(BaseModel):
    title: Optional[str] = None
    description: Optional[str] = None
    category: Optional[str] = None
    service_item_code: Optional[str] = None
    qty: Optional[float] = Field(default=None, gt=0.0)
    unit_rate: Optional[float] = Field(default=None, ge=0.0)
    line_total: Optional[float] = Field(default=None, ge=0.0)
    is_billable: Optional[bool] = None
    coverage_type: Optional[WorkDoneCoverageType] = None


class LockPreDepartureWorkDoneRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    confirmed_by_name: str = Field(default="Field Technician", min_length=1, max_length=120)
    confirmed_at_device: Optional[datetime] = None
    monotonic_elapsed_ms: int = Field(default=0, ge=0)


class RequestAdditionalWorkDoneRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    title: str = Field(..., min_length=1, max_length=200)
    description: str = Field(default="", max_length=1000)
    category: str = Field(default="Additional Service", min_length=1, max_length=120)
    service_item_code: str = Field(default="SVC-ADD-WORK", min_length=1, max_length=120)
    qty: float = Field(default=1.0, gt=0.0)
    request_evidence_photo_id: Optional[str] = None
    requested_at_device: Optional[datetime] = None
    linked_component_code: Optional[str] = Field(default=None, max_length=120)
    linked_filter_unit_id: Optional[str] = Field(default=None, max_length=120)
    linked_prompt_id: Optional[str] = Field(default=None, max_length=120)
    out_of_bom_reason: Optional[str] = Field(default=None, max_length=400)
    # Accepted solely to detect & reject forbidden mobile technician price tampering with 403
    unit_rate: Optional[float] = None
    line_total: Optional[float] = None


class ApproveAdditionalWorkDoneRequest(BaseModel):
    approved_unit_rate: float = Field(..., ge=0.0)
    coverage_type: WorkDoneCoverageType = WorkDoneCoverageType.BILLABLE
    is_billable: bool = True
    approved_by_admin_id: str = Field(default="admin", min_length=1, max_length=120)
    approved_by_name: str = Field(default="Operations Admin", min_length=1, max_length=120)


class RejectAdditionalWorkDoneRequest(BaseModel):
    rejection_reason: str = Field(..., min_length=3, max_length=400)
    rejected_by_admin_id: str = Field(default="admin", min_length=1, max_length=120)


class CompleteWorkDoneWithPhotoRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    completion_photo_id: Optional[str] = None
    completion_photo_local_uri: Optional[str] = None
    completion_photo_remote_url: Optional[str] = None
    completion_photo_thumbnail_url: Optional[str] = None
    completed_by_tech_id: Optional[str] = None
    completed_by_tech_name: Optional[str] = None
    completed_at_device: Optional[datetime] = None
    completed_monotonic_ms: int = Field(default=0, ge=0)
    caption: str = Field(default="", max_length=400)
    observed_auto_head_schedule: Optional[str] = Field(default=None, max_length=40)
    media_type: Optional[str] = Field(default=None, max_length=64)
    clip_duration_sec: Optional[int] = Field(default=None, ge=1, le=60)


def _parse_iso(value: Any, fallback: datetime) -> datetime:
    if isinstance(value, datetime):
        return ensure_utc(value)
    if isinstance(value, str) and value.strip():
        return ensure_utc(datetime.fromisoformat(value.strip().replace("Z", "+00:00")))
    return ensure_utc(fallback)


def compute_work_done_line_total(
    qty: float,
    unit_rate: Optional[float],
    is_billable: bool,
    coverage_type: WorkDoneCoverageType,
) -> tuple[float, bool]:
    eff_billable = bool(is_billable and coverage_type == WorkDoneCoverageType.BILLABLE)
    if unit_rate is None:
        return 0.0, eff_billable
    gross = round(max(0.0, float(qty)) * max(0.0, float(unit_rate)), 2)
    return (gross if eff_billable else 0.0), eff_billable


def compute_authoritative_work_done_totals(
    items: list[dict[str, Any]],
) -> tuple[float, float, list[dict[str, Any]]]:
    """Calculates authoritative billable & covered totals across `job_work_done_items`.

    Billing rule:
    - `PRE_DEPARTURE_BASELINE`: included once `completion_status == COMPLETED` (or while still in
      unlocked `DRAFT` pre-dispatch state for quote preview).
    - `ADDITIONAL_WORK_ORDER`: included ONLY when `approval_status == APPROVED` AND
      `completion_status == COMPLETED`.
    - `Warranty` / `AMC` / `Goodwill` lines remain excluded from billable total and roll into
      `work_done_covered_total`.
    """
    billable_total = 0.0
    covered_total = 0.0
    billable_lines: list[dict[str, Any]] = []

    for item in items:
        origin = str(item.get("origin_type") or WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value)
        approval = str(item.get("approval_status") or WorkDoneApprovalStatus.NOT_REQUIRED.value)
        completion = str(item.get("completion_status") or WorkDoneCompletionStatus.PENDING.value)
        rate = item.get("unit_rate")
        qty = float(item.get("qty") or 1.0)
        cov = str(item.get("coverage_type") or WorkDoneCoverageType.BILLABLE.value)
        eff_billable = bool(item.get("is_billable")) and cov == WorkDoneCoverageType.BILLABLE.value

        eligible = False
        if origin == WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value:
            eligible = completion == WorkDoneCompletionStatus.COMPLETED.value
        elif origin == WorkDoneOriginType.ADDITIONAL_WORK_ORDER.value:
            eligible = (
                approval == WorkDoneApprovalStatus.APPROVED.value
                and completion == WorkDoneCompletionStatus.COMPLETED.value
            )

        if not eligible or rate is None:
            continue

        gross = round(qty * float(rate), 2)
        if eff_billable:
            billable_total += gross
            billable_lines.append(item)
        else:
            covered_total += gross

    return round(billable_total, 2), round(covered_total, 2), billable_lines


class WorkDoneService:
    """Manages locked pre-departure work done, dashboard-priced new work orders, and photo-gated completion."""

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

    def _require_job_card(self, job_card_id: str) -> dict[str, Any]:
        job = self.db.get_job_card_by_id(job_card_id)
        if not job:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        return job

    def _resolve_channel_id(self, job: dict[str, Any]) -> str:
        channel_id = job.get("channel_id")
        if channel_id:
            return str(channel_id)
        if job.get("asset_id"):
            return f"asset-{job['asset_id']}"
        return f"job-{job['job_card_no']}"

    def _ensure_channel(self, job: dict[str, Any]) -> str:
        channel_id = self._resolve_channel_id(job)
        if self.chat_service is not None:
            if job.get("asset_id"):
                ch = self.chat_service.ensure_channel_for_asset(
                    asset_id=job["asset_id"],
                    site_name=job.get("site_name") or job.get("site_location"),
                    system_type=job.get("system_type"),
                )
                return str(ch["channel_id"])
            members = list(job.get("assigned_technicians") or [])
            if job.get("assigned_technician") and job["assigned_technician"] not in members:
                members.insert(0, job["assigned_technician"])
            ch = self.chat_service.ensure_channel_for_job_card(
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=members,
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
            )
            return str(ch["channel_id"])
        return channel_id

    def _is_baseline_locked(self, job_card_id: str) -> bool:
        items = self.db.list_work_done_items(job_card_id)
        return any(
            i["origin_type"] == WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value
            and i["lock_state"] == WorkDoneLockState.LOCKED_READ_ONLY.value
            for i in items
        )

    def _publish_realtime_work_done(self, job: dict[str, Any], action: str, now: datetime) -> None:
        if self.realtime_hub is None:
            return
        try:
            from .realtime import RealtimeEventType

            summary = self.get_summary(job["id"])
            self.realtime_hub.publish(
                event_type=RealtimeEventType.BILLING_RULES_UPDATED,
                job_card_id=job["id"],
                asset_id=job.get("asset_id"),
                channel_id=self._resolve_channel_id(job),
                target_technicians=list(job.get("assigned_technicians") or [job.get("assigned_technician") or ""]),
                payload={
                    "work_done_action": action,
                    "work_done_summary": summary,
                    "cost_breakdown": job.get("cost_breakdown", {}),
                    "updated_at": now.isoformat(),
                },
                occurred_at=now,
            )
        except Exception:
            pass

    def _recalculate_job_card_billing(self, job_card_id: str, now: datetime) -> dict[str, Any]:
        job = self._require_job_card(job_card_id)
        work_items = self.db.list_work_done_items(job_card_id)
        part_items = self.db.list_part_order_items(job_card_id)
        timers = self.db.list_delivery_timers(job_card_id)

        work_billable, work_covered, _ = compute_authoritative_work_done_totals(work_items)

        additional_parts_billable = round(
            sum(
                float(i.get("line_subtotal") or 0.0)
                for i in part_items
                if i.get("origin_type") == "ADDITIONAL_REQUESTED"
                and i.get("approval_status") == "APPROVED"
                and i.get("is_billable")
                and i.get("coverage_type") == "Billable"
            ),
            2,
        )
        additional_parts_covered = round(
            sum(
                round(float(i.get("qty") or 0.0) * float(i.get("dashboard_unit_price") or 0.0), 2)
                for i in part_items
                if i.get("origin_type") == "ADDITIONAL_REQUESTED"
                and i.get("approval_status") == "APPROVED"
                and (not i.get("is_billable") or i.get("coverage_type") != "Billable")
            ),
            2,
        )
        delivery_billable = round(
            sum(
                float(t.get("delivery_billable_amount") or 0.0)
                for t in timers
                if t.get("timer_status") == "ARRIVED_AT_SITE"
            ),
            2,
        )

        cb = dict(job.get("cost_breakdown") or {})
        time_total = float(cb.get("time_on_site_total") or 0.0)
        transport_total = float(cb.get("transport_total") or 0.0)
        parts_billable = float(cb.get("parts_billable_total") or 0.0)

        cb["work_done_billable_total"] = work_billable
        cb["work_done_covered_total"] = work_covered
        cb["additional_parts_billable_total"] = additional_parts_billable
        cb["additional_parts_covered_total"] = additional_parts_covered
        cb["delivery_billable_amount"] = delivery_billable
        cb["grand_total"] = round(
            time_total
            + transport_total
            + work_billable
            + parts_billable
            + additional_parts_billable
            + delivery_billable,
            2,
        )
        job["cost_breakdown"] = cb
        job["updated_at"] = now
        return self.db.save_job_card(job)

    def get_summary(self, job_card_id: str) -> dict[str, Any]:
        from .asset_bom_guardrail import annotate_work_done_items_with_bom, build_asset_bom_guardrail

        job = self._require_job_card(job_card_id)
        items = self.db.list_work_done_items(job_card_id)
        guardrail = build_asset_bom_guardrail(self.db, job.get("asset_id"))
        annotated_items = annotate_work_done_items_with_bom(items, guardrail)
        work_billable, work_covered, _ = compute_authoritative_work_done_totals(items)
        return {
            "job_card_id": job_card_id,
            "job_card_no": job["job_card_no"],
            "pre_departure_locked": self._is_baseline_locked(job_card_id),
            "pre_departure_work_done_locked": self._is_baseline_locked(job_card_id),
            "work_done_items": annotated_items,
            "asset_bom_guardrail": guardrail,
            "work_done_billable_total": work_billable,
            "work_done_covered_total": work_covered,
            "completed_count": sum(1 for i in items if i["completion_status"] == WorkDoneCompletionStatus.COMPLETED.value),
            "pending_approval_count": sum(1 for i in items if i["approval_status"] == WorkDoneApprovalStatus.PENDING_APPROVAL.value),
            "pending_completion_count": sum(
                1
                for i in items
                if i["completion_status"] != WorkDoneCompletionStatus.COMPLETED.value
                and i["approval_status"] in {WorkDoneApprovalStatus.NOT_REQUIRED.value, WorkDoneApprovalStatus.APPROVED.value}
            ),
            "cost_breakdown": job.get("cost_breakdown", {}),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def stage_baseline_work_item(
        self,
        job_card_id: str,
        req: StageBaselineWorkDoneRequest,
        *,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        if not is_admin:
            raise AuthServiceError(
                403,
                "WORK_DONE_PRICE_EDIT_FORBIDDEN",
                "Only Dashboard Admin / Supervisor can configure pre-departure baseline Work Done items and prices.",
            )
        job = self._require_job_card(job_card_id)
        if self._is_baseline_locked(job_card_id):
            raise AuthServiceError(
                409,
                "WORK_DONE_LOCKED_READ_ONLY",
                "Pre-departure baseline Work Done items are LOCKED_READ_ONLY after Pre-Site Checklist confirmation.",
            )

        now = ensure_utc(self.auth.now())
        channel_id = self._ensure_channel(job)
        line_total, eff_billable = compute_work_done_line_total(
            qty=req.qty,
            unit_rate=req.unit_rate,
            is_billable=req.is_billable,
            coverage_type=req.coverage_type,
        )
        record = {
            "work_item_id": f"wdi-{uuid.uuid4().hex[:10]}",
            "idempotency_key": req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": job.get("asset_id"),
            "channel_id": channel_id,
            "origin_type": WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value,
            "lock_state": WorkDoneLockState.DRAFT.value,
            "approval_status": WorkDoneApprovalStatus.NOT_REQUIRED.value,
            "title": req.title.strip(),
            "description": req.description.strip(),
            "category": req.category.strip() or "Service",
            "service_item_code": req.service_item_code.strip() or "SVC-WORK",
            "qty": float(req.qty),
            "unit_rate": round(float(req.unit_rate), 2),
            "is_billable": eff_billable,
            "coverage_type": req.coverage_type.value,
            "line_total": line_total,
            "completion_status": WorkDoneCompletionStatus.PENDING.value,
            "linked_prompt_id": (req.linked_prompt_id or "").strip() or None,
            "linked_filter_unit_id": (req.linked_filter_unit_id or "").strip() or None,
            "created_at": now,
            "updated_at": now,
        }
        saved, deduplicated = self.db.create_work_done_item(record)
        if saved.get("linked_prompt_id") and not deduplicated:
            self.db.update_admin_prompt_status(
                prompt_id=str(saved["linked_prompt_id"]),
                status="JOB_CARD_CREATED",
                updated_at=now,
                linked_job_card_id=job_card_id,
                follow_up_outcome="SERVICE_APPROVED",
                clear_next_reminder=True,
            )
        updated_job = self._recalculate_job_card_billing(job_card_id, now)
        self._publish_realtime_work_done(updated_job, "BASELINE_STAGED", now)
        return {
            "work_done_item": saved,
            "deduplicated": deduplicated,
            "summary": self.get_summary(job_card_id),
        }

    def update_work_done_item(
        self,
        job_card_id: str,
        work_item_id: str,
        req: UpdateWorkDoneItemRequest,
        *,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        self._require_job_card(job_card_id)
        existing = self.db.get_work_done_item(work_item_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "WORK_DONE_ITEM_NOT_FOUND", f"Work Done item {work_item_id} not found")

        if not is_admin:
            if req.unit_rate is not None or req.line_total is not None:
                raise AuthServiceError(
                    403,
                    "WORK_DONE_PRICE_EDIT_FORBIDDEN",
                    "Technicians cannot set or edit Work Done prices on mobile; pricing is Dashboard-only.",
                )
            if existing["lock_state"] == WorkDoneLockState.LOCKED_READ_ONLY.value:
                raise AuthServiceError(
                    409,
                    "WORK_DONE_LOCKED_READ_ONLY",
                    "Pre-departure Work Done item is LOCKED_READ_ONLY; technicians cannot modify scope, quantity, or price.",
                )
            raise AuthServiceError(
                403,
                "WORK_DONE_EDIT_FORBIDDEN",
                "Technicians cannot edit Work Done items directly. Submit an Additional Work Order or complete with a photo.",
            )

        if existing["lock_state"] == WorkDoneLockState.LOCKED_READ_ONLY.value:
            raise AuthServiceError(
                409,
                "WORK_DONE_LOCKED_READ_ONLY",
                f"Work Done item '{existing['title']}' is LOCKED_READ_ONLY and cannot be edited.",
            )
        if existing["completion_status"] == WorkDoneCompletionStatus.COMPLETED.value:
            raise AuthServiceError(
                409,
                "WORK_DONE_ALREADY_COMPLETED",
                f"Completed Work Done item '{existing['title']}' cannot be edited.",
            )

        now = ensure_utc(self.auth.now())
        qty = float(req.qty) if req.qty is not None else float(existing["qty"])
        rate = float(req.unit_rate) if req.unit_rate is not None else existing["unit_rate"]
        cov = req.coverage_type if req.coverage_type is not None else WorkDoneCoverageType(existing["coverage_type"])
        is_bill = req.is_billable if req.is_billable is not None else bool(existing["is_billable"])
        line_total, eff_billable = compute_work_done_line_total(qty, rate, is_bill, cov)

        existing["title"] = req.title.strip() if req.title else existing["title"]
        existing["description"] = req.description.strip() if req.description is not None else existing["description"]
        existing["category"] = req.category.strip() if req.category else existing["category"]
        existing["service_item_code"] = req.service_item_code.strip() if req.service_item_code else existing["service_item_code"]
        existing["qty"] = qty
        existing["unit_rate"] = round(rate, 2) if rate is not None else None
        existing["coverage_type"] = cov.value
        existing["is_billable"] = eff_billable
        existing["line_total"] = line_total
        existing["updated_at"] = now
        saved = self.db.update_work_done_item(existing)
        updated_job = self._recalculate_job_card_billing(job_card_id, now)
        self._publish_realtime_work_done(updated_job, "UPDATED", now)
        return {"work_done_item": saved, "summary": self.get_summary(job_card_id)}

    def delete_work_done_item(
        self,
        job_card_id: str,
        work_item_id: str,
        *,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        self._require_job_card(job_card_id)
        existing = self.db.get_work_done_item(work_item_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "WORK_DONE_ITEM_NOT_FOUND", f"Work Done item {work_item_id} not found")
        if existing["lock_state"] == WorkDoneLockState.LOCKED_READ_ONLY.value:
            raise AuthServiceError(
                409,
                "WORK_DONE_LOCKED_READ_ONLY",
                f"Work Done item '{existing['title']}' is LOCKED_READ_ONLY and cannot be removed.",
            )
        if not is_admin:
            raise AuthServiceError(
                403,
                "WORK_DONE_DELETE_FORBIDDEN",
                "Only Dashboard Admin / Supervisor can remove draft Work Done items.",
            )
        now = ensure_utc(self.auth.now())
        self.db.delete_work_done_item(work_item_id)
        updated_job = self._recalculate_job_card_billing(job_card_id, now)
        self._publish_realtime_work_done(updated_job, "DELETED", now)
        return {"deleted": True, "work_item_id": work_item_id, "summary": self.get_summary(job_card_id)}

    def confirm_pre_site_checklist_and_lock(
        self,
        job_card_id: str,
        req: LockPreDepartureWorkDoneRequest,
    ) -> dict[str, Any]:
        """`onPreSiteChecklistConfirmed`: Locks all `PRE_DEPARTURE_BASELINE` Work Done items as
        `LOCKED_READ_ONLY` and emits a `WORK_DONE_LOCKED` card to the job's channel."""
        job = self._require_job_card(job_card_id)
        now = ensure_utc(self.auth.now())
        channel_id = self._ensure_channel(job)
        already_locked = self._is_baseline_locked(job_card_id)

        # Bootstrap any planned baseline items from job["work_done_items"] if not yet in job_work_done_items
        existing_items = self.db.list_work_done_items(job_card_id)
        existing_titles = {i["title"].strip().lower() for i in existing_items}
        for idx, legacy in enumerate(job.get("work_done_items") or []):
            desc = str(legacy.get("description") or legacy.get("title") or "").strip()
            if not desc or desc.lower() in existing_titles:
                continue
            rate = float(legacy.get("work_item_rate") if legacy.get("work_item_rate") is not None else legacy.get("unit_rate") or 0.0)
            qty = float(legacy.get("qty") or 1.0)
            cov_raw = str(legacy.get("coverage_reason") or legacy.get("coverage_type") or "Billable")
            cov = WorkDoneCoverageType(cov_raw) if cov_raw in {c.value for c in WorkDoneCoverageType} else WorkDoneCoverageType.BILLABLE
            is_bill = bool(legacy.get("is_billable", True))
            line_total, eff_bill = compute_work_done_line_total(qty, rate, is_bill, cov)
            self.db.create_work_done_item(
                {
                    "work_item_id": str(legacy.get("id") or f"wdi-base-{job_card_id}-{idx}"),
                    "idempotency_key": f"base-wd-{job_card_id}-{idx}-{desc[:24]}",
                    "job_card_id": job_card_id,
                    "asset_id": job.get("asset_id"),
                    "channel_id": channel_id,
                    "origin_type": WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value,
                    "lock_state": WorkDoneLockState.LOCKED_READ_ONLY.value,
                    "approval_status": WorkDoneApprovalStatus.NOT_REQUIRED.value,
                    "title": desc,
                    "description": desc,
                    "category": str(legacy.get("category") or "Service"),
                    "service_item_code": str(legacy.get("service_item_code") or "SVC-WORK"),
                    "qty": qty,
                    "unit_rate": round(rate, 2),
                    "is_billable": eff_bill,
                    "coverage_type": cov.value,
                    "line_total": line_total,
                    "completion_status": WorkDoneCompletionStatus.PENDING.value,
                    "linked_prompt_id": legacy.get("linked_prompt_id"),
                    "linked_filter_unit_id": legacy.get("linked_filter_unit_id"),
                    "created_at": now,
                    "updated_at": now,
                }
            )

        locked_all = self.db.lock_pre_departure_work_done_items(job_card_id, now)
        baseline_locked = [
            i for i in locked_all if i["origin_type"] == WorkDoneOriginType.PRE_DEPARTURE_BASELINE.value
        ]
        if job.get("status") in ("Assigned", "Accepted"):
            job["status"] = "Pre_Checklist"
            job["updated_at"] = now
            self.db.save_job_card(job)
        updated_job = self._recalculate_job_card_billing(job_card_id, now)

        if self.chat_service is not None and not already_locked:
            confirmed_at = _parse_iso(req.confirmed_at_device, now)
            self.chat_service.emit_engine_chat_card(
                asset_id=job.get("asset_id"),
                channel_id=channel_id,
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                message_kind=ChatMessageKind.WORK_DONE_LOCKED,
                body_text=(
                    f"Pre-Departure Work Scope Locked ({job['job_card_no']}) — "
                    f"{len(baseline_locked)} task(s) now LOCKED_READ_ONLY by {req.confirmed_by_name}. "
                    f"Completion requires photo proof; additional work requires Dashboard approval & pricing."
                ),
                occurred_at=confirmed_at,
                idempotency_key=f"work-done-locked:{req.idempotency_key}",
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
                structured_payload={
                    "card_title": f"Work Scope Locked ({job['job_card_no']})",
                    "job_card_id": job["id"],
                    "job_card_no": job["job_card_no"],
                    "lock_state": WorkDoneLockState.LOCKED_READ_ONLY.value,
                    "baseline_task_count": len(baseline_locked),
                    "confirmed_by_name": req.confirmed_by_name,
                    "tasks": [
                        {
                            "work_item_id": i["work_item_id"],
                            "title": i["title"],
                            "qty": i["qty"],
                            "coverage_type": i["coverage_type"],
                        }
                        for i in baseline_locked
                    ],
                },
            )

        self._publish_realtime_work_done(updated_job, "PRE_DEPARTURE_LOCKED", now)
        return {
            "pre_departure_locked": True,
            "work_done_items": locked_all,
            "summary": self.get_summary(job_card_id),
        }

    def request_additional_work_order(
        self,
        job_card_id: str,
        req: RequestAdditionalWorkDoneRequest,
        *,
        actor_id: str,
        actor_name: str,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        """Technician submits a new work order discovered on site with NO mobile pricing allowed."""
        from .asset_bom_guardrail import build_asset_bom_guardrail, validate_work_done_against_asset_bom

        if not is_admin and (req.unit_rate is not None or req.line_total is not None):
            raise AuthServiceError(
                403,
                "WORK_DONE_PRICE_EDIT_FORBIDDEN",
                "Technicians cannot set unit_rate or line_total when requesting Additional Work Done. Prices are assigned exclusively by Dashboard Admin/Supervisor.",
            )

        job = self._require_job_card(job_card_id)
        now = ensure_utc(self.auth.now())
        channel_id = self._ensure_channel(job)
        requested_at = _parse_iso(req.requested_at_device, now)

        guardrail = build_asset_bom_guardrail(self.db, job.get("asset_id"))
        bom_check = validate_work_done_against_asset_bom(
            self.db,
            job.get("asset_id"),
            req.title.strip(),
            description=req.description.strip(),
            linked_component_code=req.linked_component_code,
            linked_filter_unit_id=req.linked_filter_unit_id,
            guardrail=guardrail,
        )

        desc_clean = req.description.strip()
        if bom_check.get("matched_component_code") and f"[BOM:" not in desc_clean:
            bom_tag = f"[BOM: {bom_check['matched_component_code']}"
            if bom_check.get("matched_component_name"):
                bom_tag += f" · {bom_check['matched_component_name']}"
            bom_tag += "]"
            desc_clean = f"{desc_clean} {bom_tag}".strip()
        elif not bom_check["is_bom_matched"] and (req.out_of_bom_reason or "").strip() and "[Out-of-BOM:" not in desc_clean:
            desc_clean = f"{desc_clean} [Out-of-BOM: {req.out_of_bom_reason.strip()}]".strip()

        record = {
            "work_item_id": f"wdi-add-{uuid.uuid4().hex[:10]}",
            "idempotency_key": req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": job.get("asset_id"),
            "channel_id": channel_id,
            "origin_type": WorkDoneOriginType.ADDITIONAL_WORK_ORDER.value,
            "lock_state": WorkDoneLockState.DRAFT.value,
            "approval_status": WorkDoneApprovalStatus.PENDING_APPROVAL.value,
            "title": req.title.strip(),
            "description": desc_clean,
            "category": req.category.strip() or "Additional Service",
            "service_item_code": req.service_item_code.strip() or "SVC-ADD-WORK",
            "qty": float(req.qty),
            "unit_rate": None,  # Strictly NULL until Dashboard Admin approves & prices
            "is_billable": True,
            "coverage_type": WorkDoneCoverageType.BILLABLE.value,
            "line_total": 0.0,
            "request_evidence_photo_id": req.request_evidence_photo_id,
            "requested_by_tech_id": actor_id,
            "requested_at_device": requested_at,
            "completion_status": WorkDoneCompletionStatus.PENDING.value,
            "linked_prompt_id": (req.linked_prompt_id or "").strip() or None,
            "linked_filter_unit_id": (req.linked_filter_unit_id or "").strip() or None,
            "created_at": now,
            "updated_at": now,
        }
        saved, deduplicated = self.db.create_work_done_item(record)

        if self.chat_service is not None and not deduplicated:
            bom_flag_text = ""
            if guardrail.get("has_bom") and not bom_check["is_bom_matched"]:
                bom_flag_text = " ⚠️ [OUT OF ASSET BOM — Verify Scope Before Approving]"
            self.chat_service.emit_engine_chat_card(
                asset_id=job.get("asset_id"),
                channel_id=channel_id,
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                message_kind=ChatMessageKind.WORK_DONE_ORDER_REQUESTED,
                body_text=(
                    f"Additional Work Order Requested ({job['job_card_no']}): {saved['title']} "
                    f"× {saved['qty']} — requested by {actor_name} • Awaiting Dashboard Approval & Pricing.{bom_flag_text}"
                ),
                occurred_at=requested_at,
                idempotency_key=f"work-done-req:{req.idempotency_key}",
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
                structured_payload={
                    "card_title": f"New Work Order Pending Approval ({job['job_card_no']})",
                    "job_card_id": job["id"],
                    "job_card_no": job["job_card_no"],
                    "work_item_id": saved["work_item_id"],
                    "title": saved["title"],
                    "description": saved["description"],
                    "category": saved["category"],
                    "qty": saved["qty"],
                    "approval_status": WorkDoneApprovalStatus.PENDING_APPROVAL.value,
                    "request_evidence_photo_id": saved.get("request_evidence_photo_id"),
                    "requested_by_tech_id": actor_id,
                    "requested_by_name": actor_name,
                    "is_bom_matched": bom_check["is_bom_matched"],
                    "matched_component_code": bom_check["matched_component_code"],
                    "matched_component_name": bom_check["matched_component_name"],
                    "bom_warning": bom_check["warning"],
                    "out_of_bom_reason": (req.out_of_bom_reason or "").strip() or None,
                },
            )

        self._publish_realtime_work_done(job, "ADDITIONAL_REQUESTED", now)
        enriched_item = {
            **saved,
            "is_bom_matched": bom_check["is_bom_matched"],
            "matched_component_code": bom_check["matched_component_code"],
            "matched_component_name": bom_check["matched_component_name"],
            "bom_warning": bom_check["warning"],
        }
        return {
            "work_done_item": enriched_item,
            "bom_validation": bom_check,
            "deduplicated": deduplicated,
            "summary": self.get_summary(job_card_id),
        }

    def approve_additional_work_order(
        self,
        job_card_id: str,
        work_item_id: str,
        req: ApproveAdditionalWorkDoneRequest,
        *,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        """Dashboard Admin/Supervisor approves an Additional Work Order and sets its authoritative price."""
        if not is_admin:
            raise AuthServiceError(
                403,
                "WORK_DONE_APPROVAL_FORBIDDEN",
                "Only Dashboard Admin / Supervisor can approve Additional Work Orders and set pricing.",
            )
        job = self._require_job_card(job_card_id)
        existing = self.db.get_work_done_item(work_item_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "WORK_DONE_ITEM_NOT_FOUND", f"Work Done item {work_item_id} not found")
        if existing["origin_type"] != WorkDoneOriginType.ADDITIONAL_WORK_ORDER.value:
            raise AuthServiceError(
                409,
                "WORK_DONE_NOT_ADDITIONAL",
                "Only ADDITIONAL_WORK_ORDER items require approval.",
            )
        if existing["approval_status"] == WorkDoneApprovalStatus.REJECTED.value:
            raise AuthServiceError(
                409,
                "WORK_DONE_ALREADY_REJECTED",
                "Cannot approve a rejected Work Done order.",
            )

        now = ensure_utc(self.auth.now())
        channel_id = self._ensure_channel(job)
        line_total, eff_billable = compute_work_done_line_total(
            qty=existing["qty"],
            unit_rate=req.approved_unit_rate,
            is_billable=req.is_billable,
            coverage_type=req.coverage_type,
        )
        existing["lock_state"] = WorkDoneLockState.LOCKED_READ_ONLY.value
        existing["approval_status"] = WorkDoneApprovalStatus.APPROVED.value
        existing["unit_rate"] = round(float(req.approved_unit_rate), 2)
        existing["coverage_type"] = req.coverage_type.value
        existing["is_billable"] = eff_billable
        existing["line_total"] = line_total
        existing["approved_by_admin_id"] = req.approved_by_admin_id
        existing["approved_at_server"] = now
        existing["rejection_reason"] = None
        existing["updated_at"] = now

        saved = self.db.update_work_done_item(existing)
        updated_job = self._recalculate_job_card_billing(job_card_id, now)

        if self.chat_service is not None:
            self.chat_service.emit_engine_chat_card(
                asset_id=job.get("asset_id"),
                channel_id=channel_id,
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                message_kind=ChatMessageKind.WORK_DONE_ORDER_APPROVED,
                body_text=(
                    f"Additional Work Order Approved ({job['job_card_no']}): {saved['title']} "
                    f"× {saved['qty']} • Approved by {req.approved_by_name} • "
                    f"Approved Rate: KES {saved['unit_rate']:,.2f} • Total: KES {saved['line_total']:,.2f} ({saved['coverage_type']}). "
                    f"Technician may now complete with photo proof."
                ),
                occurred_at=now,
                idempotency_key=f"work-done-approved:{work_item_id}",
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
                structured_payload={
                    "card_title": f"Work Order Approved ({job['job_card_no']})",
                    "job_card_id": job["id"],
                    "job_card_no": job["job_card_no"],
                    "work_item_id": saved["work_item_id"],
                    "title": saved["title"],
                    "qty": saved["qty"],
                    "approval_status": WorkDoneApprovalStatus.APPROVED.value,
                    "coverage_type": saved["coverage_type"],
                    "approved_by_admin_id": req.approved_by_admin_id,
                    "approved_by_name": req.approved_by_name,
                    "approved_unit_rate": saved["unit_rate"],
                    "unit_rate": saved["unit_rate"],
                    "line_total": saved["line_total"],
                },
            )

        self._publish_realtime_work_done(updated_job, "ADDITIONAL_APPROVED", now)
        return {
            "work_done_item": saved,
            "summary": self.get_summary(job_card_id),
        }

    def reject_additional_work_order(
        self,
        job_card_id: str,
        work_item_id: str,
        req: RejectAdditionalWorkDoneRequest,
        *,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        if not is_admin:
            raise AuthServiceError(
                403,
                "WORK_DONE_APPROVAL_FORBIDDEN",
                "Only Dashboard Admin / Supervisor can reject Additional Work Orders.",
            )
        job = self._require_job_card(job_card_id)
        existing = self.db.get_work_done_item(work_item_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "WORK_DONE_ITEM_NOT_FOUND", f"Work Done item {work_item_id} not found")
        if existing["approval_status"] == WorkDoneApprovalStatus.APPROVED.value:
            raise AuthServiceError(409, "WORK_DONE_ALREADY_APPROVED", "Cannot reject an already approved Work Done order.")

        now = ensure_utc(self.auth.now())
        existing["approval_status"] = WorkDoneApprovalStatus.REJECTED.value
        existing["rejection_reason"] = req.rejection_reason.strip()
        existing["unit_rate"] = None
        existing["line_total"] = 0.0
        existing["approved_by_admin_id"] = req.rejected_by_admin_id
        existing["updated_at"] = now
        saved = self.db.update_work_done_item(existing)
        updated_job = self._recalculate_job_card_billing(job_card_id, now)
        self._publish_realtime_work_done(updated_job, "ADDITIONAL_REJECTED", now)
        return {"work_done_item": saved, "summary": self.get_summary(job_card_id)}

    def complete_work_done_with_photo(
        self,
        job_card_id: str,
        work_item_id: str,
        req: CompleteWorkDoneWithPhotoRequest,
        *,
        actor_id: str,
        actor_name: str,
    ) -> dict[str, Any]:
        """`completeWorkDoneWithPhoto`: Strictly photo-gated & approval-gated task completion."""
        job = self._require_job_card(job_card_id)
        existing = self.db.get_work_done_item(work_item_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "WORK_DONE_ITEM_NOT_FOUND", f"Work Done item {work_item_id} not found")

        # 1. Approval gate: block PENDING_APPROVAL and REJECTED orders
        if existing["approval_status"] in {
            WorkDoneApprovalStatus.PENDING_APPROVAL.value,
            WorkDoneApprovalStatus.REJECTED.value,
        }:
            raise AuthServiceError(
                409,
                "WORK_DONE_NOT_APPROVED",
                f"Cannot complete Work Done item '{existing['title']}' while approval_status is {existing['approval_status']}. Wait for Dashboard Admin approval & pricing first.",
                details={
                    "work_item_id": work_item_id,
                    "approval_status": existing["approval_status"],
                },
            )

        # 2. Strict Photo Gate: completion_photo_id is mandatory
        photo_id = (req.completion_photo_id or "").strip()
        if not photo_id:
            raise AuthServiceError(
                422,
                "COMPLETION_PHOTO_REQUIRED",
                f"A completion photo (completion_photo_id) is mandatory to mark '{existing['title']}' as COMPLETED.",
                details={"work_item_id": work_item_id},
            )

        # Idempotent retry if already completed with same photo
        if existing["completion_status"] == WorkDoneCompletionStatus.COMPLETED.value:
            return {
                "work_done_item": existing,
                "deduplicated": True,
                "attachment": self.db.get_job_attachment(existing.get("completion_photo_id") or photo_id),
                "summary": self.get_summary(job_card_id),
            }

        now = ensure_utc(self.auth.now())
        channel_id = self._ensure_channel(job)
        completed_at_device = _parse_iso(req.completed_at_device, now)
        tech_id = (req.completed_by_tech_id or actor_id).strip() or actor_id
        tech_name = (req.completed_by_tech_name or actor_name).strip() or actor_name

        # 3. Resolve or index photo in job_attachments (Job Card Gallery) with photo_tag = 'After_Work'
        attachment = self.db.get_job_attachment(photo_id)
        remote_url = req.completion_photo_remote_url or (attachment["remote_url"] if attachment else f"/media/work-done/{photo_id}.jpg")
        thumb_url = req.completion_photo_thumbnail_url or (attachment["thumbnail_url"] if attachment else remote_url)
        if attachment is None:
            attachment, _ = self.db.create_job_attachment_idempotent(
                {
                    "attachment_id": photo_id,
                    "idempotency_key": f"wd-att:{req.idempotency_key}",
                    "asset_id": job.get("asset_id") or job["job_card_no"],
                    "job_card_id": job_card_id,
                    "chat_message_id": None,
                    "uploaded_by_id": tech_id,
                    "uploaded_by_role": "Technician",
                    "photo_tag": "After_Work",
                    "caption": req.caption.strip() or f"Completed: {existing['title']}",
                    "local_file_uri": req.completion_photo_local_uri,
                    "compressed_file_uri": req.completion_photo_local_uri,
                    "remote_url": remote_url,
                    "thumbnail_url": thumb_url,
                    "file_size_bytes": 0,
                    "visibility": "Shared_Asset_Thread",
                    "captured_at_device": completed_at_device,
                    "monotonic_elapsed_ms": req.completed_monotonic_ms,
                    "server_received_at": now,
                    "upload_status": "Synced",
                }
            )

        # 4. Mark Work Done item COMPLETED & recalculate Job Card billing
        existing["completion_status"] = WorkDoneCompletionStatus.COMPLETED.value
        existing["completion_photo_id"] = photo_id
        existing["completion_photo_local_uri"] = req.completion_photo_local_uri
        existing["completion_photo_remote_url"] = remote_url
        existing["completed_by_tech_id"] = tech_id
        existing["completed_at_device"] = completed_at_device
        existing["completed_monotonic_ms"] = int(req.completed_monotonic_ms)
        existing["completed_at_server"] = now
        existing["updated_at"] = now
        saved = self.db.update_work_done_item(existing)

        updated_job = self._recalculate_job_card_billing(job_card_id, now)

        # 4b. Auto-clear linked Filter Alert & remediate filter unit state on photo completion
        remediation_result: Optional[dict[str, Any]] = None
        if saved.get("linked_prompt_id"):
            from .admin_filter_decision import remediate_prompt_from_completed_work_done

            remediation_result = remediate_prompt_from_completed_work_done(
                self.db,
                prompt_id=str(saved["linked_prompt_id"]),
                job_card_id=job_card_id,
                job_card_no=str(job.get("job_card_no") or job_card_id),
                work_item_id=str(saved["work_item_id"]),
                completion_photo_id=photo_id,
                completed_by_tech_id=tech_id,
                completed_by_tech_name=tech_name,
                completed_at=now,
                observed_auto_head_schedule=req.observed_auto_head_schedule,
            )

        # 5. Emit WORK_DONE_PHOTO_COMPLETED card to Asset / Job Card channel
        chat_msg = None
        if self.chat_service is not None:
            price_suffix = (
                f" • Billable: KES {saved['line_total']:,.2f}"
                if saved.get("is_billable") and float(saved.get("line_total") or 0.0) > 0
                else f" ({saved.get('coverage_type', 'Billable')})"
            )
            remediation_suffix = (
                f" • Alert Cleared ({remediation_result['remediation_action']})"
                if remediation_result and remediation_result.get("prompt")
                else ""
            )
            is_video_proof = (
                bool((req.media_type or "").lower().startswith("video/"))
                or photo_id.startswith("wd-video-")
                or any(
                    str(u or "").lower().endswith((".mp4", ".mov", ".webm", ".3gp"))
                    for u in (remote_url, req.completion_photo_local_uri)
                )
            )
            resolved_media_type = (
                (req.media_type or "").strip()
                or ("video/mp4" if is_video_proof else "image/jpeg")
            )
            clip_dur = req.clip_duration_sec
            proof_label = (
                f"Video Clip ({clip_dur}s)" if is_video_proof and clip_dur
                else ("Video Clip" if is_video_proof else "Photo")
            )
            chat_msg = self.chat_service.emit_engine_chat_card(
                asset_id=job.get("asset_id"),
                channel_id=channel_id,
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                message_kind=ChatMessageKind.WORK_DONE_PHOTO_COMPLETED,
                body_text=(
                    f"Work Done Completed with {proof_label} ({job['job_card_no']}): {saved['title']} "
                    f"by {tech_name} at {completed_at_device.strftime('%H:%M UTC')}{price_suffix}{remediation_suffix}"
                ),
                occurred_at=completed_at_device,
                idempotency_key=f"work-done-completed:{req.idempotency_key}",
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
                attachment_url=thumb_url,
                structured_payload={
                    "card_title": f"Work Completed ({proof_label}): {saved['title']}",
                    "job_card_id": job["id"],
                    "job_card_no": job["job_card_no"],
                    "work_item_id": saved["work_item_id"],
                    "title": saved["title"],
                    "category": saved["category"],
                    "qty": saved["qty"],
                    "origin_type": saved["origin_type"],
                    "completion_status": WorkDoneCompletionStatus.COMPLETED.value,
                    "completion_photo_id": photo_id,
                    "media_type": resolved_media_type,
                    "clip_duration_sec": clip_dur,
                    "thumbnail_url": thumb_url,
                    "remote_url": remote_url,
                    "photo_tag": "After_Work",
                    "completed_by_tech_id": tech_id,
                    "completed_by_name": tech_name,
                    "completed_at_device": completed_at_device.isoformat(),
                    "completed_at_server": now.isoformat(),
                    "unit_rate": saved["unit_rate"],
                    "line_total": saved["line_total"],
                    "coverage_type": saved["coverage_type"],
                    "linked_prompt_id": saved.get("linked_prompt_id"),
                    "resolved_prompt_id": (
                        remediation_result["prompt"]["prompt_id"]
                        if remediation_result and remediation_result.get("prompt")
                        else None
                    ),
                    "remediation_action": (
                        remediation_result.get("remediation_action")
                        if remediation_result
                        else None
                    ),
                },
            )
            if chat_msg and chat_msg.get("message_id"):
                self.db.attach_chat_message_to_attachment(photo_id, str(chat_msg["message_id"]))

        self._publish_realtime_work_done(updated_job, "PHOTO_COMPLETED", now)
        return {
            "work_done_item": saved,
            "deduplicated": False,
            "attachment": self.db.get_job_attachment(photo_id),
            "chat_message": chat_msg,
            "resolved_prompt": remediation_result.get("prompt") if remediation_result else None,
            "remediation_action": remediation_result.get("remediation_action") if remediation_result else None,
            "summary": self.get_summary(job_card_id),
        }

    def submit_unified_additional_request(
        self,
        job_card_id: str,
        req: UnifiedAdditionalRequestCreate,
        *,
        actor_id: str,
        actor_name: str,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        """Technician/Operator submits a combined Request for Additional Work Orders & Parts."""
        job = self._require_job_card(job_card_id)
        now = ensure_utc(self.auth.now())
        now_str = now.isoformat()
        channel_id = self._ensure_channel(job)

        date_prefix = now.strftime("%Y%m%d")
        request_id = f"UAR-{date_prefix}-{req.idempotency_key[:8].upper()}"

        work_items_payload = [w.model_dump(mode="json") for w in req.work_items]
        part_items_payload = [p.model_dump(mode="json") for p in req.part_items]

        record = {
            "request_id": request_id,
            "idempotency_key": req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": job.get("asset_id"),
            "requested_by_tech_id": actor_id,
            "reason": req.reason.strip(),
            "work_items": work_items_payload,
            "part_items": part_items_payload,
            "transport_rate": req.transport_rate,
            "evidence_photo_id": req.evidence_photo_id,
            "approval_status": "PENDING_APPROVAL",
            "approved_by_admin_id": None,
            "approved_at": None,
            "rejection_reason": None,
            "created_at": now_str,
            "updated_at": now_str,
        }

        saved, deduplicated = self.db.save_unified_additional_request_idempotent(record)

        if not deduplicated:
            # 1. Register individual work done items under PENDING_APPROVAL
            for i, w in enumerate(req.work_items):
                w_item = {
                    "work_item_id": f"wdi-add-{request_id}-{i}",
                    "idempotency_key": f"{req.idempotency_key}-w-{i}",
                    "job_card_id": job_card_id,
                    "asset_id": job.get("asset_id"),
                    "channel_id": channel_id,
                    "origin_type": WorkDoneOriginType.ADDITIONAL_WORK_ORDER.value,
                    "lock_state": WorkDoneLockState.DRAFT.value,
                    "approval_status": WorkDoneApprovalStatus.PENDING_APPROVAL.value,
                    "title": w.title.strip(),
                    "description": w.description.strip(),
                    "category": w.category.strip() or "Additional Service",
                    "service_item_code": w.service_item_code.strip() or "SVC-ADD-WORK",
                    "qty": float(w.qty),
                    "unit_rate": None,
                    "is_billable": w.is_billable,
                    "coverage_type": w.coverage_type or WorkDoneCoverageType.BILLABLE.value,
                    "line_total": 0.0,
                    "request_evidence_photo_id": req.evidence_photo_id,
                    "requested_by_tech_id": actor_id,
                    "requested_at_device": now_str,
                    "completion_status": WorkDoneCompletionStatus.PENDING.value,
                    "created_at": now_str,
                    "updated_at": now_str,
                }
                self.db.create_work_done_item(w_item)

            # 2. Register individual part order items under PENDING_APPROVAL
            for i, p in enumerate(req.part_items):
                p_item = {
                    "part_order_line_id": f"pol-add-{request_id}-{i}",
                    "idempotency_key": f"{req.idempotency_key}-p-{i}",
                    "job_card_id": job_card_id,
                    "asset_id": job.get("asset_id"),
                    "origin_type": "ADDITIONAL_REQUESTED",
                    "lock_state": "DRAFT",
                    "approval_status": "PENDING_APPROVAL",
                    "erpnext_item_code": p.part_number.strip(),
                    "item_name": p.item_name.strip(),
                    "ordered_qty": float(p.qty),
                    "qty": float(p.qty),
                    "uom": "Nos",
                    "erp_unit_price": p.unit_price or 0.0,
                    "dashboard_unit_price": p.unit_price or 0.0,
                    "is_billable": p.is_billable,
                    "coverage_type": "Billable",
                    "line_subtotal": round(float(p.qty) * float(p.unit_price or 0.0), 2),
                    "created_at_device": now_str,
                    "requested_by_tech_id": actor_id,
                    "created_at": now_str,
                    "updated_at": now_str,
                }
                self.db.create_part_order_item_idempotent(p_item)

            # 3. Emit Chat Card
            if self.chat_service is not None:
                body_parts = []
                if req.work_items:
                    body_parts.append(f"{len(req.work_items)} Work Item(s)")
                if req.part_items:
                    body_parts.append(f"{len(req.part_items)} Part(s)")
                items_str = " & ".join(body_parts) if body_parts else "Work Order / Parts"

                self.chat_service.emit_engine_chat_card(
                    asset_id=job.get("asset_id"),
                    channel_id=channel_id,
                    job_card_id=job["id"],
                    job_card_no=job["job_card_no"],
                    assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                    message_kind=ChatMessageKind.WORK_DONE_ORDER_REQUESTED,
                    body_text=(
                        f"⚠️ Combined Request Submitted ({job['job_card_no']}): {items_str} "
                        f"— reason: '{req.reason}' • requested by {actor_name}. Awaiting Approval."
                    ),
                    occurred_at=now,
                    idempotency_key=f"uar-req:{req.idempotency_key}",
                    site_name=job.get("site_name") or job.get("site_location"),
                    system_type=job.get("system_type"),
                    structured_payload={
                        "card_title": f"Combined Work & Part Request ({job['job_card_no']})",
                        "request_id": request_id,
                        "job_card_id": job["id"],
                        "job_card_no": job["job_card_no"],
                        "work_items_count": len(req.work_items),
                        "part_items_count": len(req.part_items),
                        "transport_rate": req.transport_rate,
                        "reason": req.reason,
                        "approval_status": "PENDING_APPROVAL",
                    },
                )

        return {
            "request": saved,
            "deduplicated": deduplicated,
            "summary": self.get_summary(job_card_id),
        }

    def approve_unified_additional_request(
        self,
        job_card_id: str,
        request_id: str,
        req: UnifiedAdditionalRequestApprovePayload,
        *,
        is_admin: bool = True,
    ) -> dict[str, Any]:
        """Admin approves a combined work + part request and applies transport fee automatically."""
        if not is_admin:
            raise AuthServiceError(403, "UNIFIED_REQUEST_APPROVAL_FORBIDDEN", "Only Dashboard Admin can approve requests.")

        job = self._require_job_card(job_card_id)
        uar = self.db.get_unified_additional_request_by_id(request_id)
        if not uar or uar["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "UNIFIED_REQUEST_NOT_FOUND", f"Request '{request_id}' not found for Job Card '{job_card_id}'")

        now = ensure_utc(self.auth.now())
        now_str = now.isoformat()
        channel_id = self._ensure_channel(job)

        # 1. Update status on unified_additional_requests table
        self.db.update_unified_additional_request_status(
            request_id=request_id,
            approval_status="APPROVED",
            approved_by_admin_id="admin",
            approved_at=now_str,
        )

        # 2. Approve work items
        work_items = uar.get("work_items") or []
        for i, w in enumerate(work_items):
            if req.approved_work_item_indices is None or i in req.approved_work_item_indices:
                wdi_id = f"wdi-add-{request_id}-{i}"
                existing_wdi = self.db.get_work_done_item(wdi_id)
                if existing_wdi:
                    unit_rate = w.get("unit_rate") or 0.0
                    qty = float(w.get("qty") or 1.0)
                    line_total = round(qty * unit_rate, 2)
                    existing_wdi["approval_status"] = WorkDoneApprovalStatus.APPROVED.value
                    existing_wdi["unit_rate"] = unit_rate
                    existing_wdi["line_total"] = line_total
                    existing_wdi["approved_by_admin_id"] = "admin"
                    existing_wdi["approved_at_server"] = now_str
                    self.db.update_work_done_item(existing_wdi)

        # 3. Approve part items
        part_items = uar.get("part_items") or []
        for i, p in enumerate(part_items):
            if req.approved_part_item_indices is None or i in req.approved_part_item_indices:
                pol_id = f"pol-add-{request_id}-{i}"
                existing_pol = self.db.get_part_order_item(pol_id)
                if existing_pol:
                    existing_pol["approval_status"] = "APPROVED"
                    existing_pol["approved_by_id"] = "admin"
                    existing_pol["approved_at_server"] = now_str
                    self.db.update_part_order_item(existing_pol)

        # 4. AUTOMATIC TRANSPORT FEE APPLICATION
        applied_transport_rate = req.approved_transport_rate or uar.get("transport_rate") or 1500.0
        billing_config = job.get("billing_config") or {}

        # Set transport_billed_amount to applied_transport_rate
        billing_config["transport_billed_amount"] = applied_transport_rate
        billing_config["transport_admin_override"] = True
        billing_config["transport_override_reason"] = f"Auto-applied transport fee upon approval of request {request_id}"

        # Persist updated billing config to job_cards
        self.db.update_job_card_billing_config(job_card_id, billing_config)

        # 5. Emit Chat Card
        if self.chat_service is not None:
            self.chat_service.emit_engine_chat_card(
                asset_id=job.get("asset_id"),
                channel_id=channel_id,
                job_card_id=job["id"],
                job_card_no=job["job_card_no"],
                assigned_members=list(job.get("assigned_technicians") or [job["assigned_technician"]]),
                message_kind=ChatMessageKind.WORK_DONE_ORDER_REQUESTED,
                body_text=(
                    f"✅ Unified Request Approved ({job['job_card_no']}). Work order & parts approved. "
                    f"Transport fee (KES {applied_transport_rate:,.2f}) attached to Job Card."
                ),
                occurred_at=now,
                idempotency_key=f"uar-approved:{request_id}",
                site_name=job.get("site_name") or job.get("site_location"),
                system_type=job.get("system_type"),
                structured_payload={
                    "card_title": f"Unified Request Approved ({job['job_card_no']})",
                    "request_id": request_id,
                    "job_card_id": job["id"],
                    "job_card_no": job["job_card_no"],
                    "applied_transport_rate": applied_transport_rate,
                    "approval_status": "APPROVED",
                },
            )

        return {
            "request": self.db.get_unified_additional_request_by_id(request_id),
            "applied_transport_rate": applied_transport_rate,
            "summary": self.get_summary(job_card_id),
        }
