"""End-to-end backend tests for closed-loop Filter Alert -> Billable Work Done ->
Photo-Gated Technician Completion -> Auto-Cleared Alert & Filter Unit Remediation."""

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


class _FixedClock:
    def __init__(self, now: datetime) -> None:
        self.current = now

    def __call__(self) -> datetime:
        return self.current


def _setup_client(now: datetime) -> tuple[TestClient, PurveyorDatabase, dict[str, str], dict[str, str]]:
    clock = _FixedClock(now)
    cfg = AuthConfig(database_path=":memory:", admin_api_key="admin-test-key")
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "admin-test-key"}

    app.state.service.register_technician(
        "tech-k-wasonga-1176",
        "tech-k-wasonga-1176",
        "K. Wasonga",
        "secret123",
    )
    reg_resp = client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-REMED-01",
            "device_label": "Pixel 9 Field",
            "assigned_technician": "tech-k-wasonga-1176",
            "app_version": "1.4.0",
            "approve_immediately": True,
        },
    )
    assert reg_resp.status_code == 200, reg_resp.text
    approve_resp = client.post("/admin/devices/DEV-REMED-01/approve", headers=admin_headers)
    assert approve_resp.status_code == 200, approve_resp.text

    login_resp = client.post(
        "/auth/technician/login",
        json={
            "username": "tech-k-wasonga-1176",
            "password": "secret123",
            "device_id": "DEV-REMED-01",
            "location": {"lat": -1.1066, "lng": 36.6426, "accuracy_m": 10.0},
        },
    )
    assert login_resp.status_code == 200, login_resp.text
    tech_headers = {
        "Authorization": f"Bearer {login_resp.json()['access_token']}",
        "X-Device-Id": "DEV-REMED-01",
    }
    return client, db, admin_headers, tech_headers


