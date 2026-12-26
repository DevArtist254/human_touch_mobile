"""Operations Calendar Overview — Technician & Operator Activity Summary Service.

Aggregates Technician Job Cards, Camera Volume (m³) Captures, Backwash/Regeneration/CIP
Cycles, Auto-Head Checks, and Admin Prompts/Follow-Up Calls into daily rollups
(`CalendarDaySummary`) and chronological `CalendarEventItem` entries while enforcing:
- Strict `scoped_asset_id` isolation for QR-authenticated Operators & Client Signers
- Role-based billing/cost redaction (`billable_total` omitted/null for Operators & Clients)
- Canonical work/capture date plotting (offline events plot on capture/work date, not sync date)
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from enum import Enum
from typing import Any, Optional

from .database import PurveyorDatabase, from_iso
from .models import SubjectType
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class CalendarFilterCategory(str, Enum):
    ALL = "ALL"
    TECH_WORK = "TECH_WORK"
    OPERATOR_LOGS = "OPERATOR_LOGS"
    ALERTS_FOLLOWUPS = "ALERTS_FOLLOWUPS"


class CalendarEventCategory(str, Enum):
    TECH_JOB_CARD = "TECH_JOB_CARD"
    OPERATOR_VOLUME_CAPTURE = "OPERATOR_VOLUME_CAPTURE"
    BACKWASH_RECORD = "BACKWASH_RECORD"
    AUTO_HEAD_CHECK = "AUTO_HEAD_CHECK"
    ADMIN_PROMPT_OR_CALL = "ADMIN_PROMPT_OR_CALL"


class CalendarSyncFlag(str, Enum):
    VERIFIED = "Verified"
    OFFLINE_SYNCED = "Offline_Synced"
    CLOCK_SKEW_FLAGGED = "Clock_Skew_Flagged"
    GEO_MISMATCH_FLAGGED = "Geo_Mismatch_Flagged"


OFFLINE_SYNC_LAG_SECONDS = 300.0  # > 5 minutes between capture/work and server receipt => Offline_Synced


def _parse_iso_date(value: str, field_name: str) -> date:
    try:
        return date.fromisoformat(value[:10])
    except ValueError as exc:
        raise AuthServiceError(422, "INVALID_DATE", f"{field_name} must be YYYY-MM-DD (got {value})") from exc


def _resolve_sync_flag(
    occurred_at: datetime,
    server_received_at: Optional[datetime],
    clock_skew_flagged: bool = False,
    verification_status: Optional[str] = None,
) -> str:
    if clock_skew_flagged:
        return CalendarSyncFlag.CLOCK_SKEW_FLAGGED.value
    if verification_status == "Flagged_Review":
        return CalendarSyncFlag.GEO_MISMATCH_FLAGGED.value
    if server_received_at is not None:
        lag_sec = (ensure_utc(server_received_at) - ensure_utc(occurred_at)).total_seconds()
        if lag_sec > OFFLINE_SYNC_LAG_SECONDS:
            return CalendarSyncFlag.OFFLINE_SYNCED.value
    return CalendarSyncFlag.VERIFIED.value


def _job_card_canonical_occurred_at(jc: dict[str, Any]) -> datetime:
    """Determines the canonical work date/time so scheduled Job Cards plot on their
    scheduled date and offline-synced field Job Cards plot on their work date."""
    if jc.get("scheduled_at") and jc.get("status") in {"Assigned", "Scheduled", "Draft"}:
        dt = from_iso(jc["scheduled_at"])
        if dt is not None:
            return ensure_utc(dt)
    if jc.get("device_timestamp"):
        dt = from_iso(jc["device_timestamp"])
        if dt is not None:
            return ensure_utc(dt)
    sessions = jc.get("timer_sessions") or []
    for s in sessions:
        for key in ("started_at", "submitted_at"):
            if s.get(key):
                dt = from_iso(s[key])
                if dt is not None:
                    return ensure_utc(dt)
    tech_sig = jc.get("technician_signoff") or {}
    if tech_sig.get("signed_at"):
        dt = from_iso(tech_sig["signed_at"])
        if dt is not None:
            return ensure_utc(dt)
    srv = from_iso(jc["server_received_at"])
    assert srv is not None
    return ensure_utc(srv)


def _job_card_active_hours(jc: dict[str, Any]) -> float:
    breakdown = jc.get("cost_breakdown") or {}
    if breakdown.get("active_hours") is not None:
        return round(float(breakdown["active_hours"]), 2)
    sessions = jc.get("timer_sessions") or []
    total_ms = sum(int(s.get("active_ms") or 0) for s in sessions)
    return round(total_ms / 3_600_000.0, 2)


class OperationsCalendarService:
    """Aggregates Technician & Operator activities into a role- and asset-scoped Operations Calendar."""

    def __init__(self, auth_service: PurveyorAuthService, db: PurveyorDatabase) -> None:
        self.auth = auth_service
        self.db = db

    def get_calendar_summary(
        self,
        start_date: str,
        end_date: str,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
        asset_id: Optional[str] = None,
        site_id: Optional[str] = None,
        technician_id: Optional[str] = None,
        system_type: Optional[str] = None,
        event_category: str = CalendarFilterCategory.ALL.value,
    ) -> dict[str, Any]:
        start_d = _parse_iso_date(start_date, "start_date")
        end_d = _parse_iso_date(end_date, "end_date")
        if end_d < start_d:
            raise AuthServiceError(422, "INVALID_DATE_RANGE", "end_date must be >= start_date")
        if (end_d - start_d).days > 93:
            raise AuthServiceError(422, "DATE_RANGE_TOO_LARGE", "Calendar range cannot exceed 93 days")

        try:
            filter_cat = CalendarFilterCategory(event_category)
        except ValueError as exc:
            raise AuthServiceError(422, "INVALID_EVENT_CATEGORY", f"Unsupported event_category: {event_category}") from exc

        # 1. Determine viewer scope & billing visibility
        viewer_role: str
        scoped_asset_id: Optional[str] = None
        can_view_billing = False
        effective_asset_id = asset_id
        effective_tech_filter = technician_id
        allowed_tech_assets: Optional[set[str]] = None
        allowed_tech_alert_assets: Optional[set[str]] = None

        if is_admin:
            viewer_role = "Admin"
            can_view_billing = True
        elif session is not None:
            viewer_role = session["role"]
            if viewer_role in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}:
                scoped_asset_id = session.get("scoped_asset_id")
                if not scoped_asset_id:
                    raise AuthServiceError(403, "MISSING_ASSET_SCOPE", "Scoped session is missing asset binding")
                if asset_id and asset_id != scoped_asset_id:
                    raise AuthServiceError(
                        403,
                        "ASSET_SCOPE_VIOLATION",
                        f"QR-scoped {viewer_role} token cannot access calendar for asset {asset_id}",
                    )
                effective_asset_id = scoped_asset_id
                can_view_billing = False  # Strict rate/cost redaction for Operator & Client_Signer
            elif viewer_role == SubjectType.TECHNICIAN.value:
                # Purveyor company policy: internal non-transport pricing is hidden from Technicians
                can_view_billing = False
                # Technicians see their own job cards + operator logs on assets they service;
                # Alerts/prompts are strictly limited to assets with an active (non-completed) assigned Job Card.
                tech_subject = str(session["subject_id"])
                effective_tech_filter = technician_id or tech_subject
                tech_record = (
                    self.db.get_technician_by_id(tech_subject)
                    or self.db.get_technician_by_username(tech_subject)
                )
                tech_aliases = [tech_subject]
                if tech_record:
                    if tech_record.get("technician_id") and tech_record["technician_id"] not in tech_aliases:
                        tech_aliases.append(str(tech_record["technician_id"]))
                    if tech_record.get("username") and tech_record["username"] not in tech_aliases:
                        tech_aliases.append(str(tech_record["username"]))
                tech_jobs = self.db.list_job_cards(assigned_technician_aliases=tech_aliases)
                allowed_tech_assets = {jc["asset_id"] for jc in tech_jobs if jc.get("asset_id")}
                allowed_tech_alert_assets = {
                    jc["asset_id"]
                    for jc in tech_jobs
                    if jc.get("asset_id") and str(jc.get("status") or "").strip() != "Completed"
                }
                if effective_asset_id:
                    allowed_tech_assets.add(effective_asset_id)
            else:
                raise AuthServiceError(403, "ROLE_NOT_PERMITTED", f"Role {viewer_role} not permitted")
        else:
            raise AuthServiceError(401, "AUTHENTICATION_REQUIRED", "Admin key or Bearer token is required")

        # Lookup map for asset metadata (filter units -> asset name/tech)
        all_units = (
            self.db.list_filter_units(effective_asset_id)
            if effective_asset_id
            else self.db.list_all_filter_units()
        )
        unit_by_id = {u["unit_id"]: u for u in all_units}
        asset_meta: dict[str, dict[str, str]] = {}
        for u in all_units:
            asset_meta.setdefault(
                u["asset_id"],
                {
                    "asset_name": f"{u['asset_id']} — {u['unit_name']}",
                    "site_name": u["asset_id"],
                    "system_type": u.get("technology_type") or "RO Plant",
                },
            )

        # Initialize daily rollup buckets across [start_d, end_d]
        day_buckets: dict[str, dict[str, Any]] = {}
        events_by_date: dict[str, list[dict[str, Any]]] = {}
        cursor = start_d
        while cursor <= end_d:
            d_str = cursor.isoformat()
            day_buckets[d_str] = {
                "date": d_str,
                "tech_jobs_completed_count": 0,
                "tech_jobs_scheduled_count": 0,
                "total_tech_active_hours": 0.0,
                "operator_volume_logs_count": 0,
                "total_delta_volume_m3": 0.0,
                "backwash_events_count": 0,
                "auto_head_checks_completed": 0,
                "alerts_and_calls_due_count": 0,
                "compliance_gap_flag": False,
            }
            events_by_date[d_str] = []
            cursor += timedelta(days=1)

        all_events: list[dict[str, Any]] = []

        def matches_common_filters(ev_asset_id: str, ev_site: str, ev_sys: str) -> bool:
            if effective_asset_id and ev_asset_id != effective_asset_id:
                return False
            if site_id and site_id.lower() not in ev_site.lower():
                return False
            if system_type and system_type.lower() not in ev_sys.lower():
                return False
            return True

        # 2. Aggregate Technician Job Cards
        job_cards = self.db.list_job_cards(
            assigned_technician=effective_tech_filter if (viewer_role == SubjectType.TECHNICIAN.value or technician_id) else None,
            asset_id=effective_asset_id,
        )
        for jc in job_cards:
            meta_site = jc.get("site_name") or jc.get("site_location") or jc["asset_id"]
            meta_sys = jc.get("system_type") or "RO Plant"
            asset_meta[jc["asset_id"]] = {
                "asset_name": f"{jc['asset_id']} ({jc.get('client_name', '')})".strip(),
                "site_name": meta_site,
                "system_type": meta_sys,
            }
            if not matches_common_filters(jc["asset_id"], meta_site, meta_sys):
                continue

            occurred = _job_card_canonical_occurred_at(jc)
            d_str = occurred.date().isoformat()
            if d_str not in day_buckets:
                continue

            active_hrs = _job_card_active_hours(jc)
            is_completed = jc["status"] in {"Completed", "Pending_Client_Sign_Off"}
            tasks_count = len(jc.get("work_done_items") or [])
            parts_count = len(jc.get("parts_used") or [])
            srv_dt = from_iso(jc.get("server_received_at"))
            sync_flag = _resolve_sync_flag(
                occurred_at=occurred,
                server_received_at=srv_dt,
                clock_skew_flagged=bool(jc.get("clock_skew_flagged")),
                verification_status=jc.get("verification_status"),
            )

            # Update daily rollup regardless of category filter so header metrics stay accurate,
            # or keep them synced with included events when filtered
            if filter_cat in {CalendarFilterCategory.ALL, CalendarFilterCategory.TECH_WORK}:
                if is_completed:
                    day_buckets[d_str]["tech_jobs_completed_count"] += 1
                else:
                    day_buckets[d_str]["tech_jobs_scheduled_count"] += 1
                day_buckets[d_str]["total_tech_active_hours"] = round(
                    day_buckets[d_str]["total_tech_active_hours"] + active_hrs, 2
                )

                raw_total = (jc.get("cost_breakdown") or {}).get("grand_total")
                billable_total = round(float(raw_total), 2) if (can_view_billing and raw_total is not None) else None
                after_photo = (jc.get("after_telemetry") or {}).get("photo_uri") or (jc.get("before_telemetry") or {}).get("photo_uri")

                ev = {
                    "event_id": f"cal-jc-{jc['id']}",
                    "event_category": CalendarEventCategory.TECH_JOB_CARD.value,
                    "asset_id": jc["asset_id"],
                    "asset_name": asset_meta[jc["asset_id"]]["asset_name"],
                    "site_name": meta_site,
                    "system_type": meta_sys,
                    "actor_name": jc.get("assigned_technician") or "Technician",
                    "actor_role": "Technician",
                    "occurred_at": occurred.isoformat(),
                    "server_received_at": jc.get("server_received_at"),
                    "sync_flag": sync_flag,
                    "title": f"{jc['job_type']} ({jc['status'].replace('_', ' ')})",
                    "summary_metrics": (
                        f"{jc['job_card_no']} • {active_hrs:.2f} hrs active • "
                        f"{tasks_count} task(s) • {parts_count} part(s)"
                    ),
                    "thumbnail_url": after_photo,
                    "linked_record_id": jc["id"],
                    "billable_total": billable_total,
                }
                events_by_date[d_str].append(ev)
                all_events.append(ev)

        # 3. Aggregate Camera-Captured Volume Readings (Operator / Tech Meter Logs)
        if filter_cat in {CalendarFilterCategory.ALL, CalendarFilterCategory.OPERATOR_LOGS}:
            readings = self.db.list_volume_capture_readings(asset_id=effective_asset_id, limit=500)
            for r in readings:
                ev_asset = r["asset_id"]
                if allowed_tech_assets is not None and not effective_asset_id and ev_asset not in allowed_tech_assets:
                    continue
                meta = asset_meta.get(ev_asset, {"asset_name": ev_asset, "site_name": ev_asset, "system_type": "RO Plant"})
                if not matches_common_filters(ev_asset, meta["site_name"], meta["system_type"]):
                    continue
                if technician_id and r.get("recorded_by_subject_id") != technician_id:
                    continue

                occurred = from_iso(r["captured_at_device"])
                if occurred is None:
                    continue
                occurred = ensure_utc(occurred)
                d_str = occurred.date().isoformat()
                if d_str not in day_buckets:
                    continue

                srv_dt = from_iso(r.get("server_received_at"))
                sync_flag = _resolve_sync_flag(
                    occurred_at=occurred,
                    server_received_at=srv_dt,
                    clock_skew_flagged=bool(r.get("clock_skew_flagged")),
                    verification_status="Flagged_Review" if r.get("verification_flag") == "Needs_Review" else "Verified",
                )

                delta_v = float(r["delta_volume_m3"]) if r.get("delta_volume_m3") is not None else 0.0
                if r.get("verification_flag") == "Verified":
                    day_buckets[d_str]["operator_volume_logs_count"] += 1
                    if delta_v > 0:
                        day_buckets[d_str]["total_delta_volume_m3"] = round(
                            day_buckets[d_str]["total_delta_volume_m3"] + delta_v, 4
                        )
                else:
                    day_buckets[d_str]["operator_volume_logs_count"] += 1
                    day_buckets[d_str]["compliance_gap_flag"] = True

                q_str = (
                    f" • Q: {float(r['derived_flow_rate_m3h']):.2f} m³/h"
                    if r.get("derived_flow_rate_m3h") is not None
                    else ""
                )
                dv_str = f" (+{delta_v:.2f} m³)" if r.get("delta_volume_m3") is not None else " (baseline)"
                actor_role = "Operator" if r.get("recorded_by_role") == SubjectType.OPERATOR.value else "Technician"

                ev = {
                    "event_id": f"cal-vol-{r['reading_id']}",
                    "event_category": CalendarEventCategory.OPERATOR_VOLUME_CAPTURE.value,
                    "asset_id": ev_asset,
                    "asset_name": meta["asset_name"],
                    "site_name": meta["site_name"],
                    "system_type": meta["system_type"],
                    "actor_name": r.get("recorded_by_subject_id") or actor_role,
                    "actor_role": actor_role,
                    "occurred_at": occurred.isoformat(),
                    "server_received_at": r.get("server_received_at"),
                    "sync_flag": sync_flag,
                    "title": f"Volume Capture ({r.get('meter_serial_or_label') or r['meter_type']})",
                    "summary_metrics": f"Meter: {float(r['confirmed_volume_m3']):.2f} m³{dv_str}{q_str}",
                    "thumbnail_url": r.get("photo_remote_url") or r.get("photo_uri"),
                    "linked_record_id": r["reading_id"],
                    "billable_total": None,
                }
                events_by_date[d_str].append(ev)
                all_events.append(ev)

        # 4. Aggregate Backwash / Regeneration / CIP & Auto-Head Checks
        if filter_cat in {CalendarFilterCategory.ALL, CalendarFilterCategory.OPERATOR_LOGS, CalendarFilterCategory.TECH_WORK}:
            cycles = self.db.list_filter_maintenance_cycles(asset_id=effective_asset_id, limit=500)
            for c in cycles:
                ev_asset = c["asset_id"]
                if allowed_tech_assets is not None and not effective_asset_id and ev_asset not in allowed_tech_assets:
                    continue
                unit = unit_by_id.get(c["unit_id"])
                meta = asset_meta.get(
                    ev_asset,
                    {
                        "asset_name": f"{ev_asset} — {unit['unit_name']}" if unit else ev_asset,
                        "site_name": ev_asset,
                        "system_type": (unit.get("technology_type") if unit else None) or "RO Plant",
                    },
                )
                if not matches_common_filters(ev_asset, meta["site_name"], meta["system_type"]):
                    continue
                if technician_id and c.get("performed_by") != technician_id:
                    continue

                occurred = from_iso(c["performed_at"])
                if occurred is None:
                    continue
                occurred = ensure_utc(occurred)
                d_str = occurred.date().isoformat()
                if d_str not in day_buckets:
                    continue

                is_head_check = c["cycle_type"] == "AUTO_HEAD_CHECK"
                ev_cat = (
                    CalendarEventCategory.AUTO_HEAD_CHECK.value
                    if is_head_check
                    else CalendarEventCategory.BACKWASH_RECORD.value
                )
                if filter_cat == CalendarFilterCategory.TECH_WORK and is_head_check:
                    continue

                if is_head_check:
                    day_buckets[d_str]["auto_head_checks_completed"] += 1
                    sched = c.get("observed_auto_schedule") or "Schedule"
                    title = f"Auto-Head Check ({unit['unit_name'] if unit else c['unit_id']})"
                    summary = f"{sched.replace('_', '-')} Auto-Head Check: Verified"
                else:
                    day_buckets[d_str]["backwash_events_count"] += 1
                    if c.get("observed_auto_schedule"):
                        day_buckets[d_str]["auto_head_checks_completed"] += 1
                    pri_str = f"PRI {float(c['pri_score']):.2f}" if c.get("pri_score") is not None else "Completed"
                    title = f"{c['cycle_type'].title()} ({unit['unit_name'] if unit else c['unit_id']})"
                    summary = f"{c['head_type']} Head • {pri_str} ({c.get('recovery_status', 'HEALTHY')})"

                ev = {
                    "event_id": f"cal-cyc-{c['cycle_id']}",
                    "event_category": ev_cat,
                    "asset_id": ev_asset,
                    "asset_name": meta["asset_name"],
                    "site_name": meta["site_name"],
                    "system_type": meta["system_type"],
                    "actor_name": c.get("performed_by") or "Operator",
                    "actor_role": "Operator" if str(c.get("performed_by", "")).startswith("+") else "Technician",
                    "occurred_at": occurred.isoformat(),
                    "server_received_at": occurred.isoformat(),
                    "sync_flag": CalendarSyncFlag.VERIFIED.value,
                    "title": title,
                    "summary_metrics": summary,
                    "thumbnail_url": None,
                    "linked_record_id": c["cycle_id"],
                    "billable_total": None,
                }
                events_by_date[d_str].append(ev)
                all_events.append(ev)

        # 5. Aggregate Admin Filter-Change Prompts, Overdue Auto-Head Checks & Follow-Up Calls
        if filter_cat in {CalendarFilterCategory.ALL, CalendarFilterCategory.ALERTS_FOLLOWUPS}:
            prompts = self.db.list_admin_action_prompts(asset_id=effective_asset_id, limit=500)
            for p in prompts:
                ev_asset = p["asset_id"]
                if allowed_tech_alert_assets is not None and ev_asset not in allowed_tech_alert_assets:
                    continue
                meta = asset_meta.get(
                    ev_asset,
                    {"asset_name": f"{ev_asset} — {p['unit_name']}", "site_name": ev_asset, "system_type": p["technology_type"]},
                )
                if not matches_common_filters(ev_asset, meta["site_name"], meta["system_type"]):
                    continue

                occurred = from_iso(p["updated_at"]) or from_iso(p["created_at"])
                if occurred is not None:
                    occurred = ensure_utc(occurred)
                    d_str = occurred.date().isoformat()
                    if d_str in day_buckets:
                        day_buckets[d_str]["alerts_and_calls_due_count"] += 1
                        if p["prompt_reason"] in {"AUTO_HEAD_CHECK_OVERDUE", "AUTO_HEAD_SETTING_MISMATCH", "METER_OR_FLOW_ANOMALY"}:
                            day_buckets[d_str]["compliance_gap_flag"] = True

                        ev = {
                            "event_id": f"cal-prm-{p['prompt_id']}",
                            "event_category": CalendarEventCategory.ADMIN_PROMPT_OR_CALL.value,
                            "asset_id": ev_asset,
                            "asset_name": meta["asset_name"],
                            "site_name": meta["site_name"],
                            "system_type": meta["system_type"],
                            "actor_name": "Purveyor Decision Engine",
                            "actor_role": "Admin",
                            "occurred_at": occurred.isoformat(),
                            "server_received_at": p.get("updated_at"),
                            "sync_flag": CalendarSyncFlag.VERIFIED.value,
                            "title": f"[{p['severity']}] {p['title']}",
                            "summary_metrics": p["summary"],
                            "thumbnail_url": None,
                            "linked_record_id": p["prompt_id"],
                            "billable_total": None,
                        }
                        events_by_date[d_str].append(ev)
                        all_events.append(ev)

                # If client deferred/declined service and set a next reminder date, plot the callback reminder too
                rem_raw = p.get("next_reminder_at")
                if rem_raw and p.get("status") in {"OPEN", "ACKNOWLEDGED"}:
                    rem_dt = from_iso(rem_raw)
                    if rem_dt is not None:
                        rem_utc = ensure_utc(rem_dt)
                        rem_d_str = rem_utc.date().isoformat()
                        if rem_d_str in day_buckets:
                            day_buckets[rem_d_str]["alerts_and_calls_due_count"] += 1
                            outcome_lbl = str(p.get("follow_up_outcome") or "FOLLOW_UP").replace("_", " ")
                            fb = str(p.get("client_feedback") or "").strip()
                            rem_ev = {
                                "event_id": f"cal-rem-{p['prompt_id']}",
                                "event_category": CalendarEventCategory.ADMIN_PROMPT_OR_CALL.value,
                                "asset_id": ev_asset,
                                "asset_name": meta["asset_name"],
                                "site_name": meta["site_name"],
                                "system_type": meta["system_type"],
                                "actor_name": p.get("contact_name") or "Purveyor Support Desk",
                                "actor_role": "Admin",
                                "occurred_at": rem_utc.isoformat(),
                                "server_received_at": p.get("updated_at"),
                                "sync_flag": CalendarSyncFlag.VERIFIED.value,
                                "title": f"Follow-Up Reminder ({outcome_lbl}): {p['unit_name']}",
                                "summary_metrics": fb or p["summary"],
                                "thumbnail_url": None,
                                "linked_record_id": p["prompt_id"],
                                "billable_total": None,
                            }
                            events_by_date[rem_d_str].append(rem_ev)
                            all_events.append(rem_ev)

        # Sort events chronologically inside each day
        for d_str in events_by_date:
            events_by_date[d_str].sort(key=lambda item: item["occurred_at"])
        all_events.sort(key=lambda item: item["occurred_at"])

        return {
            "start_date": start_d.isoformat(),
            "end_date": end_d.isoformat(),
            "viewer_role": viewer_role,
            "scoped_asset_id": scoped_asset_id,
            "billing_visible": can_view_billing,
            "day_summaries": [day_buckets[d] for d in sorted(day_buckets.keys())],
            "events_by_date": events_by_date,
            "events": all_events,
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }
