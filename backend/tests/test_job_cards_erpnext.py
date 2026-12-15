"""Automated tests for Purveyor End-to-End Job Card Module & ERPNext Stock/Invoice Handoff."""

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
from purveyor_auth.models import (
    AllowedContact,
    RegisterAssetQrRequest,
    RegisterDeviceRequest,
    SubjectType,
)


SITE_LAT = -1.292100
SITE_LNG = 36.821900


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


@pytest.fixture()
def jc_env():
    clock = MutableClock(datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc))
    config = AuthConfig(
        signing_secret="jc-test-secret-256bit",
        database_path=":memory:",
        admin_api_key="jc-admin-key",
        expose_debug_otp=True,
    )
    app = create_app(config=config, time_provider=clock)
    service = app.state.service
    db = app.state.db

    service.register_technician("tech_001", "jdoe", "Jane Doe", "StrongPass!26")
    service.register_device(
        RegisterDeviceRequest(
            device_id="dev-jc-001",
            device_label="Field Tablet 01",
            assigned_technician="tech_001",
            auto_approve=True,
        )
    )
    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr_ro_plant_01",
            asset_id="RO-PLANT-01",
            site_name="Highlands Dairy Processing",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(contact_name="Dairy Op", phone="+254700999888", role=SubjectType.OPERATOR),
            ],
        )
    )
    db.upsert_filter_unit(
        unit_id="FU-MEMB-01",
        asset_id="RO-PLANT-01",
        unit_name="RO Membrane 4040 Stage 1",
        media_type="RO Membrane",
        service_interval_days=180,
        cycles_since_reset=175,
    )

    client = TestClient(app)
    login = client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": "dev-jc-001"},
        json={
            "username": "jdoe",
            "password": "StrongPass!26",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 10_000,
        },
    ).json()
    headers = {"Authorization": f"Bearer {login['access_token']}", "X-Device-Id": "dev-jc-001"}
    yield {"client": client, "clock": clock, "db": db, "headers": headers, "session_id": login["session_id"]}
    db.close()


