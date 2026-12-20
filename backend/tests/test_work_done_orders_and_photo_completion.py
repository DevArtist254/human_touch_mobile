from __future__ import annotations

from datetime import datetime, timezone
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
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_env(tmp_path: Path) -> dict:
    clock = MutableClock(datetime(2026, 12, 13, 8, 0, 0, tzinfo=timezone.utc))
    photos_dir = tmp_path / "photos"
    photos_dir.mkdir(parents=True, exist_ok=True)
    cfg = AuthConfig(
        admin_api_key="test-admin-key",
        inventory_manager_api_key="test-inv-key",
        expose_debug_otp=True,
        access_token_ttl_seconds=14400,
        database_path=str(tmp_path / "work_done_test.db"),
        photos_dir=str(photos_dir),
    )
    db = PurveyorDatabase(str(tmp_path / "work_done_test.db"))
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}

    app.state.service.register_technician("tech-wd-01", "kevin.wd", "Kevin Wasonga", "StrongPassword!123")
    reg = client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-WD-PIXEL",
            "device_label": "Pixel 8 Field",
            "assigned_technician": "tech-wd-01",
            "app_version": "1.9.0",
        },
    )
    assert reg.status_code == 200, reg.text
    approve = client.post("/admin/devices/DEV-WD-PIXEL/approve", headers=admin_headers)
    assert approve.status_code == 200, approve.text

    login = client.post(
        "/auth/technician/login",
        json={
            "username": "kevin.wd",
            "password": "StrongPassword!123",
            "device_id": "DEV-WD-PIXEL",
            "device_timestamp": clock.current.isoformat(),
            "location": {
                "lat": -1.2921,
                "lng": 36.8219,
                "accuracy_m": 10.0,
                "is_mock_location": False,
            },
        },
    )
    assert login.status_code == 200, login.text
    tech_headers = {
        "Authorization": f"Bearer {login.json()['access_token']}",
        "X-Device-Id": "DEV-WD-PIXEL",
    }

    qr_reg = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "RO-WD-01",
            "site_name": "Limuru Bottling Plant",
            "site_lat": -1.1060,
            "site_lng": 36.6430,
            "geofence_radius_m": 200.0,
            "allowed_contacts": [
                {
                    "contact_name": "Mary Operator",
                    "phone": "+254700000222",
                    "role": "Operator",
                }
            ],
        },
    )
    assert qr_reg.status_code == 200, qr_reg.text
    qr_token_id = qr_reg.json()["qr_token_id"]

    otp_req = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-WD-01",
            "contact": "+254700000222",
            "channel": "sms",
        },
    )
    assert otp_req.status_code == 200, otp_req.text
    otp_verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": otp_req.json()["challenge_id"],
            "otp_code": otp_req.json()["debug_otp"],
            "location": {
                "lat": -1.1060,
                "lng": 36.6430,
                "accuracy_m": 8.0,
                "is_mock_location": False,
            },
        },
    )
    assert otp_verify.status_code == 200, otp_verify.text
    op_headers = {"Authorization": f"Bearer {otp_verify.json()['access_token']}"}

    dispatch_resp = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-WD-2026-001",
            "asset_id": "RO-WD-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru, Kiambu",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive",
            "assigned_technician": "tech-wd-01",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_billed_amount": 2000.0,
            },
        },
    )
    assert dispatch_resp.status_code == 200, dispatch_resp.text
    job_card_id = dispatch_resp.json()["job_card"]["id"]

    return {
        "clock": clock,
        "client": client,
        "admin_headers": admin_headers,
        "tech_headers": tech_headers,
        "op_headers": op_headers,
        "job_card_id": job_card_id,
    }


