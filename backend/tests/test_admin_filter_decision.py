"""Tests for Combined Filter-Change Decision & System Admin Prompting Service."""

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


def _setup_client():
    clock = MutableClock(datetime(2026, 12, 1, 8, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(database_path=":memory:", admin_api_key="test-admin-key")
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)

    admin_headers = {"X-Admin-Key": "test-admin-key"}
    # Register approved technician & device
    app.state.service.register_technician("tech_001", "tech_001", "Field Tech 001", "secret123")
    reg_resp = client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-ADMIN-TEST-01",
            "device_label": "Pixel 9 Field",
            "assigned_technician": "tech_001",
            "app_version": "1.3.0",
            "approve_immediately": True,
        },
    )
    assert reg_resp.status_code == 200
    approve_resp = client.post("/admin/devices/DEV-ADMIN-TEST-01/approve", headers=admin_headers)
    assert approve_resp.status_code == 200

    login_resp = client.post(
        "/auth/technician/login",
        json={
            "username": "tech_001",
            "password": "secret123",
            "device_id": "DEV-ADMIN-TEST-01",
            "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
        },
    )
    assert login_resp.status_code == 200
    tokens = login_resp.json()

    def get_tech_headers(refresh: bool = False) -> dict[str, str]:
        nonlocal tokens
        if refresh:
            r = client.post(
                "/auth/refresh",
                json={
                    "refresh_token": tokens["refresh_token"],
                    "device_id": "DEV-ADMIN-TEST-01",
                    "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
                },
            )
            assert r.status_code == 200, r.text
            tokens = r.json()
        return {
            "Authorization": f"Bearer {tokens['access_token']}",
            "X-Device-Id": "DEV-ADMIN-TEST-01",
        }

    return client, clock, admin_headers, get_tech_headers


