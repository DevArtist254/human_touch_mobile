"""Camera-Captured Volume (m³) & Capture-Timestamp Filter Lifecycle / RUL Engine.

Replaces unverified time-only estimates with photo-evidenced volume deltas (ΔV in m³)
and capture-timestamp flow rates (Q_avg = ΔV / Δt_hours in m³/h), feeding:
- Cumulative treated volume (V) and Bed Volumes (BV)
- Contaminant / solids loading (M_s, M_ads, M_Fe, M_removed in kg)
- Hydraulic flow loss detection (Q_loss %)
- Backwash Trigger, Turbidity/Performance Monitor, Predictive Maintenance & Volume-to-Days RUL Engine
- Asset Channel Alerts for threshold breaches and review anomalies
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid
from pydantic import BaseModel, Field

from .admin_filter_decision import evaluate_filter_lifecycle_and_prompt_admin
from .config import AuthConfig
from .database import PurveyorDatabase, from_iso
from .models import AuditActionType, LocationSample, SubjectType, VerificationStatus
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc, evaluate_clock_skew


class MeterType(str, Enum):
    MECHANICAL_REGISTER_M3 = "Mechanical_Register_m3"
    DIGITAL_TOTALIZER_M3 = "Digital_Totalizer_m3"
    FLOW_GAUGE = "Flow_Gauge"


class VolumeVerificationFlag(str, Enum):
    VERIFIED = "Verified"
    NEEDS_REVIEW = "Needs_Review"


class VolumeInputUnit(str, Enum):
    M3 = "m3"
    LITERS = "L"


class MechanicalDialInput(BaseModel):
    """Fractional red pointers on mechanical water meters (×0.1, ×0.01, ×0.001, ×0.0001 m³)."""

    main_register_m3: int = Field(default=0, ge=0)
    dial_x0_1: int = Field(default=0, ge=0, le=9)
    dial_x0_01: int = Field(default=0, ge=0, le=9)
    dial_x0_001: int = Field(default=0, ge=0, le=9)
    dial_x0_0001: int = Field(default=0, ge=0, le=9)


def normalize_volume_to_m3(
    value: Optional[float] = None,
    unit: VolumeInputUnit = VolumeInputUnit.M3,
    mechanical_dials: Optional[MechanicalDialInput] = None,
) -> float:
    """Converts liters or mechanical fractional dials cleanly to canonical cubic meters (m³)."""
    if mechanical_dials is not None:
        m3 = (
            float(mechanical_dials.main_register_m3)
            + mechanical_dials.dial_x0_1 * 0.1
            + mechanical_dials.dial_x0_01 * 0.01
            + mechanical_dials.dial_x0_001 * 0.001
            + mechanical_dials.dial_x0_0001 * 0.0001
        )
        return round(m3, 6)
    if value is None:
        raise ValueError("Either confirmed_volume_m3 or mechanical_dials must be provided")
    if unit == VolumeInputUnit.LITERS:
        return round(value / 1000.0, 6)
    return round(float(value), 6)


class VolumeCaptureRequest(BaseModel):
    reading_id: Optional[str] = None
    idempotency_key: str
    filter_unit_id: Optional[str] = None
    meter_type: MeterType = MeterType.MECHANICAL_REGISTER_M3
    meter_serial_or_label: str = ""
    photo_uri: str = Field(..., min_length=1)
    photo_remote_url: Optional[str] = None
    photo_sha256: Optional[str] = None
    ocr_suggested_volume_m3: Optional[float] = None
    ocr_confidence: Optional[float] = Field(default=None, ge=0.0, le=1.0)
    confirmed_volume_m3: Optional[float] = Field(default=None, ge=0.0)
    input_unit: VolumeInputUnit = VolumeInputUnit.M3
    mechanical_dials: Optional[MechanicalDialInput] = None
    captured_at_device: datetime
    monotonic_elapsed_ms: int = Field(..., ge=0)
    is_meter_rollover_or_reset: bool = False
    is_offline_queued: bool = False
    location: Optional[LocationSample] = None
    # Optional water quality / loading parameters measured alongside volume capture
    turbidity_ntu: Optional[float] = Field(default=None, ge=0.0)
    delta_p_bar: Optional[float] = Field(default=None, ge=0.0)
    influent_tss_mg_l: Optional[float] = Field(default=None, ge=0.0)
    influent_toc_mg_l: Optional[float] = Field(default=None, ge=0.0)
    influent_iron_mg_l: Optional[float] = Field(default=None, ge=0.0)
    influent_tds_ppm: Optional[float] = Field(default=None, ge=0.0)
    effluent_tds_ppm: Optional[float] = Field(default=None, ge=0.0)


class VolumeLifecycleService:
    """Ingests camera volume captures, derives ΔV & Q_avg, and executes filter lifecycle/RUL models."""

    MIN_PLAUSIBLE_ELAPSED_HOURS = 10.0 / 3600.0  # 10 seconds
    HIGH_FLOW_SPIKE_MULTIPLIER = 2.5
    FLOW_LOSS_ALERT_PCT = 20.0
    FLOW_LOSS_BACKWASH_PCT = 25.0
    RUL_CRITICAL_DAYS = 7.0
    RUL_WARNING_CAPACITY_PCT = 85.0
    PREDICTIVE_RISK_ALERT_THRESHOLD = 70.0

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        config: AuthConfig,
        chat_service: Optional[Any] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.config = config
        self.chat_service = chat_service

    def ingest_volume_capture(
        self,
        session: dict[str, Any],
        asset_id: str,
        req: VolumeCaptureRequest,
    ) -> dict[str, Any]:
        # Technicians can log on any asset; Operators can log ONLY on their QR-scoped asset.
        self.auth.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR})
        self.auth.enforce_asset_scope(session, asset_id)

        # Idempotent deduplication
        existing = self.db.get_volume_reading_by_idempotency_key(req.idempotency_key)
        if existing:
            return {
                "reading": existing,
                "idempotent_replay": True,
                "updated_filter_units": self.db.list_filter_units(asset_id),
                "alerts_triggered": [],
            }

        try:
            confirmed_m3 = normalize_volume_to_m3(
                value=req.confirmed_volume_m3,
                unit=req.input_unit,
                mechanical_dials=req.mechanical_dials,
            )
        except ValueError as exc:
            raise AuthServiceError(422, "INVALID_VOLUME_READING", str(exc)) from exc

        now = ensure_utc(self.auth.now())
        captured_device_utc = ensure_utc(req.captured_at_device)

        # 1. Server Time Authority & Clock Skew Check (never drops valid submissions)
        skew_check = evaluate_clock_skew(
            server_received_at=now,
            device_timestamp=captured_device_utc,
            threshold_seconds=self.config.clock_skew_threshold_seconds,
            is_offline_queued=req.is_offline_queued,
        )
        skew_seconds = skew_check.clock_skew_seconds
        skew_flagged = skew_check.clock_skew_flagged

        # 2. Fetch previous verified reading for this asset (+ optional filter stage)
        prev = self.db.get_latest_verified_volume_reading(asset_id=asset_id, filter_unit_id=req.filter_unit_id)

        # Identify target filter units impacted by this meter
        target_units = self._resolve_target_filter_units(asset_id, req.filter_unit_id)
        nominal_flow = (
            max((u["nominal_flow_rate_m3h"] for u in target_units), default=2.0)
            if target_units
            else 2.0
        )

        anomaly_flags: list[str] = []
        if skew_flagged:
            anomaly_flags.append("CLOCK_SKEW_FLAGGED")

        delta_volume_m3: Optional[float] = None
        elapsed_hours: Optional[float] = None
        derived_flow_m3h: Optional[float] = None
        verification_flag = VolumeVerificationFlag.VERIFIED

        if prev is not None:
            prev_vol = float(prev["confirmed_volume_m3"])
            prev_captured = from_iso(prev["captured_at_device"])
            assert prev_captured is not None

            # Compute Δt_hours from capture timestamps; if clock skew was flagged on the same
            # device boot and monotonic clock moved forward, prefer monotonic elapsed delta.
            raw_delta_sec = (captured_device_utc - prev_captured).total_seconds()
            same_device = (
                prev.get("device_id") is not None
                and session.get("device_id") is not None
                and prev.get("device_id") == session.get("device_id")
            )
            mono_diff_ms = req.monotonic_elapsed_ms - int(prev["monotonic_elapsed_ms"])
            if (skew_flagged or raw_delta_sec <= 0) and same_device and mono_diff_ms > 0:
                elapsed_hours = round(mono_diff_ms / 3_600_000.0, 6)
            else:
                elapsed_hours = round(raw_delta_sec / 3600.0, 6)

            if req.is_meter_rollover_or_reset:
                # Meter was replaced or rolled over to 0; volume since reset is confirmed_m3
                delta_volume_m3 = round(confirmed_m3, 6)
            else:
                delta_volume_m3 = round(confirmed_m3 - prev_vol, 6)

            if delta_volume_m3 < 0.0:
                anomaly_flags.append("NEGATIVE_DELTA_REVIEW")
                verification_flag = VolumeVerificationFlag.NEEDS_REVIEW
            elif elapsed_hours is None or elapsed_hours < self.MIN_PLAUSIBLE_ELAPSED_HOURS:
                anomaly_flags.append("NEAR_ZERO_ELAPSED_TIME")
                verification_flag = VolumeVerificationFlag.NEEDS_REVIEW
            else:
                derived_flow_m3h = round(delta_volume_m3 / elapsed_hours, 4)
                if nominal_flow > 0 and derived_flow_m3h > nominal_flow * self.HIGH_FLOW_SPIKE_MULTIPLIER:
                    anomaly_flags.append("HIGH_FLOW_SPIKE")
                    verification_flag = VolumeVerificationFlag.NEEDS_REVIEW

        reading_id = req.reading_id or f"vol-{uuid.uuid4().hex[:12]}"
        saved_reading = self.db.save_volume_capture_reading(
            {
                "reading_id": reading_id,
                "idempotency_key": req.idempotency_key,
                "asset_id": asset_id,
                "filter_unit_id": req.filter_unit_id,
                "meter_type": req.meter_type.value,
                "meter_serial_or_label": req.meter_serial_or_label,
                "photo_uri": req.photo_uri,
                "photo_remote_url": req.photo_remote_url,
                "photo_sha256": req.photo_sha256,
                "ocr_suggested_volume_m3": req.ocr_suggested_volume_m3,
                "ocr_confidence": req.ocr_confidence,
                "confirmed_volume_m3": confirmed_m3,
                "captured_at_device": captured_device_utc,
                "monotonic_elapsed_ms": req.monotonic_elapsed_ms,
                "server_received_at": now,
                "clock_skew_seconds": skew_seconds,
                "clock_skew_flagged": skew_flagged,
                "previous_reading_id": prev["reading_id"] if prev else None,
                "previous_volume_m3": float(prev["confirmed_volume_m3"]) if prev else None,
                "delta_volume_m3": delta_volume_m3,
                "elapsed_hours_since_prev": elapsed_hours,
                "derived_flow_rate_m3h": derived_flow_m3h,
                "is_meter_rollover_or_reset": req.is_meter_rollover_or_reset,
                "verification_flag": verification_flag.value,
                "anomaly_flags": anomaly_flags,
                "turbidity_ntu": req.turbidity_ntu,
                "influent_tss_mg_l": req.influent_tss_mg_l,
                "influent_toc_mg_l": req.influent_toc_mg_l,
                "influent_iron_mg_l": req.influent_iron_mg_l,
                "influent_tds_ppm": req.influent_tds_ppm,
                "effluent_tds_ppm": req.effluent_tds_ppm,
                "recorded_by_subject_id": session["subject_id"],
                "recorded_by_role": session["role"],
                "device_id": session.get("device_id"),
            }
        )

        # 3. Record immutable TimeAndGeoAuditLog entry
        audit_status = (
            VerificationStatus.FLAGGED_REVIEW.value
            if (skew_flagged or verification_flag == VolumeVerificationFlag.NEEDS_REVIEW)
            else VerificationStatus.VERIFIED.value
        )
        self.db.append_audit_log(
            event_id=f"aud-vol-{uuid.uuid4().hex[:10]}",
            idempotency_key=f"audit:{req.idempotency_key}",
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=asset_id,
            action_type=(
                AuditActionType.CLOCK_SKEW_FLAGGED.value
                if skew_flagged
                else AuditActionType.METER_LOG.value
            ),
            device_timestamp=captured_device_utc,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew_seconds,
            lat=req.location.lat if req.location else None,
            lng=req.location.lng if req.location else None,
            accuracy_m=req.location.accuracy_m if req.location else None,
            distance_from_site_m=None,
            within_geofence=None,
            is_mock_location=req.location.is_mock_location if req.location else False,
            verification_status=audit_status,
            metadata={
                "reading_id": reading_id,
                "confirmed_volume_m3": confirmed_m3,
                "delta_volume_m3": delta_volume_m3,
                "elapsed_hours_since_prev": elapsed_hours,
                "derived_flow_rate_m3h": derived_flow_m3h,
                "verification_flag": verification_flag.value,
                "anomaly_flags": anomaly_flags,
            },
        )

        alerts_triggered: list[dict[str, Any]] = []
        if verification_flag == VolumeVerificationFlag.NEEDS_REVIEW:
            alerts_triggered.append(
                self.db.create_asset_channel_alert(
                    alert_id=f"alt-{uuid.uuid4().hex[:10]}",
                    asset_id=asset_id,
                    filter_unit_id=req.filter_unit_id,
                    reading_id=reading_id,
                    alert_type="VOLUME_ANOMALY_REVIEW",
                    severity="WARNING",
                    title=f"Meter Capture Needs Review ({', '.join(anomaly_flags)})",
                    message=(
                        f"Volume capture {confirmed_m3:.4f} m³ on {asset_id} flagged for review: "
                        f"{', '.join(anomaly_flags)}."
                    ),
                    metrics={
                        "confirmed_volume_m3": confirmed_m3,
                        "previous_volume_m3": prev["confirmed_volume_m3"] if prev else None,
                        "delta_volume_m3": delta_volume_m3,
                        "elapsed_hours_since_prev": elapsed_hours,
                        "derived_flow_rate_m3h": derived_flow_m3h,
                    },
                    created_at=now,
                )
            )

        # 4. Feed verified positive ΔV, Q_avg, loading & timestamps into Filter Lifecycle / RUL Engine
        updated_units: list[dict[str, Any]] = []
        if verification_flag == VolumeVerificationFlag.VERIFIED and target_units:
            effective_delta = max(0.0, delta_volume_m3) if delta_volume_m3 is not None else 0.0
            daily_throughput = self._compute_recent_daily_throughput(
                asset_id=asset_id,
                filter_unit_id=req.filter_unit_id,
                latest_flow_m3h=derived_flow_m3h,
            )
            for unit in target_units:
                if req.delta_p_bar is not None:
                    self.db.update_filter_unit_pressure_and_head(
                        unit_id=unit["unit_id"],
                        latest_delta_p_bar=req.delta_p_bar,
                    )
                    unit = self.db.get_filter_unit(unit["unit_id"]) or unit
                updated_unit, unit_alerts = self._update_unit_lifecycle_and_triggers(
                    unit=unit,
                    reading=saved_reading,
                    delta_v_m3=effective_delta,
                    derived_flow_m3h=derived_flow_m3h,
                    daily_throughput_m3_day=daily_throughput,
                    req=req,
                    now=now,
                )
                updated_units.append(updated_unit)
                alerts_triggered.extend(unit_alerts)
        else:
            updated_units = self.db.list_filter_units(asset_id)

        # 5. Unified Volume + Backwash Decision & Deduplicated System Admin Prompting
        admin_decisions: list[dict[str, Any]] = []
        admin_prompts_triggered: list[dict[str, Any]] = []
        eval_targets = updated_units if req.filter_unit_id is None else [
            u for u in updated_units if u["unit_id"] == req.filter_unit_id
        ]
        for unit in eval_targets:
            decision = evaluate_filter_lifecycle_and_prompt_admin(
                db=self.db,
                unit=unit,
                now=now,
                latest_reading=saved_reading,
            )
            admin_decisions.append(decision)
            admin_prompts_triggered.extend(decision["created_prompts"])
            admin_prompts_triggered.extend(decision["updated_prompts"])

        # 6. Emit Engine Program Chat Cards into #asset-<asset_id>
        if self.chat_service is not None:
            from .chat_service import ChatMessageKind

            dv = saved_reading.get("delta_volume_m3")
            q_avg = saved_reading.get("derived_flow_rate_m3h")
            is_review = saved_reading.get("verification_flag") != "Verified"
            first_unit = updated_units[0] if updated_units else None
            dv_txt = f"+{dv:.2f} m³" if dv is not None else "baseline"
            q_txt = f" • Q_avg: {q_avg:.2f} m³/h" if q_avg is not None else ""
            rul_txt = (
                f" • RUL: {first_unit['rul_remaining_m3']:.1f} m³"
                if first_unit and first_unit.get("rul_remaining_m3") is not None
                else ""
            )
            self.chat_service.emit_engine_chat_card(
                asset_id=asset_id,
                message_kind=ChatMessageKind.ANOMALY_ALERT if is_review else ChatMessageKind.VOLUME_CAPTURE_CARD,
                body_text=(
                    f"Meter Capture: {saved_reading['confirmed_volume_m3']:.2f} m³ ({dv_txt}){q_txt}{rul_txt}"
                ),
                attachment_url=saved_reading.get("photo_remote_url") or saved_reading.get("photo_uri"),
                occurred_at=ensure_utc(req.captured_at_device),
                idempotency_key=f"eng-vol-{saved_reading['reading_id']}",
                structured_payload={
                    "card_title": "Meter / Flow Anomaly Review" if is_review else "Camera Volume Capture (m³)",
                    "reading_id": saved_reading["reading_id"],
                    "confirmed_volume_m3": saved_reading["confirmed_volume_m3"],
                    "delta_volume_m3": dv,
                    "derived_flow_rate_m3h": q_avg,
                    "verification_flag": saved_reading.get("verification_flag"),
                    "anomaly_flags": saved_reading.get("anomaly_flags", []),
                    "rul_remaining_m3": first_unit.get("rul_remaining_m3") if first_unit else None,
                    "rul_estimated_days": first_unit.get("rul_estimated_days") if first_unit else None,
                    "quick_action": "OPEN_VOLUME_CAPTURE",
                    "quick_action_label": "Inspect Meter Capture",
                },
            )
            for prm in admin_prompts_triggered:
                kind = (
                    ChatMessageKind.ANOMALY_ALERT
                    if prm.get("prompt_reason") == "METER_OR_FLOW_ANOMALY"
                    else ChatMessageKind.FILTER_CHANGE_ALERT
                )
                self.chat_service.emit_engine_chat_card(
                    asset_id=asset_id,
                    message_kind=kind,
                    body_text=f"[{prm['severity']}] {prm['title']} — {prm['summary']}",
                    occurred_at=now,
                    idempotency_key=f"eng-prm-{prm['prompt_id']}-v{prm.get('occurrence_count', 1)}",
                    structured_payload={
                        "card_title": prm["title"],
                        "prompt_id": prm["prompt_id"],
                        "filter_unit_id": prm["filter_unit_id"],
                        "unit_name": prm["unit_name"],
                        "severity": prm["severity"],
                        "prompt_reason": prm["prompt_reason"],
                        "decision_action": prm["decision_action"],
                        "recommended_next_step": prm["recommended_next_step"],
                        "evidence_snapshot": prm.get("evidence_snapshot", {}),
                        "quick_action": prm["quick_action_type"],
                        "quick_action_label": "Review Filter Alert / Create Job Card",
                    },
                )

        return {
            "reading": saved_reading,
            "idempotent_replay": False,
            "updated_filter_units": updated_units,
            "alerts_triggered": alerts_triggered,
            "admin_decisions": admin_decisions,
            "admin_prompts_triggered": admin_prompts_triggered,
        }

    def get_asset_lifecycle_summary(self, session: dict[str, Any], asset_id: str) -> dict[str, Any]:
        self.auth.enforce_roles(
            session,
            {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER},
        )
        self.auth.enforce_asset_scope(session, asset_id)
        return {
            "asset_id": asset_id,
            "filter_units": self.db.list_filter_units(asset_id),
            "recent_volume_captures": self.db.list_volume_capture_readings(asset_id, limit=25),
            "alerts": self.db.list_asset_channel_alerts(asset_id, limit=25),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def record_backwash_completed(
        self,
        session: dict[str, Any],
        asset_id: str,
        unit_id: str,
    ) -> dict[str, Any]:
        self.auth.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR})
        self.auth.enforce_asset_scope(session, asset_id)
        unit = self.db.get_filter_unit(unit_id)
        if not unit or unit["asset_id"] != asset_id:
            raise AuthServiceError(404, "FILTER_UNIT_NOT_FOUND", f"Filter unit {unit_id} not found for {asset_id}")
        updated = self.db.record_filter_backwash(unit_id)
        return {"filter_unit": updated, "server_time_utc": ensure_utc(self.auth.now()).isoformat()}

    def _resolve_target_filter_units(self, asset_id: str, filter_unit_id: Optional[str]) -> list[dict[str, Any]]:
        if filter_unit_id:
            unit = self.db.get_filter_unit(filter_unit_id)
            if not unit or unit["asset_id"] != asset_id:
                raise AuthServiceError(
                    404,
                    "FILTER_UNIT_NOT_FOUND",
                    f"Filter Media Unit {filter_unit_id} not found for asset {asset_id}",
                )
            return [unit]
        return self.db.list_filter_units(asset_id)

    def _compute_recent_daily_throughput(
        self,
        asset_id: str,
        filter_unit_id: Optional[str],
        latest_flow_m3h: Optional[float],
    ) -> Optional[float]:
        """Computes rolling daily treated volume (m³/day) from recent verified camera capture timestamps."""
        recent = self.db.list_volume_capture_readings(
            asset_id=asset_id,
            filter_unit_id=filter_unit_id,
            verified_only=True,
            limit=10,
        )
        valid_intervals = [
            r
            for r in recent
            if r.get("delta_volume_m3") is not None
            and r.get("elapsed_hours_since_prev") is not None
            and float(r["delta_volume_m3"]) >= 0.0
            and float(r["elapsed_hours_since_prev"]) > 0.0
        ]
        if valid_intervals:
            total_dv = sum(float(r["delta_volume_m3"]) for r in valid_intervals)
            total_hours = sum(float(r["elapsed_hours_since_prev"]) for r in valid_intervals)
            if total_hours > 0:
                return round((total_dv / total_hours) * 24.0, 4)
        if latest_flow_m3h is not None and latest_flow_m3h > 0:
            return round(latest_flow_m3h * 24.0, 4)
        return None

    def _update_unit_lifecycle_and_triggers(
        self,
        unit: dict[str, Any],
        reading: dict[str, Any],
        delta_v_m3: float,
        derived_flow_m3h: Optional[float],
        daily_throughput_m3_day: Optional[float],
        req: VolumeCaptureRequest,
        now: datetime,
    ) -> tuple[dict[str, Any], list[dict[str, Any]]]:
        cumulative_v = round(float(unit["cumulative_volume_m3"]) + delta_v_m3, 6)
        vol_since_bw = round(float(unit["volume_since_backwash_m3"]) + delta_v_m3, 6)
        rated_cap = max(float(unit["rated_capacity_m3"]), 0.001)
        bw_threshold = max(float(unit["backwash_volume_threshold_m3"]), 0.001)
        bed_vol = max(float(unit["bed_volume_m3"]), 0.0001)
        nominal_q = max(float(unit["nominal_flow_rate_m3h"]), 0.001)
        max_turb = float(unit["max_turbidity_ntu"])

        # Bed Volumes treated (BV = V / V_bed)
        bed_volumes = round(cumulative_v / bed_vol, 2)

        # Contaminant / Solids Loading (1 mg/L = 1 g/m³ = 1e-3 kg/m³)
        tss = req.influent_tss_mg_l or 0.0
        toc = req.influent_toc_mg_l or 0.0
        iron = req.influent_iron_mg_l or 0.0
        tds_removed_mg_l = max(0.0, (req.influent_tds_ppm or 0.0) - (req.effluent_tds_ppm or 0.0))

        solids_kg = round(float(unit["solids_loading_kg"]) + (delta_v_m3 * tss / 1000.0), 6)
        adsorption_kg = round(float(unit["adsorption_loading_kg"]) + (delta_v_m3 * toc / 1000.0), 6)
        iron_kg = round(float(unit["iron_loading_kg"]) + (delta_v_m3 * iron / 1000.0), 6)
        removed_kg = round(float(unit["contaminant_removed_kg"]) + (delta_v_m3 * tds_removed_mg_l / 1000.0), 6)

        # Hydraulic Flow Loss (Q_loss %)
        effective_flow = derived_flow_m3h if derived_flow_m3h is not None else unit.get("latest_flow_rate_m3h")
        if effective_flow is not None and nominal_q > 0:
            flow_loss_pct = round(max(0.0, ((nominal_q - float(effective_flow)) / nominal_q) * 100.0), 2)
        else:
            flow_loss_pct = float(unit["flow_loss_pct"])

        # Volume-based RUL & Estimated Days Remaining
        rul_remaining_m3 = round(max(0.0, rated_cap - cumulative_v), 4)
        eff_daily = daily_throughput_m3_day or unit.get("daily_throughput_m3_day")
        rul_days = round(rul_remaining_m3 / float(eff_daily), 2) if (eff_daily and float(eff_daily) > 0) else None

        # Backwash Trigger
        backwash_required = bool(
            vol_since_bw >= bw_threshold or flow_loss_pct >= self.FLOW_LOSS_BACKWASH_PCT
        )

        # Turbidity & Predictive Maintenance Risk Score (0-100)
        latest_turb = req.turbidity_ntu if req.turbidity_ntu is not None else unit.get("latest_turbidity_ntu")
        capacity_used_pct = min(100.0, (cumulative_v / rated_cap) * 100.0)
        turb_component = 0.0
        if latest_turb is not None and max_turb > 0:
            turb_component = min(100.0, (float(latest_turb) / max_turb) * 50.0)
        risk_score = round(
            min(100.0, 0.55 * capacity_used_pct + 0.30 * flow_loss_pct + 0.15 * turb_component),
            2,
        )

        if rul_remaining_m3 <= 0 or (rul_days is not None and rul_days <= self.RUL_CRITICAL_DAYS) or risk_score >= 85.0:
            lifecycle_status = "Critical_Replace"
        elif risk_score >= self.PREDICTIVE_RISK_ALERT_THRESHOLD or capacity_used_pct >= self.RUL_WARNING_CAPACITY_PCT:
            lifecycle_status = "Maintenance_Soon"
        elif backwash_required:
            lifecycle_status = "Backwash_Due"
        else:
            lifecycle_status = "Healthy"

        updated = self.db.update_filter_unit_lifecycle(
            unit_id=unit["unit_id"],
            fields={
                "cumulative_volume_m3": cumulative_v,
                "volume_since_backwash_m3": vol_since_bw,
                "latest_flow_rate_m3h": effective_flow,
                "daily_throughput_m3_day": eff_daily,
                "flow_loss_pct": flow_loss_pct,
                "bed_volumes_treated": bed_volumes,
                "solids_loading_kg": solids_kg,
                "adsorption_loading_kg": adsorption_kg,
                "iron_loading_kg": iron_kg,
                "contaminant_removed_kg": removed_kg,
                "latest_turbidity_ntu": latest_turb,
                "rul_remaining_m3": rul_remaining_m3,
                "rul_estimated_days": rul_days,
                "backwash_required": backwash_required,
                "predictive_risk_score": risk_score,
                "lifecycle_status": lifecycle_status,
                "last_volume_reading_id": reading["reading_id"],
                "last_volume_captured_at": reading["captured_at_device"],
            },
        )
        assert updated is not None

        alerts: list[dict[str, Any]] = []
        if backwash_required:
            alerts.append(
                self.db.create_asset_channel_alert(
                    alert_id=f"alt-bw-{uuid.uuid4().hex[:10]}",
                    asset_id=unit["asset_id"],
                    filter_unit_id=unit["unit_id"],
                    reading_id=reading["reading_id"],
                    alert_type="BACKWASH_TRIGGER",
                    severity="WARNING",
                    title=f"Backwash Triggered on {unit['unit_name']}",
                    message=(
                        f"{vol_since_bw:.2f} m³ treated since last backwash (threshold {bw_threshold:.2f} m³), "
                        f"flow loss {flow_loss_pct:.1f}%."
                    ),
                    metrics={
                        "volume_since_backwash_m3": vol_since_bw,
                        "backwash_volume_threshold_m3": bw_threshold,
                        "flow_loss_pct": flow_loss_pct,
                    },
                    created_at=now,
                )
            )
        if flow_loss_pct >= self.FLOW_LOSS_ALERT_PCT:
            alerts.append(
                self.db.create_asset_channel_alert(
                    alert_id=f"alt-q-{uuid.uuid4().hex[:10]}",
                    asset_id=unit["asset_id"],
                    filter_unit_id=unit["unit_id"],
                    reading_id=reading["reading_id"],
                    alert_type="HYDRAULIC_FLOW_LOSS",
                    severity="WARNING" if flow_loss_pct < 35.0 else "CRITICAL",
                    title=f"Hydraulic Restriction Detected on {unit['unit_name']}",
                    message=(
                        f"Derived flow {effective_flow:.3f} m³/h vs nominal {nominal_q:.3f} m³/h "
                        f"({flow_loss_pct:.1f}% flow loss)."
                    ),
                    metrics={
                        "derived_flow_rate_m3h": effective_flow,
                        "nominal_flow_rate_m3h": nominal_q,
                        "flow_loss_pct": flow_loss_pct,
                    },
                    created_at=now,
                )
            )
        if latest_turb is not None and float(latest_turb) > max_turb:
            alerts.append(
                self.db.create_asset_channel_alert(
                    alert_id=f"alt-tb-{uuid.uuid4().hex[:10]}",
                    asset_id=unit["asset_id"],
                    filter_unit_id=unit["unit_id"],
                    reading_id=reading["reading_id"],
                    alert_type="TURBIDITY_EXCEEDANCE",
                    severity="CRITICAL",
                    title=f"Turbidity Breakthrough on {unit['unit_name']}",
                    message=f"Effluent turbidity {latest_turb:.2f} NTU exceeded limit {max_turb:.2f} NTU.",
                    metrics={"turbidity_ntu": latest_turb, "max_turbidity_ntu": max_turb},
                    created_at=now,
                )
            )
        if lifecycle_status in {"Critical_Replace", "Maintenance_Soon"}:
            alerts.append(
                self.db.create_asset_channel_alert(
                    alert_id=f"alt-rul-{uuid.uuid4().hex[:10]}",
                    asset_id=unit["asset_id"],
                    filter_unit_id=unit["unit_id"],
                    reading_id=reading["reading_id"],
                    alert_type="RUL_CRITICAL" if lifecycle_status == "Critical_Replace" else "PREDICTIVE_MAINTENANCE",
                    severity="CRITICAL" if lifecycle_status == "Critical_Replace" else "WARNING",
                    title=f"{lifecycle_status.replace('_', ' ')}: {unit['unit_name']}",
                    message=(
                        f"Remaining useful life {rul_remaining_m3:.2f} m³ "
                        f"(~{rul_days if rul_days is not None else 'N/A'} days at {eff_daily or 0:.2f} m³/day), "
                        f"risk score {risk_score:.1f}/100."
                    ),
                    metrics={
                        "rul_remaining_m3": rul_remaining_m3,
                        "rul_estimated_days": rul_days,
                        "daily_throughput_m3_day": eff_daily,
                        "bed_volumes_treated": bed_volumes,
                        "predictive_risk_score": risk_score,
                    },
                    created_at=now,
                )
            )
        return updated, alerts