def test_pre_departure_baseline_work_done_lock_and_read_only_guards(tmp_path: Path) -> None:
    env = _setup_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]
    job_card_id = env["job_card_id"]

    # 1. Technician CANNOT stage pre-departure baseline work/prices
    tech_stage = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/baseline",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-base-tech-try",
            "title": "Unauthorized Baseline",
            "qty": 1.0,
            "unit_rate": 5000.0,
        },
    )
    assert tech_stage.status_code == 403
    assert tech_stage.json()["error_code"] == "WORK_DONE_PRICE_EDIT_FORBIDDEN"

    # 2. Dashboard Admin stages a baseline Work Done item & can update while DRAFT
    stage_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/baseline",
        headers=admin_headers,
        json={
            "idempotency_key": "wd-base-1",
            "title": "RO Membrane CIP Flush",
            "description": "Acid & alkaline CIP cycle",
            "category": "RO Plant",
            "service_item_code": "SVC-CIP",
            "qty": 1.0,
            "unit_rate": 8500.0,
            "coverage_type": "Billable",
        },
    )
    assert stage_resp.status_code == 200, stage_resp.text
    item_id = stage_resp.json()["work_done_item"]["work_item_id"]
    assert stage_resp.json()["work_done_item"]["lock_state"] == "DRAFT"

    edit_draft = client.patch(
        f"/api/ops/job-cards/{job_card_id}/work-done/{item_id}",
        headers=admin_headers,
        json={"unit_rate": 9000.0},
    )
    assert edit_draft.status_code == 200
    assert edit_draft.json()["work_done_item"]["unit_rate"] == 9000.0

    # 3. Technician confirms Pre-Site Checklist -> locks baseline LOCKED_READ_ONLY + emits WORK_DONE_LOCKED
    lock_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/lock-pre-departure",
        headers=tech_headers,
        json={
            "idempotency_key": f"lock-wd-{job_card_id}",
            "confirmed_by_name": "Kevin Wasonga",
        },
    )
    assert lock_resp.status_code == 200, lock_resp.text
    assert lock_resp.json()["pre_departure_locked"] is True
    assert lock_resp.json()["work_done_items"][0]["lock_state"] == "LOCKED_READ_ONLY"

    # 4. Subsequent edits/deletes on locked baseline fail for BOTH Technician and Admin
    tech_edit = client.patch(
        f"/api/ops/job-cards/{job_card_id}/work-done/{item_id}",
        headers=tech_headers,
        json={"unit_rate": 100.0},
    )
    assert tech_edit.status_code == 403
    assert tech_edit.json()["error_code"] == "WORK_DONE_PRICE_EDIT_FORBIDDEN"

    tech_scope_edit = client.patch(
        f"/api/ops/job-cards/{job_card_id}/work-done/{item_id}",
        headers=tech_headers,
        json={"qty": 5.0},
    )
    assert tech_scope_edit.status_code == 409
    assert tech_scope_edit.json()["error_code"] == "WORK_DONE_LOCKED_READ_ONLY"

    admin_edit_locked = client.patch(
        f"/api/ops/job-cards/{job_card_id}/work-done/{item_id}",
        headers=admin_headers,
        json={"unit_rate": 12000.0},
    )
    assert admin_edit_locked.status_code == 409
    assert admin_edit_locked.json()["error_code"] == "WORK_DONE_LOCKED_READ_ONLY"

    admin_delete_locked = client.delete(
        f"/api/ops/job-cards/{job_card_id}/work-done/{item_id}",
        headers=admin_headers,
    )
    assert admin_delete_locked.status_code == 409

    # 5. Verify WORK_DONE_LOCKED card emitted in #asset-RO-WD-01
    msgs_resp = client.get("/api/ops/chat/messages?channel_id=asset-RO-WD-01", headers=admin_headers)
    assert msgs_resp.status_code == 200, msgs_resp.text
    kinds = [m["message_kind"] for m in msgs_resp.json()["messages"]]
    assert "WORK_DONE_LOCKED" in kinds


def test_additional_work_order_dashboard_pricing_and_mobile_price_rejection(tmp_path: Path) -> None:
    env = _setup_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]
    job_card_id = env["job_card_id"]

    # 1. Technician attempting to include price on additional work order is REJECTED (403)
    bad_req = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-add-tamper",
            "title": "Replace High Pressure Hose",
            "qty": 1.0,
            "unit_rate": 4500.0,
        },
    )
    assert bad_req.status_code == 403
    assert bad_req.json()["error_code"] == "WORK_DONE_PRICE_EDIT_FORBIDDEN"

    # 2. Valid Technician request (no price, with evidence photo) -> PENDING_APPROVAL, unit_rate=None
    add_req = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-add-1",
            "title": "Rewire Booster Pump Pressure Switch",
            "description": "Corroded terminal block discovered on site",
            "category": "Electrical",
            "qty": 1.0,
            "request_evidence_photo_id": "att-evidence-01",
        },
    )
    assert add_req.status_code == 200, add_req.text
    add_item = add_req.json()["work_done_item"]
    assert add_item["origin_type"] == "ADDITIONAL_WORK_ORDER"
    assert add_item["approval_status"] == "PENDING_APPROVAL"
    # Technician response strips unit_rate & line_total
    assert "unit_rate" not in add_item
    assert "line_total" not in add_item

    # 3. Technician CANNOT approve or price own work order
    tech_approve = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{add_item['work_item_id']}/approve",
        headers=tech_headers,
        json={"approved_unit_rate": 6000.0},
    )
    assert tech_approve.status_code == 403
    assert tech_approve.json()["error_code"] == "WORK_DONE_APPROVAL_FORBIDDEN"

    # 4. Technician CANNOT mark PENDING_APPROVAL work order complete (even WITH photo!)
    complete_unapproved = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{add_item['work_item_id']}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-comp-unapproved",
            "completion_photo_id": "att-after-001",
        },
    )
    assert complete_unapproved.status_code == 409
    assert complete_unapproved.json()["error_code"] == "WORK_DONE_NOT_APPROVED"

    # 5. Admin approves & sets authoritative price (KES 6,500) -> APPROVED + WORK_DONE_ORDER_APPROVED card
    appr_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{add_item['work_item_id']}/approve",
        headers=admin_headers,
        json={
            "approved_unit_rate": 6500.0,
            "coverage_type": "Billable",
            "approved_by_admin_id": "admin-01",
            "approved_by_name": "Ops Supervisor Jane",
        },
    )
    assert appr_resp.status_code == 200, appr_resp.text
    approved = appr_resp.json()["work_done_item"]
    assert approved["approval_status"] == "APPROVED"
    assert approved["unit_rate"] == 6500.0
    assert approved["line_total"] == 6500.0
    # Not yet photo-completed, so billable work_done_total is still 0.0
    assert appr_resp.json()["summary"]["work_done_billable_total"] == 0.0


