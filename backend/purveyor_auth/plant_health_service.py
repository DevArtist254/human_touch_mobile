"""1000 LPH RO Plant Health, Consumable RUL, Shift Readings, PM-01..18 & Major Service History Service.

Server-side source of truth mirroring the Android `RoPlantHealthEngine` and the
`RO_1000LPH_Preventive_Maintenance.xlsx` workbook formulas:
- Filter ΔP = Filter inlet bar - Filter outlet bar
- RO ΔP = RO inlet bar - RO reject bar
- Recovery % = Product L/h / (Product L/h + Reject L/h) * 100
- Rejection % = (1 - Product µS/cm / Feed µS/cm) * 100
- Condition-based PM tasks (PM-10, PM-16, PM-17, PM-18) are NEVER overdue solely by calendar date.
"""

from __future__ import annotations

from datetime import date, datetime, timedelta, timezone
import math
from typing import Any, Callable, Optional
import uuid

from pydantic import BaseModel, Field

from .chat_service import ChatMessageKind
from .database import PurveyorDatabase
from .realtime import RealtimeEventHub, RealtimeEventType
from .service import AuthServiceError
from .time_authority import ensure_utc, utc_now


TimeProvider = Callable[[], datetime]


class RecordShiftReadingRequest(BaseModel):
    reading_id: Optional[str] = None
    idempotency_key: Optional[str] = None
    date_iso: Optional[str] = None
    shift_code: str = Field(default="AM")
    filter_inlet_bar: float = Field(ge=0.0)
    filter_outlet_bar: float = Field(ge=0.0)
    ro_inlet_bar: float = Field(ge=0.0)
    ro_reject_bar: float = Field(ge=0.0)
    product_lph: float = Field(ge=0.0)
    reject_lph: float = Field(ge=0.0)
    feed_conductivity_us_cm: float = Field(ge=0.0)
    product_conductivity_us_cm: float = Field(ge=0.0)
    temp_c: float = Field(default=25.0, ge=0.0, le=60.0)
    chemical_pct: float = Field(ge=0.0, le=100.0)
    hardness_mg_l: float = Field(ge=0.0)
    chlorine_mg_l: Optional[float] = Field(default=None, ge=0.0)
    leaks_detected: bool = False
    operator_name: str = Field(default="Operator")
    cartridge_delta_p_bar: Optional[float] = Field(default=None, ge=0.0)
    salt_available_kg: Optional[float] = Field(default=None, ge=0.0)
    uv_operating_hours: Optional[float] = Field(default=None, ge=0.0)
    recorded_at: Optional[str] = None


class CompletePmTaskRequest(BaseModel):
    completed_date_iso: Optional[str] = None
    observation: str = Field(default="")
    idempotency_key: Optional[str] = None


class UpdateConsumableStockRequest(BaseModel):
    category: str
    numeric_value: float = Field(ge=0.0)
    idempotency_key: Optional[str] = None


class RecordMajorServiceRequest(BaseModel):
    service_id: Optional[str] = None
    idempotency_key: Optional[str] = None
    date_iso: Optional[str] = None
    service_type: str
    status: str = Field(default="ASSESSMENT_PENDING")
    trigger_reason: str = Field(min_length=1)
    before_metric: str = Field(default="")
    after_metric: str = Field(default="")
    after_metric_numeric: Optional[float] = None
    parts_materials: str = Field(default="")
    technician_name: str = Field(default="Technician")
    verification_notes: str = Field(default="")


def _round1(val: float) -> float:
    return round(float(val), 1)


def _round2(val: float) -> float:
    return round(float(val), 2)


def _parse_iso_date(value: Optional[str], fallback: date) -> date:
    if not value:
        return fallback
    try:
        return date.fromisoformat(value.strip()[:10])
    except Exception:
        return fallback


def _add_days(iso_date: str, days: int) -> str:
    base = _parse_iso_date(iso_date, date.today())
    return (base + timedelta(days=days)).isoformat()


def _days_between(start_iso: str, end_iso: str) -> int:
    d1 = _parse_iso_date(start_iso, date.today())
    d2 = _parse_iso_date(end_iso, date.today())
    return (d2 - d1).days


def _normalize_shift_code(raw: str) -> str:
    return "PM" if str(raw or "").strip().upper() == "PM" else "AM"


def _normalize_service_type(raw: str) -> str:
    upper = str(raw or "").strip().upper().replace(" ", "_")
    valid = {
        "CARTRIDGE_REPLACEMENT",
        "MEMBRANE_CIP",
        "RO_MEMBRANE_REPLACEMENT",
        "MEDIA_BACKWASH",
        "CARBON_CHANGEOUT",
        "RESIN_REGENERATION",
        "UV_LAMP_REPLACEMENT",
    }
    if upper in valid:
        return upper
    if "CIP" in upper:
        return "MEMBRANE_CIP"
    if "MEMBRANE" in upper:
        return "RO_MEMBRANE_REPLACEMENT"
    if "BACKWASH" in upper or "MEDIA" in upper:
        return "MEDIA_BACKWASH"
    if "CARBON" in upper:
        return "CARBON_CHANGEOUT"
    if "RESIN" in upper or "SOFTENER" in upper:
        return "RESIN_REGENERATION"
    if "UV" in upper:
        return "UV_LAMP_REPLACEMENT"
    return "CARTRIDGE_REPLACEMENT"


def _normalize_service_status(raw: str) -> str:
    upper = str(raw or "").strip().upper().replace(" ", "_")
    return "COMPLETED" if upper == "COMPLETED" else "ASSESSMENT_PENDING"


