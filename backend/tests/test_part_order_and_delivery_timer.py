"""End-to-end tests for Locked Pre-Departure Part Order, Approval Delivery Timer & Job Card Billing."""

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
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_env(tmp_path: Path):
    clock = MutableClock(datetime(2026, 12, 13, 8, 0, 0, tzinfo=timezone.utc))
    photos_dir = tmp_path / "photos"
    photos_dir.mkdir(parents=True, exist_ok=True)
    cfg = AuthConfig(
        admin_api_key="test-admin-key",
        inventory_manager_api_key="test-inv-key",
        expose_debug_otp=True,
        access_token_ttl_seconds=14400,
        database_path=str(tmp_path / "part_order_test.db"),
        photos_dir=str(photos_dir),
    )
    db = PurveyorDatabase(str(tmp_path / "part_order_test.db"))
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}
    inv_headers = {"X-Inventory-Manager-Key": "test-inv-key"}

    app.state.service.register_technician("tech-01", "mwangi", "Daniel Mwangi", "pass1234")
    reg = client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-TECH-01",
            "device_label": "Samsung Tab Active5",
            "assigned_technician": "tech-01",
            "app_version": "1.6.0",
        },
    )
    assert reg.status_code == 200, reg.text
    approve = client.post("/admin/devices/DEV-TECH-01/approve", headers=admin_headers)
    assert approve.status_code == 200, approve.text
    login = client.post(
        "/auth/technician/login",
        json={
            "username": "mwangi",
            "password": "pass1234",
            "device_id": "DEV-TECH-01",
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
        "X-Device-Id": "DEV-TECH-01",
    }

    qr_reg = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "RO-LIMURU-01",
            "site_name": "Highlands Dairy Limuru",
            "site_lat": -1.1060,
            "site_lng": 36.6430,
            "geofence_radius_m": 150.0,
            "allowed_contacts": [
                {
                    "contact_name": "Grace Operator",
                    "phone": "+254700000111",
                    "role": "Operator",
                }
            ],
        },
    )
    assert qr_reg.status_code == 200, qr_reg.text
    qr_token_id = qr_reg.json()["qr_token_id"]

    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-PO-200",
            "asset_id": "RO-LIMURU-01",
            "client_name": "Highlands Dairy Ltd",
            "site_name": "Highlands Dairy Limuru",
            "site_location": "Limuru",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "assigned_technician": "tech-01",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_billed_amount": 2000.0,
                "transport_min_amount": 1500.0,
                "transport_max_amount": 3000.0,
            },
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    job_card_id = dispatch.json()["job_card"]["id"]

    return {
        "clock": clock,
        "client": client,
        "admin_headers": admin_headers,
        "inv_headers": inv_headers,
        "tech_headers": tech_headers,
        "job_card_id": job_card_id,
        "qr_token_id": qr_token_id,
    }