def test_volume_and_backwash_recovery_separates_routine_backwash_from_filter_change_prompt() -> None:
    client, clock, admin_headers, get_tech_headers = _setup_client()

    # 1. Sand_Multimedia vessel with plenty of RUL (1000 m³) and backwash threshold 60 m³
    r = client.post(
        "/admin/assets/RO-DECISION-01/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-SAND-01",
            "unit_name": "Multimedia Sand Vessel",
            "media_type": "Quartz Sand",
            "technology_type": "Sand_Multimedia",
            "head_type": "MANUAL",
            "rated_capacity_m3": 1000.0,
            "backwash_volume_threshold_m3": 60.0,
            "bed_volume_m3": 0.4,
            "nominal_flow_rate_m3h": 2.0,
            "max_turbidity_ntu": 1.0,
            "replacement_part_item_code": "PART-SAND-25KG",
        },
    )
    assert r.status_code == 200

    # Baseline capture at 100 m³
    cap1 = client.post(
        "/assets/RO-DECISION-01/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "dec-cap-1",
            "filter_unit_id": "FU-SAND-01",
            "photo_uri": "content://purveyor/cap1.jpg",
            "confirmed_volume_m3": 100.0,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 10_000,
        },
    )
    assert cap1.status_code == 200

    # +40 hours, +70 m³ treated (exceeds 60 m³ backwash limit, but 930 m³ RUL remains & recovery is HEALTHY)
    clock.advance(hours=40)
    cap2 = client.post(
        "/assets/RO-DECISION-01/volume-captures",
        headers=get_tech_headers(refresh=True),
        json={
            "idempotency_key": "dec-cap-2",
            "filter_unit_id": "FU-SAND-01",
            "photo_uri": "content://purveyor/cap2.jpg",
            "confirmed_volume_m3": 170.0,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 10_000 + 40 * 3_600_000,
        },
    )
    assert cap2.status_code == 200
    body2 = cap2.json()
    decision2 = body2["admin_decisions"][0]
    assert decision2["decision_action"] == "PERFORM_BACKWASH_OR_MAINTENANCE"
    assert decision2["should_replace_filter"] is False
    # Must NOT generate a full media replacement prompt when routine backwash suffices!
    assert body2["admin_prompts_triggered"] == []

    # 2. Now perform backwash, but post-maintenance recovery FAILS (PRI < 0.35 -> IRREVERSIBLE_EXHAUSTION)
    clock.advance(hours=1)
    bw_resp = client.post(
        "/assets/RO-DECISION-01/filter-units/FU-SAND-01/backwash",
        headers=get_tech_headers(refresh=True),
        json={
            "cycle_type": "BACKWASH",
            "pre_flow_m3h": 1.2,
            "post_flow_m3h": 1.25,  # barely recovered towards 2.0 m³/h nominal
            "pre_delta_p_bar": 1.4,
            "post_delta_p_bar": 1.35,  # differential pressure stayed high
            "pre_turbidity_ntu": 1.6,
            "post_turbidity_ntu": 1.5,  # still above 1.0 NTU limit
            "notes": "Channeling / media fouling suspected",
        },
    )
    assert bw_resp.status_code == 200
    bw_data = bw_resp.json()
    assert bw_data["filter_unit"]["recovery_status"] == "IRREVERSIBLE_EXHAUSTION"
    assert bw_data["filter_unit"]["backwash_cycle_count"] == 1
    assert bw_data["decision"]["decision_action"] == "REPLACE_FILTER"
    assert bw_data["decision"]["should_replace_filter"] is True

    prompts = bw_data["decision"]["created_prompts"]
    assert len(prompts) == 1
    prompt = prompts[0]
    assert prompt["prompt_reason"] == "FILTER_CHANGE_DUE"
    assert prompt["severity"] == "CRITICAL"
    assert prompt["quick_action_type"] == "CREATE_REPLACEMENT_JOB_CARD"
    assert prompt["evidence_snapshot"]["latest_pri_score"] < 0.35
    assert prompt["evidence_snapshot"]["backwash_cycle_count"] == 1
    assert prompt["evidence_snapshot"]["volume_m3"] == 170.0
    assert prompt["evidence_snapshot"]["estimated_rul_m3"] == 930.0

    # 3. One-click Admin action -> Create Filter Replacement Job Card + ERPNext stock check
    jc_resp = client.post(
        f"/admin/prompts/{prompt['prompt_id']}/create-replacement-job-card",
        headers=admin_headers,
        json={
            "assigned_technician": "tech_001",
            "client_name": "Nairobi Bottlers Ltd",
            "erpnext_customer_id": "CUST-NBL-01",
            "site_location": "Industrial Area",
        },
    )
    assert jc_resp.status_code == 200
    jc_data = jc_resp.json()
    assert jc_data["prompt"]["status"] == "JOB_CARD_CREATED"
    assert jc_data["job_card"]["job_type"] == "Filter Replacement"
    assert jc_data["job_card"]["parts_used"][0]["erpnext_item_code"] == "PART-SAND-25KG"
    assert jc_data["erpnext_stock_check"]["item_code"] == "PART-SAND-25KG"

    # 4. Non-backwashable consumable Sediment_Cartridge hitting terminal ΔP immediately prompts FILTER_CHANGE_DUE
    r_sed = client.post(
        "/admin/assets/RO-DECISION-01/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-SED-CART",
            "unit_name": "5-Micron PP Cartridge",
            "media_type": "PP Cartridge",
            "technology_type": "Sediment_Cartridge",
            "head_type": "MANUAL",
            "rated_capacity_m3": 400.0,
            "max_delta_p_bar": 1.5,
            "replacement_part_item_code": "PART-PP-5M",
        },
    )
    assert r_sed.status_code == 200
    cap_sed = client.post(
        "/assets/RO-DECISION-01/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "sed-dp-cap",
            "filter_unit_id": "FU-SED-CART",
            "photo_uri": "content://purveyor/sed_dp.jpg",
            "confirmed_volume_m3": 15.0,
            "delta_p_bar": 1.65,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 200_000_000,
        },
    )
    assert cap_sed.status_code == 200
    sed_dec = cap_sed.json()["admin_decisions"][0]
    assert sed_dec["decision_action"] == "REPLACE_FILTER"
    assert sed_dec["created_prompts"][0]["prompt_reason"] == "FILTER_CHANGE_DUE"


def test_auto_head_weekly_biweekly_mismatch_and_overdue_check_prompt_admin() -> None:
    client, clock, admin_headers, _ = _setup_client()

    # Auto-head softener: recommended WEEKLY, configured BI_WEEKLY, last checked 16 days ago
    sixteen_days_ago = (clock() - timedelta(days=16)).isoformat()
    r = client.post(
        "/admin/assets/RO-AUTO-02/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-SOFT-AUTO",
            "unit_name": "Duplex Water Softener",
            "media_type": "Cation Resin",
            "technology_type": "Water_Softener",
            "head_type": "AUTOMATIC",
            "auto_head_recommended_schedule": "WEEKLY",
            "auto_head_configured_schedule": "BI_WEEKLY",
            "auto_head_last_checked_at": sixteen_days_ago,
            "auto_head_check_interval_days": 14,
            "rated_capacity_m3": 1200.0,
        },
    )
    assert r.status_code == 200

    eval_resp = client.post(
        "/admin/filter-decision/evaluate?unit_id=FU-SOFT-AUTO",
        headers=admin_headers,
    )
    assert eval_resp.status_code == 200
    ev = eval_resp.json()
    reasons = {p["prompt_reason"] for p in ev["created_prompts"]}
    assert "AUTO_HEAD_SETTING_MISMATCH" in reasons
    assert "AUTO_HEAD_CHECK_OVERDUE" in reasons
    for p in ev["created_prompts"]:
        assert p["head_type"] == "AUTOMATIC"
        assert p["quick_action_type"] == "REVIEW_AUTO_HEAD_SCHEDULE"


