"""Integration tests for GET /api/ops/calendar-summary (Operations Calendar Overview)."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path
import sys
from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


class MutableClock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


def _setup_calendar_env():
    clock = MutableClock(datetime(2026, 12, 1, 8, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(database_path=":memory:", admin_api_key="cal-admin-key", expose_debug_otp=True)
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "cal-admin-key"}

    # Technician + approved device
    app.state.service.register_technician("tech_cal", "tech_cal", "Calendar Tech", "secret123")
    assert (
        client.post(
            "/admin/devices/register",
            headers=admin_headers,
            json={
                "device_id": "DEV-CAL-01",
                "device_label": "Pixel 9 Cal",
                "assigned_technician": "tech_cal",
                "app_version": "1.4.0",
            },
        ).status_code
        == 200
    )
    assert client.post("/admin/devices/DEV-CAL-01/approve", headers=admin_headers).status_code == 200

    login = client.post(
        "/auth/technician/login",
        json={
            "username": "tech_cal",
            "password": "secret123",
            "device_id": "DEV-CAL-01",
            "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
        },
    )
    assert login.status_code == 200
    tech_tokens = login.json()

    def get_tech_headers(refresh: bool = False) -> dict[str, str]:
        nonlocal tech_tokens
        if refresh:
            r = client.post(
                "/auth/refresh",
                json={
                    "refresh_token": tech_tokens["refresh_token"],
                    "device_id": "DEV-CAL-01",
                    "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
                },
            )
            assert r.status_code == 200, r.text
            tech_tokens = r.json()
        return {
            "Authorization": f"Bearer {tech_tokens['access_token']}",
            "X-Device-Id": "DEV-CAL-01",
        }

    # Register QR access for ASSET-CAL-A so we can issue an Operator scoped token
    qr_reg = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "ASSET-CAL-A",
            "site_name": "Plant A",
            "site_lat": -1.2921,
            "site_lng": 36.8219,
            "geofence_radius_m": 250.0,
            "allowed_contacts": [
                {"contact_name": "Plant Operator A", "phone": "+254711000111", "role": "Operator"},
                {"contact_name": "Client Signer A", "email": "clienta@example.com", "role": "Client_Signer"},
            ],
        },
    )
    assert qr_reg.status_code == 200, qr_reg.text
    qr_token_id = qr_reg.json()["qr_token_id"]

    def login_qr_contact(contact: str) -> dict[str, str]:
        channel = "email" if "@" in contact else "sms"
        ch = client.post(
            "/auth/qr/challenge",
            json={
                "qr_token_id": qr_token_id,
                "asset_id": "ASSET-CAL-A",
                "contact": contact,
                "channel": channel,
            },
        )
        assert ch.status_code == 200, ch.text
        ch_json = ch.json()
        ver = client.post(
            "/auth/qr/verify",
            json={
                "challenge_id": ch_json["challenge_id"],
                "otp_code": ch_json["debug_otp"],
                "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
            },
        )
        assert ver.status_code == 200, ver.text
        return {"Authorization": f"Bearer {ver.json()['access_token']}"}

    # Seed filter units on ASSET-CAL-A and ASSET-CAL-B
    assert (
        client.post(
            "/admin/assets/ASSET-CAL-A/filter-units",
            headers=admin_headers,
            json={
                "unit_id": "FU-CAL-A1",
                "unit_name": "Carbon Vessel A",
                "technology_type": "Activated_Carbon",
                "head_type": "AUTOMATIC",
                "auto_head_recommended_schedule": "WEEKLY",
                "auto_head_configured_schedule": "BI_WEEKLY",
                "auto_head_last_checked_at": (clock() - timedelta(days=20)).isoformat(),
                "rated_capacity_m3": 1000.0,
                "nominal_flow_rate_m3h": 2.0,
            },
        ).status_code
        == 200
    )
    assert (
        client.post(
            "/admin/assets/ASSET-CAL-B/filter-units",
            headers=admin_headers,
            json={
                "unit_id": "FU-CAL-B1",
                "unit_name": "Sand Vessel B",
                "technology_type": "Sand_Multimedia",
                "head_type": "MANUAL",
                "rated_capacity_m3": 1000.0,
                "nominal_flow_rate_m3h": 2.0,
            },
        ).status_code
        == 200
    )

    return client, clock, admin_headers, get_tech_headers, login_qr_contact


def test_calendar_aggregates_tech_hours_operator_volume_backwash_and_offline_capture_dates() -> None:
    client, clock, admin_headers, get_tech_headers, login_qr_contact = _setup_calendar_env()
    op_headers = login_qr_contact("+254711000111")

    # Day 1 (2026-12-01): Operator logs baseline volume 100.0 m³ on ASSET-CAL-A
    assert (
        client.post(
            "/assets/ASSET-CAL-A/volume-captures",
            headers=op_headers,
            json={
                "idempotency_key": "cal-vol-1",
                "filter_unit_id": "FU-CAL-A1",
                "photo_uri": "content://purveyor/cal_v1.jpg",
                "confirmed_volume_m3": 100.0,
                "captured_at_device": clock().isoformat(),
                "monotonic_elapsed_ms": 10_000,
            },
        ).status_code
        == 200
    )

    # Day 1 (2026-12-01): Operator logs backwash + auto-head check on ASSET-CAL-A
    assert (
        client.post(
            "/assets/ASSET-CAL-A/filter-units/FU-CAL-A1/backwash",
            headers=op_headers,
            json={
                "cycle_type": "AUTO_HEAD_CHECK",
                "observed_auto_schedule": "BI_WEEKLY",
                "notes": "Verified valve display",
            },
        ).status_code
        == 200
    )

    # Advance server clock to Day 5 (2026-12-05), then sync OFFLINE events captured on Day 2 (2026-12-02)!
    day2_ts = datetime(2026, 12, 2, 10, 0, 0, tzinfo=timezone.utc)
    clock.advance(days=4)  # Server is now 2026-12-05T08:00:00Z

    # Offline-queued camera volume capture taken on 2026-12-02 (+42.0 m³ over 26h)
    cap_offline = client.post(
        "/assets/ASSET-CAL-A/volume-captures",
        headers=get_tech_headers(refresh=True),
        json={
            "idempotency_key": "cal-vol-offline-day2",
            "filter_unit_id": "FU-CAL-A1",
            "photo_uri": "content://purveyor/cal_v2_offline.jpg",
            "confirmed_volume_m3": 142.0,
            "captured_at_device": day2_ts.isoformat(),
            "monotonic_elapsed_ms": 10_000 + 26 * 3_600_000,
            "is_offline_queued": True,
        },
    )
    assert cap_offline.status_code == 200, cap_offline.text

    # Offline-queued Completed Job Card worked on 2026-12-02 (2.5 hrs active, billable total > 0)
    jc_resp = client.post(
        "/job-cards",
        headers=get_tech_headers(),
        json={
            "id": "jc-cal-day2",
            "job_card_no": "PJC-CAL-202",
            "asset_id": "ASSET-CAL-A",
            "client_name": "Nairobi Bottlers",
            "erpnext_customer_id": "CUST-NBL",
            "site_name": "Plant A",
            "site_location": "Industrial Area",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "status": "Completed",
            "timer_sessions": [
                {
                    "started_at": day2_ts.isoformat(),
                    "active_ms": int(2.5 * 3_600_000),
                    "break_ms": int(0.5 * 3_600_000),
                    "monotonic_elapsed_ms": int(3.0 * 3_600_000),
                }
            ],
            "work_done_items": [
                {
                    "id": "w1",
                    "description": "RO Membrane Inspection",
                    "qty": 1.0,
                    "unit_rate": 150.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "parts_used": [],
            "billing_config": {
                "hourly_labor_rate": 100.0,
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 50.0,
            },
            "technician_signoff": {
                "technician_name": "Calendar Tech",
                "signed_at": day2_ts.isoformat(),
                "signature_hash": "sig-tech-cal",
            },
            "client_signoff": {
                "client_name": "Manager A",
                "company": "Nairobi Bottlers",
                "position_title": "Ops Lead",
                "signed_at": day2_ts.isoformat(),
                "signature_hash": "sig-client-cal",
            },
            "idempotency_key": "jc-cal-day2-idem",
            "device_timestamp": day2_ts.isoformat(),
            "monotonic_elapsed_ms": 99_000_000,
            "is_offline_queued": True,
        },
    )
    assert jc_resp.status_code == 200, jc_resp.text

    # Also log a volume capture on ASSET-CAL-B so we can verify multi-asset Admin vs single-asset Operator scoping
    assert (
        client.post(
            "/assets/ASSET-CAL-B/volume-captures",
            headers=get_tech_headers(),
            json={
                "idempotency_key": "cal-vol-b1",
                "filter_unit_id": "FU-CAL-B1",
                "photo_uri": "content://purveyor/cal_b1.jpg",
                "confirmed_volume_m3": 500.0,
                "captured_at_device": clock().isoformat(),
                "monotonic_elapsed_ms": 120_000_000,
            },
        ).status_code
        == 200
    )

    # 1. Admin calendar query across 2026-12-01..2026-12-05 sees both assets & billing totals
    admin_cal = client.get(
        "/api/ops/calendar-summary?start_date=2026-12-01&end_date=2026-12-05",
        headers=admin_headers,
    )
    assert admin_cal.status_code == 200, admin_cal.text
    cal = admin_cal.json()
    assert cal["viewer_role"] == "Admin"
    assert cal["billing_visible"] is True

    by_date = {d["date"]: d for d in cal["day_summaries"]}
    # Day 1 rollup: 1 volume capture (baseline), 1 auto-head check verified
    assert by_date["2026-12-01"]["operator_volume_logs_count"] == 1
    assert by_date["2026-12-01"]["auto_head_checks_completed"] == 1

    # Day 2 rollup: OFFLINE capture (+42.0 m³) and OFFLINE Job Card (2.5 hrs active) plotted on 2026-12-02!
    day2_summary = by_date["2026-12-02"]
    assert day2_summary["tech_jobs_completed_count"] == 1
    assert day2_summary["total_tech_active_hours"] == 2.5
    assert day2_summary["operator_volume_logs_count"] == 1
    assert day2_summary["total_delta_volume_m3"] == 42.0

    day2_events = cal["events_by_date"]["2026-12-02"]
    jc_ev = next(e for e in day2_events if e["event_category"] == "TECH_JOB_CARD")
    vol_ev = next(e for e in day2_events if e["event_category"] == "OPERATOR_VOLUME_CAPTURE")
    assert jc_ev["sync_flag"] == "Offline_Synced"
    assert vol_ev["sync_flag"] == "Offline_Synced"
    # Admin sees billable total: 2.5h*100 + 50 transport + 150 work = 450.0
    assert jc_ev["billable_total"] == 450.0

    # Admin sees both ASSET-CAL-A and ASSET-CAL-B
    admin_assets = {e["asset_id"] for e in cal["events"]}
    assert "ASSET-CAL-A" in admin_assets
    assert "ASSET-CAL-B" in admin_assets

    # 2. QR-scoped Operator token for ASSET-CAL-A:
    #    - Strictly isolated to ASSET-CAL-A
    #    - Rejects cross-asset query (?asset_id=ASSET-CAL-B -> 403)
    #    - Redacts billable_total (None)
    fresh_op_headers = login_qr_contact("+254711000111")
    forbidden = client.get(
        "/api/ops/calendar-summary?start_date=2026-12-01&end_date=2026-12-05&asset_id=ASSET-CAL-B",
        headers=fresh_op_headers,
    )
    assert forbidden.status_code == 403
    assert forbidden.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    op_cal_resp = client.get(
        "/api/ops/calendar-summary?start_date=2026-12-01&end_date=2026-12-05",
        headers=fresh_op_headers,
    )
    assert op_cal_resp.status_code == 200, op_cal_resp.text
    op_cal = op_cal_resp.json()
    assert op_cal["scoped_asset_id"] == "ASSET-CAL-A"
    assert op_cal["billing_visible"] is False
    assert all(e["asset_id"] == "ASSET-CAL-A" for e in op_cal["events"])
    assert all(e["billable_total"] is None for e in op_cal["events"])

    # Client Signer also gets single-asset view with billable_total redacted
    client_headers = login_qr_contact("clienta@example.com")
    cli_cal = client.get(
        "/api/ops/calendar-summary?start_date=2026-12-01&end_date=2026-12-05",
        headers=client_headers,
    ).json()
    assert cli_cal["billing_visible"] is False
    assert all(e["asset_id"] == "ASSET-CAL-A" for e in cli_cal["events"])
    assert all(e["billable_total"] is None for e in cli_cal["events"])