def test_pre_departure_parts_become_read_only_after_checklist_lock(tmp_path: Path):
    env = _setup_env(tmp_path)
    client = env["client"]
    tech_headers = env["tech_headers"]
    jc_id = env["job_card_id"]

    # 1. Price below ERPNext price is rejected (422)
    below_erp = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/baseline",
        headers=tech_headers,
        json={
            "idempotency_key": "stage-below-erp-1",
            "erpnext_item_code": "MEM-4040-BW",
            "item_name": "4040 RO Membrane",
            "qty": 1,
            "uom": "Nos",
            "erp_unit_price": 18000.0,
            "dashboard_unit_price": 15000.0,
        },
    )
    assert below_erp.status_code == 422, below_erp.text
    assert below_erp.json()["error_code"] == "CONSUMABLE_PRICE_BELOW_ERP"

    # 2. Stage valid baseline part & verify editable while DRAFT
    staged = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/baseline",
        headers=tech_headers,
        json={
            "idempotency_key": "stage-base-1",
            "erpnext_item_code": "CART-PP-5M",
            "item_name": "20-inch PP Sediment Cartridge",
            "qty": 2,
            "uom": "Nos",
            "erp_unit_price": 1200.0,
            "dashboard_unit_price": 1500.0,
        },
    )
    assert staged.status_code == 200, staged.text
    line = staged.json()["part_order_item"]
    line_id = line["part_order_line_id"]
    assert line["origin_type"] == "PRE_DEPARTURE_BASELINE"
    assert line["lock_state"] == "DRAFT"
    assert line["approval_status"] == "NOT_REQUIRED"
    assert line["line_subtotal"] == 3000.0

    edited = client.patch(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}",
        headers=tech_headers,
        json={"qty": 3},
    )
    assert edited.status_code == 200, edited.text
    assert edited.json()["part_order_item"]["qty"] == 3.0
    assert edited.json()["part_order_item"]["line_subtotal"] == 4500.0

    # 3. Confirm Pre-Site Checklist -> locks baseline parts read-only & emits PART_ORDER_LOCKED card
    lock_resp = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/lock-pre-departure",
        headers=tech_headers,
        json={
            "idempotency_key": "lock-pre-dep-001",
            "confirmed_by_name": "Daniel Mwangi",
            "monotonic_elapsed_ms": 5000,
        },
    )
    assert lock_resp.status_code == 200, lock_resp.text
    body = lock_resp.json()
    assert body["pre_departure_locked"] is True
    assert len(body["baseline_items"]) == 1
    assert body["baseline_items"][0]["lock_state"] == "LOCKED_READ_ONLY"
    assert body["chat_message"]["message_kind"] == "PART_ORDER_LOCKED"

    # 4. Subsequent PATCH, PUT, DELETE, and new baseline POST must fail with 409 PART_ORDER_LOCKED_READ_ONLY
    patch_after = client.patch(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}",
        headers=tech_headers,
        json={"qty": 5},
    )
    assert patch_after.status_code == 409
    assert patch_after.json()["error_code"] == "PART_ORDER_LOCKED_READ_ONLY"

    put_after = client.put(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}",
        headers=tech_headers,
        json={"qty": 5},
    )
    assert put_after.status_code == 409
    assert put_after.json()["error_code"] == "PART_ORDER_LOCKED_READ_ONLY"

    del_after = client.delete(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}",
        headers=tech_headers,
    )
    assert del_after.status_code == 409
    assert del_after.json()["error_code"] == "PART_ORDER_LOCKED_READ_ONLY"

    stage_after = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/baseline",
        headers=tech_headers,
        json={
            "idempotency_key": "stage-after-lock",
            "erpnext_item_code": "ORING-4040",
            "item_name": "Vessel O-Ring",
            "qty": 1,
            "erp_unit_price": 500.0,
            "dashboard_unit_price": 600.0,
        },
    )
    assert stage_after.status_code == 409
    assert stage_after.json()["error_code"] == "PART_ORDER_LOCKED_READ_ONLY"