def test_admin_prompt_deduplication_throttles_unchanged_status_and_escalates_on_material_change() -> None:
    client, clock, admin_headers, get_tech_headers = _setup_client()

    r = client.post(
        "/admin/assets/RO-DEDUP-03/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-CARB-DEDUP",
            "unit_name": "Activated Carbon Vessel",
            "media_type": "GAC",
            "technology_type": "Activated_Carbon",
            "head_type": "AUTOMATIC",
            "auto_head_recommended_schedule": "WEEKLY",
            "auto_head_configured_schedule": "BI_WEEKLY",
            "auto_head_last_checked_at": clock().isoformat(),
            "rated_capacity_m3": 500.0,
            "backwash_volume_threshold_m3": 100.0,
            "nominal_flow_rate_m3h": 2.0,
        },
    )
    assert r.status_code == 200

    # First evaluation creates 1 AUTO_HEAD_SETTING_MISMATCH (WARNING)
    eval1 = client.post(
        "/admin/filter-decision/evaluate?unit_id=FU-CARB-DEDUP",
        headers=admin_headers,
    ).json()
    assert len(eval1["created_prompts"]) == 1
    assert eval1["created_prompts"][0]["severity"] == "WARNING"
    prompt_id = eval1["created_prompts"][0]["prompt_id"]

    # Second evaluation with NO material change -> deduplicated!
    eval2 = client.post(
        "/admin/filter-decision/evaluate?unit_id=FU-CARB-DEDUP",
        headers=admin_headers,
    ).json()
    assert eval2["created_prompts"] == []
    assert eval2["updated_prompts"] == []
    assert "AUTO_HEAD_SETTING_MISMATCH" in eval2["deduplicated_reasons"]

    # Verify DB still has only 1 prompt with occurrence_count == 1
    prompts_list = client.get("/admin/prompts?filter_unit_id=FU-CARB-DEDUP", headers=admin_headers).json()["prompts"]
    assert len(prompts_list) == 1
    assert prompts_list[0]["occurrence_count"] == 1

    # Now ingest volume captures causing >= 20% flow loss -> severity escalates WARNING -> CRITICAL in-place!
    client.post(
        "/assets/RO-DEDUP-03/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "dedup-cap-1",
            "filter_unit_id": "FU-CARB-DEDUP",
            "photo_uri": "content://purveyor/d1.jpg",
            "confirmed_volume_m3": 10.0,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 5_000,
        },
    )
    clock.advance(hours=10)
    cap_drop = client.post(
        "/assets/RO-DEDUP-03/volume-captures",
        headers=get_tech_headers(refresh=True),
        json={
            "idempotency_key": "dedup-cap-2",
            "filter_unit_id": "FU-CARB-DEDUP",
            "photo_uri": "content://purveyor/d2.jpg",
            "confirmed_volume_m3": 24.0,  # +14 m³ in 10h = 1.4 m³/h (30% flow loss vs 2.0 nominal)
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 5_000 + 10 * 3_600_000,
        },
    )
    assert cap_drop.status_code == 200
    mismatch_prompts = [
        p
        for p in client.get("/admin/prompts?filter_unit_id=FU-CARB-DEDUP", headers=admin_headers).json()["prompts"]
        if p["prompt_reason"] == "AUTO_HEAD_SETTING_MISMATCH"
    ]
    assert len(mismatch_prompts) == 1  # still 1 deduplicated prompt, escalated in place!
    assert mismatch_prompts[0]["prompt_id"] == prompt_id
    assert mismatch_prompts[0]["severity"] == "CRITICAL"
    assert mismatch_prompts[0]["occurrence_count"] == 2

    # Meter anomaly (negative delta without rollover) triggers METER_OR_FLOW_ANOMALY prompt
    clock.advance(hours=2)
    cap_neg = client.post(
        "/assets/RO-DEDUP-03/volume-captures",
        headers=get_tech_headers(refresh=True),
        json={
            "idempotency_key": "dedup-cap-neg",
            "filter_unit_id": "FU-CARB-DEDUP",
            "photo_uri": "content://purveyor/d_neg.jpg",
            "confirmed_volume_m3": 12.0,  # lower than 24.0 without rollover
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 5_000 + 12 * 3_600_000,
        },
    )
    assert cap_neg.status_code == 200
    anomaly_prompts = [
        p
        for p in cap_neg.json()["admin_prompts_triggered"]
        if p["prompt_reason"] == "METER_OR_FLOW_ANOMALY"
    ]
    assert len(anomaly_prompts) == 1
    assert anomaly_prompts[0]["quick_action_type"] == "INSPECT_METER_READING"