def test_photo_gated_completion_updates_gallery_chat_redaction_billing_and_erpnext_invoice(tmp_path: Path) -> None:
    env = _setup_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]
    op_headers = env["op_headers"]
    job_card_id = env["job_card_id"]

    # Stage 1 baseline item (KES 9,000) & lock on Pre-Site Checklist
    b1 = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/baseline",
        headers=admin_headers,
        json={
            "idempotency_key": "wd-base-comp-1",
            "title": "RO Membrane CIP Flush",
            "service_item_code": "SVC-CIP",
            "qty": 1.0,
            "unit_rate": 9000.0,
            "coverage_type": "Billable",
        },
    ).json()["work_done_item"]
    client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/lock-pre-departure",
        headers=tech_headers,
        json={"idempotency_key": "lock-comp-1", "confirmed_by_name": "Kevin Wasonga"},
    )

    # Request 2 additional orders: one Billable (6500), one Warranty (4000)
    a_bill = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/additional",
        headers=tech_headers,
        json={"idempotency_key": "wd-add-bill", "title": "Replace Pressure Switch", "qty": 1.0},
    ).json()["work_done_item"]
    a_warr = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/additional",
        headers=tech_headers,
        json={"idempotency_key": "wd-add-warr", "title": "Reseat Warranty Pump Seal", "qty": 1.0},
    ).json()["work_done_item"]

    client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{a_bill['work_item_id']}/approve",
        headers=admin_headers,
        json={"approved_unit_rate": 6500.0, "coverage_type": "Billable"},
    )
    client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{a_warr['work_item_id']}/approve",
        headers=admin_headers,
        json={"approved_unit_rate": 4000.0, "coverage_type": "Warranty"},
    )

    # 1. Completing WITHOUT a photo MUST FAIL (422 COMPLETION_PHOTO_REQUIRED)
    no_photo = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{b1['work_item_id']}/complete",
        headers=tech_headers,
        json={"idempotency_key": "wd-comp-nophoto", "completion_photo_id": ""},
    )
    assert no_photo.status_code == 422
    assert no_photo.json()["error_code"] == "COMPLETION_PHOTO_REQUIRED"

    # 2. Completing WITH photo succeeds, indexes in Job Card gallery, updates billing, emits chat card
    c1 = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{b1['work_item_id']}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-comp-b1",
            "completion_photo_id": "att-cip-done-01",
            "completion_photo_local_uri": "content://purveyor/after/cip.jpg",
            "completion_photo_remote_url": "https://backend.devartist.art/media/cip.jpg",
            "completed_monotonic_ms": 120_000,
        },
    )
    assert c1.status_code == 200, c1.text
    assert c1.json()["work_done_item"]["completion_status"] == "COMPLETED"
    assert c1.json()["attachment"]["photo_tag"] == "After_Work"
    # Technician response redacts work_done_billable_total; Admin verifies authoritative KES total
    assert "work_done_billable_total" not in c1.json()["summary"]
    admin_wd1 = client.get(f"/api/ops/job-cards/{job_card_id}/work-done", headers=admin_headers).json()
    assert admin_wd1["work_done_billable_total"] == 9000.0

    c2 = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{a_bill['work_item_id']}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-comp-abill",
            "completion_photo_id": "att-switch-done-02",
            "completion_photo_remote_url": "https://backend.devartist.art/media/switch.jpg",
        },
    )
    assert c2.status_code == 200
    assert "work_done_billable_total" not in c2.json()["summary"]
    admin_wd2 = client.get(f"/api/ops/job-cards/{job_card_id}/work-done", headers=admin_headers).json()
    assert admin_wd2["work_done_billable_total"] == 15500.0

    c3 = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{a_warr['work_item_id']}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-comp-awarr",
            "completion_photo_id": "att-warr-done-03",
            "completion_photo_remote_url": "https://backend.devartist.art/media/warr.jpg",
        },
    )
    assert c3.status_code == 200
    admin_wd3 = client.get(f"/api/ops/job-cards/{job_card_id}/work-done", headers=admin_headers).json()
    # Warranty stays excluded from billable total (15500), rolls into covered total (4000)
    assert admin_wd3["work_done_billable_total"] == 15500.0
    assert admin_wd3["work_done_covered_total"] == 4000.0
    # Grand total = Transport (2000) + Billable Work Done (15500) = 17500 KES
    assert admin_wd3["cost_breakdown"]["grand_total"] == 17500.0

    # 3. Verify gallery contains all 3 After_Work completion photos
    gallery_resp = client.get(
        f"/api/ops/job-cards/{job_card_id}/attachments",
        headers=admin_headers,
    )
    assert gallery_resp.status_code == 200, gallery_resp.text
    att_ids = {a["attachment_id"] for a in gallery_resp.json()["attachments"]}
    assert {"att-cip-done-01", "att-switch-done-02", "att-warr-done-03"}.issubset(att_ids)

    # 4. Verify QR-scoped Operator sees WORK_DONE_PHOTO_COMPLETED with thumbnail, NO prices / KES!
    op_msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-WD-01", headers=op_headers)
    assert op_msgs.status_code == 200, op_msgs.text
    completed_cards = [
        m for m in op_msgs.json()["messages"] if m["message_kind"] == "WORK_DONE_PHOTO_COMPLETED"
    ]
    assert len(completed_cards) == 3
    for card in completed_cards:
        assert card["attachment_url"]
        assert "KES" not in card["body_text"]
        assert "unit_rate" not in card["structured_payload"]
        assert "line_total" not in card["structured_payload"]
        assert card["structured_payload"]["completion_status"] == "COMPLETED"

    # 5. Complete Job Card & verify ERPNext Draft Sales Invoice (docstatus=0) includes ONLY completed billable items
    submit_resp = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "id": job_card_id,
            "idempotency_key": f"submit-wd-{job_card_id}",
            "job_card_no": "JC-WD-2026-001",
            "asset_id": "RO-WD-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru, Kiambu",
            "system_type": "RO Plant",
            "status": "Completed",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_billed_amount": 2000.0,
            },
            "technician_signoff": {
                "technician_name": "Kevin Wasonga",
                "signed_at": datetime.now(timezone.utc).isoformat(),
                "signature_hash": "tech-sig-wd",
            },
            "client_signoff": {
                "client_name": "Plant Manager",
                "company": "Highlands Dairy Ltd",
                "position_title": "Manager",
                "signed_at": datetime.now(timezone.utc).isoformat(),
                "signature_hash": "client-sig-wd",
            },
            "device_timestamp": datetime.now(timezone.utc).isoformat(),
            "monotonic_elapsed_ms": 240_000,
        },
    )
    assert submit_resp.status_code == 200, submit_resp.text
    assert submit_resp.json()["sales_invoice"] is None
    admin_detail = client.get(f"/job-cards/{job_card_id}", headers=admin_headers).json()
    invoice_rec = admin_detail["sales_invoice"]
    assert invoice_rec is not None
    invoice = invoice_rec["payload"]
    assert invoice["docstatus"] == 0
    item_names = [i["item_name"] for i in invoice["items"]]
    assert "RO Membrane CIP Flush" in item_names
    assert "Replace Pressure Switch" in item_names
    assert "Reseat Warranty Pump Seal" not in item_names
    assert invoice["grand_total"] == 17500.0

    # 6. Admin reset endpoint resets completed job back to Assigned and clears progress/work/invoices
    reset_resp = client.post(
        "/api/admin/job-cards/reset",
        headers=admin_headers,
        json={"clear_work_done_and_parts": True},
    )
    assert reset_resp.status_code == 200, reset_resp.text
    reset_body = reset_resp.json()
    assert reset_body["reset_count"] >= 1
    reset_jc = next(j for j in reset_body["job_cards"] if j["id"] == job_card_id)
    assert reset_jc["status"] == "Assigned"
    assert reset_jc["timer_sessions"] == []
    assert reset_jc["travel_milestones"] == []
    assert reset_jc["technician_signoff"] is None
    assert reset_jc["client_signoff"] is None
    assert reset_jc["erpnext_sales_invoice_id"] is None
    assert reset_jc["work_done_summary"]["work_done_items"] == []
    assert reset_jc["work_done_summary"]["pre_departure_work_done_locked"] is False