def test_additional_part_approval_geo_gated_delivery_timer_billing_and_erpnext_invoice(tmp_path: Path):
    env = _setup_env(tmp_path)
    clock = env["clock"]
    client = env["client"]
    tech_headers = env["tech_headers"]
    inv_headers = env["inv_headers"]
    admin_headers = env["admin_headers"]
    jc_id = env["job_card_id"]

    # Lock pre-departure first
    assert client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/lock-pre-departure",
        headers=tech_headers,
        json={"idempotency_key": "lock-1", "confirmed_by_name": "Daniel Mwangi"},
    ).status_code == 200

    # 1. Request an additional BILLABLE part + an additional WARRANTY part
    req_billable = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "add-part-billable-1",
            "erpnext_item_code": "PUMP-SEAL-CR5",
            "item_name": "Grundfos CR5 Mechanical Seal",
            "qty": 2,
            "uom": "Nos",
            "erp_unit_price": 4000.0,
            "dashboard_unit_price": 4500.0,
            "is_billable": True,
            "coverage_type": "Billable",
            "photo_attachment_id": "att-seal-leak-01",
        },
    )
    assert req_billable.status_code == 200, req_billable.text
    billable_line = req_billable.json()["part_order_item"]
    billable_id = billable_line["part_order_line_id"]
    assert billable_line["origin_type"] == "ADDITIONAL_REQUESTED"
    assert billable_line["approval_status"] == "PENDING_APPROVAL"

    req_warranty = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "add-part-warranty-1",
            "erpnext_item_code": "VALVE-SOL-24V",
            "item_name": "24V Solenoid Valve",
            "qty": 1,
            "uom": "Nos",
            "erp_unit_price": 3200.0,
            "dashboard_unit_price": 3500.0,
            "is_billable": True,
            "coverage_type": "Warranty",
        },
    )
    assert req_warranty.status_code == 200, req_warranty.text
    warranty_id = req_warranty.json()["part_order_item"]["part_order_line_id"]

    # Pending parts must NOT yet appear in Job Card billable total
    summary_before = client.get(f"/api/ops/job-cards/{jc_id}/part-orders", headers=tech_headers).json()
    assert summary_before["cost_breakdown"].get("additional_parts_billable_total", 0.0) == 0.0

    # Technician cannot self-approve -> 403
    self_approve = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{billable_id}/approve",
        headers=tech_headers,
        json={"idempotency_key": "self-appr-1"},
    )
    assert self_approve.status_code == 403
    assert self_approve.json()["error_code"] == "PART_APPROVAL_FORBIDDEN"

    # 2. Inventory Manager approves billable additional part -> starts RUNNING_TO_SITE timer (FLAT_PLUS_PER_HOUR)
    appr_billable = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{billable_id}/approve",
        headers=inv_headers,
        json={
            "idempotency_key": "inv-approve-billable-1",
            "approved_by_id": "inv-mgr-faith",
            "approved_by_name": "Faith Inventory",
            "started_monotonic_ms": 100_000,
            "delivery_pricing_mode": "FLAT_PLUS_PER_HOUR",
            "delivery_base_fee": 500.0,
            "delivery_rate": 1200.0,
        },
    )
    assert appr_billable.status_code == 200, appr_billable.text
    appr_data = appr_billable.json()
    assert appr_data["part_order_item"]["approval_status"] == "APPROVED"
    timer = appr_data["delivery_timer"]
    timer_id = timer["delivery_timer_id"]
    assert timer["timer_status"] == "RUNNING_TO_SITE"
    assert timer["site_geo_matched"] is False
    assert appr_data["chat_message"]["message_kind"] == "ADDITIONAL_PART_APPROVED"
    # 2 * 4500 = KES 9,000 immediately added to additional_parts_billable_total
    assert appr_data["cost_breakdown"]["additional_parts_billable_total"] == 9000.0
    assert appr_data["cost_breakdown"]["delivery_billable_amount"] == 0.0

    # Approve Warranty additional part (FIXED_FEE delivery = 0) -> covered total tracked, billable unchanged
    appr_warr = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{warranty_id}/approve",
        headers=inv_headers,
        json={
            "idempotency_key": "inv-approve-warranty-1",
            "started_monotonic_ms": 105_000,
            "delivery_pricing_mode": "FIXED_FEE",
            "delivery_rate": 0.0,
        },
    )
    assert appr_warr.status_code == 200, appr_warr.text
    assert appr_warr.json()["cost_breakdown"]["additional_parts_billable_total"] == 9000.0
    assert appr_warr.json()["cost_breakdown"]["additional_parts_covered_total"] == 3500.0

    # Advance 90 minutes (5,400,000 ms) while courier is en route
    clock.current += timedelta(minutes=90)

    # 3a. Attempting to stop delivery timer 900m away from site MUST fail (409) & stay RUNNING_TO_SITE
    far_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "stop-far-1",
            "arrived_monotonic_ms": 5_500_000,
            "lat": -1.1140,  # ~890m south of Limuru site
            "lng": 36.6430,
            "accuracy_m": 12.0,
            "is_mock_location": False,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
        },
    )
    assert far_stop.status_code == 409, far_stop.text
    assert far_stop.json()["error_code"] == "DELIVERY_STOP_GEO_GATE_BLOCKED"
    assert far_stop.json()["details"]["timer_status"] == "RUNNING_TO_SITE"

    # 3b. Attempting to stop with spoofed/mock GPS at exact site coordinates MUST fail (409)
    mock_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "stop-mock-1",
            "arrived_monotonic_ms": 5_500_000,
            "lat": -1.1060,
            "lng": 36.6430,
            "accuracy_m": 8.0,
            "is_mock_location": True,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
        },
    )
    assert mock_stop.status_code == 409, mock_stop.text
    assert mock_stop.json()["error_code"] == "DELIVERY_STOP_GEO_GATE_BLOCKED"

    # 3c. Attempting to stop with poor GPS accuracy (650m > max 500m) MUST fail (409)
    poor_acc_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "stop-poor-acc-1",
            "arrived_monotonic_ms": 5_500_000,
            "lat": -1.1060,
            "lng": 36.6430,
            "accuracy_m": 650.0,
            "is_mock_location": False,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
        },
    )
    assert poor_acc_stop.status_code == 409, poor_acc_stop.text
    assert poor_acc_stop.json()["error_code"] == "DELIVERY_STOP_GEO_GATE_BLOCKED"

    # 4. Valid site arrival inside geofence stops timer, computes 1.5hr fee (500 + 1.5*1200 = 2300),
    #    updates Job Card grand_total, and posts ADDITIONAL_PART_ARRIVED card
    valid_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "stop-valid-1",
            "arrived_monotonic_ms": 5_500_000,  # 5,400,000 ms = 1.5 hours
            "lat": -1.1062,
            "lng": 36.6431,
            "accuracy_m": 12.0,
            "is_mock_location": False,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
        },
    )
    assert valid_stop.status_code == 200, valid_stop.text
    stop_data = valid_stop.json()
    assert stop_data["delivery_timer"]["timer_status"] == "ARRIVED_AT_SITE"
    assert stop_data["delivery_timer"]["site_geo_matched"] is True
    assert stop_data["delivery_timer"]["elapsed_delivery_ms"] == 5_400_000
    # Technician response redacts delivery fee & non-transport billing totals
    assert "delivery_billable_amount" not in stop_data["delivery_timer"]
    assert "grand_total" not in stop_data["cost_breakdown"]
    assert stop_data["chat_message"]["message_kind"] == "ADDITIONAL_PART_ARRIVED"

    # Admin inspects authoritative part order & delivery fee totals
    admin_po = client.get(f"/api/ops/job-cards/{jc_id}/part-orders", headers=admin_headers).json()
    arrived_timer = next(t for t in admin_po["delivery_timers"] if t["delivery_timer_id"] == timer_id)
    assert arrived_timer["delivery_billable_amount"] == 2300.0
    assert admin_po["cost_breakdown"]["additional_parts_billable_total"] == 9000.0
    assert admin_po["cost_breakdown"]["delivery_billable_amount"] == 2300.0
    # Transport (2000) + Additional Parts (9000) + Delivery Fee (2300) = 13,300
    assert admin_po["cost_breakdown"]["grand_total"] == 13300.0

    # 5. Complete Job Card and verify ERPNext Draft Sales Invoice (docstatus == 0) includes
    #    both the approved billable additional part AND SVC-PART-DELIVERY fee (excluding Warranty part)
    submit_jc = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "id": jc_id,
            "idempotency_key": "submit-jc-po-200",
            "job_card_no": "JC-PO-200",
            "asset_id": "RO-LIMURU-01",
            "erpnext_customer_id": "CUST-HIGHLANDS-01",
            "client_name": "Highlands Dairy Ltd",
            "site_name": "Highlands Dairy Limuru",
            "site_location": "Limuru",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "assigned_technician": "tech-01",
            "status": "Completed",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_billed_amount": 2000.0,
                "transport_min_amount": 1500.0,
                "transport_max_amount": 3000.0,
            },
            "timer_sessions": [
                {
                    "started_at": (clock.current - timedelta(hours=1)).isoformat(),
                    "submitted_at": clock.current.isoformat(),
                    "active_ms": 3_600_000,
                    "monotonic_elapsed_ms": 3_600_000,
                }
            ],
            "work_done": [],
            "parts_used": [],
            "client_signoff": {
                "client_name": "John Manager",
                "company": "Highlands Dairy Ltd",
                "client_role": "Plant Manager",
                "signature_hash": "sig-hash-highlands-001",
                "signed_at": clock.current.isoformat(),
                "privacy_mode_active": True,
            },
        },
    )
    assert submit_jc.status_code == 200, submit_jc.text
    # Technician gets redacted response (transport preserved, invoice & non-transport totals hidden)
    assert submit_jc.json()["sales_invoice"] is None
    assert submit_jc.json()["job_card"]["cost_breakdown"]["transport_total"] == 2000.0
    assert "grand_total" not in submit_jc.json()["job_card"]["cost_breakdown"]

    # Admin fetches full Job Card & Draft Sales Invoice
    admin_detail = client.get(f"/job-cards/{jc_id}", headers=admin_headers).json()
    cb = admin_detail["job_card"]["cost_breakdown"]
    # Labor (3500) + Transport (2000) + Additional Parts (9000) + Delivery Fee (2300) = 16,800
    assert cb["time_on_site_total"] == 3500.0
    assert cb["transport_total"] == 2000.0
    assert cb["additional_parts_billable_total"] == 9000.0
    assert cb["delivery_billable_amount"] == 2300.0
    assert cb["grand_total"] == 16800.0

    sales_invoice_rec = admin_detail["sales_invoice"]
    assert sales_invoice_rec is not None
    invoice = sales_invoice_rec["payload"]
    assert invoice["docstatus"] == 0
    item_codes = [item["item_code"] for item in invoice["items"]]
    assert "PUMP-SEAL-CR5" in item_codes
    assert "SVC-PART-DELIVERY" in item_codes
    assert "VALVE-SOL-24V" not in item_codes  # Warranty additional part excluded from invoice
    assert invoice["grand_total"] == 16800.0

    # 6. Verify QR-scoped Operator chat view redacts prices & delivery fees from PART cards
    otp_req = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": env["qr_token_id"],
            "asset_id": "RO-LIMURU-01",
            "contact": "+254700000111",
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
                "accuracy_m": 10.0,
                "is_mock_location": False,
            },
        },
    )
    assert otp_verify.status_code == 200, otp_verify.text
    op_headers = {"Authorization": f"Bearer {otp_verify.json()['access_token']}"}
    msgs_resp = client.get(
        "/api/ops/chat/messages?channel_id=asset-RO-LIMURU-01",
        headers=op_headers,
    )
    assert msgs_resp.status_code == 200, msgs_resp.text
    msgs = msgs_resp.json()["messages"]
    arrived_msgs = [m for m in msgs if m["message_kind"] == "ADDITIONAL_PART_ARRIVED"]
    assert len(arrived_msgs) == 1
    arrived_msg = arrived_msgs[0]
    assert "delivery_billable_amount" not in arrived_msg["structured_payload"]
    assert "additional_parts_billable_total" not in arrived_msg["structured_payload"]
    assert "grand_total" not in arrived_msg["structured_payload"]
    assert "2,300" not in arrived_msg["body_text"]
    assert "KES" not in arrived_msg["body_text"]

    # Admin still sees full unredacted payload
    admin_msgs = client.get(
        "/api/ops/chat/messages?channel_id=asset-RO-LIMURU-01",
        headers=admin_headers,
    ).json()["messages"]
    admin_arrived = [m for m in admin_msgs if m["message_kind"] == "ADDITIONAL_PART_ARRIVED"][0]
    assert admin_arrived["structured_payload"]["delivery_billable_amount"] == 2300.0


