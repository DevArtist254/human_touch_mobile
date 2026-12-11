"""Overview Analytics aggregation service combining Asset System Builder valuations & Job Card KES billing."""

from __future__ import annotations

from collections import defaultdict
from datetime import datetime, timedelta, timezone
from typing import Any, Optional

from .database import PurveyorDatabase
from .time_authority import TimeProvider, ensure_utc, utc_now


SYSTEM_TYPE_COLORS: dict[str, str] = {
    "RO_Plant": "#2563eb",
    "Milk_ATM": "#8b5cf6",
    "Borehole_Purifier": "#10b981",
    "UF_System": "#06b6d4",
    "Iron_Manganese_Plant": "#f59e0b",
    "Softener_Plant": "#ec4899",
    "Custom": "#64748b",
}

BILLING_COMPONENT_COLORS: dict[str, str] = {
    "Consumables & Parts": "#2563eb",
    "Time on Site": "#8b5cf6",
    "Work Done": "#10b981",
    "Transport": "#f59e0b",
}


def _parse_iso(value: Optional[str], fallback: datetime) -> datetime:
    if not value:
        return fallback
    try:
        cleaned = value.replace("Z", "+00:00")
        parsed = datetime.fromisoformat(cleaned)
        return ensure_utc(parsed)
    except (ValueError, TypeError):
        return fallback


def _normalize_system_type(raw: Optional[str]) -> str:
    if not raw:
        return "Custom"
    cleaned = raw.strip()
    if cleaned in SYSTEM_TYPE_COLORS:
        return cleaned
    lower = cleaned.lower()
    if "ro" in lower:
        return "RO_Plant"
    if "milk" in lower or "atm" in lower:
        return "Milk_ATM"
    if "borehole" in lower:
        return "Borehole_Purifier"
    if "uf" in lower or "ultra" in lower:
        return "UF_System"
    if "iron" in lower or "manganese" in lower:
        return "Iron_Manganese_Plant"
    if "softener" in lower:
        return "Softener_Plant"
    return cleaned


def _format_system_label(system_type: str) -> str:
    return system_type.replace("_", " ")


def _bucket_label(dt: datetime, days: int) -> tuple[str, str]:
    if days <= 14:
        key = dt.strftime("%Y-%m-%d")
        label = dt.strftime("%d %b")
        return key, label
    if days <= 90:
        # Weekly buckets (Monday start)
        week_start = dt - timedelta(days=dt.weekday())
        key = week_start.strftime("%Y-%m-%d")
        label = week_start.strftime("%d %b")
        return key, label
    key = dt.strftime("%Y-%m")
    label = dt.strftime("%b %Y")
    return key, label


def _generate_time_buckets(now: datetime, days: int) -> list[tuple[str, str]]:
    start = now - timedelta(days=max(days - 1, 1))
    seen: list[tuple[str, str]] = []
    seen_keys: set[str] = set()
    cursor = start
    while cursor <= now:
        key, label = _bucket_label(cursor, days)
        if key not in seen_keys:
            seen_keys.add(key)
            seen.append((key, label))
        cursor += timedelta(days=1)
    key_now, label_now = _bucket_label(now, days)
    if key_now not in seen_keys:
        seen.append((key_now, label_now))
    return seen