class RoPlantHealthService:
    """Backend service managing 1000 LPH RO plant health, shift logs, PM-01..18 & major service."""

    DEFAULT_ASSET_ID = "RO-1000-001"

    def __init__(
        self,
        db: PurveyorDatabase,
        time_provider: TimeProvider = utc_now,
        realtime_hub: Optional[RealtimeEventHub] = None,
        chat_service: Optional[Any] = None,
    ) -> None:
        self.db = db
        self._time_provider = time_provider
        self._realtime_hub = realtime_hub
        self.chat_service = chat_service

    def _now(self) -> datetime:
        return ensure_utc(self._time_provider())

    def _today_iso(self) -> str:
        return self._now().date().isoformat()

    def _resolve_site_name(self, asset_id: str, fallback: Optional[str] = None) -> str:
        if fallback and fallback.strip():
            return fallback.strip()
        try:
            with self.db._lock:
                row = self.db._conn.execute(
                    "SELECT site_name FROM asset_system_builds WHERE asset_id = ? LIMIT 1",
                    (asset_id,),
                ).fetchone()
                if row and row["site_name"]:
                    return str(row["site_name"])
                qr_row = self.db._conn.execute(
                    "SELECT site_name FROM asset_qr_access WHERE asset_id = ? AND site_name != '' LIMIT 1",
                    (asset_id,),
                ).fetchone()
                if qr_row and qr_row["site_name"]:
                    return str(qr_row["site_name"])
        except Exception:
            pass
        return "Demo plant"

    # --- Default 1000 LPH RO Baseline Seed (exact workbook parity) ---

    def _default_stock_state(self, asset_id: str, site_name: str, now_iso: str) -> dict[str, Any]:
        return {
            "asset_id": asset_id,
            "site_name": site_name,
            "rated_capacity_lph": 1000.0,
            "latest_product_lph": 985.0,
            "cartridge_delta_p_bar": 0.85,
            "multimedia_delta_p_bar": 0.25,
            "membrane_rejection_pct": 98.0,
            "normalized_flow_decline_pct": 4.0,
            "carbon_remaining_days": 21,
            "chlorine_mg_l": None,
            "resin_remaining_days": 150,
            "hardness_mg_l": 2.0,
            "antiscalant_liters": 12.0,
            "antiscalant_tank_capacity_liters": 50.0,
            "antiscalant_daily_usage_liters": 2.0,
            "regeneration_salt_kg": 15.0,
            "regeneration_salt_capacity_kg": 125.0,
            "regeneration_salt_daily_usage_kg": 5.0,
            "uv_lamp_hours_used": 3240.0,
            "uv_lamp_rated_hours": 9000.0,
            "is_simulated_baseline": True,
            "updated_at": now_iso,
            "updated_by": "system_seed",
        }

    def _default_pm_tasks(self, asset_id: str, review_date_iso: str, now_iso: str) -> list[dict[str, Any]]:
        def _task(
            code: str,
            activity: str,
            freq: str,
            interval_days: Optional[int],
            responsible: str,
            days_ago: int,
            obs: str,
            basis: str,
            review_req: bool = False,
        ) -> dict[str, Any]:
            last_done = _add_days(review_date_iso, -days_ago)
            next_due = _add_days(last_done, interval_days) if (interval_days and freq not in ("EVERY_SHIFT", "CONDITION_BASED")) else None
            return {
                "task_key": f"{asset_id}::{code}",
                "asset_id": asset_id,
                "code": code,
                "activity": activity,
                "frequency": freq,
                "interval_days": interval_days,
                "responsible": responsible,
                "last_completed_date_iso": last_done,
                "next_due_date_iso": next_due,
                "observation": obs,
                "action_basis": basis,
                "condition_review_required": review_req,
                "updated_at": now_iso,
                "updated_by": "system_seed",
            }

        return [
            _task("PM-01", "Record pressure readings", "EVERY_SHIFT", None, "OPERATOR", 0, "Feed 2.5 bar; RO 10.2 bar", "Compare with commissioning limits"),
            _task("PM-02", "Record product and reject flow", "EVERY_SHIFT", None, "OPERATOR", 0, "1000 / 750 L/h", "Verify design flow and recovery"),
            _task("PM-03", "Check TDS and conductivity", "EVERY_SHIFT", None, "OPERATOR", 0, "Feed 650; product 13 µS/cm", "Verify product quality limits"),
            _task("PM-04", "Inspect water leaks", "DAILY", 1, "OPERATOR", 0, "No visible leaks", "Inspect joints and housings"),
            _task("PM-05", "Check chemical tank levels", "DAILY", 1, "OPERATOR", 0, "65% full", "Refill approved chemical as needed"),
            _task("PM-06", "Check regeneration salt", "DAILY", 1, "OPERATOR", 0, "20 kg available", "Check salt bridging"),
            _task("PM-07", "Test softener outlet hardness", "DAILY", 1, "OPERATOR", 0, "2 mg/L as CaCO3", "Compare with design limit"),
            _task("PM-08", "Check residual chlorine before RO", "DAILY_OR_AS_REQUIRED", 1, "OPERATOR", 0, "Not detected", "Use approved test and detection limit"),
            _task("PM-09", "Check cartridge filter pressure drop", "DAILY", 1, "OPERATOR", 0, "0.3 bar", "Compare with filter limit"),
            _task("PM-10", "Backwash media filters", "CONDITION_BASED", None, "OPERATOR", 3, "0.4 bar differential", "Follow media filter design", True),
            _task("PM-11", "Inspect chemical dosing pump", "WEEKLY", 7, "TECHNICIAN", 8, "Primed; no leaks", "Verify dosing rate"),
            _task("PM-12", "Inspect electrical panel externally", "WEEKLY", 7, "TECHNICIAN", 4, "No visible damage", "Qualified staff for internal work"),
            _task("PM-13", "Verify instrument accuracy", "MONTHLY", 30, "TECHNICIAN", 25, "Conductivity check passed", "Use calibration procedure"),
            _task("PM-14", "Inspect pump condition", "MONTHLY", 30, "TECHNICIAN", 32, "No abnormal vibration", "Check noise and load"),
            _task("PM-15", "Review normalized membrane performance", "WEEKLY", 7, "TECHNICIAN", 5, "Flow decline 4%", "Compare normalized baseline"),
            _task("PM-16", "Replace cartridge filters", "CONDITION_BASED", None, "TECHNICIAN", 20, "0.8 bar differential", "Replace at approved differential limit", True),
            _task("PM-17", "Perform membrane CIP", "CONDITION_BASED", None, "TECHNICIAN", 90, "Normalized flow decline 11%", "Assess CIP per membrane manual", True),
            _task("PM-18", "Replace RO membranes", "CONDITION_BASED", None, "TECHNICIAN", 365, "Rejection 98%; no replacement", "Replace if verified irreversible failure", False),
        ]

    def _default_shift_readings(self, asset_id: str, review_date_iso: str, now_iso: str) -> list[dict[str, Any]]:
        rows: list[dict[str, Any]] = []
        idx = 0
        for day_offset in range(6, -1, -1):
            date_iso = _add_days(review_date_iso, -day_offset)
            for shift_code in ("AM", "PM"):
                req = RecordShiftReadingRequest(
                    reading_id=f"seed-{asset_id}-{date_iso}-{shift_code}",
                    idempotency_key=f"seed-{asset_id}-{date_iso}-{shift_code}",
                    date_iso=date_iso,
                    shift_code=shift_code,
                    filter_inlet_bar=2.5,
                    filter_outlet_bar=2.2,
                    ro_inlet_bar=10.2,
                    ro_reject_bar=9.7,
                    product_lph=float(1000 - (idx * 3)),
                    reject_lph=750.0,
                    feed_conductivity_us_cm=float(650 + idx),
                    product_conductivity_us_cm=_round1(13.0 + (idx * 0.1)),
                    temp_c=25.0,
                    chemical_pct=float(65 - idx),
                    hardness_mg_l=2.0,
                    chlorine_mg_l=None,
                    leaks_detected=False,
                    operator_name="Operator A" if shift_code == "AM" else "Operator B",
                    recorded_at=f"{date_iso}T{'08:00:00Z' if shift_code == 'AM' else '17:00:00Z'}",
                )
                rows.append(self.evaluate_shift_reading(asset_id, req, rated_capacity_lph=1000.0, synced_at=now_iso))
                idx += 1
        return list(reversed(rows))

    def _default_service_history(self, asset_id: str, review_date_iso: str, now_iso: str) -> list[dict[str, Any]]:
        return [
            {
                "service_id": f"seed-svc-{asset_id}-1",
                "idempotency_key": f"seed-svc-{asset_id}-1",
                "asset_id": asset_id,
                "date_iso": _add_days(review_date_iso, -20),
                "service_type": "CARTRIDGE_REPLACEMENT",
                "status": "COMPLETED",
                "trigger_reason": "High filter differential",
                "before_metric": "0.9 bar",
                "after_metric": "0.2 bar",
                "parts_materials": "5 cartridges",
                "technician_name": "Technician A",
                "verification_notes": "Example only",
                "created_at": now_iso,
                "updated_at": now_iso,
            },
            {
                "service_id": f"seed-svc-{asset_id}-2",
                "idempotency_key": f"seed-svc-{asset_id}-2",
                "asset_id": asset_id,
                "date_iso": _add_days(review_date_iso, -90),
                "service_type": "MEMBRANE_CIP",
                "status": "COMPLETED",
                "trigger_reason": "Normalized flow decline",
                "before_metric": "12% decline",
                "after_metric": "2% decline",
                "parts_materials": "Approved CIP chemicals",
                "technician_name": "Technician B",
                "verification_notes": "Example only",
                "created_at": now_iso,
                "updated_at": now_iso,
            },
            {
                "service_id": f"seed-svc-{asset_id}-3",
                "idempotency_key": f"seed-svc-{asset_id}-3",
                "asset_id": asset_id,
                "date_iso": _add_days(review_date_iso, -365),
                "service_type": "RO_MEMBRANE_REPLACEMENT",
                "status": "COMPLETED",
                "trigger_reason": "Verified irreversible rejection loss",
                "before_metric": "85% rejection",
                "after_metric": "98% rejection",
                "parts_materials": "Per installed configuration",
                "technician_name": "Technician B",
                "verification_notes": "Example only",
                "created_at": now_iso,
                "updated_at": now_iso,
            },
            {
                "service_id": f"seed-svc-{asset_id}-4",
                "idempotency_key": f"seed-svc-{asset_id}-4",
                "asset_id": asset_id,
                "date_iso": review_date_iso,
                "service_type": "CARTRIDGE_REPLACEMENT",
                "status": "ASSESSMENT_PENDING",
                "trigger_reason": "Differential trending upward",
                "before_metric": "0.8 bar",
                "after_metric": "",
                "parts_materials": "",
                "technician_name": "Technician A",
                "verification_notes": "Confirm site limit",
                "created_at": now_iso,
                "updated_at": now_iso,
            },
            {
                "service_id": f"seed-svc-{asset_id}-5",
                "idempotency_key": f"seed-svc-{asset_id}-5",
                "asset_id": asset_id,
                "date_iso": review_date_iso,
                "service_type": "MEMBRANE_CIP",
                "status": "ASSESSMENT_PENDING",
                "trigger_reason": "Normalized flow decline",
                "before_metric": "11% decline",
                "after_metric": "",
                "parts_materials": "",
                "technician_name": "Technician B",
                "verification_notes": "Verify baseline and foulant",
                "created_at": now_iso,
                "updated_at": now_iso,
            },
        ]

    def ensure_asset_initialized(
        self,
        asset_id: str,
        *,
        site_name: Optional[str] = None,
        review_date_iso: Optional[str] = None,
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = review_date_iso or self._today_iso()
        now_iso = self._now().isoformat()
        resolved_site = self._resolve_site_name(clean_id, site_name)

        stock = self.db.get_ro_plant_health_state(clean_id)
        if stock is None:
            stock = self.db.upsert_ro_plant_health_state(
                self._default_stock_state(clean_id, resolved_site, now_iso)
            )
        if not self.db.list_ro_pm_tasks(clean_id):
            self.db.upsert_ro_pm_tasks(self._default_pm_tasks(clean_id, today, now_iso))
        if not self.db.list_ro_shift_readings(clean_id, limit=1):
            for row in self._default_shift_readings(clean_id, today, now_iso):
                self.db.upsert_ro_shift_reading(row)
        if not self.db.list_ro_major_service_history(clean_id):
            for rec in self._default_service_history(clean_id, today, now_iso):
                self.db.upsert_ro_major_service_record(rec)
        return stock

    # --- Deterministic Calculation Engine (exact Excel + Kotlin parity) ---

    def evaluate_shift_reading(
        self,
        asset_id: str,
        req: RecordShiftReadingRequest,
        *,
        rated_capacity_lph: float = 1000.0,
        synced_at: Optional[str] = None,
    ) -> dict[str, Any]:
        now_iso = synced_at or self._now().isoformat()
        date_iso = _parse_iso_date(req.date_iso, self._now().date()).isoformat()
        shift_code = _normalize_shift_code(req.shift_code)

        filter_delta_p = _round2(req.filter_inlet_bar - req.filter_outlet_bar)
        ro_delta_p = _round2(req.ro_inlet_bar - req.ro_reject_bar)
        total_flow = req.product_lph + req.reject_lph
        recovery_pct = _round1((req.product_lph / total_flow) * 100.0) if total_flow > 0.0 else 0.0
        rejection_pct = (
            _round1((1.0 - (req.product_conductivity_us_cm / req.feed_conductivity_us_cm)) * 100.0)
            if req.feed_conductivity_us_cm > 0.0
            else 0.0
        )

        # ASTM-style temperature correction around 25°C (~3% viscosity/permeate change per °C)
        tcf = math.exp(0.03 * (25.0 - req.temp_c))
        normalized_product = req.product_lph * tcf
        normalized_decline = (
            _round1(max(0.0, ((rated_capacity_lph - normalized_product) / rated_capacity_lph) * 100.0))
            if rated_capacity_lph > 0.0
            else 0.0
        )

        warnings: list[str] = []
        if filter_delta_p < 0.0:
            warnings.append("Sensor fault: Filter outlet pressure exceeds inlet pressure (negative ΔP).")
        if ro_delta_p < 0.0:
            warnings.append("Sensor fault: RO reject pressure exceeds RO inlet pressure.")
        if req.chlorine_mg_l is not None and req.chlorine_mg_l > 0.05:
            warnings.append(
                f"CRITICAL: Residual chlorine detected before RO ({req.chlorine_mg_l} mg/L). Inspect activated carbon immediately."
            )
        if req.hardness_mg_l > 5.0:
            warnings.append(
                f"Softener hardness {req.hardness_mg_l} mg/L exceeds 5 mg/L limit — check regeneration salt & brine."
            )
        if req.leaks_detected:
            warnings.append("Water leak flagged — inspect housings, joints, and high-pressure seals (PM-04).")
        effective_cartridge_dp = req.cartridge_delta_p_bar if req.cartridge_delta_p_bar is not None else filter_delta_p
        if effective_cartridge_dp >= 0.80:
            warnings.append(
                f"Cartridge differential pressure ({_round2(effective_cartridge_dp)} bar) reached replacement threshold (PM-16)."
            )
        if normalized_decline >= 10.0:
            warnings.append(
                f"Normalized flow declined {normalized_decline}% — assess membrane CIP condition (PM-17)."
            )
        if rejection_pct < 95.0:
            warnings.append(
                f"Salt rejection dropped to {rejection_pct}% (< 95%) — inspect membranes & O-rings (PM-18)."
            )
        if req.chemical_pct <= 25.0:
            warnings.append(
                f"Antiscalant tank low ({int(round(req.chemical_pct))}%) — schedule refill & reorder (PM-05)."
            )

        return {
            "reading_id": (req.reading_id or "").strip() or f"shift-{uuid.uuid4().hex[:12]}",
            "idempotency_key": (req.idempotency_key or "").strip() or None,
            "asset_id": asset_id,
            "date_iso": date_iso,
            "shift_code": shift_code,
            "filter_inlet_bar": float(req.filter_inlet_bar),
            "filter_outlet_bar": float(req.filter_outlet_bar),
            "ro_inlet_bar": float(req.ro_inlet_bar),
            "ro_reject_bar": float(req.ro_reject_bar),
            "product_lph": float(req.product_lph),
            "reject_lph": float(req.reject_lph),
            "feed_conductivity_us_cm": float(req.feed_conductivity_us_cm),
            "product_conductivity_us_cm": float(req.product_conductivity_us_cm),
            "temp_c": float(req.temp_c),
            "chemical_pct": float(req.chemical_pct),
            "hardness_mg_l": float(req.hardness_mg_l),
            "chlorine_mg_l": req.chlorine_mg_l,
            "leaks_detected": bool(req.leaks_detected),
            "operator_name": (req.operator_name or "Operator").strip() or "Operator",
            "filter_delta_p_bar": filter_delta_p,
            "ro_delta_p_bar": ro_delta_p,
            "recovery_pct": recovery_pct,
            "rejection_pct": rejection_pct,
            "normalized_flow_decline_pct": normalized_decline,
            "validation_warnings": warnings,
            "recorded_at": (req.recorded_at or "").strip() or now_iso,
            "synced_at": now_iso,
        }

    def _estimate_daily_chemical_usage_liters(
        self,
        history: list[dict[str, Any]],
        tank_capacity_liters: float,
        fallback_daily_liters: float,
    ) -> float:
        if len(history) < 2:
            return fallback_daily_liters
        ordered = sorted(history, key=lambda r: (r["date_iso"], 0 if r["shift_code"] == "AM" else 1))
        first = ordered[0]
        last = ordered[-1]
        days = max(1, _days_between(first["date_iso"], last["date_iso"]))
        pct_drop = float(first["chemical_pct"]) - float(last["chemical_pct"])
        if pct_drop <= 0.0:
            return fallback_daily_liters
        liters_used = (pct_drop / 100.0) * tank_capacity_liters
        return max(0.5, _round2(liters_used / days))

    def evaluate_pm_task(self, task: dict[str, Any], review_date_iso: str) -> dict[str, Any]:
        freq = str(task.get("frequency") or "DAILY")
        last_completed = task.get("last_completed_date_iso")
        interval_days = task.get("interval_days")
        cond_req = bool(task.get("condition_review_required"))

        if freq == "EVERY_SHIFT":
            next_due = None
            status = "EACH_SHIFT"
        elif freq == "CONDITION_BASED":
            # Critical workbook rule: condition-based work is NEVER overdue solely by calendar date.
            next_due = None
            status = "REVIEW_REQUIRED" if cond_req else "MONITOR"
        else:
            if last_completed and interval_days is not None:
                next_due = _add_days(last_completed, int(interval_days))
            else:
                next_due = task.get("next_due_date_iso")
            if next_due and _days_between(review_date_iso, next_due) < 0:
                status = "OVERDUE"
            else:
                status = "SCHEDULED"

        return {
            **task,
            "next_due_date_iso": next_due,
            "status": status,
        }

    def compute_consumable_cards(self, stock: dict[str, Any]) -> list[dict[str, Any]]:
        cards: list[dict[str, Any]] = []

        # 1. Cartridge filters (ΔP)
        c_dp = max(0.0, float(stock["cartridge_delta_p_bar"]))
        c_pct = max(0, min(100, round((1.0 - ((c_dp - 0.15) / (1.0 - 0.15))) * 100.0)))
        c_days = max(1, round((1.0 - c_dp) / 0.038)) if c_dp < 1.0 else 0
        if c_dp >= 0.80 or c_pct <= 20:
            c_status, c_urgent, c_reorder = "REPLACE_SOON", True, False
        elif c_dp >= 0.60 or c_pct <= 40:
            c_status, c_urgent, c_reorder = "MONITOR", False, False
        else:
            c_status, c_urgent, c_reorder = "HEALTHY", False, False
        cards.append({
            "category": "CARTRIDGE_FILTERS",
            "title": "Cartridge filters",
            "subtitle": "Differential pressure",
            "health_pct": c_pct,
            "status": c_status,
            "remaining_label": f"~{c_days} days remaining",
            "remaining_days": c_days,
            "current_reading_label": f"Current reading: {_round2(c_dp)} bar",
            "is_urgent": c_urgent,
            "requires_reorder": c_reorder,
        })

        # 2. RO membranes
        rej = float(stock["membrane_rejection_pct"])
        decline = max(0.0, float(stock["normalized_flow_decline_pct"]))
        m_pct = max(0, min(100, round(100.0 - (decline * 4.0) - (max(0.0, 99.0 - rej) * 12.0))))
        if rej < 94.0 or decline >= 15.0:
            m_status, m_urgent = "REPLACE_SOON", True
        elif rej < 96.5 or decline >= 10.0:
            m_status, m_urgent = "MONITOR", False
        else:
            m_status, m_urgent = "HEALTHY", False
        rej_str = str(int(rej)) if rej.is_integer() else str(_round1(rej))
        cards.append({
            "category": "RO_MEMBRANES",
            "title": "RO membranes",
            "subtitle": "Normalized performance",
            "health_pct": m_pct,
            "status": m_status,
            "remaining_label": "Condition based",
            "remaining_days": None,
            "current_reading_label": f"Current reading: {rej_str}% rejection",
            "is_urgent": m_urgent,
            "requires_reorder": False,
        })

        # 3. Activated carbon
        chlorine = stock.get("chlorine_mg_l")
        c_rem_days = max(0, int(stock["carbon_remaining_days"]))
        if chlorine is not None and float(chlorine) > 0.05:
            ac_pct, ac_status, ac_urgent, ac_reorder = 10, "REPLACE_SOON", True, True
        else:
            ac_pct = max(0, min(100, round((c_rem_days / 62.0) * 100.0)))
            if c_rem_days <= 7:
                ac_status, ac_urgent, ac_reorder = "REPLACE_SOON", True, True
            elif c_rem_days <= 30:
                ac_status, ac_urgent, ac_reorder = "MONITOR", False, False
            else:
                ac_status, ac_urgent, ac_reorder = "HEALTHY", False, False
        chlorine_text = (
            "Chlorine not detected"
            if (chlorine is None or float(chlorine) <= 0.001)
            else f"{_round2(float(chlorine))} mg/L chlorine detected"
        )
        cards.append({
            "category": "ACTIVATED_CARBON",
            "title": "Activated carbon",
            "subtitle": "Capacity & chlorine",
            "health_pct": ac_pct,
            "status": ac_status,
            "remaining_label": f"~{c_rem_days} days remaining",
            "remaining_days": c_rem_days,
            "current_reading_label": f"Current reading: {chlorine_text}",
            "is_urgent": ac_urgent,
            "requires_reorder": ac_reorder,
        })

        # 4. Softener resin
        hard = max(0.0, float(stock["hardness_mg_l"]))
        r_days = max(0, int(stock["resin_remaining_days"]))
        if hard > 5.0:
            r_pct, r_status, r_urgent = 25, "MONITOR", True
        else:
            r_pct = max(0, min(100, round((r_days / 176.0) * 100.0)))
            r_status = "HEALTHY" if r_pct >= 45 else "MONITOR"
            r_urgent = False
        hard_str = str(int(hard)) if hard.is_integer() else str(_round1(hard))
        cards.append({
            "category": "SOFTENER_RESIN",
            "title": "Softener resin",
            "subtitle": "Exchange capacity",
            "health_pct": r_pct,
            "status": r_status,
            "remaining_label": f"~{r_days} days remaining",
            "remaining_days": r_days,
            "current_reading_label": f"Current reading: {hard_str} mg/L hardness",
            "is_urgent": r_urgent,
            "requires_reorder": False,
        })

        # 5. Antiscalant
        anti_l = max(0.0, float(stock["antiscalant_liters"]))
        anti_cap = max(1.0, float(stock["antiscalant_tank_capacity_liters"]))
        anti_daily = max(0.2, float(stock["antiscalant_daily_usage_liters"]))
        anti_pct = max(0, min(100, round((anti_l / anti_cap) * 100.0)))
        anti_days = max(0, round(anti_l / anti_daily))
        if anti_days <= 7 or anti_pct <= 25:
            anti_status, anti_reorder, anti_urgent = "REORDER", True, (anti_days <= 3)
        elif anti_pct <= 40:
            anti_status, anti_reorder, anti_urgent = "MONITOR", False, False
        else:
            anti_status, anti_reorder, anti_urgent = "HEALTHY", False, False
        anti_str = str(int(anti_l)) if anti_l.is_integer() else str(_round1(anti_l))
        cards.append({
            "category": "ANTISCALANT",
            "title": "Antiscalant",
            "subtitle": "Chemical consumption",
            "health_pct": anti_pct,
            "status": anti_status,
            "remaining_label": f"~{anti_days} days remaining",
            "remaining_days": anti_days,
            "current_reading_label": f"Current reading: {anti_str} litres",
            "is_urgent": anti_urgent,
            "requires_reorder": anti_reorder,
        })

        # 6. Regeneration salt
        salt_kg = max(0.0, float(stock["regeneration_salt_kg"]))
        salt_cap = max(1.0, float(stock["regeneration_salt_capacity_kg"]))
        salt_daily = max(0.5, float(stock["regeneration_salt_daily_usage_kg"]))
        salt_pct = max(0, min(100, round((salt_kg / salt_cap) * 100.0)))
        salt_days = max(0, round(salt_kg / salt_daily))
        if salt_days <= 5 or salt_pct <= 20:
            salt_status, salt_reorder, salt_urgent = "REORDER", True, True
        elif salt_pct <= 40:
            salt_status, salt_reorder, salt_urgent = "MONITOR", False, False
        else:
            salt_status, salt_reorder, salt_urgent = "HEALTHY", False, False
        salt_str = str(int(salt_kg)) if salt_kg.is_integer() else str(_round1(salt_kg))
        cards.append({
            "category": "REGENERATION_SALT",
            "title": "Regeneration salt",
            "subtitle": "Salt consumption",
            "health_pct": salt_pct,
            "status": salt_status,
            "remaining_label": f"~{salt_days} days remaining",
            "remaining_days": salt_days,
            "current_reading_label": f"Current reading: {salt_str} kg",
            "is_urgent": salt_urgent,
            "requires_reorder": salt_reorder,
        })

        # 7. UV lamp
        uv_used = max(0.0, float(stock["uv_lamp_hours_used"]))
        uv_rated = max(1.0, float(stock["uv_lamp_rated_hours"]))
        uv_rem_hrs = max(0.0, uv_rated - uv_used)
        uv_pct = max(0, min(100, round((uv_rem_hrs / uv_rated) * 100.0)))
        uv_days = max(0, round(uv_rem_hrs / 32.0))
        if uv_pct <= 15:
            uv_status, uv_urgent, uv_reorder = "REPLACE_SOON", True, True
        elif uv_pct <= 35:
            uv_status, uv_urgent, uv_reorder = "MONITOR", False, False
        else:
            uv_status, uv_urgent, uv_reorder = "HEALTHY", False, False
        cards.append({
            "category": "UV_LAMP",
            "title": "UV lamp",
            "subtitle": "Operating hours",
            "health_pct": uv_pct,
            "status": uv_status,
            "remaining_label": f"~{uv_days} days remaining",
            "remaining_days": uv_days,
            "current_reading_label": f"Current reading: {int(round(uv_used)):,} hours used",
            "is_urgent": uv_urgent,
            "requires_reorder": uv_reorder,
        })

        # 8. Multimedia filter
        mm_dp = max(0.0, float(stock["multimedia_delta_p_bar"]))
        mm_pct = max(0, min(100, round((1.0 - ((mm_dp - 0.10) / (0.90 - 0.10))) * 100.0)))
        if mm_dp >= 0.70:
            mm_status, mm_urgent = "REPLACE_SOON", True
        elif mm_dp >= 0.45:
            mm_status, mm_urgent = "MONITOR", False
        else:
            mm_status, mm_urgent = "HEALTHY", False
        cards.append({
            "category": "MULTIMEDIA_FILTER",
            "title": "Multimedia filter",
            "subtitle": "Media condition",
            "health_pct": mm_pct,
            "status": mm_status,
            "remaining_label": "Condition based",
            "remaining_days": None,
            "current_reading_label": f"Current reading: {_round2(mm_dp)} bar ΔP",
            "is_urgent": mm_urgent,
            "requires_reorder": False,
        })

        return cards

    def _short_label(self, category: str) -> str:
        mapping = {
            "CARTRIDGE_FILTERS": "cartridge",
            "RO_MEMBRANES": "membranes",
            "ACTIVATED_CARBON": "carbon",
            "SOFTENER_RESIN": "resin",
            "ANTISCALANT": "antiscalant",
            "REGENERATION_SALT": "salt",
            "UV_LAMP": "UV lamp",
            "MULTIMEDIA_FILTER": "multimedia",
        }
        return mapping.get(category, category.lower())

    def _summarize_names(self, categories: list[str], empty_label: str) -> str:
        if not categories:
            return empty_label
        names = [self._short_label(c) for c in categories]
        if len(names) == 1:
            return names[0].capitalize()
        if len(names) == 2:
            return f"{names[0].capitalize()} and {names[1]}"
        return f"{names[0].capitalize()}, {names[1]} +{len(names) - 2}"

    def _broadcast_update(self, asset_id: str, action: str, actor: str, extra: Optional[dict[str, Any]] = None) -> None:
        if self._realtime_hub is None:
            return
        try:
            self._realtime_hub.publish(
                event_type=RealtimeEventType.PLANT_HEALTH_UPDATED,
                payload={
                    "asset_id": asset_id,
                    "action": action,
                    "actor": actor,
                    **(extra or {}),
                },
                asset_id=asset_id,
                actor_id=actor,
            )
        except Exception:
            pass

    # --- Public API Operations ---

    def get_dashboard_snapshot(
        self,
        asset_id: str,
        *,
        review_date_iso: Optional[str] = None,
        site_name: Optional[str] = None,
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = review_date_iso or self._today_iso()
        stock = self.ensure_asset_initialized(clean_id, site_name=site_name, review_date_iso=today)
        pm_raw = self.db.list_ro_pm_tasks(clean_id)
        pm_tasks = [self.evaluate_pm_task(t, today) for t in pm_raw]
        shift_readings = self.db.list_ro_shift_readings(clean_id, limit=100)
        service_history = self.db.list_ro_major_service_history(clean_id)
        cards = self.compute_consumable_cards(stock)

        urgent_cats = [c["category"] for c in cards if c["is_urgent"]]
        reorder_cats = [c["category"] for c in cards if c["requires_reorder"]]

        rated = float(stock["rated_capacity_lph"])
        prod = float(stock["latest_product_lph"])
        prod_pct = _round1((prod / rated) * 100.0) if rated > 0.0 else 0.0

        overdue_count = sum(1 for t in pm_tasks if t["status"] == "OVERDUE")
        review_req_count = sum(1 for t in pm_tasks if t["status"] == "REVIEW_REQUIRED")

        return {
            "asset_id": clean_id,
            "site_name": stock["site_name"],
            "rated_capacity_lph": rated,
            "is_online": True,
            "review_date_iso": today,
            "plant_production_lph": prod,
            "plant_production_pct": prod_pct,
            "consumables_tracked_count": len(cards),
            "urgent_attention_count": len(urgent_cats),
            "urgent_attention_summary": self._summarize_names(urgent_cats, "None urgent"),
            "reorder_required_count": len(reorder_cats),
            "reorder_required_summary": self._summarize_names(reorder_cats, "Stock adequate"),
            "pm_overdue_count": overdue_count,
            "pm_review_required_count": review_req_count,
            "is_simulated_baseline": bool(stock.get("is_simulated_baseline")),
            "stock_state": stock,
            "consumables": cards,
            "pm_tasks": pm_tasks,
            "shift_readings": shift_readings,
            "service_history": service_history,
            "server_time_utc": self._now().isoformat(),
        }

    def list_assets_overview(self) -> dict[str, Any]:
        today = self._today_iso()
        known_ids: list[str] = []
        site_map: dict[str, str] = {}

        for row in self.db.list_ro_plant_health_states():
            aid = str(row["asset_id"])
            if aid not in known_ids:
                known_ids.append(aid)
                site_map[aid] = str(row.get("site_name") or "Demo plant")

        try:
            with self.db._lock:
                for b in self.db._conn.execute(
                    "SELECT asset_id, site_name FROM asset_system_builds ORDER BY updated_at DESC LIMIT 50"
                ).fetchall():
                    aid = str(b["asset_id"])
                    if aid and aid not in known_ids:
                        known_ids.append(aid)
                        site_map[aid] = str(b["site_name"] or "Site")
                for q in self.db._conn.execute(
                    "SELECT DISTINCT asset_id, site_name FROM asset_qr_access WHERE is_active = 1 LIMIT 50"
                ).fetchall():
                    aid = str(q["asset_id"])
                    if aid and aid not in known_ids:
                        known_ids.append(aid)
                        site_map[aid] = str(q["site_name"] or "Site")
        except Exception:
            pass

        if self.DEFAULT_ASSET_ID not in known_ids:
            known_ids.insert(0, self.DEFAULT_ASSET_ID)
            site_map[self.DEFAULT_ASSET_ID] = "Demo plant"

        summaries: list[dict[str, Any]] = []
        for aid in known_ids:
            snap = self.get_dashboard_snapshot(aid, review_date_iso=today, site_name=site_map.get(aid))
            summaries.append({
                "asset_id": snap["asset_id"],
                "site_name": snap["site_name"],
                "rated_capacity_lph": snap["rated_capacity_lph"],
                "plant_production_lph": snap["plant_production_lph"],
                "plant_production_pct": snap["plant_production_pct"],
                "urgent_attention_count": snap["urgent_attention_count"],
                "reorder_required_count": snap["reorder_required_count"],
                "pm_overdue_count": snap["pm_overdue_count"],
                "pm_review_required_count": snap["pm_review_required_count"],
                "is_simulated_baseline": snap["is_simulated_baseline"],
                "updated_at": snap["stock_state"]["updated_at"],
            })

        return {
            "assets": summaries,
            "count": len(summaries),
            "default_asset_id": known_ids[0],
            "server_time_utc": self._now().isoformat(),
        }

    def record_shift_reading(
        self,
        asset_id: str,
        req: RecordShiftReadingRequest,
        *,
        actor: str = "Operator",
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = self._today_iso()
        now_iso = self._now().isoformat()
        stock = self.ensure_asset_initialized(clean_id, review_date_iso=today)

        # Idempotent replay check
        if req.idempotency_key:
            existing = self.db.get_ro_shift_reading_by_idempotency_key(req.idempotency_key.strip())
            if existing is not None:
                return {
                    "reading": existing,
                    "idempotent_replay": True,
                    "snapshot": self.get_dashboard_snapshot(clean_id, review_date_iso=today),
                }

        existing_history = self.db.list_ro_shift_readings(clean_id, limit=60)
        evaluated = self.evaluate_shift_reading(
            clean_id,
            req,
            rated_capacity_lph=float(stock["rated_capacity_lph"]),
            synced_at=now_iso,
        )
        self.db.upsert_ro_shift_reading(evaluated)

        # Update live stock state from shift reading
        tank_cap = float(stock["antiscalant_tank_capacity_liters"])
        est_liters = _round1((evaluated["chemical_pct"] / 100.0) * tank_cap)
        burn_rate = self._estimate_daily_chemical_usage_liters(
            [evaluated, *existing_history],
            tank_capacity_liters=tank_cap,
            fallback_daily_liters=float(stock["antiscalant_daily_usage_liters"]),
        )
        new_cartridge_dp = (
            float(req.cartridge_delta_p_bar)
            if req.cartridge_delta_p_bar is not None
            else (
                evaluated["filter_delta_p_bar"]
                if evaluated["filter_delta_p_bar"] >= 0.0
                else float(stock["cartridge_delta_p_bar"])
            )
        )
        new_mm_dp = (
            evaluated["filter_delta_p_bar"]
            if (req.cartridge_delta_p_bar is not None and evaluated["filter_delta_p_bar"] >= 0.0)
            else float(stock["multimedia_delta_p_bar"])
        )
        updated_stock = {
            **stock,
            "latest_product_lph": evaluated["product_lph"],
            "cartridge_delta_p_bar": new_cartridge_dp,
            "multimedia_delta_p_bar": new_mm_dp,
            "membrane_rejection_pct": evaluated["rejection_pct"],
            "normalized_flow_decline_pct": evaluated["normalized_flow_decline_pct"],
            "chlorine_mg_l": evaluated["chlorine_mg_l"],
            "hardness_mg_l": evaluated["hardness_mg_l"],
            "antiscalant_liters": est_liters,
            "antiscalant_daily_usage_liters": burn_rate,
            "regeneration_salt_kg": float(req.salt_available_kg) if req.salt_available_kg is not None else float(stock["regeneration_salt_kg"]),
            "uv_lamp_hours_used": float(req.uv_operating_hours) if req.uv_operating_hours is not None else float(stock["uv_lamp_hours_used"]),
            "is_simulated_baseline": False,
            "updated_at": now_iso,
            "updated_by": actor,
        }
        self.db.upsert_ro_plant_health_state(updated_stock)

        # Auto-stamp PM-01..PM-09 covered by shift log
        pm_obs_map = {
            "PM-01": f"Feed {evaluated['filter_inlet_bar']} bar; RO {evaluated['ro_inlet_bar']} bar",
            "PM-02": f"{int(round(evaluated['product_lph']))} / {int(round(evaluated['reject_lph']))} L/h ({evaluated['recovery_pct']}%)",
            "PM-03": f"Feed {int(round(evaluated['feed_conductivity_us_cm']))}; product {evaluated['product_conductivity_us_cm']} µS/cm ({evaluated['rejection_pct']}%)",
            "PM-04": "Leak detected — inspect joints" if evaluated["leaks_detected"] else "No visible leaks",
            "PM-05": f"{int(round(evaluated['chemical_pct']))}% full ({est_liters} L)",
            "PM-07": f"{evaluated['hardness_mg_l']} mg/L as CaCO3",
            "PM-08": (
                f"{evaluated['chlorine_mg_l']} mg/L chlorine"
                if evaluated["chlorine_mg_l"] is not None
                else "Not detected"
            ),
            "PM-09": f"{new_cartridge_dp} bar",
        }
        for task in self.db.list_ro_pm_tasks(clean_id):
            obs = pm_obs_map.get(task["code"])
            if obs is not None:
                self.db.upsert_ro_pm_task({
                    **task,
                    "last_completed_date_iso": evaluated["date_iso"],
                    "observation": obs,
                    "updated_at": now_iso,
                    "updated_by": actor,
                })
            elif task["code"] == "PM-16" and new_cartridge_dp >= 0.80:
                self.db.upsert_ro_pm_task({
                    **task,
                    "observation": f"{new_cartridge_dp} bar differential",
                    "condition_review_required": True,
                    "updated_at": now_iso,
                    "updated_by": actor,
                })
            elif task["code"] == "PM-17" and evaluated["normalized_flow_decline_pct"] >= 10.0:
                self.db.upsert_ro_pm_task({
                    **task,
                    "observation": f"Normalized flow decline {evaluated['normalized_flow_decline_pct']}%",
                    "condition_review_required": True,
                    "updated_at": now_iso,
                    "updated_by": actor,
                })

        self._broadcast_update(clean_id, "SHIFT_READING_RECORDED", actor, {"reading_id": evaluated["reading_id"]})
        snapshot = self.get_dashboard_snapshot(clean_id, review_date_iso=today)
        alerts_emitted = self._emit_ro_alerts_to_chat(
            asset_id=clean_id,
            snapshot=snapshot,
            trigger_key=evaluated["reading_id"],
            extra_warnings=evaluated.get("validation_warnings") or [],
        )
        return {
            "reading": evaluated,
            "idempotent_replay": False,
            "alerts_emitted": alerts_emitted,
            "snapshot": snapshot,
        }

    def complete_pm_task(
        self,
        asset_id: str,
        task_code: str,
        req: CompletePmTaskRequest,
        *,
        actor: str = "Operator",
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = self._today_iso()
        now_iso = self._now().isoformat()
        self.ensure_asset_initialized(clean_id, review_date_iso=today)

        code_upper = task_code.strip().upper()
        tasks = self.db.list_ro_pm_tasks(clean_id)
        target = next((t for t in tasks if t["code"].upper() == code_upper), None)
        if target is None:
            raise AuthServiceError(404, "PM_TASK_NOT_FOUND", f"PM task '{code_upper}' not found for asset {clean_id}")

        completed_iso = _parse_iso_date(req.completed_date_iso, self._now().date()).isoformat()
        updated_task = {
            **target,
            "last_completed_date_iso": completed_iso,
            "observation": req.observation.strip() or target["observation"],
            "condition_review_required": False,
            "updated_at": now_iso,
            "updated_by": actor,
        }
        self.db.upsert_ro_pm_task(updated_task)
        self._broadcast_update(clean_id, "PM_TASK_COMPLETED", actor, {"task_code": code_upper})
        if self.chat_service is not None:
            try:
                self.chat_service.emit_engine_chat_card(
                    asset_id=clean_id,
                    message_kind=ChatMessageKind.JOB_CARD_EVENT,
                    body_text=(
                        f"[RO PM COMPLETED] {code_upper} — {updated_task['activity']}: "
                        f"{updated_task['observation']} (by {actor})"
                    ),
                    occurred_at=self._now(),
                    idempotency_key=f"ro-pm-done-{clean_id}-{code_upper}-{completed_iso}",
                    structured_payload={
                        "card_title": f"PM Completed: {code_upper} — {updated_task['activity']}",
                        "alert_type": "RO_PM_COMPLETED",
                        "asset_id": clean_id,
                        "task_code": code_upper,
                        "completed_date_iso": completed_iso,
                        "observation": updated_task["observation"],
                        "actor": actor,
                        "quick_action": "OPEN_PLANT_HEALTH_PM",
                        "quick_action_label": "Open PM Schedule",
                    },
                )
            except Exception:
                pass
        return {
            "task": self.evaluate_pm_task(updated_task, today),
            "snapshot": self.get_dashboard_snapshot(clean_id, review_date_iso=today),
        }

    def update_consumable_stock(
        self,
        asset_id: str,
        req: UpdateConsumableStockRequest,
        *,
        actor: str = "Operator",
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = self._today_iso()
        now_iso = self._now().isoformat()
        stock = self.ensure_asset_initialized(clean_id, review_date_iso=today)

        cat = req.category.strip().upper()
        val = max(0.0, float(req.numeric_value))
        updated = dict(stock)

        if cat == "CARTRIDGE_FILTERS":
            updated["cartridge_delta_p_bar"] = _round2(val)
        elif cat == "RO_MEMBRANES":
            updated["membrane_rejection_pct"] = _round1(min(100.0, val))
        elif cat == "ACTIVATED_CARBON":
            updated["chlorine_mg_l"] = None if val <= 0.0001 else _round2(val)
        elif cat == "SOFTENER_RESIN":
            updated["hardness_mg_l"] = _round1(val)
        elif cat == "ANTISCALANT":
            updated["antiscalant_liters"] = _round1(val)
        elif cat == "REGENERATION_SALT":
            updated["regeneration_salt_kg"] = _round1(val)
        elif cat == "UV_LAMP":
            updated["uv_lamp_hours_used"] = _round1(val)
        elif cat == "MULTIMEDIA_FILTER":
            updated["multimedia_delta_p_bar"] = _round2(val)
        else:
            raise AuthServiceError(400, "INVALID_CONSUMABLE_CATEGORY", f"Unsupported consumable category: {cat}")

        updated["is_simulated_baseline"] = False
        updated["updated_at"] = now_iso
        updated["updated_by"] = actor
        self.db.upsert_ro_plant_health_state(updated)
        self._broadcast_update(clean_id, "CONSUMABLE_UPDATED", actor, {"category": cat})
        snapshot = self.get_dashboard_snapshot(clean_id, review_date_iso=today)
        alerts_emitted = self._emit_ro_alerts_to_chat(
            asset_id=clean_id,
            snapshot=snapshot,
            trigger_key=f"stock-{cat}-{today}",
        )
        return {
            "alerts_emitted": alerts_emitted,
            "snapshot": snapshot,
        }

    def record_or_verify_major_service(
        self,
        asset_id: str,
        req: RecordMajorServiceRequest,
        *,
        actor: str = "Technician",
    ) -> dict[str, Any]:
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = self._today_iso()
        now_iso = self._now().isoformat()
        stock = self.ensure_asset_initialized(clean_id, review_date_iso=today)

        if req.idempotency_key:
            existing = self.db.get_ro_major_service_by_idempotency_key(req.idempotency_key.strip())
            if existing is not None:
                return {
                    "service_record": existing,
                    "idempotent_replay": True,
                    "snapshot": self.get_dashboard_snapshot(clean_id, review_date_iso=today),
                }

        service_type = _normalize_service_type(req.service_type)
        status = _normalize_service_status(req.status)
        date_iso = _parse_iso_date(req.date_iso, self._now().date()).isoformat()
        service_id = (req.service_id or "").strip() or f"svc-{uuid.uuid4().hex[:12]}"

        record = {
            "service_id": service_id,
            "idempotency_key": (req.idempotency_key or "").strip() or None,
            "asset_id": clean_id,
            "date_iso": date_iso,
            "service_type": service_type,
            "status": status,
            "trigger_reason": req.trigger_reason.strip(),
            "before_metric": req.before_metric.strip(),
            "after_metric": req.after_metric.strip(),
            "parts_materials": req.parts_materials.strip(),
            "technician_name": (req.technician_name or actor).strip() or actor,
            "verification_notes": req.verification_notes.strip(),
            "created_at": now_iso,
            "updated_at": now_iso,
        }
        self.db.upsert_ro_major_service_record(record)

        if status == "COMPLETED":
            updated_stock = dict(stock)
            after_num = req.after_metric_numeric
            if service_type == "CARTRIDGE_REPLACEMENT":
                updated_stock["cartridge_delta_p_bar"] = float(after_num) if after_num is not None else 0.20
                pm_code = "PM-16"
            elif service_type == "MEMBRANE_CIP":
                updated_stock["normalized_flow_decline_pct"] = float(after_num) if after_num is not None else 2.0
                pm_code = "PM-17"
            elif service_type == "RO_MEMBRANE_REPLACEMENT":
                updated_stock["membrane_rejection_pct"] = float(after_num) if after_num is not None else 98.5
                updated_stock["normalized_flow_decline_pct"] = 0.0
                pm_code = "PM-18"
            elif service_type == "MEDIA_BACKWASH":
                updated_stock["multimedia_delta_p_bar"] = float(after_num) if after_num is not None else 0.20
                pm_code = "PM-10"
            elif service_type == "CARBON_CHANGEOUT":
                updated_stock["carbon_remaining_days"] = 180
                updated_stock["chlorine_mg_l"] = None
                pm_code = None
            elif service_type == "RESIN_REGENERATION":
                updated_stock["resin_remaining_days"] = 180
                updated_stock["hardness_mg_l"] = float(after_num) if after_num is not None else 1.5
                pm_code = None
            elif service_type == "UV_LAMP_REPLACEMENT":
                updated_stock["uv_lamp_hours_used"] = 0.0
                pm_code = None
            else:
                pm_code = None

            updated_stock["is_simulated_baseline"] = False
            updated_stock["updated_at"] = now_iso
            updated_stock["updated_by"] = actor
            self.db.upsert_ro_plant_health_state(updated_stock)

            if pm_code:
                for task in self.db.list_ro_pm_tasks(clean_id):
                    if task["code"] == pm_code:
                        self.db.upsert_ro_pm_task({
                            **task,
                            "last_completed_date_iso": date_iso,
                            "observation": record["after_metric"] or f"{service_type} completed",
                            "condition_review_required": False,
                            "updated_at": now_iso,
                            "updated_by": actor,
                        })

        self._broadcast_update(clean_id, "MAJOR_SERVICE_RECORDED", actor, {"service_id": service_id, "status": status})
        if self.chat_service is not None:
            try:
                svc_label = service_type.replace("_", " ").title()
                if status == "COMPLETED":
                    card_title = f"Major Service Verified: {svc_label}"
                    body_text = (
                        f"[RO SERVICE VERIFIED] {svc_label}: "
                        f"{record['before_metric'] or '—'} → {record['after_metric'] or 'Verified'} · "
                        f"Parts: {record['parts_materials'] or 'Standard'} (Tech: {record['technician_name']})"
                    )
                else:
                    card_title = f"Condition Assessment Pending: {svc_label}"
                    body_text = (
                        f"[RO ASSESSMENT PENDING] {svc_label}: {record['trigger_reason'] or 'Condition trigger'} "
                        f"(Current: {record['before_metric'] or '—'}) — Tech: {record['technician_name']}"
                    )
                self.chat_service.emit_engine_chat_card(
                    asset_id=clean_id,
                    message_kind=ChatMessageKind.JOB_CARD_EVENT,
                    body_text=body_text,
                    occurred_at=self._now(),
                    idempotency_key=f"ro-svc-{clean_id}-{service_id}-{status}",
                    structured_payload={
                        "card_title": card_title,
                        "alert_type": "RO_MAJOR_SERVICE_VERIFIED" if status == "COMPLETED" else "RO_MAJOR_SERVICE_PENDING",
                        "asset_id": clean_id,
                        "service_id": service_id,
                        "service_type": service_type,
                        "status": status,
                        "trigger_reason": record["trigger_reason"],
                        "before_metric": record["before_metric"],
                        "after_metric": record["after_metric"],
                        "parts_materials": record["parts_materials"],
                        "technician_name": record["technician_name"],
                        "quick_action": "OPEN_PLANT_HEALTH_SERVICE",
                        "quick_action_label": "View Service History",
                    },
                )
            except Exception:
                pass
        return {
            "service_record": record,
            "idempotent_replay": False,
            "snapshot": self.get_dashboard_snapshot(clean_id, review_date_iso=today),
        }

    # --- Operator Checklist Bridge & Automated Chat/Operations Alerting ---

    def apply_operator_checklist_submission(
        self,
        asset_id: str,
        checklist_items: dict[str, dict[str, Any]],
        responses: list[dict[str, Any]],
        *,
        actor: str = "Operator",
        submission_id: str = "",
    ) -> dict[str, Any]:
        """Synchronizes submitted Operator Checklist entries into RO Plant Health & PM-04..PM-10."""
        clean_id = (asset_id or self.DEFAULT_ASSET_ID).strip() or self.DEFAULT_ASSET_ID
        today = self._today_iso()
        now_iso = self._now().isoformat()
        stock = self.ensure_asset_initialized(clean_id, review_date_iso=today)

        updated_stock = dict(stock)
        pm_updates: dict[str, tuple[str, Optional[bool]]] = {}
        extra_warnings: list[str] = []
        changed_stock = False

        for resp in responses:
            item_id = str(resp.get("item_id") or "")
            definition = checklist_items.get(item_id) or {}
            check_type = str(definition.get("check_type") or "").upper()
            title = str(definition.get("title") or "").strip()
            title_lc = title.lower()
            unit_lc = str(definition.get("unit_label") or "").lower()
            checked = bool(resp.get("checked"))
            tank_pct = resp.get("tank_level_pct")
            numeric_val = resp.get("numeric_value")
            notes = str(resp.get("notes") or "").strip()

            if check_type == "CHEMICAL_TANK_LEVEL" and tank_pct is not None:
                pct = max(0.0, min(100.0, float(tank_pct)))
                cap = float(
                    definition.get("tank_capacity_liters")
                    or updated_stock.get("antiscalant_tank_capacity_liters")
                    or 50.0
                )
                liters = _round1(cap * pct / 100.0)
                updated_stock["antiscalant_tank_capacity_liters"] = cap
                updated_stock["antiscalant_liters"] = liters
                changed_stock = True
                pm_updates["PM-05"] = (f"{int(round(pct))}% full ({liters} L)", False)
                if pct <= 25.0:
                    extra_warnings.append(
                        f"Antiscalant tank low at {int(round(pct))}% ({liters} L) — schedule chemical refill (PM-05)."
                    )
            elif "salt" in title_lc and numeric_val is not None:
                salt_kg = max(0.0, float(numeric_val))
                updated_stock["regeneration_salt_kg"] = _round1(salt_kg)
                changed_stock = True
                pm_updates["PM-06"] = (f"{_round1(salt_kg)} kg available", False)
                if salt_kg <= float(updated_stock.get("regeneration_salt_capacity_kg") or 125.0) * 0.20:
                    extra_warnings.append(
                        f"Regeneration salt low at {_round1(salt_kg)} kg — reorder salt bags (PM-06)."
                    )
            elif "hardness" in title_lc and numeric_val is not None:
                hard = max(0.0, float(numeric_val))
                updated_stock["hardness_mg_l"] = _round1(hard)
                changed_stock = True
                pm_updates["PM-07"] = (f"{_round1(hard)} mg/L as CaCO3", False)
                if hard > 5.0:
                    extra_warnings.append(
                        f"Softener hardness breakthrough ({_round1(hard)} mg/L > 5 mg/L limit) — check brine tank & regeneration (PM-07)."
                    )
            elif "chlorine" in title_lc and (numeric_val is not None or checked):
                cl = max(0.0, float(numeric_val)) if numeric_val is not None else 0.0
                updated_stock["chlorine_mg_l"] = None if cl <= 0.0001 else _round2(cl)
                changed_stock = True
                pm_updates["PM-08"] = (
                    f"{_round2(cl)} mg/L chlorine" if cl > 0.0001 else "Not detected",
                    False,
                )
                if cl > 0.05:
                    extra_warnings.append(
                        f"CRITICAL: Residual chlorine detected before RO ({_round2(cl)} mg/L > 0.05 mg/L) — membrane oxidation risk (PM-08)."
                    )
            elif (
                ("cartridge" in title_lc or "differential" in title_lc or "Δp" in title_lc or "dp" in title_lc)
                and numeric_val is not None
            ):
                dp = max(0.0, float(numeric_val))
                updated_stock["cartridge_delta_p_bar"] = _round2(dp)
                changed_stock = True
                pm_updates["PM-09"] = (f"{_round2(dp)} bar", False)
                if dp >= 0.80:
                    pm_updates["PM-16"] = (f"{_round2(dp)} bar differential", True)
                    extra_warnings.append(
                        f"Cartridge filter ΔP reached {_round2(dp)} bar (≥ 0.80 bar) — schedule cartridge replacement (PM-16)."
                    )
            elif check_type == "VISUAL_PRESSURE" and (numeric_val is not None or checked):
                obs = f"{numeric_val} {unit_lc}".strip() if numeric_val is not None else (notes or "Visual pressure OK")
                pm_updates["PM-01"] = (obs, False)
                if "leak" in title_lc:
                    leak_flagged = "leak" in notes.lower() and "no leak" not in notes.lower()
                    pm_updates["PM-04"] = (
                        notes if leak_flagged else "No visible leaks",
                        False,
                    )
                    if leak_flagged:
                        extra_warnings.append(
                            f"Water leak flagged during operator check: {notes} (PM-04)."
                        )
            elif "leak" in title_lc and checked:
                leak_flagged = "leak" in notes.lower() and "no leak" not in notes.lower()
                pm_updates["PM-04"] = (notes if leak_flagged else "No visible leaks", False)
                if leak_flagged:
                    extra_warnings.append(f"Water leak flagged during operator check: {notes} (PM-04).")
            elif check_type == "AUTO_HEAD_VERIFICATION" and checked:
                pm_updates["PM-10"] = (notes or f"Verified: {title}", False)

        if changed_stock:
            updated_stock["is_simulated_baseline"] = False
            updated_stock["updated_at"] = now_iso
            updated_stock["updated_by"] = actor
            self.db.upsert_ro_plant_health_state(updated_stock)

        if pm_updates:
            for task in self.db.list_ro_pm_tasks(clean_id):
                upd = pm_updates.get(task["code"])
                if upd is None:
                    continue
                obs, review_flag = upd
                next_task = {
                    **task,
                    "observation": obs,
                    "updated_at": now_iso,
                    "updated_by": actor,
                }
                if review_flag is True:
                    next_task["condition_review_required"] = True
                else:
                    next_task["last_completed_date_iso"] = today
                    next_task["condition_review_required"] = False
                self.db.upsert_ro_pm_task(next_task)

        if changed_stock or pm_updates:
            self._broadcast_update(
                clean_id,
                "OPERATOR_CHECKLIST_SYNCED",
                actor,
                {"submission_id": submission_id, "pm_codes": sorted(pm_updates.keys())},
            )

        snapshot = self.get_dashboard_snapshot(clean_id, review_date_iso=today)
        alerts_emitted = self._emit_ro_alerts_to_chat(
            asset_id=clean_id,
            snapshot=snapshot,
            trigger_key=submission_id or f"chk-{today}",
            extra_warnings=extra_warnings,
        )
        return {
            "pm_codes_updated": sorted(pm_updates.keys()),
            "stock_updated": changed_stock,
            "alerts_emitted": alerts_emitted,
            "snapshot": snapshot,
        }

    def _emit_ro_alerts_to_chat(
        self,
        *,
        asset_id: str,
        snapshot: dict[str, Any],
        trigger_key: str,
        extra_warnings: Optional[list[str]] = None,
    ) -> list[dict[str, Any]]:
        """Emits deduplicated RO anomaly, consumable reorder, and overdue PM cards to #asset-<asset_id>."""
        if self.chat_service is None:
            return []

        now = self._now()
        today = snapshot.get("review_date_iso") or self._today_iso()
        emitted: list[dict[str, Any]] = []

        def _post(
            *,
            kind: ChatMessageKind,
            body_text: str,
            idem_key: str,
            payload: dict[str, Any],
        ) -> None:
            try:
                self.chat_service.emit_engine_chat_card(
                    asset_id=asset_id,
                    message_kind=kind,
                    body_text=body_text,
                    occurred_at=now,
                    idempotency_key=idem_key,
                    structured_payload=payload,
                )
                emitted.append({"kind": kind.value, "alert_type": payload.get("alert_type"), "title": payload.get("card_title")})
            except Exception:
                # Never break shift/checklist writes if chat channel notification fails
                pass

        # 1. Critical operational warnings (chlorine, hardness, sensor fault, water leak)
        warnings = list(extra_warnings or [])
        for idx, warn in enumerate(warnings):
            w_lc = warn.lower()
            if "chlorine" in w_lc:
                code = "RO_CHLORINE_BREAKTHROUGH"
                title = "CRITICAL: Chlorine Breakthrough Before RO"
            elif "hardness" in w_lc:
                code = "RO_HARDNESS_EXCEEDED"
                title = "Softener Hardness Above Limit"
            elif "sensor fault" in w_lc:
                code = "RO_SENSOR_FAULT"
                title = "Pressure Gauge Sensor Fault Detected"
            elif "leak" in w_lc:
                code = "RO_WATER_LEAK"
                title = "Water Leak Flagged on RO Plant"
            elif "cartridge" in w_lc:
                code = "RO_CARTRIDGE_HIGH_DP"
                title = "Cartridge Filter ΔP Critical"
            elif "antiscalant" in w_lc or "chemical" in w_lc:
                code = "RO_CHEMICAL_LOW"
                title = "Antiscalant Chemical Tank Low"
            elif "salt" in w_lc:
                code = "RO_SALT_LOW"
                title = "Regeneration Salt Low"
            else:
                code = f"RO_SHIFT_WARNING_{idx + 1}"
                title = "RO Plant Validation Alert"

            _post(
                kind=ChatMessageKind.ANOMALY_ALERT,
                body_text=f"[RO ALERT] {warn}",
                idem_key=f"ro-warn-{asset_id}-{trigger_key}-{code}",
                payload={
                    "card_title": title,
                    "alert_type": code,
                    "asset_id": asset_id,
                    "detail": warn,
                    "quick_action": "CREATE_WORK_ORDER",
                    "quick_action_label": "Inspect / Create Work Order",
                },
            )

        # 2. Consumable Urgent / Reorder alerts (deduplicated per asset+category+day)
        for cons in snapshot.get("consumables") or []:
            status = str(cons.get("status") or "").upper()
            cat = str(cons.get("category") or "").upper()
            if status not in ("REPLACE_SOON", "REORDER"):
                continue
            action_label = (
                "Request Chemical / Salt Refill"
                if cat in ("ANTISCALANT", "REGENERATION_SALT")
                else f"Order {cons.get('title', 'Consumable')}"
            )
            _post(
                kind=ChatMessageKind.FILTER_CHANGE_ALERT,
                body_text=(
                    f"[RO CONSUMABLE] {cons.get('title')}: {cons.get('status_label')} "
                    f"({cons.get('health_percent')}% · {cons.get('current_reading_label')} · {cons.get('remaining_label')})"
                ),
                idem_key=f"ro-cons-{asset_id}-{cat}-{status}-{today}",
                payload={
                    "card_title": f"{cons.get('title')} — {cons.get('status_label')}",
                    "alert_type": f"RO_CONSUMABLE_{status}",
                    "asset_id": asset_id,
                    "consumable_category": cat,
                    "health_percent": cons.get("health_percent"),
                    "current_reading": cons.get("current_reading_label"),
                    "remaining_label": cons.get("remaining_label"),
                    "recommended_action": cons.get("recommended_action"),
                    "quick_action": "CREATE_INVENTORY_REQUEST",
                    "quick_action_label": action_label,
                },
            )

        # 3. Overdue calendar PM tasks (rolled up into 1 card per day)
        overdue_tasks = [
            t for t in (snapshot.get("pm_tasks") or [])
            if str(t.get("status") or "").upper() == "OVERDUE"
        ]
        if overdue_tasks:
            codes = ", ".join(t["code"] for t in overdue_tasks)
            summary = "; ".join(f"{t['code']} ({t['activity']})" for t in overdue_tasks[:4])
            _post(
                kind=ChatMessageKind.FILTER_CHANGE_ALERT,
                body_text=f"[RO PM OVERDUE] {len(overdue_tasks)} overdue task(s): {summary}",
                idem_key=f"ro-pm-overdue-{asset_id}-{today}-{codes}",
                payload={
                    "card_title": f"Overdue RO Preventive Maintenance ({len(overdue_tasks)})",
                    "alert_type": "RO_PM_OVERDUE",
                    "asset_id": asset_id,
                    "overdue_codes": [t["code"] for t in overdue_tasks],
                    "quick_action": "OPEN_PLANT_HEALTH_PM",
                    "quick_action_label": "Open PM Schedule",
                },
            )

        return emitted