def test_idempotency_and_admin_geo_override_for_delivery_timer(tmp_path: Path):
    env = _setup_env(tmp_path)
    clock = env["clock"]
    client = env["client"]
    tech_headers = env["tech_headers"]
    inv_headers = env["inv_headers"]
    admin_headers = env["admin_headers"]
    jc_id = env["job_card_id"]

    # Duplicate additional part requests with same idempotency key return exact same line
    r1 = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-add-001",
            "erpnext_item_code": "PRESSURE-GAUGE-10B",
            "item_name": "10 Bar Glycerine Pressure Gauge",
            "qty": 1,
            "erp_unit_price": 1800.0,
            "dashboard_unit_price": 2200.0,
        },
    )
    r2 = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-add-001",
            "erpnext_item_code": "PRESSURE-GAUGE-10B",
            "item_name": "10 Bar Glycerine Pressure Gauge",
            "qty": 1,
            "erp_unit_price": 1800.0,
            "dashboard_unit_price": 2200.0,
        },
    )
    assert r1.status_code == 200 and r2.status_code == 200
    assert r1.json()["part_order_item"]["part_order_line_id"] == r2.json()["part_order_item"]["part_order_line_id"]
    assert r2.json()["deduplicated"] is True

    line_id = r1.json()["part_order_item"]["part_order_line_id"]

    # Approve with PER_HOUR = 1800, then replay approval -> deduplicated
    a1 = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}/approve",
        headers=inv_headers,
        json={
            "idempotency_key": "idem-appr-001",
            "started_monotonic_ms": 10_000,
            "delivery_pricing_mode": "PER_HOUR",
            "delivery_rate": 1800.0,
        },
    )
    a2 = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{line_id}/approve",
        headers=inv_headers,
        json={
            "idempotency_key": "idem-appr-001",
            "started_monotonic_ms": 10_000,
            "delivery_pricing_mode": "PER_HOUR",
            "delivery_rate": 1800.0,
        },
    )
    assert a1.status_code == 200 and a2.status_code == 200
    assert a2.json()["deduplicated"] is True
    timer_id = a1.json()["delivery_timer"]["delivery_timer_id"]

    clock.current += timedelta(minutes=30)  # 0.5 hr -> KES 900

    # Admin geo override allows stopping timer when basement plant room blocks GPS
    override_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=admin_headers,
        json={
            "idempotency_key": "idem-arrive-override-001",
            "arrived_monotonic_ms": 1_810_000,  # 1,800,000 ms = 0.5 hr
            "lat": -1.1150,
            "lng": 36.6430,
            "accuracy_m": 85.0,
            "is_mock_location": False,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
            "admin_geo_override": True,
            "geo_override_reason": "Underground plant room blocks GPS; courier confirmed at gate by supervisor.",
            "geo_override_by": "Ops Admin",
        },
    )
    assert override_stop.status_code == 200, override_stop.text
    assert override_stop.json()["delivery_timer"]["timer_status"] == "ARRIVED_AT_SITE"
    assert override_stop.json()["delivery_timer"]["delivery_billable_amount"] == 900.0
    assert override_stop.json()["delivery_timer"]["geo_override_by"] == "Ops Admin"

    # Replaying arrive returns deduplicated response
    replay_stop = client.post(
        f"/api/ops/job-cards/{jc_id}/delivery-timers/{timer_id}/arrive",
        headers=admin_headers,
        json={
            "idempotency_key": "idem-arrive-override-001",
            "arrived_monotonic_ms": 1_810_000,
            "lat": -1.1150,
            "lng": 36.6430,
            "accuracy_m": 85.0,
            "is_mock_location": False,
            "received_by_name": "Daniel Mwangi",
            "received_by_role_or_id": "tech-01",
            "admin_geo_override": True,
            "geo_override_reason": "Underground plant room blocks GPS; courier confirmed at gate by supervisor.",
            "geo_override_by": "Ops Admin",
        },
    )
    assert replay_stop.status_code == 200
    assert replay_stop.json()["deduplicated"] is True