def test_admin_prompt_client_decline_feedback_and_next_reminder() -> None:
    client, clock, admin_headers, get_tech_headers = _setup_client()

    # Register a sediment cartridge and log a terminal ΔP capture to trigger FILTER_CHANGE_DUE
    reg = client.post(
        "/admin/assets/RO-CLIENT-FB-01/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-FB-CART",
            "unit_name": "20-inch Jumbo Sediment 5u",
            "media_type": "PP Cartridge",
            "technology_type": "Sediment_Cartridge",
            "head_type": "MANUAL",
            "rated_capacity_m3": 100.0,
            "max_delta_p_bar": 1.5,
            "replacement_part_item_code": "FLT-SED-20J-5U",
        },
    )
    assert reg.status_code == 200

    cap = client.post(
        "/assets/RO-CLIENT-FB-01/volume-captures",
        headers=get_tech_headers(),
        json={
            "idempotency_key": "fb-cap-1",
            "filter_unit_id": "FU-FB-CART",
            "photo_uri": "content://purveyor/fb1.jpg",
            "confirmed_volume_m3": 95.0,
            "delta_p_bar": 1.65,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 5_000,
        },
    )
    assert cap.status_code == 200

    ev = client.post("/admin/filter-decision/evaluate?asset_id=RO-CLIENT-FB-01", headers=admin_headers)
    assert ev.status_code == 200
    prompts = ev.json()["open_prompts"]
    assert len(prompts) == 1
    prompt_id = prompts[0]["prompt_id"]

    # Client declines service for now; admin logs feedback and schedules a reminder 10 days later
    next_rem = (clock() + timedelta(days=10)).isoformat()
    patch = client.patch(
        f"/admin/prompts/{prompt_id}/status",
        headers=admin_headers,
        json={
            "status": "ACKNOWLEDGED",
            "follow_up_outcome": "CLIENT_DECLINED_SERVICE",
            "client_feedback": "Client says budget is approved next month; plant output still acceptable.",
            "next_reminder_at": next_rem,
            "contact_name": "Peter Mwangi",
            "contact_phone": "+254722110099",
            "assigned_to": "Faith Wambui",
            "post_follow_up_card": True,
        },
    )
    assert patch.status_code == 200
    body = patch.json()
    updated = body["prompt"]
    assert updated["status"] == "ACKNOWLEDGED"
    assert updated["follow_up_outcome"] == "CLIENT_DECLINED_SERVICE"
    assert "budget is approved next month" in updated["client_feedback"]
    assert updated["next_reminder_at"].startswith(next_rem[:10])
    assert updated["contact_name"] == "Peter Mwangi"
    assert len(updated["feedback_history"]) == 1
    assert body["chat_message"]["message_kind"] == "FOLLOW_UP_CALL_CARD"

    # GET /admin/prompts includes summary with declined_or_deferred_count = 1
    listing = client.get("/admin/prompts?asset_id=RO-CLIENT-FB-01", headers=admin_headers)
    assert listing.status_code == 200
    assert listing.json()["summary"]["declined_or_deferred_count"] == 1
    assert listing.json()["summary"]["reminders_due_count"] == 0

    # Calendar summary plots the reminder callback on the target reminder date
    rem_date = next_rem[:10]
    cal = client.get(
        "/api/ops/calendar-summary",
        params={"start_date": rem_date, "end_date": rem_date, "asset_id": "RO-CLIENT-FB-01"},
        headers=admin_headers,
    )
    assert cal.status_code == 200
    titles = [e["title"] for e in cal.json()["events"]]
    assert any("Follow-Up Reminder" in t for t in titles)

