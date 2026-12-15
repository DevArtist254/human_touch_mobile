"""Purveyor Company Policy Tests: Technician Zero Internal Pricing (Transport Exempt).

Verifies two-layer backend enforcement:
1. Technicians NEVER receive non-transport internal Purveyor pricing (hourly labor rates,
   part/ERP/dashboard unit prices, work-done rates, part delivery fees, invoice totals,
   calendar billable totals, chat billing/valuation cards, or ERP billing/invoice endpoints).
2. TRANSPORT EXEMPTION: Technicians STILL see Transport receipt amounts, total receipts,
   approved [transport_min_amount, transport_max_amount] range, and TRANSPORT_COST_UPDATE cards.
3. ADMIN / DASHBOARD: Continues seeing ALL KES pricing & Draft Sales Invoices unredacted,
   and when a Technician submits a zero-priced Job Card from mobile, Backend preserves
   Dashboard-configured rates & prices on the Draft Sales Invoice.
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path
import sys
import pytest
from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.models import AllowedContact, RegisterAssetQrRequest, RegisterDeviceRequest, SubjectType

SITE_LAT = -1.1060
SITE_LNG = 36.6430


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_policy_env(tmp_path: Path):
    clock = MutableClock(datetime(2026, 12, 14, 9, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(
        signing_secret="policy-test-secret-256bit",
        database_path=str(tmp_path / "policy.db"),
        admin_api_key="policy-admin-key",
        inventory_manager_api_key="policy-inv-key",
        expose_debug_otp=True,
    )
    app = create_app(config=cfg, time_provider=clock)
    service = app.state.service
    client = TestClient(app)

    service.register_technician("tech-pol-01", "kevin.p", "Kevin Policy", "TechPass!26")
    service.register_device(
        RegisterDeviceRequest(
            device_id="DEV-POL-01",
            device_label="Pixel Field Unit",
            assigned_technician="tech-pol-01",
            auto_approve=True,
        )
    )
    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr-pol-01",
            asset_id="RO-POLICY-01",
            site_name="Limuru Bottling Plant",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=250.0,
            allowed_contacts=[
                AllowedContact(phone="+254711000999", role=SubjectType.OPERATOR, contact_name="Site Op"),
            ],
        )
    )

    admin_headers = {"X-Admin-Key": "policy-admin-key"}
    inv_headers = {"X-Inventory-Manager-Key": "policy-inv-key"}

    login = client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": "DEV-POL-01"},
        json={
            "username": "kevin.p",
            "password": "TechPass!26",
            "device_id": "DEV-POL-01",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert login.status_code == 200, login.text
    tech_token = login.json()["access_token"]
    tech_headers = {"Authorization": f"Bearer {tech_token}", "X-Device-Id": "DEV-POL-01"}

    # Operator token for verifying Operator still sees ZERO pricing (including transport)
    ch_resp = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": "qr-pol-01", "asset_id": "RO-POLICY-01", "contact": "+254711000999", "channel": "sms"},
    )
    assert ch_resp.status_code == 200, ch_resp.text
    ch = ch_resp.json()
    op_resp = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch["challenge_id"],
            "otp_code": ch["debug_otp"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 8.0, "is_mock_location": False},
        },
    )
    assert op_resp.status_code == 200, op_resp.text
    op_headers = {"Authorization": f"Bearer {op_resp.json()['access_token']}"}

    return client, clock, admin_headers, inv_headers, tech_headers, op_headers


def test_technician_cannot_access_internal_erp_pricing_endpoints_while_admin_can(tmp_path: Path):
    client, _, admin_headers, _, tech_headers, _ = _setup_policy_env(tmp_path)

    # Admin succeeds
    assert client.get("/erp/billing-rates", headers=admin_headers).status_code == 200
    assert client.get("/erp/stock-invoices", headers=admin_headers).status_code == 200

    # Technician strictly blocked (403 INTERNAL_PRICING_FORBIDDEN)
    r_rates = client.get("/erp/billing-rates", headers=tech_headers)
    assert r_rates.status_code == 403
    assert r_rates.json()["error_code"] == "INTERNAL_PRICING_FORBIDDEN"

    r_inv = client.get("/erp/stock-invoices", headers=tech_headers)
    assert r_inv.status_code == 403
    assert r_inv.json()["error_code"] == "INTERNAL_PRICING_FORBIDDEN"


def test_technician_sees_zero_non_transport_pricing_across_all_surfaces_and_preserves_dashboard_invoice(tmp_path: Path):
    client, clock, admin_headers, inv_headers, tech_headers, op_headers = _setup_policy_env(tmp_path)

    # 1. Admin dispatches a priced Job Card with labor rate, parts, work done, and transport range
    disp = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-POL-2026-01",
            "asset_id": "RO-POLICY-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru, Kiambu",
            "assigned_technician": "tech-pol-01",
            "estimated_active_hours": 2.0,
            "billing_config": {
                "currency": "KES",
                "technician_count": 1,
                "technician_multiplier": 1.0,
                "hourly_labor_rate": 4000.0,
                "transport_mode": "ACTUAL_RECEIPT",
                "transport_min_amount": 1500.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 2500.0,
            },
            "work_done_items": [
                {
                    "id": "w-base-1",
                    "description": "High-Pressure Pump Overhaul",
                    "service_item_code": "SVC-PUMP",
                    "qty": 1.0,
                    "work_item_rate": 12000.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "parts_used": [
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "4040 RO Membrane",
                    "qty": 1.0,
                    "erp_unit_price": 28500.0,
                    "dashboard_unit_price": 32000.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert disp.status_code == 200, disp.text
    jc_id = disp.json()["job_card"]["id"]

    # Stage & approve a Work Done baseline + Additional Part Order with delivery fee
    wd_base = client.post(
        f"/api/ops/job-cards/{jc_id}/work-done/baseline",
        headers=admin_headers,
        json={
            "idempotency_key": "pol-wd-base-1",
            "title": "High-Pressure Pump Overhaul",
            "service_item_code": "SVC-PUMP",
            "qty": 1.0,
            "unit_rate": 12000.0,
            "coverage_type": "Billable",
        },
    ).json()["work_done_item"]

    add_part = client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/additional",
        headers=tech_headers,
        json={
            "idempotency_key": "pol-part-add-1",
            "erpnext_item_code": "PUMP-SEAL-01",
            "item_name": "Mechanical Pump Seal",
            "qty": 2.0,
            "uom": "Nos",
            "erp_unit_price": 4000.0,
            "dashboard_unit_price": 4500.0,
            "is_billable": True,
            "coverage_type": "Billable",
        },
    ).json()["part_order_item"]

    client.post(
        f"/api/ops/job-cards/{jc_id}/part-orders/{add_part['part_order_line_id']}/approve",
        headers=inv_headers,
        json={
            "idempotency_key": "pol-part-appr-1",
            "delivery_pricing_mode": "FIXED_FEE",
            "delivery_rate": 1800.0,
            "started_monotonic_ms": 1000,
        },
    )

    # Record a Transport Receipt (KES 2,500) -> MUST remain visible to Technician (Transport Exempt!)
    client.post(
        f"/api/ops/job-cards/{jc_id}/travel/depart",
        headers=tech_headers,
        json={
            "idempotency_key": "pol-dep-1",
            "departed_monotonic_ms": 1000,
            "lat": SITE_LAT - 0.01,
            "lng": SITE_LNG,
            "accuracy_m": 10.0,
        },
    )
    rec_resp = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "pol-rcpt-1",
            "amount": 2500.0,
            "category": "Fuel",
            "note": "Diesel to Limuru",
        },
    )
    assert rec_resp.status_code == 200, rec_resp.text

    # 2. Check GET /job-cards (Technician): ZERO non-transport pricing, Transport preserved
    tech_list = client.get("/job-cards", headers=tech_headers).json()["job_cards"]
    tech_jc = next(j for j in tech_list if j["id"] == jc_id)
    assert "hourly_labor_rate" not in tech_jc["billing_config"]
    assert "technician_multiplier" not in tech_jc["billing_config"]
    assert tech_jc["billing_config"]["transport_min_amount"] == pytest.approx(1500.0)
    assert tech_jc["billing_config"]["transport_max_amount"] == pytest.approx(5000.0)
    assert "grand_total" not in tech_jc["cost_breakdown"]
    assert "time_on_site_total" not in tech_jc["cost_breakdown"]
    assert "parts_billable_total" not in tech_jc["cost_breakdown"]
    assert "work_done_billable_total" not in tech_jc["cost_breakdown"]
    assert tech_jc["cost_breakdown"]["transport_total"] == pytest.approx(2500.0)
    assert "unit_rate" not in tech_jc["work_done_items"][0]
    assert "dashboard_unit_price" not in tech_jc["parts_used"][0]
    assert "erp_unit_price" not in tech_jc["parts_used"][0]
    assert tech_jc["travel_session"]["total_receipts_amount"] == pytest.approx(2500.0)
    assert tech_jc["travel_session"]["receipts"][0]["amount"] == pytest.approx(2500.0)

    # 3. Check Part Orders & Work Done endpoints (Technician vs Admin)
    tech_po = client.get(f"/api/ops/job-cards/{jc_id}/part-orders", headers=tech_headers).json()
    assert "additional_parts_billable_total" not in tech_po
    assert "delivery_billable_amount" not in tech_po
    assert "dashboard_unit_price" not in tech_po["part_order_items"][0]
    assert "delivery_rate" not in tech_po["delivery_timers"][0]

    tech_wd = client.get(f"/api/ops/job-cards/{jc_id}/work-done", headers=tech_headers).json()
    assert "work_done_billable_total" not in tech_wd
    assert "unit_rate" not in tech_wd["work_done_items"][0]
    assert "line_total" not in tech_wd["work_done_items"][0]

    # 4. Check Calendar Summary: Technician sees billable_total=None, Admin sees KES total
    today = clock().date().isoformat()
    tech_cal = client.get(
        f"/api/ops/calendar-summary?start_date={today}&end_date={today}",
        headers=tech_headers,
    ).json()
    assert len(tech_cal["events"]) >= 1
    assert all(e["billable_total"] is None for e in tech_cal["events"])

    admin_cal = client.get(
        f"/api/ops/calendar-summary?start_date={today}&end_date={today}",
        headers=admin_headers,
    ).json()
    assert any((e["billable_total"] or 0.0) > 0.0 for e in admin_cal["events"])

    # 5. Check Chat Messages:
    #    - Technician sees TRANSPORT_COST_UPDATE receipt amount (KES 2,500)
    #    - Technician does NOT see non-transport KES pricing on JOB_CARD_EVENT / ADDITIONAL_PART_APPROVED
    #    - Operator sees NEITHER transport nor non-transport pricing
    tech_msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-POLICY-01", headers=tech_headers).json()["messages"]
    transport_msg = next(m for m in tech_msgs if m["message_kind"] == "TRANSPORT_COST_UPDATE")
    assert transport_msg["structured_payload"]["total_receipts_amount"] == pytest.approx(2500.0)
    assert "2,500" in transport_msg["body_text"]

    jc_msg = next(m for m in tech_msgs if m["message_kind"] == "JOB_CARD_EVENT")
    assert "billable_total" not in jc_msg["structured_payload"]
    assert "grand_total" not in jc_msg["structured_payload"]
    assert "KES" not in jc_msg["body_text"]

    part_msg = next(m for m in tech_msgs if m["message_kind"] == "ADDITIONAL_PART_APPROVED")
    assert "dashboard_unit_price" not in part_msg["structured_payload"]
    assert "delivery_rate" not in part_msg["structured_payload"]
    assert "KES" not in part_msg["body_text"]

    op_msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-POLICY-01", headers=op_headers).json()["messages"]
    op_transport = next(m for m in op_msgs if m["message_kind"] == "TRANSPORT_COST_UPDATE")
    assert "total_receipts_amount" not in op_transport["structured_payload"]
    assert "2,500" not in op_transport["body_text"]

    # 6. Check Realtime Pull Events for Technician: zero non-transport pricing leaked
    rt_events = client.get("/api/realtime/events?since_seq=0", headers=tech_headers).json()["events"]
    jc_created = next(e for e in rt_events if e["event_type"] == "JOB_CARD_CREATED")
    assert "hourly_labor_rate" not in jc_created["payload"]["job_card"]["billing_config"]
    assert "grand_total" not in jc_created["payload"]["job_card"]["cost_breakdown"]
    assert jc_created["payload"]["job_card"]["billing_config"]["transport_min_amount"] == pytest.approx(1500.0)

    # 7. Technician completes work with photo & submits Job Card with ZEROED non-transport rates
    #    (matching the zero-pricing Android app). Backend MUST preserve Dashboard's KES 4,000/hr labor,
    #    KES 32,000 membrane, and KES 12,000 pump overhaul on Admin's Draft Sales Invoice!
    client.post(
        f"/api/ops/job-cards/{jc_id}/work-done/{wd_base['work_item_id']}/complete",
        headers=tech_headers,
        json={"idempotency_key": "pol-wd-comp-1", "completion_photo_id": "att-pol-after-1"},
    )
    submit = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "id": jc_id,
            "job_card_no": "JC-POL-2026-01",
            "asset_id": "RO-POLICY-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_location": "Limuru, Kiambu",
            "status": "Completed",
            "timer_sessions": [{"active_ms": 7_200_000, "break_ms": 0}],  # 2h active
            "work_done_items": [
                {
                    "id": "w-base-1",
                    "description": "High-Pressure Pump Overhaul",
                    "service_item_code": "SVC-PUMP",
                    "qty": 1.0,
                    "unit_rate": 0.0,  # Redacted on technician device!
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "parts_used": [
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "4040 RO Membrane",
                    "qty": 1.0,
                    "unit_rate": 0.0,  # Redacted on technician device!
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "billing_config": {
                "currency": "KES",
                "technician_count": 1,
                "hourly_labor_rate": 0.0,  # Redacted on technician device!
                "transport_mode": "ACTUAL_RECEIPT",
                "actual_receipt_cost": 2500.0,
            },
            "idempotency_key": "pol-submit-final-1",
        },
    )
    assert submit.status_code == 200, submit.text
    assert submit.json()["sales_invoice"] is None
    assert "grand_total" not in submit.json()["job_card"]["cost_breakdown"]

    # Admin inspects authoritative Draft Sales Invoice -> all Dashboard prices preserved!
    # Labor: 2h * 4,000 = 8,000
    # Transport: 2,500
    # Work Done: 12,000
    # Baseline Part: 32,000
    # Approved Additional Part: 2 * 4,500 = 9,000
    # Grand Total = 8,000 + 2,500 + 12,000 + 32,000 + 9,000 = 63,500 KES
    admin_detail = client.get(f"/job-cards/{jc_id}", headers=admin_headers).json()
    admin_cb = admin_detail["job_card"]["cost_breakdown"]
    assert admin_cb["time_on_site_total"] == pytest.approx(8000.0)
    assert admin_cb["transport_total"] == pytest.approx(2500.0)
    assert admin_cb["work_done_billable_total"] == pytest.approx(12000.0)
    assert admin_cb["parts_billable_total"] == pytest.approx(32000.0)
    assert admin_cb["additional_parts_billable_total"] == pytest.approx(9000.0)
    assert admin_cb["grand_total"] == pytest.approx(63500.0)
    assert admin_detail["sales_invoice"]["grand_total"] == pytest.approx(63500.0)
