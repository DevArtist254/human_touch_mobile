"""Combined Filter-Change Decision & System Admin Prompting Service.

Connects:
1. Camera-Captured Volume (m³) & Capture-Timestamp Service (V, ΔV, Q_avg, daily throughput, RUL, anomalies)
2. Automatic vs. Manual Filter Head Backwash / Regeneration / CIP & Post-Maintenance Recovery Index (PRI)
-> Determines whether to perform routine maintenance vs. replace the filter media/cartridge,
   and emits deduplicated, actionable `AdminActionPrompt` records for the System Admin with
   one-click Replacement Job Card + ERPNext stock check handoff.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid
from pydantic import BaseModel, Field

from .database import PurveyorDatabase, from_iso
from .models import SubjectType
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class FilterTechnologyType(str, Enum):
    SAND_MULTIMEDIA = "Sand_Multimedia"
    ACTIVATED_CARBON = "Activated_Carbon"
    SEDIMENT_CARTRIDGE = "Sediment_Cartridge"
    RO_MEMBRANE = "RO_Membrane"
    IRON_MANGANESE = "Iron_Manganese"
    WATER_SOFTENER = "Water_Softener"


class FilterHeadType(str, Enum):
    AUTOMATIC = "AUTOMATIC"
    MANUAL = "MANUAL"


class AutoHeadSchedule(str, Enum):
    DAILY = "DAILY"
    EVERY_3_DAYS = "EVERY_3_DAYS"
    WEEKLY = "WEEKLY"
    BI_WEEKLY = "BI_WEEKLY"
    MONTHLY = "MONTHLY"


class RecoveryStatus(str, Enum):
    HEALTHY = "HEALTHY"
    LOW_RECOVERY = "LOW_RECOVERY"
    IRREVERSIBLE_EXHAUSTION = "IRREVERSIBLE_EXHAUSTION"


class AdminPromptReason(str, Enum):
    FILTER_CHANGE_DUE = "FILTER_CHANGE_DUE"
    FILTER_CHANGE_WARNING = "FILTER_CHANGE_WARNING"
    AUTO_HEAD_SETTING_MISMATCH = "AUTO_HEAD_SETTING_MISMATCH"
    AUTO_HEAD_CHECK_OVERDUE = "AUTO_HEAD_CHECK_OVERDUE"
    METER_OR_FLOW_ANOMALY = "METER_OR_FLOW_ANOMALY"


class FilterDecisionAction(str, Enum):
    REPLACE_FILTER = "REPLACE_FILTER"
    PLAN_FILTER_REPLACEMENT = "PLAN_FILTER_REPLACEMENT"
    PERFORM_BACKWASH_OR_MAINTENANCE = "PERFORM_BACKWASH_OR_MAINTENANCE"
    VERIFY_AUTO_HEAD_SETTING = "VERIFY_AUTO_HEAD_SETTING"
    INSPECT_METER_READING = "INSPECT_METER_READING"
    MONITOR = "MONITOR"


class AdminQuickActionType(str, Enum):
    CREATE_REPLACEMENT_JOB_CARD = "CREATE_REPLACEMENT_JOB_CARD"
    ASSIGN_TECHNICIAN = "ASSIGN_TECHNICIAN"
    REVIEW_AUTO_HEAD_SCHEDULE = "REVIEW_AUTO_HEAD_SCHEDULE"
    INSPECT_METER_READING = "INSPECT_METER_READING"


SEVERITY_RANK = {"INFO": 1, "WARNING": 2, "CRITICAL": 3}

SCHEDULE_DAYS_MAP = {
    "DAILY": 1,
    "EVERY_3_DAYS": 3,
    "WEEKLY": 7,
    "BI_WEEKLY": 14,
    "MONTHLY": 30,
}


def is_consumable_non_backwashable(technology_type: str) -> bool:
    return technology_type == FilterTechnologyType.SEDIMENT_CARTRIDGE.value


def maintenance_verb_for_technology(technology_type: str) -> str:
    return {
        FilterTechnologyType.SAND_MULTIMEDIA.value: "Backwash",
        FilterTechnologyType.ACTIVATED_CARBON.value: "Backwash",
        FilterTechnologyType.IRON_MANGANESE.value: "Backwash / Oxidation Rinse",
        FilterTechnologyType.WATER_SOFTENER.value: "Brine Regeneration",
        FilterTechnologyType.RO_MEMBRANE.value: "CIP Chemical Clean",
        FilterTechnologyType.SEDIMENT_CARTRIDGE.value: "Cartridge Replacement",
    }.get(technology_type, "Backwash")


def compute_post_maintenance_recovery_index(
    nominal_flow_m3h: float,
    pre_flow_m3h: Optional[float] = None,
    post_flow_m3h: Optional[float] = None,
    pre_delta_p_bar: Optional[float] = None,
    post_delta_p_bar: Optional[float] = None,
    max_delta_p_bar: float = 1.5,
    pre_turbidity_ntu: Optional[float] = None,
    post_turbidity_ntu: Optional[float] = None,
    max_turbidity_ntu: float = 1.0,
    prior_consecutive_low_recovery: int = 0,
) -> tuple[float, str, int]:
    """Computes Post-Maintenance Recovery Index (PRI in 0.0..1.0) and recovery status.

    Combines available hydraulic & water-quality recovery components:
    - Flow recovery towards nominal Q_nominal
    - Differential pressure (ΔP) drop recovery
    - Effluent turbidity recovery relative to max_turbidity_ntu
    """
    components: list[float] = []

    if post_flow_m3h is not None and nominal_flow_m3h > 0:
        if pre_flow_m3h is not None and pre_flow_m3h < nominal_flow_m3h:
            denom = max(nominal_flow_m3h - pre_flow_m3h, 0.05)
            flow_rec = (post_flow_m3h - pre_flow_m3h) / denom
        else:
            flow_rec = post_flow_m3h / nominal_flow_m3h
        components.append(max(0.0, min(1.0, flow_rec)))

    if post_delta_p_bar is not None:
        if pre_delta_p_bar is not None and pre_delta_p_bar > 0.1:
            dp_rec = (pre_delta_p_bar - post_delta_p_bar) / max(pre_delta_p_bar - 0.1, 0.1)
        elif max_delta_p_bar > 0:
            dp_rec = 1.0 - (post_delta_p_bar / max_delta_p_bar)
        else:
            dp_rec = 1.0
        components.append(max(0.0, min(1.0, dp_rec)))

    if post_turbidity_ntu is not None and max_turbidity_ntu > 0:
        if post_turbidity_ntu <= max_turbidity_ntu * 0.5:
            turb_rec = 1.0
        elif post_turbidity_ntu <= max_turbidity_ntu:
            turb_rec = 0.75
        elif pre_turbidity_ntu is not None and pre_turbidity_ntu > post_turbidity_ntu:
            turb_rec = max(0.2, 1.0 - (post_turbidity_ntu / (max_turbidity_ntu * 2.0)))
        else:
            turb_rec = 0.2
        components.append(max(0.0, min(1.0, turb_rec)))

    pri = round(sum(components) / len(components), 3) if components else 0.9

    if pri < 0.35:
        consecutive_low = prior_consecutive_low_recovery + 1
        status = RecoveryStatus.IRREVERSIBLE_EXHAUSTION.value
    elif pri < 0.65:
        consecutive_low = prior_consecutive_low_recovery + 1
        status = (
            RecoveryStatus.IRREVERSIBLE_EXHAUSTION.value
            if consecutive_low >= 2
            else RecoveryStatus.LOW_RECOVERY.value
        )
    else:
        consecutive_low = 0
        status = RecoveryStatus.HEALTHY.value

    return pri, status, consecutive_low


class MaintenanceCycleRequest(BaseModel):
    cycle_type: str = "BACKWASH"  # BACKWASH, REGENERATION, CIP, AUTO_HEAD_CHECK
    pre_flow_m3h: Optional[float] = Field(default=None, ge=0.0)
    post_flow_m3h: Optional[float] = Field(default=None, ge=0.0)
    pre_delta_p_bar: Optional[float] = Field(default=None, ge=0.0)
    post_delta_p_bar: Optional[float] = Field(default=None, ge=0.0)
    pre_turbidity_ntu: Optional[float] = Field(default=None, ge=0.0)
    post_turbidity_ntu: Optional[float] = Field(default=None, ge=0.0)
    observed_auto_schedule: Optional[str] = None
    notes: str = ""


class CreateReplacementJobCardRequest(BaseModel):
    assigned_technician: str = "tech_001"
    client_name: str = "Purveyor Client"
    erpnext_customer_id: str = "CUST-DEFAULT"
    site_name: str = ""
    site_location: str = "Site Location"
    urgency: str = "High"
    source_warehouse: str = "Main Depot - PURV"


class FollowUpOutcome(str, Enum):
    PENDING_CALL = "PENDING_CALL"
    CLIENT_DECLINED_SERVICE = "CLIENT_DECLINED_SERVICE"
    CLIENT_DEFERRED = "CLIENT_DEFERRED"
    NO_ANSWER = "NO_ANSWER"
    CALL_SCHEDULED = "CALL_SCHEDULED"
    SERVICE_APPROVED = "SERVICE_APPROVED"


class UpdatePromptStatusRequest(BaseModel):
    status: str = Field(..., pattern="^(OPEN|ACKNOWLEDGED|JOB_CARD_CREATED|RESOLVED)$")
    follow_up_outcome: Optional[str] = Field(
        default=None,
        pattern="^(PENDING_CALL|CLIENT_DECLINED_SERVICE|CLIENT_DEFERRED|NO_ANSWER|CALL_SCHEDULED|SERVICE_APPROVED)$",
    )
    client_feedback: Optional[str] = Field(default=None, max_length=2000)
    next_reminder_at: Optional[datetime] = None
    clear_next_reminder: bool = False
    contact_name: Optional[str] = Field(default=None, max_length=160)
    contact_phone: Optional[str] = Field(default=None, max_length=64)
    assigned_to: str = Field(default="Purveyor Support Desk", max_length=120)
    post_follow_up_card: bool = True


def evaluate_filter_lifecycle_and_prompt_admin(
    db: PurveyorDatabase,
    unit: dict[str, Any],
    now: datetime,
    latest_reading: Optional[dict[str, Any]] = None,
) -> dict[str, Any]:
    """Unified evaluation combining camera volume/RUL + backwash/PRI + auto-head checks.

    Determines whether the filter needs routine maintenance vs. filter replacement, and
    creates/updates deduplicated `AdminActionPrompt` rows for the System Admin.
    """
    now_utc = ensure_utc(now)
    unit_id = unit["unit_id"]
    asset_id = unit["asset_id"]
    unit_name = unit["unit_name"]
    tech = unit.get("technology_type") or FilterTechnologyType.SAND_MULTIMEDIA.value
    head_type = unit.get("head_type") or FilterHeadType.MANUAL.value
    consumable = is_consumable_non_backwashable(tech)
    maint_verb = maintenance_verb_for_technology(tech)

    if latest_reading is None:
        readings = db.list_volume_capture_readings(asset_id=asset_id, filter_unit_id=unit_id, limit=1)
        if not readings:
            readings = db.list_volume_capture_readings(asset_id=asset_id, limit=1)
        latest_reading = readings[0] if readings else None

    rated_cap = max(float(unit.get("rated_capacity_m3") or 1000.0), 0.001)
    cum_vol = float(unit.get("cumulative_volume_m3") or 0.0)
    vol_since_bw = float(unit.get("volume_since_backwash_m3") or 0.0)
    bw_threshold = max(float(unit.get("backwash_volume_threshold_m3") or 120.0), 0.001)
    capacity_used_pct = round(min(100.0, (cum_vol / rated_cap) * 100.0), 2)
    rul_m3 = float(unit.get("rul_remaining_m3") if unit.get("rul_remaining_m3") is not None else max(0.0, rated_cap - cum_vol))
    rul_days = unit.get("rul_estimated_days")
    flow_loss_pct = float(unit.get("flow_loss_pct") or 0.0)
    latest_turb = unit.get("latest_turbidity_ntu")
    max_turb = float(unit.get("max_turbidity_ntu") or 1.0)
    latest_dp = unit.get("latest_delta_p_bar")
    max_dp = float(unit.get("max_delta_p_bar") or 1.5)
    recovery_status = unit.get("recovery_status") or RecoveryStatus.HEALTHY.value
    latest_pri = unit.get("latest_pri_score")
    consec_low = int(unit.get("consecutive_low_recovery_cycles") or 0)
    bw_cycles = int(unit.get("backwash_cycle_count") or 0)
    backwash_required = bool(unit.get("backwash_required")) or (vol_since_bw >= bw_threshold) or (flow_loss_pct >= 25.0)
    part_code = unit.get("replacement_part_item_code") or "PART-FILTER-MEDIA"

    evidence_snapshot = {
        "volume_m3": latest_reading.get("confirmed_volume_m3") if latest_reading else cum_vol,
        "cumulative_volume_m3": cum_vol,
        "delta_volume_m3": latest_reading.get("delta_volume_m3") if latest_reading else None,
        "captured_at": latest_reading.get("captured_at_device") if latest_reading else unit.get("last_volume_captured_at"),
        "derived_flow_rate_m3h": (
            latest_reading.get("derived_flow_rate_m3h")
            if (latest_reading and latest_reading.get("derived_flow_rate_m3h") is not None)
            else unit.get("latest_flow_rate_m3h")
        ),
        "daily_throughput_m3_day": unit.get("daily_throughput_m3_day"),
        "flow_loss_pct": flow_loss_pct,
        "estimated_rul_m3": rul_m3,
        "estimated_rul_days": rul_days,
        "capacity_used_pct": capacity_used_pct,
        "backwash_cycle_count": bw_cycles,
        "volume_since_backwash_m3": vol_since_bw,
        "latest_pri_score": latest_pri,
        "recovery_status": recovery_status,
        "consecutive_low_recovery_cycles": consec_low,
        "latest_turbidity_ntu": latest_turb,
        "max_turbidity_ntu": max_turb,
        "latest_delta_p_bar": latest_dp,
        "max_delta_p_bar": max_dp,
        "auto_head_recommended_schedule": unit.get("auto_head_recommended_schedule"),
        "auto_head_configured_schedule": unit.get("auto_head_configured_schedule"),
        "auto_head_last_checked_at": unit.get("auto_head_last_checked_at"),
        "replacement_part_item_code": part_code,
    }

    candidate_prompts: list[dict[str, Any]] = []
    primary_decision = FilterDecisionAction.MONITOR
    rationale_parts: list[str] = []

    turbidity_breach = latest_turb is not None and float(latest_turb) > max_turb
    terminal_dp = latest_dp is not None and float(latest_dp) >= max_dp
    rul_exhausted_or_critical = rul_m3 <= 0.0 or (rul_days is not None and float(rul_days) <= 7.0)
    rul_warning = capacity_used_pct >= 85.0 or (rul_days is not None and float(rul_days) <= 21.0)

    # 1. Evaluate Replacement vs. Routine Maintenance (per technology & PRI recovery)
    if consumable:
        # Non-backwashable consumable (e.g., Sediment_Cartridge): terminal ΔP, volume, or breakthrough -> replace!
        if terminal_dp or rul_exhausted_or_critical or turbidity_breach:
            primary_decision = FilterDecisionAction.REPLACE_FILTER
            reasons = []
            if terminal_dp:
                reasons.append(f"terminal ΔP {latest_dp:.2f} bar >= {max_dp:.2f} bar")
            if rul_exhausted_or_critical:
                reasons.append(f"RUL {rul_m3:.1f} m³ (~{rul_days if rul_days is not None else 0} days)")
            if turbidity_breach:
                reasons.append(f"turbidity breakthrough {latest_turb:.2f} NTU > {max_turb:.2f} NTU")
            rationale_parts.append(f"Consumable {tech} reached replacement limit: {', '.join(reasons)}.")
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.FILTER_CHANGE_DUE,
                    decision_action=FilterDecisionAction.REPLACE_FILTER,
                    severity="CRITICAL",
                    title=f"Filter Change Due: {unit_name} ({tech})",
                    summary=f"Consumable media reached replacement threshold ({', '.join(reasons)}).",
                    recommended_next_step=(
                        f"Create Filter Replacement Job Card and verify ERPNext stock for {part_code}."
                    ),
                    quick_action_type=AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                    quick_action_payload={
                        "action": "CREATE_REPLACEMENT_JOB_CARD",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "technology_type": tech,
                        "erpnext_item_code": part_code,
                        "stock_check_required": True,
                        "suggested_job_type": "Filter Replacement",
                        "urgency": "Critical",
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"REPLACE_DUE:{recovery_status}:DP={latest_dp}:TB={latest_turb}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )
        elif capacity_used_pct >= 80.0 or (rul_days is not None and float(rul_days) <= 14.0):
            primary_decision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT
            rationale_parts.append(
                f"Consumable {tech} approaching end of life ({capacity_used_pct:.1f}% capacity, RUL {rul_m3:.1f} m³)."
            )
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.FILTER_CHANGE_WARNING,
                    decision_action=FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
                    severity="WARNING",
                    title=f"Filter Replacement Soon: {unit_name}",
                    summary=(
                        f"{capacity_used_pct:.1f}% of rated volume used ({rul_m3:.1f} m³ / "
                        f"~{rul_days if rul_days is not None else 'N/A'} days left)."
                    ),
                    recommended_next_step=(
                        f"Check ERPNext stock for {part_code} and schedule replacement Job Card."
                    ),
                    quick_action_type=AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                    quick_action_payload={
                        "action": "CREATE_REPLACEMENT_JOB_CARD",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "technology_type": tech,
                        "erpnext_item_code": part_code,
                        "stock_check_required": True,
                        "suggested_job_type": "Preventive Filter Replacement",
                        "urgency": "High",
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"REPLACE_WARN:{capacity_used_pct >= 90.0}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )
    else:
        # Backwashable / Regenerable / CIP media:
        # Rule: Do NOT prompt full replacement solely because backwash is due when recovery & RUL are healthy!
        irreversible = recovery_status == RecoveryStatus.IRREVERSIBLE_EXHAUSTION.value or consec_low >= 2
        low_recovery = recovery_status == RecoveryStatus.LOW_RECOVERY.value

        if irreversible or rul_exhausted_or_critical or (low_recovery and turbidity_breach):
            primary_decision = FilterDecisionAction.REPLACE_FILTER
            triggers = []
            if irreversible:
                triggers.append(
                    f"irreversible exhaustion (PRI={latest_pri}, {consec_low} low-recovery cycle(s))"
                )
            if rul_exhausted_or_critical:
                triggers.append(f"RUL {rul_m3:.1f} m³ (~{rul_days if rul_days is not None else 0} days)")
            if low_recovery and turbidity_breach:
                triggers.append(f"low post-{maint_verb.lower()} recovery (PRI={latest_pri}) with turbidity {latest_turb:.2f} NTU")
            rationale_parts.append(f"Media replacement required: {', '.join(triggers)}.")
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.FILTER_CHANGE_DUE,
                    decision_action=FilterDecisionAction.REPLACE_FILTER,
                    severity="CRITICAL",
                    title=f"Filter Change Due: {unit_name} ({tech})",
                    summary=(
                        f"{tech} media requires replacement after {bw_cycles} maintenance cycle(s): "
                        f"{', '.join(triggers)}."
                    ),
                    recommended_next_step=(
                        f"Create Filter Replacement Job Card, assign technician, and reserve {part_code} in ERPNext."
                    ),
                    quick_action_type=AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                    quick_action_payload={
                        "action": "CREATE_REPLACEMENT_JOB_CARD",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "technology_type": tech,
                        "erpnext_item_code": part_code,
                        "stock_check_required": True,
                        "suggested_job_type": "Filter Media Replacement",
                        "urgency": "Critical",
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"REPLACE_DUE:{recovery_status}:{consec_low}:{turbidity_breach}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )
        elif low_recovery or rul_warning:
            primary_decision = FilterDecisionAction.PLAN_FILTER_REPLACEMENT
            triggers = []
            if low_recovery:
                triggers.append(f"low post-{maint_verb.lower()} recovery (PRI={latest_pri})")
            if rul_warning:
                triggers.append(
                    f"RUL warning ({capacity_used_pct:.1f}% capacity, {rul_m3:.1f} m³ / "
                    f"~{rul_days if rul_days is not None else 'N/A'} days remaining)"
                )
            rationale_parts.append(f"Filter replacement review recommended: {', '.join(triggers)}.")
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.FILTER_CHANGE_WARNING,
                    decision_action=FilterDecisionAction.PLAN_FILTER_REPLACEMENT,
                    severity="WARNING",
                    title=f"Filter Replacement Review: {unit_name}",
                    summary=f"Combined volume/recovery warning: {', '.join(triggers)}.",
                    recommended_next_step=(
                        f"Review replacement timeline, verify ERPNext stock ({part_code}), or prepare Job Card."
                    ),
                    quick_action_type=AdminQuickActionType.CREATE_REPLACEMENT_JOB_CARD,
                    quick_action_payload={
                        "action": "CREATE_REPLACEMENT_JOB_CARD",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "technology_type": tech,
                        "erpnext_item_code": part_code,
                        "stock_check_required": True,
                        "suggested_job_type": "Filter Replacement Review",
                        "urgency": "High",
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"REPLACE_WARN:{recovery_status}:{capacity_used_pct >= 90.0}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )
        elif backwash_required or turbidity_breach:
            # Healthy recovery & plenty of RUL -> routine maintenance ONLY, no filter replacement prompt!
            primary_decision = FilterDecisionAction.PERFORM_BACKWASH_OR_MAINTENANCE
            rationale_parts.append(
                f"Perform routine {maint_verb} ({vol_since_bw:.1f} m³ since last cycle, flow loss {flow_loss_pct:.1f}%); "
                f"recovery is {recovery_status} with {rul_m3:.1f} m³ RUL remaining, so full filter replacement is NOT required."
            )

    # 2. Automatic Filter Head Checks (Weekly / Bi-Weekly setting mismatch & overdue inspection)
    if head_type == FilterHeadType.AUTOMATIC.value:
        rec_sched = unit.get("auto_head_recommended_schedule")
        cfg_sched = unit.get("auto_head_configured_schedule")
        if rec_sched and cfg_sched and rec_sched != cfg_sched:
            mismatch_severity = "CRITICAL" if (backwash_required or flow_loss_pct >= 20.0) else "WARNING"
            if primary_decision == FilterDecisionAction.MONITOR:
                primary_decision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING
            rationale_parts.append(
                f"Automatic head schedule mismatch: configured={cfg_sched}, recommended={rec_sched}."
            )
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH,
                    decision_action=FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING,
                    severity=mismatch_severity,
                    title=f"Auto-Head Schedule Mismatch: {unit_name}",
                    summary=(
                        f"Automatic head is set to {cfg_sched} but recommended schedule for current throughput "
                        f"is {rec_sched}."
                    ),
                    recommended_next_step=(
                        f"Review automatic valve timer/meter programming and adjust head from {cfg_sched} to {rec_sched}."
                    ),
                    quick_action_type=AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE,
                    quick_action_payload={
                        "action": "REVIEW_AUTO_HEAD_SCHEDULE",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "configured_schedule": cfg_sched,
                        "recommended_schedule": rec_sched,
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"MISMATCH:{cfg_sched}->{rec_sched}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )

        check_interval_days = int(unit.get("auto_head_check_interval_days") or 14)
        if rec_sched in SCHEDULE_DAYS_MAP:
            check_interval_days = min(check_interval_days, SCHEDULE_DAYS_MAP[rec_sched])
        last_checked_raw = unit.get("auto_head_last_checked_at")
        last_checked_dt = from_iso(last_checked_raw) if isinstance(last_checked_raw, str) else last_checked_raw
        days_since_check = (
            round((now_utc - ensure_utc(last_checked_dt)).total_seconds() / 86400.0, 1)
            if last_checked_dt is not None
            else None
        )
        if days_since_check is None or days_since_check > float(check_interval_days):
            overdue_severity = (
                "CRITICAL"
                if (days_since_check is not None and days_since_check > check_interval_days * 2)
                else "WARNING"
            )
            if primary_decision == FilterDecisionAction.MONITOR:
                primary_decision = FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING
            overdue_desc = (
                f"{days_since_check:.1f} days since last check; interval {check_interval_days} days"
                if days_since_check is not None
                else f"never inspected; required every {check_interval_days} days"
            )
            rationale_parts.append(f"Automatic head check overdue: {overdue_desc}.")
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE,
                    decision_action=FilterDecisionAction.VERIFY_AUTO_HEAD_SETTING,
                    severity=overdue_severity,
                    title=f"Auto-Head Check Overdue: {unit_name}",
                    summary=f"Automatic backwash head verification is overdue ({overdue_desc}).",
                    recommended_next_step=(
                        "Assign technician/operator to verify auto-head clock, brine/backwash schedule, and valve actuation."
                    ),
                    quick_action_type=AdminQuickActionType.REVIEW_AUTO_HEAD_SCHEDULE,
                    quick_action_payload={
                        "action": "REVIEW_AUTO_HEAD_SCHEDULE",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "check_interval_days": check_interval_days,
                        "days_since_check": days_since_check,
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"OVERDUE:{overdue_severity}:{check_interval_days}",
                    reading_id=latest_reading["reading_id"] if latest_reading else None,
                )
            )

    # 3. Meter / Flow / Time Anomaly Prompt
    if latest_reading is not None:
        anomalies = list(latest_reading.get("anomaly_flags") or [])
        needs_review = latest_reading.get("verification_flag") == "Needs_Review"
        skew_flagged = bool(latest_reading.get("clock_skew_flagged"))
        if needs_review or skew_flagged or anomalies:
            if primary_decision == FilterDecisionAction.MONITOR:
                primary_decision = FilterDecisionAction.INSPECT_METER_READING
            flags_label = ", ".join(anomalies) if anomalies else ("CLOCK_SKEW_FLAGGED" if skew_flagged else "NEEDS_REVIEW")
            rationale_parts.append(f"Meter/time anomaly detected on reading {latest_reading['reading_id']}: {flags_label}.")
            candidate_prompts.append(
                _build_candidate_prompt(
                    unit=unit,
                    reason=AdminPromptReason.METER_OR_FLOW_ANOMALY,
                    decision_action=FilterDecisionAction.INSPECT_METER_READING,
                    severity="WARNING",
                    title=f"Meter / Flow Anomaly: {unit_name}",
                    summary=(
                        f"Camera capture {latest_reading['reading_id']} ({latest_reading.get('confirmed_volume_m3')} m³) "
                        f"flagged: {flags_label}."
                    ),
                    recommended_next_step="Inspect captured meter photo, confirm digits/rollover status, and audit device time.",
                    quick_action_type=AdminQuickActionType.INSPECT_METER_READING,
                    quick_action_payload={
                        "action": "INSPECT_METER_READING",
                        "asset_id": asset_id,
                        "filter_unit_id": unit_id,
                        "reading_id": latest_reading["reading_id"],
                        "photo_uri": latest_reading.get("photo_uri"),
                        "anomaly_flags": anomalies,
                    },
                    evidence_snapshot=evidence_snapshot,
                    fingerprint_status=f"ANOMALY:{flags_label}",
                    reading_id=latest_reading["reading_id"],
                )
            )

    # 4. Persist with Deduplication / Throttling & Escalation Detection
    created_prompts: list[dict[str, Any]] = []
    updated_prompts: list[dict[str, Any]] = []
    deduplicated_reasons: list[str] = []
    active_prompts: list[dict[str, Any]] = []

    for candidate in candidate_prompts:
        existing = db.get_active_admin_prompt_by_dedup_key(candidate["dedup_key"])
        if existing is None:
            saved = db.upsert_admin_action_prompt(
                {
                    **candidate,
                    "prompt_id": f"aprm-{uuid.uuid4().hex[:10]}",
                    "status": "OPEN",
                    "occurrence_count": 1,
                    "created_at": now_utc,
                    "updated_at": now_utc,
                    "last_notified_at": now_utc,
                }
            )
            created_prompts.append(saved)
            active_prompts.append(saved)
        else:
            should_escalate_or_refresh = _has_material_change(
                existing=existing,
                candidate=candidate,
                rated_capacity_m3=rated_cap,
            )
            if should_escalate_or_refresh:
                saved = db.upsert_admin_action_prompt(
                    {
                        **candidate,
                        "prompt_id": existing["prompt_id"],
                        "status": "OPEN"
                        if SEVERITY_RANK[candidate["severity"]] > SEVERITY_RANK[existing["severity"]]
                        else existing["status"],
                        "linked_job_card_id": existing.get("linked_job_card_id"),
                        "occurrence_count": int(existing.get("occurrence_count") or 1) + 1,
                        "created_at": existing["created_at"],
                        "updated_at": now_utc,
                        "last_notified_at": now_utc,
                    }
                )
                updated_prompts.append(saved)
                active_prompts.append(saved)
            else:
                deduplicated_reasons.append(candidate["prompt_reason"])
                active_prompts.append(existing)

    return {
        "asset_id": asset_id,
        "filter_unit_id": unit_id,
        "unit_name": unit_name,
        "technology_type": tech,
        "head_type": head_type,
        "decision_action": primary_decision.value,
        "should_replace_filter": primary_decision
        in {FilterDecisionAction.REPLACE_FILTER, FilterDecisionAction.PLAN_FILTER_REPLACEMENT},
        "rationale": " ".join(rationale_parts) if rationale_parts else "Filter operating within normal lifecycle limits.",
        "evidence_snapshot": evidence_snapshot,
        "created_prompts": created_prompts,
        "updated_prompts": updated_prompts,
        "deduplicated_reasons": deduplicated_reasons,
        "active_prompts": active_prompts,
        "evaluated_at": now_utc.isoformat(),
    }


def _build_candidate_prompt(
    unit: dict[str, Any],
    reason: AdminPromptReason,
    decision_action: FilterDecisionAction,
    severity: str,
    title: str,
    summary: str,
    recommended_next_step: str,
    quick_action_type: AdminQuickActionType,
    quick_action_payload: dict[str, Any],
    evidence_snapshot: dict[str, Any],
    fingerprint_status: str,
    reading_id: Optional[str],
) -> dict[str, Any]:
    return {
        "dedup_key": f"{unit['unit_id']}:{reason.value}",
        "asset_id": unit["asset_id"],
        "filter_unit_id": unit["unit_id"],
        "unit_name": unit["unit_name"],
        "technology_type": unit.get("technology_type") or FilterTechnologyType.SAND_MULTIMEDIA.value,
        "head_type": unit.get("head_type") or FilterHeadType.MANUAL.value,
        "prompt_reason": reason.value,
        "decision_action": decision_action.value,
        "severity": severity,
        "title": title,
        "summary": summary,
        "recommended_next_step": recommended_next_step,
        "quick_action_type": quick_action_type.value,
        "quick_action_payload": quick_action_payload,
        "evidence_snapshot": evidence_snapshot,
        "fingerprint_rul_m3": evidence_snapshot.get("estimated_rul_m3"),
        "fingerprint_rul_days": evidence_snapshot.get("estimated_rul_days"),
        "fingerprint_status": fingerprint_status,
        "fingerprint_reading_id": reading_id,
    }


def _has_material_change(
    existing: dict[str, Any],
    candidate: dict[str, Any],
    rated_capacity_m3: float,
) -> bool:
    # 1. Severity escalated (e.g., WARNING -> CRITICAL)
    if SEVERITY_RANK.get(candidate["severity"], 0) > SEVERITY_RANK.get(existing["severity"], 0):
        return True
    # 2. Fingerprint status changed (e.g., recovery degraded or mismatch changed)
    if candidate.get("fingerprint_status") != existing.get("fingerprint_status"):
        return True
    # 3. Material RUL volume change (>= max(10 m³, 5% of rated capacity))
    prev_rul = existing.get("fingerprint_rul_m3")
    new_rul = candidate.get("fingerprint_rul_m3")
    if prev_rul is not None and new_rul is not None:
        rul_delta_threshold = max(10.0, rated_capacity_m3 * 0.05)
        if abs(float(prev_rul) - float(new_rul)) >= rul_delta_threshold:
            return True
    # 4. Material RUL days change (>= 2.0 days drop)
    prev_days = existing.get("fingerprint_rul_days")
    new_days = candidate.get("fingerprint_rul_days")
    if prev_days is not None and new_days is not None:
        if float(prev_days) - float(new_days) >= 2.0:
            return True
    # 5. For meter/flow anomalies, a new reading_id represents a fresh event
    if (
        candidate.get("prompt_reason") == AdminPromptReason.METER_OR_FLOW_ANOMALY.value
        and candidate.get("fingerprint_reading_id")
        and candidate.get("fingerprint_reading_id") != existing.get("fingerprint_reading_id")
    ):
        return True
    return False


class AdminFilterDecisionService:
    """Service coordinating Backwash/PRI logging, fleet/unit lifecycle evaluation, and Admin prompt actions."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        chat_service: Optional[Any] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.chat_service = chat_service

    def evaluate_unit(
        self,
        unit_id: str,
        latest_reading: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        unit = self.db.get_filter_unit(unit_id)
        if not unit:
            raise AuthServiceError(404, "FILTER_UNIT_NOT_FOUND", f"Filter unit {unit_id} not found")
        return evaluate_filter_lifecycle_and_prompt_admin(
            db=self.db,
            unit=unit,
            now=self.auth.now(),
            latest_reading=latest_reading,
        )

    def evaluate_asset_or_fleet(self, asset_id: Optional[str] = None) -> dict[str, Any]:
        units = self.db.list_filter_units(asset_id) if asset_id else self.db.list_all_filter_units()
        now = self.auth.now()
        evaluations = [
            evaluate_filter_lifecycle_and_prompt_admin(db=self.db, unit=u, now=now)
            for u in units
        ]
        if self.chat_service is not None:
            for ev in evaluations:
                self._emit_prompt_chat_cards(ev, now)
        return {
            "evaluated_count": len(evaluations),
            "evaluations": evaluations,
            "open_prompts": self.db.list_admin_action_prompts(asset_id=asset_id, status="OPEN"),
            "server_time_utc": ensure_utc(now).isoformat(),
        }

    def record_maintenance_cycle_and_evaluate(
        self,
        session: dict[str, Any],
        asset_id: str,
        unit_id: str,
        req: MaintenanceCycleRequest,
    ) -> dict[str, Any]:
        self.auth.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR})
        self.auth.enforce_asset_scope(session, asset_id)
        unit = self.db.get_filter_unit(unit_id)
        if not unit or unit["asset_id"] != asset_id:
            raise AuthServiceError(404, "FILTER_UNIT_NOT_FOUND", f"Filter unit {unit_id} not found for {asset_id}")

        now = ensure_utc(self.auth.now())
        is_head_check_only = req.cycle_type == "AUTO_HEAD_CHECK"

        if is_head_check_only:
            updated_unit = self.db.update_filter_unit_pressure_and_head(
                unit_id=unit_id,
                latest_delta_p_bar=req.post_delta_p_bar,
                auto_head_configured_schedule=req.observed_auto_schedule,
                auto_head_last_checked_at=now,
            )
            pri_score = unit.get("latest_pri_score")
            rec_status = unit.get("recovery_status") or RecoveryStatus.HEALTHY.value
        else:
            pri_score, rec_status, consec_low = compute_post_maintenance_recovery_index(
                nominal_flow_m3h=float(unit.get("nominal_flow_rate_m3h") or 2.0),
                pre_flow_m3h=req.pre_flow_m3h,
                post_flow_m3h=req.post_flow_m3h,
                pre_delta_p_bar=req.pre_delta_p_bar,
                post_delta_p_bar=req.post_delta_p_bar,
                max_delta_p_bar=float(unit.get("max_delta_p_bar") or 1.5),
                pre_turbidity_ntu=req.pre_turbidity_ntu,
                post_turbidity_ntu=req.post_turbidity_ntu,
                max_turbidity_ntu=float(unit.get("max_turbidity_ntu") or 1.0),
                prior_consecutive_low_recovery=int(unit.get("consecutive_low_recovery_cycles") or 0),
            )
            updated_unit = self.db.record_filter_backwash(
                unit_id=unit_id,
                performed_at=now,
                pri_score=pri_score,
                recovery_status=rec_status,
                consecutive_low_recovery_cycles=consec_low,
                post_flow_m3h=req.post_flow_m3h,
                post_delta_p_bar=req.post_delta_p_bar,
                post_turbidity_ntu=req.post_turbidity_ntu,
                observed_auto_schedule=req.observed_auto_schedule,
                increment_cycle_count=True,
            )

        assert updated_unit is not None
        cycle = self.db.save_filter_maintenance_cycle(
            {
                "cycle_id": f"cyc-{uuid.uuid4().hex[:10]}",
                "unit_id": unit_id,
                "asset_id": asset_id,
                "cycle_type": req.cycle_type,
                "head_type": updated_unit.get("head_type") or FilterHeadType.MANUAL.value,
                "pre_flow_m3h": req.pre_flow_m3h,
                "post_flow_m3h": req.post_flow_m3h,
                "pre_delta_p_bar": req.pre_delta_p_bar,
                "post_delta_p_bar": req.post_delta_p_bar,
                "pre_turbidity_ntu": req.pre_turbidity_ntu,
                "post_turbidity_ntu": req.post_turbidity_ntu,
                "pri_score": pri_score,
                "recovery_status": rec_status,
                "observed_auto_schedule": req.observed_auto_schedule,
                "notes": req.notes,
                "performed_by": session["subject_id"],
                "performed_at": now,
            }
        )
        decision = evaluate_filter_lifecycle_and_prompt_admin(
            db=self.db,
            unit=updated_unit,
            now=now,
        )
        if self.chat_service is not None:
            from .chat_service import ChatMessageKind

            pri_txt = f" • PRI: {pri_score:.2f} ({rec_status})" if pri_score is not None else ""
            sched_txt = f" • Schedule: {req.observed_auto_schedule}" if req.observed_auto_schedule else ""
            self.chat_service.emit_engine_chat_card(
                asset_id=asset_id,
                message_kind=ChatMessageKind.BACKWASH_OR_HEAD_CARD,
                body_text=(
                    f"{req.cycle_type} logged on {updated_unit['unit_name']} "
                    f"({updated_unit.get('head_type', 'MANUAL')} head){pri_txt}{sched_txt}"
                ),
                occurred_at=now,
                idempotency_key=f"eng-cyc-{cycle['cycle_id']}",
                structured_payload={
                    "card_title": f"{req.cycle_type} — {updated_unit['unit_name']}",
                    "cycle_id": cycle["cycle_id"],
                    "unit_id": unit_id,
                    "unit_name": updated_unit["unit_name"],
                    "head_type": updated_unit.get("head_type", "MANUAL"),
                    "cycle_type": req.cycle_type,
                    "backwash_cycle_count": updated_unit.get("backwash_cycle_count", 0),
                    "pri_score": pri_score,
                    "recovery_status": rec_status,
                    "observed_auto_schedule": req.observed_auto_schedule,
                    "quick_action": "OPEN_CALENDAR",
                    "quick_action_label": "View in Calendar",
                },
            )
            self._emit_prompt_chat_cards(decision, now)

        return {
            "filter_unit": updated_unit,
            "maintenance_cycle": cycle,
            "decision": decision,
            "server_time_utc": now.isoformat(),
        }

    def _emit_prompt_chat_cards(self, decision: dict[str, Any], now: datetime) -> None:
        if self.chat_service is None:
            return
        from .chat_service import ChatMessageKind

        for prm in [*decision.get("created_prompts", []), *decision.get("updated_prompts", [])]:
            kind = (
                ChatMessageKind.ANOMALY_ALERT
                if prm.get("prompt_reason") == "METER_OR_FLOW_ANOMALY"
                else ChatMessageKind.FILTER_CHANGE_ALERT
            )
            self.chat_service.emit_engine_chat_card(
                asset_id=prm["asset_id"],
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

    def create_replacement_job_card_from_prompt(
        self,
        prompt_id: str,
        req: CreateReplacementJobCardRequest,
    ) -> dict[str, Any]:
        prompt = self.db.get_admin_action_prompt(prompt_id)
        if not prompt:
            raise AuthServiceError(404, "ADMIN_PROMPT_NOT_FOUND", f"Admin prompt {prompt_id} not found")
        if prompt.get("linked_job_card_id"):
            existing_jc = self.db.get_job_card_by_id(prompt["linked_job_card_id"])
            if existing_jc:
                return {
                    "prompt": prompt,
                    "job_card": existing_jc,
                    "erpnext_stock_check": {
                        "item_code": prompt["quick_action_payload"].get("erpnext_item_code", "PART-FILTER-MEDIA"),
                        "warehouse": req.source_warehouse,
                        "status": "READY_FOR_DISPATCH",
                    },
                    "already_created": True,
                }

        now = ensure_utc(self.auth.now())
        jc_id = f"jc-repl-{uuid.uuid4().hex[:8]}"
        jc_no = f"PJC-REPL-{uuid.uuid4().hex[:6].upper()}"
        unit_id = prompt["filter_unit_id"]
        template = build_billable_work_done_template_for_prompt(prompt)
        part_code = template.get("replacement_part_item_code") or prompt["quick_action_payload"].get("erpnext_item_code", "PART-FILTER-MEDIA")
        ev = prompt.get("evidence_snapshot", {})
        channel_id = f"asset-{prompt['asset_id']}" if prompt.get("asset_id") else f"job-{jc_no}"
        work_item_id = f"wdi-prm-{uuid.uuid4().hex[:8]}"
        unit_rate = float(template.get("suggested_rate_kes") or 0.0)

        parts_payload: list[dict[str, Any]] = []
        if template.get("requires_replacement_part"):
            parts_payload.append(
                {
                    "erpnext_item_code": part_code,
                    "item_name": f"Replacement Media/Cartridge ({prompt['unit_name']})",
                    "qty": 1.0,
                    "uom": "Nos",
                    "unit_rate": 0.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                    "resets_filter_unit_id": unit_id,
                }
            )

        job_card = self.db.save_job_card(
            {
                "id": jc_id,
                "job_card_no": jc_no,
                "asset_id": prompt["asset_id"],
                "channel_id": channel_id,
                "channel_scope": "ASSET" if prompt.get("asset_id") else "JOB_CARD",
                "client_name": req.client_name,
                "erpnext_customer_id": req.erpnext_customer_id,
                "site_name": req.site_name or prompt["asset_id"],
                "site_location": req.site_location,
                "system_type": prompt["technology_type"],
                "job_type": template["job_type"],
                "urgency": req.urgency if prompt["severity"] != "CRITICAL" else "Critical",
                "status": "Assigned",
                "assigned_technician": req.assigned_technician,
                "work_done_items": [
                    {
                        "id": work_item_id,
                        "description": template["title"],
                        "category": template["category"],
                        "service_item_code": template["service_item_code"],
                        "qty": 1.0,
                        "unit_rate": unit_rate,
                        "is_billable": True,
                        "coverage_reason": "Billable",
                        "line_total": unit_rate,
                        "linked_filter_unit_id": unit_id,
                        "linked_prompt_id": prompt_id,
                    }
                ],
                "parts_used": parts_payload,
                "before_telemetry": {
                    "flow_lph": round(float(ev["derived_flow_rate_m3h"]) * 1000.0, 1)
                    if ev.get("derived_flow_rate_m3h") is not None
                    else None,
                    "turbidity_ntu": ev.get("latest_turbidity_ntu"),
                    "pressure_bar": ev.get("latest_delta_p_bar"),
                    "extra_params": {
                        "admin_prompt_id": prompt_id,
                        "prompt_reason": prompt["prompt_reason"],
                        "estimated_rul_m3": ev.get("estimated_rul_m3"),
                        "estimated_rul_days": ev.get("estimated_rul_days"),
                        "latest_pri_score": ev.get("latest_pri_score"),
                    },
                },
                "idempotency_key": f"admin-prompt-jc:{prompt_id}",
                "server_received_at": now,
                "updated_at": now,
            }
        )
        self.db.create_work_done_item(
            {
                "work_item_id": work_item_id,
                "idempotency_key": f"prompt-wd:{prompt_id}:{jc_id}",
                "job_card_id": jc_id,
                "asset_id": prompt.get("asset_id"),
                "channel_id": channel_id,
                "origin_type": "PRE_DEPARTURE_BASELINE",
                "lock_state": "DRAFT",
                "approval_status": "NOT_REQUIRED",
                "title": template["title"],
                "description": template["description"],
                "category": template["category"],
                "service_item_code": template["service_item_code"],
                "qty": 1.0,
                "unit_rate": unit_rate,
                "is_billable": True,
                "coverage_type": "Billable",
                "line_total": unit_rate,
                "completion_status": "PENDING",
                "linked_prompt_id": prompt_id,
                "linked_filter_unit_id": unit_id,
                "created_at": now,
                "updated_at": now,
            }
        )
        updated_prompt = self.db.update_admin_prompt_status(
            prompt_id=prompt_id,
            status="JOB_CARD_CREATED",
            updated_at=now,
            linked_job_card_id=jc_id,
            follow_up_outcome=FollowUpOutcome.SERVICE_APPROVED.value,
            clear_next_reminder=True,
        )
        return {
            "prompt": updated_prompt,
            "job_card": job_card,
            "billable_work_template": template,
            "erpnext_stock_check": {
                "item_code": part_code,
                "warehouse": req.source_warehouse,
                "requested_qty": 1.0 if template.get("requires_replacement_part") else 0.0,
                "status": "READY_FOR_DISPATCH",
            },
            "already_created": False,
        }

    def update_prompt_with_follow_up(
        self,
        prompt_id: str,
        req: UpdatePromptStatusRequest,
    ) -> dict[str, Any]:
        existing = self.db.get_admin_action_prompt(prompt_id)
        if not existing:
            raise AuthServiceError(404, "ADMIN_PROMPT_NOT_FOUND", f"Admin prompt {prompt_id} not found")

        now = ensure_utc(self.auth.now())
        feedback_text = req.client_feedback.strip() if req.client_feedback is not None else None
        next_rem = ensure_utc(req.next_reminder_at) if req.next_reminder_at is not None else None
        contact_name = req.contact_name.strip() if req.contact_name is not None else None
        contact_phone = req.contact_phone.strip() if req.contact_phone is not None else None

        has_follow_up_details = bool(
            req.follow_up_outcome
            or feedback_text
            or next_rem is not None
            or contact_name
            or contact_phone
        )

        feedback_entry: Optional[dict[str, Any]] = None
        if has_follow_up_details:
            feedback_entry = {
                "recorded_at": now.isoformat(),
                "status": req.status,
                "outcome": req.follow_up_outcome or existing.get("follow_up_outcome", "PENDING_CALL"),
                "client_feedback": feedback_text if feedback_text is not None else existing.get("client_feedback", ""),
                "next_reminder_at": next_rem.isoformat() if next_rem is not None else None,
                "contact_name": contact_name if contact_name is not None else existing.get("contact_name", ""),
                "contact_phone": contact_phone if contact_phone is not None else existing.get("contact_phone", ""),
                "assigned_to": req.assigned_to,
            }

        updated = self.db.update_admin_prompt_status(
            prompt_id=prompt_id,
            status=req.status,
            updated_at=now,
            follow_up_outcome=req.follow_up_outcome,
            client_feedback=feedback_text,
            next_reminder_at=next_rem,
            clear_next_reminder=req.clear_next_reminder,
            contact_name=contact_name,
            contact_phone=contact_phone,
            feedback_entry=feedback_entry,
        )
        assert updated is not None

        chat_message: Optional[dict[str, Any]] = None
        if self.chat_service is not None and req.post_follow_up_card and has_follow_up_details:
            from .chat_service import ChatMessageKind

            outcome_label = (updated.get("follow_up_outcome") or "FOLLOW_UP").replace("_", " ")
            contact_label = updated.get("contact_name") or "Client Contact"
            phone_suffix = f" ({updated['contact_phone']})" if updated.get("contact_phone") else ""
            feedback_suffix = f" — Client feedback: {updated['client_feedback']}" if updated.get("client_feedback") else ""
            reminder_suffix = (
                f" • Next reminder: {updated['next_reminder_at'][:10]}"
                if updated.get("next_reminder_at")
                else ""
            )
            body = (
                f"Client Follow-Up [{outcome_label}] for {updated['unit_name']}: "
                f"{contact_label}{phone_suffix}{feedback_suffix}{reminder_suffix}"
            )
            chat_message = self.chat_service.emit_engine_chat_card(
                asset_id=updated["asset_id"],
                message_kind=ChatMessageKind.FOLLOW_UP_CALL_CARD,
                body_text=body,
                occurred_at=now,
                idempotency_key=f"prompt-followup-{prompt_id}-{uuid.uuid4().hex[:8]}",
                structured_payload={
                    "card_title": f"Client Follow-Up ({outcome_label}): {updated['unit_name']}",
                    "prompt_id": prompt_id,
                    "follow_up_outcome": updated.get("follow_up_outcome"),
                    "client_feedback": updated.get("client_feedback", ""),
                    "contact_name": contact_label,
                    "contact_phone": updated.get("contact_phone") or None,
                    "due_at_utc": updated.get("next_reminder_at") or now.isoformat(),
                    "assigned_to": req.assigned_to,
                    "quick_action": "LOG_FOLLOW_UP_CALL",
                    "quick_action_label": "Open Follow-Up Center",
                },
            )

        return {
            "prompt": updated,
            "chat_message": chat_message,
            "server_time_utc": now.isoformat(),
        }


def build_billable_work_done_template_for_prompt(prompt: dict[str, Any]) -> dict[str, Any]:
    """Maps an AdminActionPrompt into an authoritative, KES-priced billable Work Done service template
    for Dashboard Job Card creation and auto-remediation on technician photo completion."""
    reason = str(prompt.get("prompt_reason") or "").strip().upper()
    unit_name = str(prompt.get("unit_name") or prompt.get("filter_unit_id") or "Filter Unit").strip()
    unit_id = str(prompt.get("filter_unit_id") or "").strip() or None
    prompt_id = str(prompt.get("prompt_id") or "").strip() or None
    ev = prompt.get("evidence_snapshot") or {}
    payload = prompt.get("quick_action_payload") or {}
    part_code = (
        payload.get("erpnext_item_code")
        or ev.get("replacement_part_item_code")
        or None
    )

    if reason == AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE.value:
        return {
            "prompt_id": prompt_id,
            "prompt_reason": reason,
            "linked_filter_unit_id": unit_id,
            "job_type": "Auto-Head Inspection & Calibration",
            "title": f"Auto-Head Clock, Valve & Backwash Verification — {unit_name}",
            "description": str(prompt.get("summary") or f"Inspect auto-head clock, brine/backwash schedule, and valve cycle for {unit_name}."),
            "category": "Auto-Head Verification",
            "service_item_code": "SVC-AUTOHEAD-CHECK",
            "qty": 1.0,
            "suggested_rate_kes": 3500.0,
            "coverage_reason": "Billable",
            "is_billable": True,
            "requires_replacement_part": False,
            "replacement_part_item_code": None,
            "remediation_action": "STAMP_AUTO_HEAD_CHECKED",
        }

    if reason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH.value:
        cfg = ev.get("auto_head_configured_schedule") or "current"
        rec = ev.get("auto_head_recommended_schedule") or "recommended"
        return {
            "prompt_id": prompt_id,
            "prompt_reason": reason,
            "linked_filter_unit_id": unit_id,
            "job_type": "Auto-Head Inspection & Calibration",
            "title": f"Reprogram Auto-Head Schedule ({cfg} → {rec}) — {unit_name}",
            "description": str(prompt.get("summary") or f"Reprogram automatic head valve schedule from {cfg} to {rec} on {unit_name}."),
            "category": "Auto-Head Calibration",
            "service_item_code": "SVC-AUTOHEAD-REPROG",
            "qty": 1.0,
            "suggested_rate_kes": 4000.0,
            "coverage_reason": "Billable",
            "is_billable": True,
            "requires_replacement_part": False,
            "replacement_part_item_code": None,
            "remediation_action": "UPDATE_AUTO_HEAD_SCHEDULE",
        }

    if reason == AdminPromptReason.METER_OR_FLOW_ANOMALY.value:
        return {
            "prompt_id": prompt_id,
            "prompt_reason": reason,
            "linked_filter_unit_id": unit_id,
            "job_type": "Meter & Flow Calibration Audit",
            "title": f"Flow Meter Inspection & Calibration Audit — {unit_name}",
            "description": str(prompt.get("summary") or f"Verify flow meter digits, rollover flag, and sensor calibration on {unit_name}."),
            "category": "Meter Inspection",
            "service_item_code": "SVC-METER-AUDIT",
            "qty": 1.0,
            "suggested_rate_kes": 3000.0,
            "coverage_reason": "Billable",
            "is_billable": True,
            "requires_replacement_part": False,
            "replacement_part_item_code": None,
            "remediation_action": "VERIFY_METER_ANOMALY",
        }

    # FILTER_CHANGE_DUE / FILTER_CHANGE_WARNING / fallback
    return {
        "prompt_id": prompt_id,
        "prompt_reason": reason or AdminPromptReason.FILTER_CHANGE_DUE.value,
        "linked_filter_unit_id": unit_id,
        "job_type": "Filter Replacement",
        "title": f"Replace Filter Media / Cartridge — {unit_name}",
        "description": str(prompt.get("summary") or f"Replace filter media/cartridge for {unit_name} and reset lifecycle counter."),
        "category": "Filter Replacement",
        "service_item_code": "SVC-FILTER-REPLACE",
        "qty": 1.0,
        "suggested_rate_kes": 6500.0,
        "coverage_reason": "Billable",
        "is_billable": True,
        "requires_replacement_part": True,
        "replacement_part_item_code": part_code or "PART-FILTER-MEDIA",
        "remediation_action": "RESET_FILTER_UNIT",
    }


def remediate_prompt_from_completed_work_done(
    db: PurveyorDatabase,
    *,
    prompt_id: str,
    job_card_id: str,
    job_card_no: str,
    work_item_id: str,
    completion_photo_id: str,
    completed_by_tech_id: str,
    completed_by_tech_name: str,
    completed_at: datetime,
    observed_auto_head_schedule: Optional[str] = None,
) -> Optional[dict[str, Any]]:
    """Closes the loop when a Technician completes a prompt-linked Work Done item with photo proof:
    1. Updates the underlying filter unit state (stamps auto_head_last_checked_at, aligns schedule,
       or resets filter media volume/RUL counter) so the decision engine will not re-raise the error.
    2. Marks the linked AdminActionPrompt as RESOLVED with full audit metadata."""
    clean_prompt_id = str(prompt_id or "").strip()
    if not clean_prompt_id:
        return None
    prompt = db.get_admin_action_prompt(clean_prompt_id)
    if not prompt:
        return None

    now_utc = ensure_utc(completed_at)
    reason = str(prompt.get("prompt_reason") or "").strip().upper()
    unit_id = str(prompt.get("filter_unit_id") or "").strip()
    ev = prompt.get("evidence_snapshot") or {}
    remediation_applied = "RESOLVED"

    if unit_id:
        if reason == AdminPromptReason.AUTO_HEAD_CHECK_OVERDUE.value:
            schedule_val = (observed_auto_head_schedule or "").strip().upper() or None
            db.update_filter_unit_pressure_and_head(
                unit_id=unit_id,
                auto_head_configured_schedule=schedule_val,
                auto_head_last_checked_at=now_utc,
            )
            remediation_applied = "STAMPED_AUTO_HEAD_LAST_CHECKED"
        elif reason == AdminPromptReason.AUTO_HEAD_SETTING_MISMATCH.value:
            rec_schedule = (
                (observed_auto_head_schedule or "").strip().upper()
                or str(ev.get("auto_head_recommended_schedule") or "").strip().upper()
                or None
            )
            db.update_filter_unit_pressure_and_head(
                unit_id=unit_id,
                auto_head_configured_schedule=rec_schedule,
                auto_head_last_checked_at=now_utc,
            )
            remediation_applied = "ALIGNED_AUTO_HEAD_SCHEDULE"
        elif reason in {
            AdminPromptReason.FILTER_CHANGE_DUE.value,
            AdminPromptReason.FILTER_CHANGE_WARNING.value,
        }:
            db.reset_filter_unit(
                unit_id=unit_id,
                reset_at=now_utc,
                job_card_id=job_card_id,
            )
            remediation_applied = "RESET_FILTER_UNIT_LIFECYCLE"
        elif reason == AdminPromptReason.METER_OR_FLOW_ANOMALY.value:
            remediation_applied = "METER_ANOMALY_VERIFIED"

    audit_note = (
        f"Auto-resolved via completed Work Done item {work_item_id} on Job Card {job_card_no} "
        f"by {completed_by_tech_name} (photo: {completion_photo_id}; action: {remediation_applied})."
    )
    resolved = db.update_admin_prompt_status(
        prompt_id=clean_prompt_id,
        status="RESOLVED",
        updated_at=now_utc,
        linked_job_card_id=job_card_id,
        follow_up_outcome=FollowUpOutcome.SERVICE_APPROVED.value,
        client_feedback=audit_note,
        clear_next_reminder=True,
        feedback_entry={
            "timestamp": now_utc.isoformat(),
            "outcome": "RESOLVED_BY_WORK_DONE_PHOTO",
            "remediation_action": remediation_applied,
            "job_card_id": job_card_id,
            "job_card_no": job_card_no,
            "work_item_id": work_item_id,
            "completion_photo_id": completion_photo_id,
            "completed_by_tech_id": completed_by_tech_id,
            "completed_by_tech_name": completed_by_tech_name,
            "feedback": audit_note,
        },
    )
    return {
        "prompt": resolved,
        "remediation_action": remediation_applied,
        "filter_unit_id": unit_id or None,
    }