class OverviewAnalyticsService:
    """Computes live KES analytics across Asset System Builder builds and Job Cards."""

    def __init__(
        self,
        db: PurveyorDatabase,
        time_provider: TimeProvider = utc_now,
    ) -> None:
        self.db = db
        self.time_provider = time_provider

    def get_overview_analytics(
        self,
        days: int = 30,
        system_type: Optional[str] = None,
        channel_scope: Optional[str] = None,
    ) -> dict[str, Any]:
        days_clamped = max(7, min(int(days or 30), 365))
        now = ensure_utc(self.time_provider())
        cutoff = now - timedelta(days=days_clamped)

        norm_sys_filter = (
            _normalize_system_type(system_type)
            if system_type and system_type.upper() != "ALL"
            else None
        )
        norm_scope_filter = (
            channel_scope.strip().upper()
            if channel_scope and channel_scope.strip().upper() in {"ASSET", "JOB_CARD"}
            else None
        )

        all_builds = self.db.list_asset_system_builds()
        all_jobs = self.db.list_job_cards()
        all_channels = self.db.list_chat_channels()
        open_prompts = self.db.list_admin_action_prompts(status="OPEN", limit=200)

        filtered_builds: list[dict[str, Any]] = []
        for build in all_builds:
            ts = _parse_iso(
                build.get("commissioned_at") or build.get("updated_at") or build.get("created_at"),
                now,
            )
            if ts < cutoff:
                continue
            b_sys = _normalize_system_type(build.get("system_type"))
            if norm_sys_filter and b_sys != norm_sys_filter:
                continue
            filtered_builds.append({**build, "_ts": ts, "_norm_sys": b_sys})

        filtered_jobs: list[dict[str, Any]] = []
        for job in all_jobs:
            ts = _parse_iso(job.get("updated_at") or job.get("created_at"), now)
            if ts < cutoff:
                continue
            j_sys = _normalize_system_type(job.get("system_type"))
            if norm_sys_filter and j_sys != norm_sys_filter:
                continue
            j_scope = (job.get("channel_scope") or ("ASSET" if job.get("asset_id") else "JOB_CARD")).upper()
            if norm_scope_filter and j_scope != norm_scope_filter:
                continue
            filtered_jobs.append({**job, "_ts": ts, "_norm_sys": j_sys, "_scope": j_scope})

        # --- KPI 1: Commissioned & Draft Asset Portfolio Value ---
        commissioned_builds = [b for b in filtered_builds if b.get("status") == "Commissioned"]
        total_asset_portfolio_kes = round(
            sum(float(b.get("total_asset_build_value") or 0.0) for b in filtered_builds), 2
        )
        commissioned_portfolio_kes = round(
            sum(float(b.get("total_asset_build_value") or 0.0) for b in commissioned_builds), 2
        )
        total_components_kes = round(
            sum(float(b.get("components_total_value") or 0.0) for b in filtered_builds), 2
        )
        total_assembly_kes = round(
            sum(float(b.get("assembly_and_commissioning_cost") or 0.0) for b in filtered_builds), 2
        )

        # --- KPI 2: Job Card Billed Revenue (KES) ---
        total_job_revenue_kes = 0.0
        total_time_kes = 0.0
        total_transport_kes = 0.0
        total_work_done_kes = 0.0
        total_consumables_kes = 0.0
        total_consumables_erp_kes = 0.0
        total_upward_adj_kes = 0.0
        total_covered_kes = 0.0
        exceptions_count = 0
        asset_channel_jobs = 0
        standalone_job_channel_jobs = 0

        for job in filtered_jobs:
            cb = job.get("cost_breakdown") or {}
            grand = float(cb.get("grand_total") or 0.0)
            time_tot = float(cb.get("time_on_site_total") or 0.0)
            trans_tot = float(cb.get("transport_total") or 0.0)
            work_tot = float(cb.get("work_done_billable_total") or 0.0)
            parts_tot = float(cb.get("parts_billable_total") or 0.0)
            erp_tot = float(cb.get("consumables_erp_base_total") or 0.0)
            adj_tot = float(cb.get("consumables_upward_adjustment_total") or 0.0)
            covered_tot = float(cb.get("work_done_covered_total") or 0.0) + float(
                cb.get("parts_covered_total") or 0.0
            )

            total_job_revenue_kes += grand
            total_time_kes += time_tot
            total_transport_kes += trans_tot
            total_work_done_kes += work_tot
            total_consumables_kes += parts_tot
            total_consumables_erp_kes += erp_tot
            total_upward_adj_kes += adj_tot
            total_covered_kes += covered_tot

            if job["_scope"] == "ASSET":
                asset_channel_jobs += 1
            else:
                standalone_job_channel_jobs += 1

            is_exception = (
                job.get("status") == "Pending Client Sign-Off"
                or bool(cb.get("transport_out_of_range"))
                or bool(job.get("clock_skew_flagged"))
                or covered_tot > 0.0
            )
            if is_exception:
                exceptions_count += 1

        total_job_revenue_kes = round(total_job_revenue_kes, 2)
        total_time_kes = round(total_time_kes, 2)
        total_transport_kes = round(total_transport_kes, 2)
        total_work_done_kes = round(total_work_done_kes, 2)
        total_consumables_kes = round(total_consumables_kes, 2)
        total_consumables_erp_kes = round(total_consumables_erp_kes, 2)
        total_upward_adj_kes = round(total_upward_adj_kes, 2)
        total_covered_kes = round(total_covered_kes, 2)
        open_prompt_count = len(open_prompts)
        total_exceptions = exceptions_count + open_prompt_count

        # --- Time-Series Buckets (Sparklines + Main Bar Chart) ---
        buckets = _generate_time_buckets(now, days_clamped)
        bucket_asset_val: dict[str, float] = defaultdict(float)
        bucket_job_rev: dict[str, float] = defaultdict(float)
        bucket_exceptions: dict[str, int] = defaultdict(int)

        for b in filtered_builds:
            bkey, _ = _bucket_label(b["_ts"], days_clamped)
            bucket_asset_val[bkey] += float(b.get("total_asset_build_value") or 0.0)

        for j in filtered_jobs:
            bkey, _ = _bucket_label(j["_ts"], days_clamped)
            cb = j.get("cost_breakdown") or {}
            bucket_job_rev[bkey] += float(cb.get("grand_total") or 0.0)
            covered_tot = float(cb.get("work_done_covered_total") or 0.0) + float(
                cb.get("parts_covered_total") or 0.0
            )
            if (
                j.get("status") == "Pending Client Sign-Off"
                or bool(cb.get("transport_out_of_range"))
                or covered_tot > 0.0
            ):
                bucket_exceptions[bkey] += 1

        for p in open_prompts:
            pts = _parse_iso(p.get("created_at"), now)
            if pts >= cutoff:
                bkey, _ = _bucket_label(pts, days_clamped)
                bucket_exceptions[bkey] += 1

        series = []
        for bkey, label in buckets:
            asset_v = round(bucket_asset_val.get(bkey, 0.0), 2)
            job_v = round(bucket_job_rev.get(bkey, 0.0), 2)
            exc_c = int(bucket_exceptions.get(bkey, 0))
            series.append(
                {
                    "date": label,
                    "bucket_key": bkey,
                    "asset_valuation_kes": asset_v,
                    "job_revenue_kes": job_v,
                    "combined_kes": round(asset_v + job_v, 2),
                    "exceptions_count": exc_c,
                }
            )

        # --- Donut Breakdown 1: Job Billing Mix ---
        billing_components = [
            ("Consumables & Parts", total_consumables_kes),
            ("Time on Site", total_time_kes),
            ("Work Done", total_work_done_kes),
            ("Transport", total_transport_kes),
        ]
        billing_sum = sum(v for _, v in billing_components)
        billing_mix = [
            {
                "name": name,
                "amount_kes": round(val, 2),
                "share_pct": round((val / billing_sum) * 100.0, 1) if billing_sum > 0 else 0.0,
                "color": BILLING_COMPONENT_COLORS[name],
            }
            for name, val in billing_components
            if val > 0 or billing_sum == 0
        ]

        # --- Donut Breakdown 2: Asset Portfolio by System Type ---
        sys_totals: dict[str, float] = defaultdict(float)
        for b in filtered_builds:
            sys_totals[b["_norm_sys"]] += float(b.get("total_asset_build_value") or 0.0)
        for j in filtered_jobs:
            if j["_norm_sys"] not in sys_totals:
                cb = j.get("cost_breakdown") or {}
                if float(cb.get("grand_total") or 0.0) > 0:
                    sys_totals[j["_norm_sys"]] += float(cb.get("grand_total") or 0.0)

        sys_sum = sum(sys_totals.values())
        system_type_mix = [
            {
                "system_type": sys_key,
                "name": _format_system_label(sys_key),
                "amount_kes": round(val, 2),
                "share_pct": round((val / sys_sum) * 100.0, 1) if sys_sum > 0 else 0.0,
                "color": SYSTEM_TYPE_COLORS.get(sys_key, "#64748b"),
            }
            for sys_key, val in sorted(sys_totals.items(), key=lambda kv: kv[1], reverse=True)
        ]

        # --- Table 1: Recent Dispatched Job Cards ---
        recent_job_cards = []
        for j in sorted(filtered_jobs, key=lambda x: x["_ts"], reverse=True)[:8]:
            cb = j.get("cost_breakdown") or {}
            channel_handle = (
                f"#asset-{j['asset_id']}"
                if j.get("asset_id")
                else f"#job-{j.get('job_card_no', j['id'])}"
            )
            recent_job_cards.append(
                {
                    "id": j["id"],
                    "job_card_no": j.get("job_card_no", j["id"]),
                    "client_name": j.get("client_name", "Unknown Client"),
                    "site_name": j.get("site_name", ""),
                    "system_type": j["_norm_sys"],
                    "channel_scope": j["_scope"],
                    "channel_handle": channel_handle,
                    "status": j.get("status", "Assigned"),
                    "grand_total_kes": round(float(cb.get("grand_total") or 0.0), 2),
                    "upward_adjustment_kes": round(
                        float(cb.get("consumables_upward_adjustment_total") or 0.0), 2
                    ),
                    "updated_at": j.get("updated_at") or j.get("created_at") or now.isoformat(),
                }
            )

        # --- Table 2: Top Valued Asset Builds ---
        top_asset_builds = []
        for b in sorted(
            filtered_builds,
            key=lambda x: float(x.get("total_asset_build_value") or 0.0),
            reverse=True,
        )[:8]:
            comps = b.get("components") or []
            filter_count = sum(1 for c in comps if c.get("is_filter_consumable"))
            asset_id_str = b.get("asset_id", "")
            channel_id_str = b.get("chat_channel_id") or (f"asset-{asset_id_str}" if asset_id_str else "")
            channel_handle = f"#asset-{asset_id_str}" if asset_id_str else ""
            top_asset_builds.append(
                {
                    "build_id": b["build_id"],
                    "build_code": b.get("build_code", b["build_id"]),
                    "asset_id": asset_id_str,
                    "asset_name": b.get("asset_name", ""),
                    "system_type": b["_norm_sys"],
                    "client_name": b.get("client_name", ""),
                    "site_name": b.get("site_name", ""),
                    "status": b.get("status", "Draft"),
                    "channel_id": channel_id_str,
                    "channel_handle": channel_handle,
                    "total_value_kes": round(float(b.get("total_asset_build_value") or 0.0), 2),
                    "components_value_kes": round(float(b.get("components_total_value") or 0.0), 2),
                    "assembly_cost_kes": round(
                        float(b.get("assembly_and_commissioning_cost") or 0.0), 2
                    ),
                    "filter_consumables_count": filter_count,
                }
            )

        # --- Table 3 / Channel Feed: Active Asset & Job Channels ---
        filtered_channels: list[dict[str, Any]] = []
        for ch in all_channels:
            c_scope = (ch.get("channel_scope") or ("ASSET" if ch.get("asset_id") else "JOB_CARD")).upper()
            if norm_scope_filter and c_scope != norm_scope_filter:
                continue
            c_sys = _normalize_system_type(ch.get("system_type"))
            if norm_sys_filter and c_sys != norm_sys_filter:
                continue
            ts = _parse_iso(
                ch.get("last_message_at") or ch.get("updated_at") or ch.get("created_at"),
                now,
            )
            raw_name = (ch.get("channel_name") or ch.get("channel_id") or "").lstrip("#")
            if c_scope == "JOB_CARD" and ch.get("job_card_no"):
                handle = f"#job-{ch['job_card_no']}"
            elif ch.get("asset_id"):
                handle = f"#asset-{ch['asset_id']}"
            else:
                handle = f"#{raw_name}" if raw_name else f"#{ch['channel_id']}"
            filtered_channels.append(
                {
                    "channel_id": ch["channel_id"],
                    "channel_handle": handle,
                    "channel_scope": c_scope,
                    "asset_id": ch.get("asset_id"),
                    "job_card_id": ch.get("job_card_id"),
                    "job_card_no": ch.get("job_card_no"),
                    "site_name": ch.get("site_name", ""),
                    "system_type": c_sys,
                    "unread_alert_count": int(ch.get("unread_alert_count") or 0),
                    "members_count": len(ch.get("assigned_members") or []),
                    "last_activity_at": ch.get("last_message_at")
                    or ch.get("updated_at")
                    or ch.get("created_at")
                    or now.isoformat(),
                    "_ts": ts,
                }
            )

        filtered_channels.sort(
            key=lambda c: (c["unread_alert_count"], c["_ts"]),
            reverse=True,
        )
        active_channels = [
            {k: v for k, v in ch.items() if k != "_ts"}
            for ch in filtered_channels[:10]
        ]
        asset_channels_count = sum(1 for c in filtered_channels if c["channel_scope"] == "ASSET")
        standalone_job_channels_count = sum(
            1 for c in filtered_channels if c["channel_scope"] == "JOB_CARD"
        )
        unread_channel_alerts_count = sum(c["unread_alert_count"] for c in filtered_channels)

        available_system_types = sorted(
            {_normalize_system_type(b.get("system_type")) for b in all_builds}
            | {_normalize_system_type(j.get("system_type")) for j in all_jobs}
            | {_normalize_system_type(c.get("system_type")) for c in all_channels}
        )

        return {
            "currency": "KES",
            "range_days": days_clamped,
            "filters": {
                "system_type": norm_sys_filter or "ALL",
                "channel_scope": norm_scope_filter or "ALL",
                "available_system_types": available_system_types,
            },
            "kpis": {
                "asset_portfolio_value_kes": total_asset_portfolio_kes,
                "commissioned_portfolio_value_kes": commissioned_portfolio_kes,
                "components_value_kes": total_components_kes,
                "assembly_cost_kes": total_assembly_kes,
                "total_builds_count": len(filtered_builds),
                "commissioned_builds_count": len(commissioned_builds),
                "job_card_revenue_kes": total_job_revenue_kes,
                "job_cards_count": len(filtered_jobs),
                "asset_channel_jobs_count": asset_channel_jobs,
                "standalone_job_channel_jobs_count": standalone_job_channel_jobs,
                "active_channels_count": len(filtered_channels),
                "asset_channels_count": asset_channels_count,
                "standalone_job_channels_count": standalone_job_channels_count,
                "unread_channel_alerts_count": unread_channel_alerts_count,
                "consumables_erp_base_kes": total_consumables_erp_kes,
                "consumables_upward_adjustment_kes": total_upward_adj_kes,
                "covered_warranty_amc_kes": total_covered_kes,
                "exceptions_and_prompts_count": total_exceptions,
                "open_filter_prompts_count": open_prompt_count,
            },
            "time_series": series,
            "billing_mix": billing_mix,
            "system_type_mix": system_type_mix,
            "active_channels": active_channels,
            "recent_job_cards": recent_job_cards,
            "top_asset_builds": top_asset_builds,
            "has_live_data": bool(filtered_builds or filtered_jobs or filtered_channels),
            "server_time_utc": now.isoformat(),
        }
