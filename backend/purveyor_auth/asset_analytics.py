"""Single-Asset Deep-Dive Analytics aggregation service for Purveyor Dashboard."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Optional

from .database import PurveyorDatabase, from_iso
from .time_authority import ensure_utc, utc_now


def _round2(value: Any) -> float:
    try:
        return round(float(value or 0.0), 2)
    except (TypeError, ValueError):
        return 0.0


def _parse_dt(value: Optional[str]) -> Optional[datetime]:
    if not value:
        return None
    try:
        return from_iso(value)
    except Exception:
        return None


def _auto_schedule_label(unit: dict[str, Any]) -> str:
    head = str(unit.get("head_type") or "MANUAL").upper()
    if head != "AUTOMATIC":
        return "Manual backwash"
    if unit.get("auto_head_configured_schedule"):
        return str(unit["auto_head_configured_schedule"])
    mode = str(unit.get("auto_schedule_mode") or "DAILY").upper()
    cycles = max(1, int(unit.get("auto_cycles_per_interval") or 1))
    if mode == "DAILY":
        return f"Auto Daily ({cycles}x/day)"
    days = max(1, int(unit.get("auto_interval_days") or 3))
    return f"Auto Every {days}d ({cycles}x)"


class AssetAnalyticsService:
    """Aggregates build valuation, volume captures, filter RUL, KES job costs, alerts & chat for one asset."""

    def __init__(
        self,
        db: PurveyorDatabase,
        time_provider: Callable[[], datetime] = utc_now,
    ) -> None:
        self.db = db
        self.now = time_provider

    def get_single_asset_analytics(
        self,
        asset_id: Optional[str] = None,
        days: int = 30,
    ) -> dict[str, Any]:
        window_days = max(7, min(int(days or 30), 365))
        now = ensure_utc(self.now())
        since = now - timedelta(days=window_days)

        builds = self.db.list_asset_system_builds()
        all_filter_units = self.db.list_all_filter_units()
        all_job_cards = self.db.list_job_cards()

        # Build directory of all known assets from builds, filter units, and asset-linked job cards
        assets_map: dict[str, dict[str, Any]] = {}
        for b in builds:
            aid = str(b.get("asset_id") or "").strip()
            if not aid:
                continue
            assets_map[aid] = {
                "asset_id": aid,
                "asset_name": str(b.get("asset_name") or aid),
                "system_type": str(b.get("system_type") or "Custom"),
                "client_name": str(b.get("client_name") or "Unassigned Client"),
                "site_name": str(b.get("site_name") or aid),
                "status": str(b.get("status") or "Draft"),
                "total_value_kes": _round2(b.get("total_asset_build_value")),
                "_build": b,
            }

        for u in all_filter_units:
            aid = str(u.get("asset_id") or "").strip()
            if aid and aid not in assets_map:
                assets_map[aid] = {
                    "asset_id": aid,
                    "asset_name": aid,
                    "system_type": "Custom",
                    "client_name": "Field Client",
                    "site_name": aid,
                    "status": "Commissioned",
                    "total_value_kes": 0.0,
                    "_build": None,
                }

        for jc in all_job_cards:
            aid = str(jc.get("asset_id") or "").strip()
            if aid and aid not in assets_map:
                assets_map[aid] = {
                    "asset_id": aid,
                    "asset_name": str(jc.get("asset_name") or aid),
                    "system_type": "Custom",
                    "client_name": str(jc.get("client_name") or "Field Client"),
                    "site_name": str(jc.get("site_name") or aid),
                    "status": "Commissioned",
                    "total_value_kes": 0.0,
                    "_build": None,
                }

        available_assets = [
            {k: v for k, v in item.items() if k != "_build"}
            for item in assets_map.values()
        ]

        if not available_assets:
            return {
                "has_live_data": False,
                "currency": "KES",
                "window_days": window_days,
                "available_assets": [],
                "selected_asset": None,
                "server_time_utc": now.isoformat(),
            }

        target_id = (asset_id or "").strip()
        if not target_id or target_id not in assets_map:
            target_id = available_assets[0]["asset_id"]

        entry = assets_map[target_id]
        build = entry.get("_build")

        # 1. Selected Asset Profile & QR Access
        qr_record = self.db.get_asset_qr_by_asset_id(target_id)
        qr_contacts = qr_record.get("allowed_contacts", []) if qr_record else []
        data_sheet = (build.get("data_sheet") if build else None) or {}
        components = (build.get("components") if build else None) or []
        checklist = (build.get("operator_checklist") if build else None) or []

        selected_asset = {
            "asset_id": target_id,
            "build_id": build.get("build_id") if build else None,
            "build_code": build.get("build_code") if build else f"ASSET-{target_id}",
            "asset_name": entry["asset_name"],
            "system_type": entry["system_type"],
            "client_name": entry["client_name"],
            "site_name": entry["site_name"],
            "site_location": str(build.get("site_location") or "") if build else "",
            "status": entry["status"],
            "channel_handle": f"#asset-{target_id}",
            "erpnext_bom_id": str(build.get("erpnext_bom_id") or "Pending BOM") if build else "Pending BOM",
            "erpnext_asset_id": str(build.get("erpnext_asset_id") or "Pending Asset") if build else "Pending Asset",
            "geofence_radius_m": float(build.get("geofence_radius_m") or (qr_record.get("geofence_radius_m") if qr_record else 200.0)),
            "qr_contacts_count": len(qr_contacts),
            "components_count": len(components),
            "operator_checklist_count": len(checklist),
            "components_value_kes": _round2(build.get("components_total_value")) if build else 0.0,
            "assembly_cost_kes": _round2(build.get("assembly_and_commissioning_cost")) if build else 0.0,
            "total_value_kes": entry["total_value_kes"],
            "data_sheet": data_sheet,
        }

        # 2. Volume Captures & Daily Production Trend (m³)
        readings = self.db.list_volume_capture_readings(asset_id=target_id, limit=250)
        in_window_readings: list[dict[str, Any]] = []
        for r in readings:
            dt = _parse_dt(r.get("captured_at_device") or r.get("server_received_at"))
            if dt and dt >= since:
                in_window_readings.append(r)

        daily_buckets: dict[str, dict[str, Any]] = {}
        period_volume_m3 = 0.0
        verified_count = 0
        latest_tds: Optional[float] = None
        latest_turbidity: Optional[float] = None

        for r in readings:
            if latest_tds is None and r.get("effluent_tds_ppm") is not None:
                latest_tds = _round2(r.get("effluent_tds_ppm"))
            if latest_turbidity is None and r.get("turbidity_ntu") is not None:
                latest_turbidity = _round2(r.get("turbidity_ntu"))

        for r in reversed(in_window_readings):
            dt = _parse_dt(r.get("captured_at_device") or r.get("server_received_at"))
            if not dt:
                continue
            key = dt.strftime("%Y-%m-%d")
            delta = max(0.0, float(r.get("delta_volume_m3") or 0.0))
            period_volume_m3 += delta
            if r.get("verification_flag") == "Verified":
                verified_count += 1
            bucket = daily_buckets.setdefault(
                key,
                {
                    "bucket_key": key,
                    "date": dt.strftime("%d %b"),
                    "volume_m3": 0.0,
                    "captures_count": 0,
                    "flow_sum": 0.0,
                    "flow_n": 0,
                    "effluent_tds_ppm": None,
                },
            )
            bucket["volume_m3"] = _round2(bucket["volume_m3"] + delta)
            bucket["captures_count"] += 1
            if r.get("derived_flow_rate_m3h") is not None:
                bucket["flow_sum"] += float(r["derived_flow_rate_m3h"])
                bucket["flow_n"] += 1
            if r.get("effluent_tds_ppm") is not None:
                bucket["effluent_tds_ppm"] = _round2(r["effluent_tds_ppm"])

        daily_volume = [
            {
                "bucket_key": b["bucket_key"],
                "date": b["date"],
                "volume_m3": b["volume_m3"],
                "captures_count": b["captures_count"],
                "avg_flow_m3h": _round2(b["flow_sum"] / b["flow_n"]) if b["flow_n"] else None,
                "effluent_tds_ppm": b["effluent_tds_ppm"],
            }
            for _, b in sorted(daily_buckets.items())
        ]

        # 3. Filter Units & Consumable RUL
        filter_units_raw = self.db.list_filter_units(target_id)
        filter_units: list[dict[str, Any]] = []
        for u in filter_units_raw:
            rated = max(1.0, float(u.get("rated_capacity_m3") or 1000.0))
            cum = max(0.0, float(u.get("cumulative_volume_m3") or 0.0))
            consumed_pct = min(100.0, _round2((cum / rated) * 100.0))
            rul_m3 = _round2(max(0.0, float(u.get("rul_remaining_m3") if u.get("rul_remaining_m3") is not None else rated - cum)))
            filter_units.append(
                {
                    "unit_id": u["unit_id"],
                    "unit_name": u["unit_name"],
                    "technology_type": str(u.get("technology_type") or u.get("media_type") or "Sand_Multimedia"),
                    "head_type": str(u.get("head_type") or "MANUAL"),
                    "cumulative_volume_m3": _round2(cum),
                    "rated_capacity_m3": _round2(rated),
                    "consumed_pct": consumed_pct,
                    "rul_remaining_m3": rul_m3,
                    "rul_estimated_days": _round2(u["rul_estimated_days"]) if u.get("rul_estimated_days") is not None else None,
                    "lifecycle_status": str(u.get("lifecycle_status") or "Healthy"),
                    "recovery_status": str(u.get("recovery_status") or "HEALTHY"),
                    "backwash_required": bool(u.get("backwash_required", False)),
                    "backwash_cycle_count": int(u.get("backwash_cycle_count") or 0),
                    "latest_delta_p_bar": _round2(u["latest_delta_p_bar"]) if u.get("latest_delta_p_bar") is not None else None,
                    "max_delta_p_bar": _round2(u.get("max_delta_p_bar") or 1.5),
                    "replacement_part_item_code": str(u.get("replacement_part_item_code") or ""),
                    "auto_schedule_summary": _auto_schedule_label(u),
                }
            )

        volume_candidates = (
            [float(readings[0].get("confirmed_volume_m3") or 0.0)] if readings else [0.0]
        ) + [u["cumulative_volume_m3"] for u in filter_units]
        cumulative_volume_m3 = _round2(max(volume_candidates))

        most_critical_unit = (
            max(filter_units, key=lambda u: u["consumed_pct"]) if filter_units else None
        )

        # 4. Asset Job Cards & KES Maintenance Spend Breakdown
        asset_jobs = self.db.list_job_cards(asset_id=target_id)
        total_labor_kes = 0.0
        total_transport_kes = 0.0
        total_work_done_kes = 0.0
        total_consumables_kes = 0.0
        total_upward_adj_kes = 0.0
        total_spend_kes = 0.0
        period_spend_kes = 0.0
        total_active_ms = 0
        recent_job_cards: list[dict[str, Any]] = []

        for jc in asset_jobs:
            cb = jc.get("cost_breakdown") or jc.get("billing_summary") or {}
            labor = _round2(cb.get("time_on_site_total", cb.get("time_billing_amount", 0.0)))
            transport = _round2(cb.get("transport_total", cb.get("transport_billed_amount", 0.0)))
            work_done = _round2(cb.get("work_done_billable_total", cb.get("work_done_total", 0.0)))
            consumables = _round2(cb.get("parts_billable_total", cb.get("consumables_total", 0.0)))
            upward = _round2(cb.get("consumables_upward_adjustment_total", 0.0))
            grand = _round2(
                cb.get("grand_total")
                if cb.get("grand_total") is not None
                else labor + transport + work_done + consumables
            )
            total_labor_kes += labor
            total_transport_kes += transport
            total_work_done_kes += work_done
            total_consumables_kes += consumables
            total_upward_adj_kes += upward
            total_spend_kes += grand
            active_ms = int(jc.get("active_ms") or cb.get("active_ms") or 0)
            total_active_ms += active_ms

            jc_dt = _parse_dt(jc.get("updated_at") or jc.get("created_at"))
            if jc_dt and jc_dt >= since:
                period_spend_kes += grand

            recent_job_cards.append(
                {
                    "id": jc["id"],
                    "job_card_no": jc["job_card_no"],
                    "title": str(jc.get("title") or jc.get("service_summary") or jc["job_card_no"]),
                    "assigned_technician": str(jc.get("assigned_technician") or "Unassigned"),
                    "status": str(jc.get("status") or "Draft"),
                    "active_hours": _round2(active_ms / 3_600_000.0),
                    "total_kes": grand,
                    "created_at": str(jc.get("created_at") or ""),
                }
            )

        denom = total_spend_kes if total_spend_kes > 0 else 1.0
        cost_breakdown = [
            {
                "key": "consumables",
                "label": "Consumables & Replacement Media",
                "amount_kes": _round2(total_consumables_kes),
                "share_pct": _round2((total_consumables_kes / denom) * 100.0) if total_spend_kes > 0 else 0.0,
                "note": f"Includes KES {_round2(total_upward_adj_kes):,.2f} dashboard upward adjustment",
            },
            {
                "key": "labor",
                "label": "On-Site Technician Time",
                "amount_kes": _round2(total_labor_kes),
                "share_pct": _round2((total_labor_kes / denom) * 100.0) if total_spend_kes > 0 else 0.0,
                "note": f"{_round2(total_active_ms / 3_600_000.0)} verified active hours",
            },
            {
                "key": "work_done",
                "label": "Work Done & Service Rates",
                "amount_kes": _round2(total_work_done_kes),
                "share_pct": _round2((total_work_done_kes / denom) * 100.0) if total_spend_kes > 0 else 0.0,
                "note": "Billable line items (excl. Warranty/AMC)",
            },
            {
                "key": "transport",
                "label": "Site Transport (Range-Enforced)",
                "amount_kes": _round2(total_transport_kes),
                "share_pct": _round2((total_transport_kes / denom) * 100.0) if total_spend_kes > 0 else 0.0,
                "note": f"Across {len(asset_jobs)} job card(s)",
            },
        ]

        # 5. Alerts, Admin Prompts & #asset-<id> Channel Activity
        alerts = self.db.list_asset_channel_alerts(asset_id=target_id, limit=25)
        prompts = self.db.list_admin_action_prompts(asset_id=target_id, limit=25)
        open_prompts = [p for p in prompts if str(p.get("status") or "").upper() in {"OPEN", "ACKNOWLEDGED", "PENDING"}]

        alerts_and_prompts: list[dict[str, Any]] = []
        for p in open_prompts:
            alerts_and_prompts.append(
                {
                    "id": p["prompt_id"],
                    "kind": "PROMPT",
                    "severity": str(p.get("severity") or "WARNING").upper(),
                    "title": str(p.get("title") or p.get("recommended_action") or "Filter Maintenance Prompt"),
                    "message": str(p.get("summary") or p.get("rationale") or ""),
                    "status": str(p.get("status") or "OPEN"),
                    "created_at": str(p.get("updated_at") or p.get("created_at") or ""),
                }
            )
        for a in alerts[:15]:
            alerts_and_prompts.append(
                {
                    "id": a["alert_id"],
                    "kind": "ALERT",
                    "severity": str(a.get("severity") or "INFO").upper(),
                    "title": str(a.get("title") or a.get("alert_type") or "Asset Alert"),
                    "message": str(a.get("message") or ""),
                    "status": "ACTIVE",
                    "created_at": str(a.get("created_at") or ""),
                }
            )
        alerts_and_prompts.sort(key=lambda item: item["created_at"], reverse=True)

        recent_channel_messages: list[dict[str, Any]] = []
        channels = self.db.list_chat_channels()
        matched_channel = next(
            (c for c in channels if str(c.get("asset_id") or "") == target_id or str(c.get("channel_handle") or "") == f"#asset-{target_id}"),
            None,
        )
        if matched_channel:
            msgs = self.db.list_chat_messages(channel_id=matched_channel["channel_id"], limit=12)
            for m in msgs:
                recent_channel_messages.append(
                    {
                        "message_id": m["message_id"],
                        "sender_name": str(m.get("sender_name") or m.get("sender_id") or "System"),
                        "sender_role": str(m.get("sender_role") or "System"),
                        "message_type": str(m.get("message_type") or "TEXT"),
                        "body": str(m.get("body") or ""),
                        "created_at": str(m.get("server_received_at") or m.get("created_at") or ""),
                    }
                )

        asset_value = entry["total_value_kes"]
        kpis = {
            "period_volume_m3": _round2(period_volume_m3),
            "cumulative_volume_m3": cumulative_volume_m3,
            "avg_daily_volume_m3": _round2(period_volume_m3 / max(1, len(daily_volume) or window_days)),
            "captures_count": len(in_window_readings),
            "verified_captures_pct": _round2((verified_count / len(in_window_readings)) * 100.0) if in_window_readings else 100.0,
            "highest_consumed_pct": most_critical_unit["consumed_pct"] if most_critical_unit else 0.0,
            "lowest_rul_pct_remaining": _round2(100.0 - most_critical_unit["consumed_pct"]) if most_critical_unit else 100.0,
            "lowest_rul_days": most_critical_unit["rul_estimated_days"] if most_critical_unit else None,
            "lowest_rul_unit_name": most_critical_unit["unit_name"] if most_critical_unit else "No tracked filters",
            "filter_units_count": len(filter_units),
            "backwash_due_count": sum(1 for u in filter_units if u["backwash_required"]),
            "maintenance_spend_kes": _round2(total_spend_kes),
            "period_maintenance_spend_kes": _round2(period_spend_kes),
            "job_cards_count": len(asset_jobs),
            "active_service_hours": _round2(total_active_ms / 3_600_000.0),
            "maintenance_to_value_pct": _round2((total_spend_kes / asset_value) * 100.0) if asset_value > 0 else 0.0,
            "open_alerts_count": len(alerts),
            "open_prompts_count": len(open_prompts),
            "critical_alerts_count": sum(1 for item in alerts_and_prompts if item["severity"] == "CRITICAL"),
            "latest_effluent_tds_ppm": latest_tds,
            "latest_turbidity_ntu": latest_turbidity,
        }

        return {
            "has_live_data": True,
            "currency": "KES",
            "window_days": window_days,
            "available_assets": available_assets,
            "selected_asset": selected_asset,
            "kpis": kpis,
            "daily_volume": daily_volume,
            "filter_units": filter_units,
            "cost_breakdown": cost_breakdown,
            "recent_job_cards": recent_job_cards[:10],
            "alerts_and_prompts": alerts_and_prompts[:12],
            "recent_channel_messages": recent_channel_messages,
            "server_time_utc": now.isoformat(),
        }