def test_preloaded_baseline_shortfall_auto_triggers_inventory_request(tmp_path: Path):
    env = _setup_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    inv_headers = env["inv_headers"]
    tech_headers = env["tech_headers"]

    # 1. Dispatch a job card with pre-ordered parts (`parts_used`)
    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-PO-SHORTFALL-01",
            "asset_id": "RO-LIMURU-01",
            "client_name": "Highlands Dairy Ltd",
            "site_name": "Highlands Dairy Limuru",
            "site_location": "Limuru",
            "system_type": "RO Plant",
            "job_type": "Filter Replacement",
            "assigned_technician": "tech-01",
            "parts_used": [
                {
                    "erpnext_item_code": "FILT-PP-5U",
                    "item_name": "20\" 5-Micron PP Cartridge",
                    "qty": 4.0,
                    "uom": "Nos",
                    "erp_unit_price": 650.0,
                    "dashboard_unit_price": 900.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                },
                {
                    "erpnext_item_code": "MEM-4040-BW",
                    "item_name": "4040 RO Membrane",
                    "qty": 2.0,
                    "uom": "Nos",
                    "erp_unit_price": 18000.0,
                    "dashboard_unit_price": 22500.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                },
            ],
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    jc_id = dispatch.json()["job_card"]["id"]

    # 2. Pre-departure part order list is preloaded automatically with ordered_qty == qty
    summary_resp = client.get(
        f"/api/ops/job-cards/{jc_id}/part-orders",
        headers=tech_headers,
    )
    assert summary_resp.status_code == 200, summary_resp.text
    summary = summary_resp.json()
    assert summary["pre_departure_locked"] is False
    items = summary["part_order_items"]
    assert len(items) == 2
    by_code = {i["erpnext_item_code"]: i for i in items}
    assert by_code["FILT-PP-5U"]["ordered_qty"] == 4.0
    assert by_code["FILT-PP-5U"]["qty"] == 4.0
    assert by_code["MEM-4040-BW"]["ordered_qty"] == 2.0
    assert by_code["MEM-4040-BW"]["qty"] == 2.0
    # Zero internal pricing exposure to technician
    assert "erp_unit_price" not in by_code["FILT-PP-5U"]
    assert "dashboard_unit_price" not in by_code["FILT-PP-5U"]

    # 3. Technician edits ONLY the quantities (1 cartridge in van instead of 4; 0 membranes instead of 2)
    upd1 = client.patch(
        f"/api/ops/job-cards/{jc_id}/part-orders/{by_code['FILT-PP-5U']['part_order_line_id']}",
        headers=tech_headers,
        json={"qty": 1.0},
    )
    assert upd1.status_code == 200, upd1.text
    assert upd1.json()["part_order_item"]["qty"] == 1.0
    assert upd1.json()["part_order_item"]["ordered_qty"] == 4.0
    assert upd1.json()["part_order_item"]["shortfall_qty"] == 3.0

    upd2 = client.patch(
        f"/api/ops/job-cards/{jc_id}/part-orders/{by_code['MEM-4040-BW']['part_order_line_id']}",
        headers=tech_headers,
        json={"qty": 0.0},
    )
    assert upd2.status_code == 200, upd2.text
    assert upd2.json()["part_order_item"]["qty"] == 0.0
    assert upd2.json()["part_order_item"]["ordered_qty"] == 2.0
    assert upd2.json()["part_order_item"]["shortfall_qty"] == 2.0

    # 4. Confirming Pre-Site Checklist locks baseline AND auto-triggers an Inventory Parts Request for the shortfall
    lock_resp = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/lock-pre-departure",
        headers=tech_headers,
        json={
            "idempotency_key": f"lock-shortfall-{jc_id}",
            "confirmed_by_name": "Daniel Mwangi",
        },
    )
    assert lock_resp.status_code == 200, lock_resp.text
    lock_data = lock_resp.json()
    assert lock_data["pre_departure_locked"] is True
    assert len(lock_data["shortfall_lines"]) == 2
    sf_by_code = {s["erpnext_item_code"]: s for s in lock_data["shortfall_lines"]}
    assert sf_by_code["FILT-PP-5U"]["shortfall_qty"] == 3.0
    assert sf_by_code["MEM-4040-BW"]["shortfall_qty"] == 2.0

    inv_req = lock_data["shortfall_inventory_request"]
    assert inv_req is not None
    assert inv_req["status"] == "Pending_Inventory_Approval"
    inv_lines_by_code = {l["erpnext_item_code"]: l for l in inv_req["lines"]}
    assert inv_lines_by_code["FILT-PP-5U"]["requested_qty"] == 3.0
    assert inv_lines_by_code["MEM-4040-BW"]["requested_qty"] == 2.0
    # Verify unit_rate_hint is stripped from technician lock response
    assert "unit_rate_hint" not in inv_lines_by_code["FILT-PP-5U"]

    # 5. Inventory Manager sees the auto-triggered request & unread notification
    inv_list = client.get(
        f"/api/inventory/requests?job_card_id={jc_id}",
        headers=inv_headers,
    )
    assert inv_list.status_code == 200, inv_list.text
    assert len(inv_list.json()["requests"]) == 1
    assert inv_list.json()["requests"][0]["request_id"] == inv_req["request_id"]