def test_admin_delete_job_card_removes_job_and_child_records_and_enforces_admin_auth(tmp_path: Path) -> None:
    env = _setup_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]
    op_headers = env["op_headers"]
    job_card_id = env["job_card_id"]

    # Seed baseline work done, lock it, complete with photo, and submit Draft Sales Invoice
    stage_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/baseline",
        headers=admin_headers,
        json={
            "idempotency_key": "wd-del-base-1",
            "title": "Pressure Vessel Integrity Check",
            "category": "Inspection",
            "qty": 1.0,
            "uom": "Job",
            "unit_rate": 5000.0,
            "coverage_type": "Billable",
        },
    )
    assert stage_resp.status_code == 200, stage_resp.text
    work_item_id = stage_resp.json()["work_done_item"]["work_item_id"]

    lock_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/lock-pre-departure",
        headers=tech_headers,
        json={"idempotency_key": "wd-del-lock-01"},
    )
    assert lock_resp.status_code == 200, lock_resp.text

    comp_resp = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}/complete",
        headers=tech_headers,
        json={
            "idempotency_key": "wd-del-photo-01",
            "completion_photo_id": "att-del-photo-01",
            "completion_photo_remote_url": "https://backend.devartist.art/media/del-photo.jpg",
        },
    )
    assert comp_resp.status_code == 200, comp_resp.text

    submit_resp = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "id": job_card_id,
            "idempotency_key": f"submit-del-{job_card_id}",
            "job_card_no": "JC-WD-2026-001",
            "asset_id": "RO-WD-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru, Kiambu",
            "system_type": "RO Plant",
            "status": "Completed",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_billed_amount": 2000.0,
            },
            "technician_signoff": {
                "technician_name": "Kevin Wasonga",
                "signed_at": datetime.now(timezone.utc).isoformat(),
                "signature_hash": "tech-sig-del",
            },
            "client_signoff": {
                "client_name": "Plant Manager",
                "company": "Highlands Dairy Ltd",
                "position_title": "Manager",
                "signed_at": datetime.now(timezone.utc).isoformat(),
                "signature_hash": "client-sig-del",
            },
            "device_timestamp": datetime.now(timezone.utc).isoformat(),
            "monotonic_elapsed_ms": 180_000,
        },
    )
    assert submit_resp.status_code == 200, submit_resp.text
    assert submit_resp.json()["sales_invoice"] is None
    assert client.get(f"/job-cards/{job_card_id}", headers=admin_headers).json()["sales_invoice"] is not None

    # 1. Non-admin (missing key or technician bearer token) is rejected
    unauth = client.delete(f"/api/admin/job-cards/{job_card_id}")
    assert unauth.status_code in (401, 403)
    tech_del = client.delete(f"/api/admin/job-cards/{job_card_id}", headers=tech_headers)
    assert tech_del.status_code in (401, 403)

    # 2. Admin can delete the Job Card cleanly despite child work-done, attachments, chat & invoice rows
    del_resp = client.delete(f"/api/admin/job-cards/{job_card_id}", headers=admin_headers)
    assert del_resp.status_code == 200, del_resp.text
    body = del_resp.json()
    assert body["deleted"] is True
    assert body["job_card_id"] == job_card_id
    assert body["job_card_no"] == "JC-WD-2026-001"
    assert body["cleared_child_records"]["job_work_done_items"] == 1
    assert body["cleared_child_records"]["erpnext_sales_invoices"] == 1
    assert body["cleared_child_records"]["unlinked_job_attachments"] == 1

    # 3. Job Card is no longer returned in list or detail, and repeat delete returns 404
    list_resp = client.get("/api/admin/job-cards", headers=admin_headers)
    assert list_resp.status_code == 200
    assert all(j["id"] != job_card_id for j in list_resp.json()["job_cards"])

    detail_resp = client.get(f"/job-cards/{job_card_id}", headers=tech_headers)
    assert detail_resp.status_code == 404

    repeat_del = client.delete(f"/api/admin/job-cards/{job_card_id}", headers=admin_headers)
    assert repeat_del.status_code == 404

    # 4. Shared ASSET chat channel remains accessible, removes stale job Engine cards,
    # and contains a clear Engine update noting the Job Card was deleted.
    assert body["channel_scope"] == "ASSET"
    assert body["channel_deleted"] is False
    assert body["channel_update_message"] is not None
    assert "deleted" in body["channel_update_message"]["body_text"].lower()

    op_msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-WD-01", headers=op_headers)
    assert op_msgs.status_code == 200, op_msgs.text
    messages = op_msgs.json()["messages"]
    assert len(messages) >= 1
    assert any(
        m["message_kind"] == "JOB_CARD_EVENT"
        and m.get("structured_payload", {}).get("deleted") is True
        and m.get("structured_payload", {}).get("job_card_no") == "JC-WD-2026-001"
        and m.get("job_card_id") is None
        for m in messages
    ), f"Expected deletion update in asset channel, got: {messages}"
    assert not any(
        m.get("sender_type") == "ENGINE_PROGRAM" and m.get("job_card_id") == job_card_id
        for m in messages
    ), "Stale automated engine cards for deleted Job Card should be removed from asset channel"