def _sample_job_card_payload(clock: MutableClock, status: str = "Completed", idem: str = "jc-idem-001", device_ts: datetime | None = None, lat: float = SITE_LAT):
    return {
        "job_card_no": f"JC-2026-{idem[-3:]}",
        "asset_id": "RO-PLANT-01",
        "client_name": "Highlands Dairy Ltd",
        "erpnext_customer_id": "CUST-HIGHLANDS-01",
        "site_name": "Highlands Dairy Processing",
        "site_location": "Industrial Area Block C",
        "system_type": "RO Plant",
        "job_type": "Quarterly Preventive Service",
        "urgency": "High",
        "status": status,
        "travel_milestones": [
            {
                "id": "tm-1",
                "milestone_type": "Departed",
                "label": "Main Depot",
                "lat": SITE_LAT + 0.05,
                "lng": SITE_LNG,
                "accuracy_m": 15.0,
                "recorded_at": (clock() - timedelta(hours=1)).isoformat(),
                "monotonic_elapsed_ms": 100_000,
            },
            {
                "id": "tm-2",
                "milestone_type": "Site_Arrival",
                "label": "Highlands Dairy Gate",
                "lat": lat,
                "lng": SITE_LNG,
                "accuracy_m": 12.0,
                "recorded_at": clock().isoformat(),
                "monotonic_elapsed_ms": 3_700_000,
            },
        ],
        "pre_checklist": [
            {"id": "pre-1", "label": "Power & breaker lockout verified", "category": "Safety", "checked": True},
            {"id": "pre-2", "label": "Feed water valve accessible", "category": "Access", "checked": True},
        ],
        "post_checklist": [
            {"id": "post-1", "label": "Zero leaks under 8 bar test", "category": "Verification", "checked": True},
            {"id": "post-2", "label": "Site cleaned & panel locked", "category": "Handover", "checked": True},
        ],
        "timer_sessions": [
            {
                "started_at": (clock() - timedelta(hours=2, minutes=30)).isoformat(),
                "paused_at": (clock() - timedelta(hours=1, minutes=30)).isoformat(),
                "resumed_at": (clock() - timedelta(hours=1)).isoformat(),
                "submitted_at": clock().isoformat(),
                "active_ms": 2 * 3_600_000,   # 2.0h active
                "break_ms": 30 * 60_000,      # 0.5h break (excluded from billing)
                "monotonic_elapsed_ms": 9_000_000,
            }
        ],
        "before_telemetry": {"pressure_bar": 6.2, "flow_lph": 820.0, "tds_ppm": 480.0, "turbidity_ntu": 2.1},
        "after_telemetry": {"pressure_bar": 8.0, "flow_lph": 1050.0, "tds_ppm": 24.0, "turbidity_ntu": 0.2},
        "work_done_items": [
            {
                "id": "wd-1",
                "description": "Chemical CIP membrane flush",
                "category": "Preventive",
                "service_item_code": "SVC-CIP-FLUSH",
                "qty": 1.0,
                "unit_rate": 150.0,
                "is_billable": True,
                "coverage_reason": "Billable",
            },
            {
                "id": "wd-2",
                "description": "Pressure switch recalibration (AMC covered)",
                "category": "Calibration",
                "service_item_code": "SVC-CALIB",
                "qty": 1.0,
                "unit_rate": 90.0,
                "is_billable": True,
                "coverage_reason": "AMC",  # Excluded from billable invoice!
            },
        ],
        "parts_used": [
            {
                "erpnext_item_code": "PART-RO-4040",
                "item_name": "RO Membrane 4040",
                "qty": 2.0,
                "uom": "Nos",
                "unit_rate": 220.0,
                "is_billable": True,
                "coverage_reason": "Billable",
                "resets_filter_unit_id": "FU-MEMB-01",
            },
            {
                "erpnext_item_code": "PART-ORING-KIT",
                "item_name": "High-Pressure O-Ring Kit (Warranty)",
                "qty": 1.0,
                "uom": "Set",
                "unit_rate": 35.0,
                "is_billable": True,
                "coverage_reason": "Warranty",
            },
        ],
        "billing_config": {
            "technician_count": 2,
            "hourly_labor_rate": 100.0,
            "include_break_in_billing": False,
            "transport_mode": "DISTANCE",
            "distance_km": 40.0,
            "rate_per_km": 2.5,
            "source_warehouse": "Main Depot - PURV",
        },
        "technician_signoff": {
            "technician_name": "Jane Doe",
            "signed_at": clock().isoformat(),
            "signature_hash": "sha256:techsig01",
        },
        "client_signoff": None if status == "Pending_Client_Sign_Off" else {
            "client_name": "Peter Manager",
            "company": "Highlands Dairy Ltd",
            "position_title": "Plant Engineer",
            "signed_at": clock().isoformat(),
            "signature_hash": "sha256:clientsig01",
        },
        "location": {"lat": lat, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
        "idempotency_key": idem,
        "device_timestamp": (device_ts or clock()).isoformat(),
        "monotonic_elapsed_ms": 9_000_000,
        "is_offline_queued": False,
    }


def test_completed_job_card_computes_billing_issues_stock_entry_resets_filters_and_creates_draft_invoice(jc_env):
    client, clock, db, headers = jc_env["client"], jc_env["clock"], jc_env["db"], jc_env["headers"]
    admin_headers = {"X-Admin-Key": "jc-admin-key"}

    payload = _sample_job_card_payload(clock, status="Completed", idem="jc-idem-101")
    resp = client.post("/job-cards", headers=headers, json=payload)
    assert resp.status_code == 200, resp.text
    data = resp.json()
    assert data["deduplicated"] is False

    # Technician response redacts non-transport internal pricing & sales_invoice, while keeping hours & transport
    tech_jc = data["job_card"]
    tech_cb = tech_jc["cost_breakdown"]
    assert tech_cb["currency"] == "KES"
    assert tech_cb["active_hours"] == pytest.approx(2.0)
    assert tech_cb["break_hours"] == pytest.approx(0.5)
    assert tech_cb["billable_hours"] == pytest.approx(2.0)
    assert tech_cb["transport_total"] == pytest.approx(100.0)
    assert "time_on_site_total" not in tech_cb
    assert "work_done_billable_total" not in tech_cb
    assert "parts_billable_total" not in tech_cb
    assert "grand_total" not in tech_cb
    assert data["sales_invoice"] is None

    # Admin/Dashboard sees authoritative KES cost breakdown & Draft Sales Invoice
    admin_resp = client.get(f"/job-cards/{tech_jc['id']}", headers=admin_headers)
    assert admin_resp.status_code == 200, admin_resp.text
    admin_data = admin_resp.json()
    jc = admin_data["job_card"]
    cb = jc["cost_breakdown"]
    assert cb["currency"] == "KES"
    # Time: 2.0h active (0.5h break excluded) * 2 techs * KES 100 = KES 400.00
    assert cb["active_hours"] == pytest.approx(2.0)
    assert cb["break_hours"] == pytest.approx(0.5)
    assert cb["billable_hours"] == pytest.approx(2.0)
    assert cb["time_on_site_total"] == pytest.approx(400.0)
    # Transport: 40km * KES 2.50 = KES 100.00
    assert cb["transport_total"] == pytest.approx(100.0)
    # Work Done: KES 150 billable, KES 90 AMC covered
    assert cb["work_done_billable_total"] == pytest.approx(150.0)
    assert cb["work_done_covered_total"] == pytest.approx(90.0)
    # Parts: 2 * KES 220 = KES 440 billable, KES 35 Warranty covered
    assert cb["parts_billable_total"] == pytest.approx(440.0)
    assert cb["parts_covered_total"] == pytest.approx(35.0)
    # Grand total = 400 + 100 + 150 + 440 = KES 1090.00
    assert cb["grand_total"] == pytest.approx(1090.0)

    # ERPNext Stock Entry (Material Issue) deducts BOTH consumed parts (even warranty ones come out of inventory!)
    ste = data["stock_entry"]
    assert ste is not None
    assert ste["stock_entry_type"] == "Material Issue"
    assert len(ste["payload"]["items"]) == 2
    assert ste["payload"]["items"][0]["item_code"] == "PART-RO-4040"
    assert ste["payload"]["items"][0]["s_warehouse"] == "Main Depot - PURV"

    # Replaced filter unit counter reset to 0!
    fu = db.get_filter_unit("FU-MEMB-01")
    assert fu["cycles_since_reset"] == 0
    assert fu["last_reset_job_card_id"] == jc["id"]

    # ERPNext Draft Sales Invoice (docstatus == 0) contains ONLY billable lines (4 lines: Time, Transport, CIP Flush, RO Membrane)
    sinv = admin_data["sales_invoice"]
    assert sinv is not None
    assert sinv["docstatus"] == 0
    assert sinv["customer_id"] == "CUST-HIGHLANDS-01"
    assert sinv["payload"]["currency"] == "KES"
    assert sinv["grand_total"] == pytest.approx(1090.0)
    inv_codes = [item["item_code"] for item in sinv["payload"]["items"]]
    assert inv_codes == ["SVC-TIME-ONSITE", "SVC-TRANSPORT", "SVC-CIP-FLUSH", "PART-RO-4040"]
    assert "SVC-CALIB" not in inv_codes
    assert "PART-ORING-KIT" not in inv_codes

    # Idempotent retry never duplicates Job Card, Stock Entry, or Sales Invoice
    retry = client.post("/job-cards", headers=headers, json=payload)
    assert retry.status_code == 200
    assert retry.json()["deduplicated"] is True
    assert retry.json()["job_card"]["id"] == jc["id"]
    assert retry.json()["stock_entry"]["stock_entry_id"] == ste["stock_entry_id"]
    assert retry.json()["sales_invoice"] is None
    assert db.get_erpnext_sales_invoice_for_job(jc["id"])["sales_invoice_id"] == sinv["sales_invoice_id"]

    # Asset Data Sheet exposes previous telemetry & reset filter units
    ds = client.get("/assets/RO-PLANT-01/data-sheet", headers=headers)
    assert ds.status_code == 200
    ds_data = ds.json()
    assert ds_data["previous_telemetry"]["tds_ppm"] == pytest.approx(24.0)
    assert ds_data["filter_units"][0]["cycles_since_reset"] == 0


def test_pending_client_signoff_defers_erpnext_handoff_until_approval_and_preserves_skewed_work(jc_env):
    client, clock, db, headers, session_id = (
        jc_env["client"],
        jc_env["clock"],
        jc_env["db"],
        jc_env["headers"],
        jc_env["session_id"],
    )
    admin_headers = {"X-Admin-Key": "jc-admin-key"}

    # Submit Pending_Client_Sign_Off with backdated phone clock (1 hour skew) AND off-site coordinates
    backdated = clock() - timedelta(hours=1)
    payload = _sample_job_card_payload(
        clock,
        status="Pending_Client_Sign_Off",
        idem="jc-idem-202",
        device_ts=backdated,
        lat=SITE_LAT + 0.02,  # ~2.2km off-site
    )
    resp = client.post("/job-cards", headers=headers, json=payload)
    assert resp.status_code == 200
    data = resp.json()

    # Valid field work is preserved (NOT dropped), flagged for supervisor review, and ERPNext handoff is deferred
    jc = data["job_card"]
    assert jc["status"] == "Pending_Client_Sign_Off"
    assert jc["clock_skew_flagged"] is True
    assert jc["verification_status"] == "Flagged_Review"
    assert data["stock_entry"] is None
    assert data["sales_invoice"] is None

    # Both CLOCK_SKEW_FLAGGED and GEO_MISMATCH recorded in immutable audit trail
    audit_logs = db.list_audit_logs(session_id=session_id)
    action_types = {a["action_type"] for a in audit_logs}
    assert "CLOCK_SKEW_FLAGGED" in action_types
    assert "GEO_MISMATCH" in action_types

    # Now approve with late client sign-off -> triggers Stock Entry + Draft Sales Invoice idempotently
    approve_resp = client.post(
        f"/job-cards/{jc['id']}/approve",
        headers=headers,
        json={
            "client_signoff": {
                "client_name": "Peter Manager",
                "company": "Highlands Dairy Ltd",
                "position_title": "Plant Engineer",
                "signed_at": clock().isoformat(),
                "signature_hash": "sha256:lateclient01",
            },
            "source_warehouse": "Main Depot - PURV",
        },
    )
    assert approve_resp.status_code == 200
    approved = approve_resp.json()
    assert approved["job_card"]["status"] == "Completed"
    assert approved["stock_entry"] is not None
    # Technician response redacts sales_invoice, while Admin sees the created Draft Sales Invoice (docstatus=0)
    assert approved["sales_invoice"] is None
    admin_check = client.get(f"/job-cards/{jc['id']}", headers=admin_headers).json()
    assert admin_check["sales_invoice"] is not None
    assert admin_check["sales_invoice"]["docstatus"] == 0