def test_filter_alert_dedup_dispatch_billable_and_auto_clear_on_photo() -> None:
    now = datetime(2026, 12, 26, 10, 0, 0, tzinfo=timezone.utc)
    client, db, admin_headers, tech_headers = _setup_client(now)
    asset_id = "RO-LIMURU-02"
    unit_id = "FU-RO-LIMURU-02-03"

    # 1. Seed an Automatic-Head filter unit whose last check was 15 days ago (interval 7 days -> CRITICAL)
    db.upsert_filter_unit(
        unit_id=unit_id,
        asset_id=asset_id,
        unit_name="FRP 1354 Multimedia Silica Sand Vessel",
        media_type="Sand / Multimedia",
        service_interval_days=180,
        rated_capacity_m3=2400.0,
        backwash_volume_threshold_m3=120.0,
        technology_type="Sand_Multimedia",
        head_type="AUTOMATIC",
        auto_head_check_interval_days=7,
        auto_head_last_checked_at=now - timedelta(days=15),
        replacement_part_item_code="ITEM-FRP-SAND-1354",
    )

    # 2. Evaluate asset -> creates 1 CRITICAL AUTO_HEAD_CHECK_OVERDUE prompt with billable_work_template
    eval_res = client.post(
        "/admin/filter-decision/evaluate",
        params={"asset_id": asset_id},
        headers=admin_headers,
    )
    assert eval_res.status_code == 200, eval_res.text

    prompts_res = client.get(
        "/admin/prompts",
        params={"asset_id": asset_id},
        headers=admin_headers,
    )
    assert prompts_res.status_code == 200, prompts_res.text
    prompts = prompts_res.json()["prompts"]
    assert len(prompts) == 1
    prompt = prompts[0]
    prompt_id = prompt["prompt_id"]
    assert prompt["prompt_reason"] == "AUTO_HEAD_CHECK_OVERDUE"
    assert prompt["severity"] == "CRITICAL"
    assert prompt["status"] == "OPEN"
    tmpl = prompt["billable_work_template"]
    assert tmpl["service_item_code"] == "SVC-AUTOHEAD-CHECK"
    assert tmpl["suggested_rate_kes"] == 3500.0
    assert tmpl["requires_replacement_part"] is False

    # 3. Dispatch a Job Card from Dashboard bundling the alert as a billable KES Work Done item
    dispatch_res = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "asset_id": asset_id,
            "job_card_no": "JC-REMED-001",
            "client_name": "Limuru Bottlers Ltd",
            "erpnext_customer_id": "CUST-LIMURU",
            "site_name": "Limuru Plant",
            "site_location": "Limuru, Kenya",
            "system_type": "RO Plant",
            "job_type": "Auto-Head Inspection & Calibration",
            "urgency": "Critical",
            "assigned_technician": "tech-k-wasonga-1176",
            "work_done_items": [
                {
                    "id": "wdi-alert-01",
                    "description": tmpl["title"],
                    "category": tmpl["category"],
                    "service_item_code": tmpl["service_item_code"],
                    "qty": 1.0,
                    "unit_rate": 4200.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                    "linked_filter_unit_id": unit_id,
                    "linked_prompt_id": prompt_id,
                }
            ],
        },
    )
    assert dispatch_res.status_code == 200, dispatch_res.text
    dispatch_body = dispatch_res.json()
    jc = dispatch_body["job_card"]
    jc_id = jc["id"]
    assert jc["cost_breakdown"]["work_done_billable_total"] == 4200.0
    assert len(dispatch_body["staged_work_done_items"]) == 1
    staged_item = dispatch_body["staged_work_done_items"][0]
    assert staged_item["linked_prompt_id"] == prompt_id
    assert staged_item["linked_filter_unit_id"] == unit_id
    assert len(dispatch_body["linked_prompts"]) == 1
    assert dispatch_body["linked_prompts"][0]["status"] == "JOB_CARD_CREATED"
    assert dispatch_body["linked_prompts"][0]["linked_job_card_id"] == jc_id

    # 4. Re-evaluating asset while JOB_CARD_CREATED must NOT spawn a duplicate OPEN prompt
    re_eval = client.post(
        "/admin/filter-decision/evaluate",
        params={"asset_id": asset_id},
        headers=admin_headers,
    )
    assert re_eval.status_code == 200, re_eval.text
    after_reeval = client.get(
        "/admin/prompts",
        params={"asset_id": asset_id},
        headers=admin_headers,
    ).json()["prompts"]
    assert len(after_reeval) == 1
    assert after_reeval[0]["prompt_id"] == prompt_id
    assert after_reeval[0]["status"] == "JOB_CARD_CREATED"

    # 5. Technician completes the Work Done item with mandatory After-Work photo proof -> auto-clears alert!
    complete_res = client.post(
        f"/api/ops/job-cards/{jc_id}/work-done/{staged_item['work_item_id']}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "complete-alert-wd-01",
            "completion_photo_id": "att-photo-autohead-01",
            "completion_photo_local_uri": "content://purveyor/work/after_autohead.jpg",
            "completed_by_tech_id": "tech-k-wasonga-1176",
            "completed_by_tech_name": "K. Wasonga",
            "observed_auto_head_schedule": "WEEKLY",
            "caption": "Verified clock & weekly backwash valve cycle",
        },
    )
    assert complete_res.status_code == 200, complete_res.text
    comp_body = complete_res.json()
    assert comp_body["work_done_item"]["completion_status"] == "COMPLETED"
    # Zero-pricing privacy: technician response must not leak unit_rate or line_total
    assert "unit_rate" not in comp_body["work_done_item"]
    assert "line_total" not in comp_body["work_done_item"]
    assert comp_body["remediation_action"] == "STAMPED_AUTO_HEAD_LAST_CHECKED"
    assert comp_body["resolved_prompt"]["prompt_id"] == prompt_id
    assert comp_body["resolved_prompt"]["status"] == "RESOLVED"

    # 6. Underlying filter unit was updated and re-evaluating does NOT re-trigger the overdue alert
    unit_after = db.get_filter_unit(unit_id)
    assert unit_after is not None
    assert unit_after["auto_head_configured_schedule"] == "WEEKLY"
    assert unit_after["auto_head_last_checked_at"] is not None

    re_eval_after_fix = client.post(
        "/admin/filter-decision/evaluate",
        params={"asset_id": asset_id},
        headers=admin_headers,
    )
    assert re_eval_after_fix.status_code == 200, re_eval_after_fix.text
    open_prompts_after_fix = [
        p
        for p in client.get("/admin/prompts", params={"asset_id": asset_id}, headers=admin_headers).json()["prompts"]
        if p["status"] != "RESOLVED"
    ]
    assert open_prompts_after_fix == []
