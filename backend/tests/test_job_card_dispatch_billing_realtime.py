"""End-to-end tests for Dashboard Job Card Dispatch, Standalone vs. Asset Channel Routing,
Transport Range & Upward-Only Consumable Billing Rules, and Realtime WebSocket/Pull Sync."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import sys

import pytest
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


def _setup_env():
    clock = MutableClock(datetime(2026, 7, 1, 9, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(admin_api_key="test-admin-key", expose_debug_otp=True)
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}

    # Provision an approved technician device + login token
    app.state.service.register_technician("tech-01", "mwangi", "Daniel Mwangi", "pass1234")
    client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-TECH-01",
            "device_label": "Samsung Tab Active5",
            "assigned_technician": "tech-01",
            "platform": "android",
            "app_version": "1.8.0",
        },
    )
    client.post("/admin/devices/DEV-TECH-01/approve", headers=admin_headers)
    login_resp = client.post(
        "/auth/technician/login",
        json={
            "username": "mwangi",
            "password": "pass1234",
            "device_id": "DEV-TECH-01",
            "location": {"lat": -1.286389, "lng": 36.817223, "accuracy_m": 12.0},
        },
    )
    assert login_resp.status_code == 200, login_resp.text
    tech_headers = {
        "Authorization": f"Bearer {login_resp.json()['access_token']}",
        "X-Device-Id": "DEV-TECH-01",
    }
    return client, clock, db, admin_headers, tech_headers, login_resp.json()["access_token"]


def test_asset_linked_vs_asset_less_job_card_channel_creation_and_scoping():
    client, _, _, admin_headers, tech_headers, _ = _setup_env()

    # 1. Dispatch Job Card WITH an asset_id -> links to #asset-RO-LIMURU-01
    resp_asset = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-2026-8001",
            "asset_id": "RO-LIMURU-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru Industrial Park",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "urgency": "High",
            "assigned_technician": "tech-01",
            "assigned_technicians": ["tech-01", "tech-02"],
            "pre_checklist": [
                {"id": "pre-1", "label": "Lockout raw water feed valve", "category": "Safety", "required": True},
            ],
            "post_checklist": [
                {"id": "post-1", "label": "Confirm permeate TDS < 50 ppm", "category": "Quality", "required": True},
            ],
        },
    )
    assert resp_asset.status_code == 200, resp_asset.text
    data_asset = resp_asset.json()
    assert data_asset["job_card"]["channel_id"] == "asset-RO-LIMURU-01"
    assert data_asset["job_card"]["channel_scope"] == "ASSET"
    assert data_asset["channel"]["channel_id"] == "asset-RO-LIMURU-01"
    assert data_asset["channel"]["channel_scope"] == "ASSET"

    # Verify thread event was posted in #asset-RO-LIMURU-01
    msgs_asset = client.get(
        "/api/ops/chat/messages",
        headers=tech_headers,
        params={"channel_id": "asset-RO-LIMURU-01", "job_card_id": data_asset["job_card"]["id"]},
    )
    assert msgs_asset.status_code == 200
    assert any(m["message_kind"] == "JOB_CARD_EVENT" for m in msgs_asset.json()["messages"])

    # 2. Dispatch Job Card WITHOUT an asset_id (asset_id=None) -> creates standalone #job-JC-2026-8002
    resp_standalone = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-2026-8002",
            "asset_id": None,
            "client_name": "Rift Valley Creameries",
            "erpnext_customer_id": "CUST-RIFT-VALLEY",
            "site_name": "Nakuru New Site Survey",
            "site_location": "Nakuru Industrial Area",
            "system_type": "Site Survey / Custom",
            "job_type": "Other",
            "urgency": "Normal",
            "assigned_technician": "tech-01",
            "assigned_technicians": ["tech-01"],
            "pre_checklist": [
                {"id": "pre-s1", "label": "Carry portable TDS & conductivity kit", "category": "Tools", "required": True},
            ],
        },
    )
    assert resp_standalone.status_code == 200, resp_standalone.text
    data_standalone = resp_standalone.json()
    assert data_standalone["job_card"]["asset_id"] is None
    assert data_standalone["job_card"]["channel_id"] == "job-JC-2026-8002"
    assert data_standalone["job_card"]["channel_scope"] == "JOB_CARD"
    assert data_standalone["channel"]["channel_id"] == "job-JC-2026-8002"
    assert data_standalone["channel"]["channel_scope"] == "JOB_CARD"
    assert "tech-01" in data_standalone["channel"]["assigned_members"]
    assert "admin" in data_standalone["channel"]["assigned_members"]

    # Technician can post & read inside standalone #job-JC-2026-8002 channel
    post_msg = client.post(
        "/api/ops/chat/messages",
        headers=tech_headers,
        json={
            "idempotency_key": "msg-standalone-1",
            "channel_id": "job-JC-2026-8002",
            "job_card_id": data_standalone["job_card"]["id"],
            "body_text": "Arrived at Nakuru site for raw water sampling.",
        },
    )
    assert post_msg.status_code == 200, post_msg.text
    assert post_msg.json()["message"]["channel_id"] == "job-JC-2026-8002"

    # QR-scoped Operator for RO-LIMURU-01 must be BLOCKED from standalone #job-JC-2026-8002
    qr_reg = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "qr_token_id": "QR-RO-LIMURU-01",
            "asset_id": "RO-LIMURU-01",
            "site_name": "Limuru Bottling Plant",
            "site_lat": -1.1136,
            "site_lng": 36.6421,
            "geofence_radius_m": 200.0,
            "allowed_contacts": [{"phone": "+254712000111", "contact_name": "Site Op", "role": "Operator"}],
        },
    )
    assert qr_reg.status_code == 200
    chal = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": "QR-RO-LIMURU-01", "asset_id": "RO-LIMURU-01", "contact": "+254712000111", "channel": "sms"},
    )
    ver = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": chal.json()["debug_otp"],
            "location": {"lat": -1.1136, "lng": 36.6421, "accuracy_m": 10.0},
        },
    )
    op_headers = {"Authorization": f"Bearer {ver.json()['access_token']}"}
    blocked = client.get(
        "/api/ops/chat/messages",
        headers=op_headers,
        params={"channel_id": "job-JC-2026-8002"},
    )
    assert blocked.status_code == 403
    assert blocked.json()["error_code"] == "ASSET_SCOPE_VIOLATION"


def test_consumable_upward_only_pricing_and_transport_range_enforcement_into_erpnext_invoice():
    client, _, _, admin_headers, tech_headers, _ = _setup_env()

    # 1. Consumable price LOWER than erp_unit_price MUST be rejected (422 CONSUMABLE_PRICE_BELOW_ERP)
    bad_consumable = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-2026-9001",
            "asset_id": "RO-RUIRU-01",
            "client_name": "Savannah Bottlers",
            "erpnext_customer_id": "CUST-SAVANNAH",
            "site_location": "Ruiru Plot 12",
            "assigned_technician": "tech-01",
            "parts_used": [
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "qty": 2,
                    "erp_unit_price": 28500.0,
                    "dashboard_unit_price": 25000.0,  # Below ERP floor!
                }
            ],
        },
    )
    assert bad_consumable.status_code == 422
    assert bad_consumable.json()["error_code"] == "CONSUMABLE_PRICE_BELOW_ERP"

    # 2. Transport outside [transport_min_amount, transport_max_amount] MUST be rejected without Admin override
    bad_transport = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-2026-9002",
            "asset_id": "RO-RUIRU-01",
            "client_name": "Savannah Bottlers",
            "erpnext_customer_id": "CUST-SAVANNAH",
            "site_location": "Ruiru Plot 12",
            "assigned_technician": "tech-01",
            "billing_config": {
                "currency": "KES",
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 6500.0,  # Exceeds max!
                "transport_admin_override": False,
            },
        },
    )
    assert bad_transport.status_code == 422
    assert bad_transport.json()["error_code"] == "TRANSPORT_OUT_OF_RANGE"

    # 3. Valid upward-only consumable pricing + valid transport in range + work done + time pricing
    good_dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-2026-9003",
            "asset_id": "RO-RUIRU-01",
            "client_name": "Savannah Bottlers",
            "erpnext_customer_id": "CUST-SAVANNAH",
            "site_location": "Ruiru Plot 12",
            "assigned_technician": "tech-01",
            "estimated_active_hours": 2.0,
            "billing_config": {
                "currency": "KES",
                "technician_count": 2,
                "technician_multiplier": 1.25,
                "hourly_labor_rate": 3000.0,  # 2h * 2 tech * 1.25 * 3000 = KES 15,000
                "include_break_in_billing": False,
                "transport_mode": "ZONE_FLAT",
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 3500.0,  # Valid inside [2000, 5000]
                "transport_zone_ref": "Ruiru / Thika Rd Zone B",
            },
            "work_done_items": [
                {
                    "id": "w1",
                    "description": "RO Membrane Bank CIP & Replacement",
                    "service_item_code": "SVC-CIP",
                    "qty": 1,
                    "work_item_rate": 8500.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                },
                {
                    "id": "w2",
                    "description": "Valve Seal Warranty Check",
                    "service_item_code": "SVC-WARR",
                    "qty": 1,
                    "work_item_rate": 4000.0,
                    "is_billable": True,
                    "coverage_reason": "Warranty",  # Covered, excluded from billable total!
                },
            ],
            "parts_used": [
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "qty": 2,
                    "erp_unit_price": 28500.0,
                    "dashboard_unit_price": 31000.0,  # +2,500 upward adjustment per unit -> line_total = 62,000
                    "is_billable": True,
                    "coverage_reason": "Billable",
                },
            ],
        },
    )
    assert good_dispatch.status_code == 200, good_dispatch.text
    jc = good_dispatch.json()["job_card"]
    cb = jc["cost_breakdown"]
    assert cb["currency"] == "KES"
    assert cb["time_on_site_total"] == pytest.approx(15000.0)
    assert cb["transport_total"] == pytest.approx(3500.0)
    assert cb["work_done_billable_total"] == pytest.approx(8500.0)
    assert cb["work_done_covered_total"] == pytest.approx(4000.0)
    assert cb["parts_billable_total"] == pytest.approx(62000.0)
    assert cb["consumables_erp_base_total"] == pytest.approx(57000.0)
    assert cb["consumables_upward_adjustment_total"] == pytest.approx(5000.0)
    # Grand total = 15,000 + 3,500 + 8,500 + 62,000 = KES 89,000
    assert cb["grand_total"] == pytest.approx(89000.0)

    part = jc["parts_used"][0]
    assert part["erp_unit_price"] == pytest.approx(28500.0)
    assert part["dashboard_unit_price"] == pytest.approx(31000.0)
    assert part["upward_adjustment_amount"] == pytest.approx(2500.0)
    assert part["line_total"] == pytest.approx(62000.0)

    # 4. Explicit Admin transport override works when approved, and ERPNext Draft Sales Invoice receives full breakdown
    override_resp = client.patch(
        f"/api/admin/job-cards/{jc['id']}/billing-rules",
        headers=admin_headers,
        json={
            "billing_config": {
                "currency": "KES",
                "technician_count": 2,
                "technician_multiplier": 1.25,
                "hourly_labor_rate": 3000.0,
                "transport_mode": "ZONE_FLAT",
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 6000.0,
                "transport_admin_override": True,
                "transport_override_reason": "Emergency night dispatch taxi",
            }
        },
    )
    assert override_resp.status_code == 200, override_resp.text
    assert override_resp.json()["job_card"]["cost_breakdown"]["transport_override_applied"] is True
    assert override_resp.json()["job_card"]["cost_breakdown"]["grand_total"] == pytest.approx(91500.0)

    # 5. Technician completes job card -> Draft Sales Invoice (docstatus=0) reflects upward-adjusted prices & KES total
    submit_resp = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "id": jc["id"],
            "job_card_no": jc["job_card_no"],
            "asset_id": "RO-RUIRU-01",
            "client_name": "Savannah Bottlers",
            "erpnext_customer_id": "CUST-SAVANNAH",
            "site_location": "Ruiru Plot 12",
            "status": "Completed",
            "timer_sessions": [{"active_ms": 7_200_000, "break_ms": 1_800_000}],  # 2h active + 0.5h break excluded
            "work_done_items": jc["work_done_items"],
            "parts_used": jc["parts_used"],
            "billing_config": {
                "currency": "KES",
                "technician_count": 2,
                "technician_multiplier": 1.25,
                "hourly_labor_rate": 3000.0,
                "include_break_in_billing": False,
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 3500.0,
            },
            "idempotency_key": "submit-9003-completed",
        },
    )
    assert submit_resp.status_code == 200, submit_resp.text
    # Technician response redacts internal Draft Sales Invoice & non-transport totals
    assert submit_resp.json()["sales_invoice"] is None
    assert "grand_total" not in submit_resp.json()["job_card"]["cost_breakdown"]
    assert submit_resp.json()["job_card"]["cost_breakdown"]["transport_total"] == pytest.approx(3500.0)

    # Admin inspects authoritative Draft Sales Invoice (docstatus=0) with upward-adjusted prices & KES total
    admin_detail = client.get(f"/job-cards/{jc['id']}", headers=admin_headers)
    assert admin_detail.status_code == 200, admin_detail.text
    inv = admin_detail.json()["sales_invoice"]
    assert inv["docstatus"] == 0
    assert inv["grand_total"] == pytest.approx(89000.0)
    inv_part = next(i for i in inv["payload"]["items"] if i["item_code"] == "PART-MEM-4040")
    assert inv_part["rate"] == pytest.approx(31000.0)
    assert inv_part["erp_unit_price"] == pytest.approx(28500.0)
    assert inv_part["upward_adjustment_amount"] == pytest.approx(2500.0)
    assert inv_part["amount"] == pytest.approx(62000.0)


def test_realtime_websocket_and_pull_sync_broadcasts_all_five_event_types():
    client, _, _, admin_headers, tech_headers, tech_token = _setup_env()

    # Connect Technician WebSocket first to receive live pushed events
    with client.websocket_connect(
        f"/ws/realtime?since_seq=0&token={tech_token}&device_id=DEV-TECH-01"
    ) as ws:
        # 1. Dispatch Job Card -> emits CHANNEL_MESSAGE_CREATED + JOB_CARD_CREATED + JOB_CARD_ASSIGNED
        disp = client.post(
            "/api/admin/job-cards/dispatch",
            headers=admin_headers,
            json={
                "job_card_no": "JC-2026-RT01",
                "asset_id": None,
                "client_name": "Nairobi Cold Chain",
                "erpnext_customer_id": "CUST-NCC",
                "site_location": "Industrial Area Road C",
                "assigned_technician": "tech-01",
                "pre_checklist": [
                    {"id": "p1", "label": "Verify isolation breaker", "category": "Safety", "required": True}
                ],
                "billing_config": {
                    "currency": "KES",
                    "transport_min_amount": 1500.0,
                    "transport_max_amount": 3000.0,
                    "transport_billed_amount": 2000.0,
                },
            },
        )
        assert disp.status_code == 200, disp.text
        jc_id = disp.json()["job_card"]["id"]

        # 2. Update checklists -> emits CHECKLIST_UPDATED
        chk = client.patch(
            f"/api/admin/job-cards/{jc_id}/checklists",
            headers=admin_headers,
            json={
                "pre_checklist": [
                    {"id": "p1", "label": "Verify isolation breaker", "category": "Safety", "required": True},
                    {"id": "p2", "label": "Check antiscalant dosing line", "category": "Chemical", "required": True},
                ],
                "post_checklist": [
                    {"id": "q1", "label": "Confirm zero pressure drop", "category": "Handover", "required": True},
                ],
            },
        )
        assert chk.status_code == 200, chk.text

        # 3. Update billing rules -> emits BILLING_RULES_UPDATED
        bill = client.patch(
            f"/api/admin/job-cards/{jc_id}/billing-rules",
            headers=admin_headers,
            json={
                "billing_config": {
                    "currency": "KES",
                    "hourly_labor_rate": 4000.0,
                    "transport_min_amount": 1500.0,
                    "transport_max_amount": 3000.0,
                    "transport_billed_amount": 2500.0,
                }
            },
        )
        assert bill.status_code == 200, bill.text

        received_types: list[str] = []
        for _ in range(5):
            ev = ws.receive_json()
            received_types.append(ev["event_type"])

        assert "CHANNEL_MESSAGE_CREATED" in received_types
        assert "JOB_CARD_CREATED" in received_types
        assert "JOB_CARD_ASSIGNED" in received_types
        assert "CHECKLIST_UPDATED" in received_types
        assert "BILLING_RULES_UPDATED" in received_types

    # 4. Pull catch-up endpoint (WorkManager reconnect fallback) returns the exact persisted sequence
    pull = client.get("/api/realtime/events", headers=tech_headers, params={"since_seq": 0})
    assert pull.status_code == 200
    pull_types = [e["event_type"] for e in pull.json()["events"]]
    assert set(pull_types) >= {
        "JOB_CARD_CREATED",
        "JOB_CARD_ASSIGNED",
        "CHECKLIST_UPDATED",
        "BILLING_RULES_UPDATED",
        "CHANNEL_MESSAGE_CREATED",
    }
    assert pull.json()["latest_seq"] >= 5


def test_ops_technicians_assets_and_alias_job_card_sync():
    client, _, _, admin_headers, tech_headers, _ = _setup_env()

    # 1. Commission a real asset build so /api/ops/assets returns it
    build_resp = client.post(
        "/api/admin/asset-builds?commission_now=true",
        headers=admin_headers,
        json={
            "asset_id": "RO-LIVE-900",
            "asset_name": "Live RO Plant 3000 LPH",
            "system_type": "RO_Plant",
            "client_name": "Kasarani Foods Ltd",
            "erpnext_customer_id": "CUST-KASARANI",
            "site_name": "Kasarani Plant",
            "site_location": "Thika Rd, Nairobi",
            "site_lat": -1.22,
            "site_lng": 36.89,
            "components": [],
        },
    )
    assert build_resp.status_code == 200, build_resp.text

    # 2. Technician fetches live technicians & live assets via session-authenticated ops endpoints
    techs_resp = client.get("/api/ops/technicians", headers=tech_headers)
    assert techs_resp.status_code == 200, techs_resp.text
    techs = techs_resp.json()["technicians"]
    assert len(techs) == 1
    assert techs[0]["technician_id"] == "tech-01"
    assert techs[0]["full_name"] == "Daniel Mwangi"

    assets_resp = client.get("/api/ops/assets", headers=tech_headers)
    assert assets_resp.status_code == 200, assets_resp.text
    assets = assets_resp.json()["assets"]
    assert any(a["asset_id"] == "RO-LIVE-900" and a["asset_name"] == "Live RO Plant 3000 LPH" for a in assets)

    # 3. Dispatch a job card using the technician's username ("mwangi") -> GET /job-cards still matches via alias!
    disp = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-ALIAS-01",
            "asset_id": "RO-LIVE-900",
            "client_name": "Kasarani Foods Ltd",
            "erpnext_customer_id": "CUST-KASARANI",
            "site_name": "Kasarani Plant",
            "site_location": "Thika Rd, Nairobi",
            "assigned_technician": "mwangi",
            "assigned_technicians": ["mwangi"],
        },
    )
    assert disp.status_code == 200, disp.text

    jc_resp = client.get("/job-cards", headers=tech_headers)
    assert jc_resp.status_code == 200, jc_resp.text
    cards = jc_resp.json()["job_cards"]
    assert len(cards) == 1
    assert cards[0]["job_card_no"] == "JC-ALIAS-01"
    assert cards[0]["asset_name"] == "Live RO Plant 3000 LPH"
    assert cards[0]["assigned_technician_names"]["mwangi"] == "Daniel Mwangi"

