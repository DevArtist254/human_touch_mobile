"""Operator & Client_Signer Zero-Pricing Privacy Regression Tests.

Verifies strict RBAC & fail-closed pricing redaction across internal job-card
operations and BOM guardrail endpoints:
1. QR-scoped Operator & Client_Signer sessions receive 403 ROLE_NOT_PERMITTED on
   all internal job-card part-order, work-done, delivery-timer, unified additional
   request, and asset allowed-items endpoints (preventing direct unredacted KES leaks
   and unauthorized mutations).
2. Technicians receive 200 on allowed-items, job-cards, and unified additional
   requests with non-transport commercial pricing (`valuation_rate`, `erp_unit_price`,
   `dashboard_unit_price`, `suggested_rate_kes`, `unit_rate`, `line_total`) stripped.
3. Admin / Dashboard continues to receive full unredacted KES pricing.
"""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import sys
from typing import Any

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
from purveyor_auth.pricing_policy import scrub_all_pricing_text

SITE_LAT = -1.3180
SITE_LNG = 36.8900

FORBIDDEN_NON_TRANSPORT_KEYS = {
    "valuation_rate",
    "erp_unit_price",
    "dashboard_unit_price",
    "suggested_rate_kes",
    "unit_rate",
    "approved_unit_rate",
    "line_total",
    "line_subtotal",
    "grand_total",
    "delivery_rate",
    "delivery_billable_amount",
}


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _collect_keys(obj: Any) -> set[str]:
    found: set[str] = set()
    if isinstance(obj, dict):
        for k, v in obj.items():
            found.add(str(k))
            found.update(_collect_keys(v))
    elif isinstance(obj, list):
        for item in obj:
            found.update(_collect_keys(item))
    return found


def _qr_login(client: TestClient, qr_token_id: str, asset_id: str, contact: str) -> dict[str, str]:
    ch_resp = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": asset_id,
            "contact": contact,
            "channel": "sms",
        },
    )
    assert ch_resp.status_code == 200, ch_resp.text
    ch = ch_resp.json()
    ver_resp = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch["challenge_id"],
            "otp_code": ch["debug_otp"],
            "location": {
                "lat": SITE_LAT,
                "lng": SITE_LNG,
                "accuracy_m": 8.0,
                "is_mock_location": False,
            },
        },
    )
    assert ver_resp.status_code == 200, ver_resp.text
    return {"Authorization": f"Bearer {ver_resp.json()['access_token']}"}


@pytest.fixture()
def privacy_env(tmp_path: Path):
    clock = MutableClock(datetime(2026, 12, 24, 9, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(
        signing_secret="operator-privacy-secret-256bit",
        database_path=str(tmp_path / "operator_privacy.db"),
        admin_api_key="privacy-admin-key",
        inventory_manager_api_key="privacy-inv-key",
        expose_debug_otp=True,
    )
    app = create_app(config=cfg, time_provider=clock)
    service = app.state.service
    client = TestClient(app)

    service.register_technician("tech-priv-01", "tech.priv", "Privacy Tech", "TechPass!26")
    service.register_device(
        RegisterDeviceRequest(
            device_id="DEV-PRIV-01",
            device_label="Field Unit 01",
            assigned_technician="tech-priv-01",
            auto_approve=True,
        )
    )
    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr-priv-01",
            asset_id="RO-PRIVACY-01",
            site_name="Embakasi RO Site",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=250.0,
            allowed_contacts=[
                AllowedContact(phone="+254722100001", role=SubjectType.OPERATOR, contact_name="Site Operator"),
                AllowedContact(phone="+254722100002", role=SubjectType.CLIENT_SIGNER, contact_name="Site Signer"),
            ],
        )
    )

    admin_headers = {"X-Admin-Key": "privacy-admin-key"}

    # Commission an Asset System Build with BOM pricing
    build_resp = client.post(
        "/api/admin/asset-builds?commission_now=true",
        headers=admin_headers,
        json={
            "asset_id": "RO-PRIVACY-01",
            "asset_name": "Embakasi 1000LPH RO",
            "system_type": "RO_Plant",
            "client_name": "Embakasi Water Ltd",
            "site_name": "Embakasi RO Site",
            "site_lat": SITE_LAT,
            "site_lng": SITE_LNG,
            "components": [
                {
                    "erpnext_item_code": "PART-PP-5M",
                    "item_name": '5-Micron PP Sediment Cartridge (20")',
                    "qty": 4,
                    "uom": "Nos",
                    "valuation_rate": 1800.0,
                    "is_filter_consumable": True,
                    "technology_type": "Sediment_Cartridge",
                    "rated_volume_capacity_m3": 800.0,
                },
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "qty": 1,
                    "uom": "Nos",
                    "valuation_rate": 28500.0,
                    "is_filter_consumable": True,
                    "technology_type": "RO_Membrane",
                    "rated_volume_capacity_m3": 5000.0,
                },
            ],
        },
    )
    assert build_resp.status_code == 200, build_resp.text

    # Dispatch a Job Card with priced baseline parts & work-done items
    dispatch_resp = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-PRIV-01",
            "asset_id": "RO-PRIVACY-01",
            "client_name": "Embakasi Water Ltd",
            "site_location": "Embakasi RO Site",
            "assigned_technician": "tech-priv-01",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_mode": "ACTUAL_RECEIPT",
                "transport_min_amount": 1500.0,
                "transport_max_amount": 4500.0,
                "transport_billed_amount": 2500.0,
            },
            "parts_used": [
                {
                    "erpnext_item_code": "PART-PP-5M",
                    "item_name": '5-Micron PP Sediment Cartridge (20")',
                    "qty": 2,
                    "uom": "Nos",
                    "erp_unit_price": 1800.0,
                    "dashboard_unit_price": 2400.0,
                }
            ],
            "work_done_items": [
                {
                    "description": "Replace 5-Micron Sediment Cartridge",
                    "qty": 1,
                    "unit_rate": 4500.0,
                    "is_billable": True,
                }
            ],
        },
    )
    assert dispatch_resp.status_code == 200, dispatch_resp.text
    job_card_id = dispatch_resp.json()["job_card"]["id"]

    # Technician login
    tech_login = client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": "DEV-PRIV-01"},
        json={
            "username": "tech.priv",
            "password": "TechPass!26",
            "device_id": "DEV-PRIV-01",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert tech_login.status_code == 200, tech_login.text
    tech_headers = {
        "Authorization": f"Bearer {tech_login.json()['access_token']}",
        "X-Device-Id": "DEV-PRIV-01",
    }

    op_headers = _qr_login(client, "qr-priv-01", "RO-PRIVACY-01", "+254722100001")
    signer_headers = _qr_login(client, "qr-priv-01", "RO-PRIVACY-01", "+254722100002")

    return {
        "client": client,
        "admin_headers": admin_headers,
        "tech_headers": tech_headers,
        "op_headers": op_headers,
        "signer_headers": signer_headers,
        "job_card_id": job_card_id,
    }


@pytest.mark.parametrize("role_key", ["op_headers", "signer_headers"])
def test_operator_and_signer_blocked_from_job_ops_and_allowed_items(privacy_env, role_key: str):
    client: TestClient = privacy_env["client"]
    headers = privacy_env[role_key]
    jc_id = privacy_env["job_card_id"]

    # 1. Read endpoints that previously fell through to unredacted Admin response
    for url in (
        f"/api/ops/job-cards/{jc_id}/part-orders",
        f"/api/ops/job-cards/{jc_id}/work-done",
        f"/api/ops/job-cards/{jc_id}/unified-additional-requests",
        "/api/ops/assets/RO-PRIVACY-01/allowed-items",
    ):
        resp = client.get(url, headers=headers)
        assert resp.status_code == 403, f"Expected 403 for {role_key} on GET {url}, got {resp.status_code}: {resp.text}"
        assert resp.json()["error_code"] == "ROLE_NOT_PERMITTED"

    # 2. Write endpoints on job-card part orders, work done & unified requests must also return 403
    write_probes = [
        (
            "post",
            f"/api/ops/job-cards/{jc_id}/part-orders/baseline",
            {
                "erpnext_item_code": "PART-PP-5M",
                "item_name": '5-Micron PP Sediment Cartridge (20")',
                "qty": 1,
                "uom": "Nos",
            },
        ),
        (
            "post",
            f"/api/ops/job-cards/{jc_id}/work-done/baseline",
            {"title": "Unauthorized Task", "qty": 1},
        ),
        (
            "post",
            f"/api/ops/job-cards/{jc_id}/unified-additional-requests",
            {"idempotency_key": f"unauth-{role_key}", "work_items": [{"title": "Extra", "qty": 1}], "part_items": []},
        ),
    ]
    for method, url, payload in write_probes:
        resp = getattr(client, method)(url, headers=headers, json=payload)
        assert resp.status_code == 403, f"Expected 403 for {role_key} on {method.upper()} {url}, got {resp.status_code}"
        assert resp.json()["error_code"] == "ROLE_NOT_PERMITTED"


def test_technician_allowed_items_and_job_cards_strip_bom_pricing_while_admin_keeps_it(privacy_env):
    client: TestClient = privacy_env["client"]
    admin_headers = privacy_env["admin_headers"]
    tech_headers = privacy_env["tech_headers"]
    jc_id = privacy_env["job_card_id"]

    # Admin still gets full pricing on allowed-items
    admin_allowed = client.get("/api/ops/assets/RO-PRIVACY-01/allowed-items", headers=admin_headers)
    assert admin_allowed.status_code == 200, admin_allowed.text
    admin_allowed_json = admin_allowed.json()
    assert any(c.get("valuation_rate", 0) > 0 for c in admin_allowed_json["components"])
    assert any(t.get("suggested_rate_kes", 0) > 0 for t in admin_allowed_json["work_done_templates"])

    # Technician gets allowed-items with all pricing keys stripped
    tech_allowed = client.get("/api/ops/assets/RO-PRIVACY-01/allowed-items", headers=tech_headers)
    assert tech_allowed.status_code == 200, tech_allowed.text
    tech_allowed_json = tech_allowed.json()
    assert len(tech_allowed_json["components"]) == 2
    assert len(tech_allowed_json["work_done_templates"]) >= 2
    leaked_allowed = _collect_keys(tech_allowed_json) & FORBIDDEN_NON_TRANSPORT_KEYS
    assert not leaked_allowed, f"Technician allowed-items leaked pricing keys: {leaked_allowed}"

    # Technician GET /job-cards (which embeds asset_bom_guardrail) must also strip BOM pricing
    tech_jobs = client.get("/job-cards", headers=tech_headers)
    assert tech_jobs.status_code == 200, tech_jobs.text
    leaked_jobs = _collect_keys(tech_jobs.json()) & FORBIDDEN_NON_TRANSPORT_KEYS
    assert not leaked_jobs, f"Technician /job-cards leaked pricing keys: {leaked_jobs}"

    # Technician GET /unified-additional-requests must strip non-transport pricing
    tech_uar = client.get(f"/api/ops/job-cards/{jc_id}/unified-additional-requests", headers=tech_headers)
    assert tech_uar.status_code == 200, tech_uar.text
    leaked_uar = _collect_keys(tech_uar.json()) & FORBIDDEN_NON_TRANSPORT_KEYS
    assert not leaked_uar, f"Technician unified-additional-requests leaked pricing keys: {leaked_uar}"


def test_operator_chat_scrubs_transport_range_receipts_and_unified_request_fees(privacy_env):
    client: TestClient = privacy_env["client"]
    admin_headers = privacy_env["admin_headers"]
    tech_headers = privacy_env["tech_headers"]
    op_headers = privacy_env["op_headers"]
    signer_headers = privacy_env["signer_headers"]
    jc_id = privacy_env["job_card_id"]

    # 1. Technician departs & adds a transport receipt -> emits TRANSPORT_COST_UPDATE with KES Total & Range
    dep = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/depart",
        headers=tech_headers,
        json={
            "idempotency_key": "priv-dep-01",
            "departed_monotonic_ms": 100_000,
            "departed_lat": SITE_LAT,
            "departed_lng": SITE_LNG,
        },
    )
    assert dep.status_code == 200, dep.text
    rcpt = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "priv-rcpt-01",
            "amount": 2500.0,
            "currency": "KES",
            "category_label": "Fuel",
            "note": "Shell Embakasi",
        },
    )
    assert rcpt.status_code == 200, rcpt.text

    # 2. Technician submits a Unified Additional Request & Admin approves with KES 3,200 transport fee
    uar_sub = client.post(
        f"/api/ops/job-cards/{jc_id}/unified-additional-requests",
        headers=tech_headers,
        json={
            "idempotency_key": "priv-uar-01",
            "reason": "Additional vessel flush and cartridge replacement discovered on site.",
            "work_items": [{"title": "Flush RO Vessel", "qty": 1.0}],
            "part_items": [
                {
                    "part_number": "PART-PP-5M",
                    "item_name": '5-Micron PP Sediment Cartridge (20")',
                    "qty": 1.0,
                }
            ],
            "transport_rate": 3200.0,
        },
    )
    assert uar_sub.status_code == 200, uar_sub.text
    req_id = uar_sub.json()["request"]["request_id"]

    uar_app = client.post(
        f"/api/ops/job-cards/{jc_id}/unified-additional-requests/{req_id}/approve",
        headers=admin_headers,
        json={
            "approved_transport_rate": 3200.0,
        },
    )
    assert uar_app.status_code == 200, uar_app.text

    # 3. Verify Admin & Technician retain expected visibility (Admin: all; Tech: transport exempt)
    tech_msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-PRIVACY-01", headers=tech_headers).json()["messages"]
    tech_transport = next(m for m in tech_msgs if m["message_kind"] == "TRANSPORT_COST_UPDATE")
    assert "KES 2,500.00" in tech_transport["body_text"]
    assert "Range [KES 1,500.00 - KES 4,500.00]" in tech_transport["body_text"]

    # 4. Verify BOTH Operator and Client_Signer see ZERO KES, ZERO transport range, ZERO receipt URLs,
    #    ZERO Transport fee sentences, and ZERO pricing keys across ALL messages in the channel
    forbidden_operator_keys = FORBIDDEN_NON_TRANSPORT_KEYS | {
        "total_receipts_amount",
        "transport_min_amount",
        "transport_max_amount",
        "transport_billed_amount",
        "transport_range_status",
        "applied_transport_rate",
        "receipts",
        "currency",
        "amount",
    }
    for label, hdrs in (("Operator", op_headers), ("Client_Signer", signer_headers)):
        msgs = client.get("/api/ops/chat/messages?channel_id=asset-RO-PRIVACY-01", headers=hdrs).json()["messages"]
        assert len(msgs) >= 2

        transport_card = next(m for m in msgs if m["message_kind"] == "TRANSPORT_COST_UPDATE")
        assert transport_card["attachment_url"] is None
        assert transport_card["attachment_local_uri"] is None
        assert transport_card["structured_payload"].get("receipt_count") == 1
        assert "Range" not in transport_card["body_text"]
        assert "1,500" not in transport_card["body_text"]
        assert "2,500" not in transport_card["body_text"]
        assert "4,500" not in transport_card["body_text"]
        assert "KES" not in transport_card["body_text"]

        uar_card = next(
            m for m in msgs
            if m["message_kind"] == "WORK_DONE_ORDER_REQUESTED"
            and "Unified Request Approved" in m["body_text"]
        )
        assert "Transport fee" not in uar_card["body_text"]
        assert "3,200" not in uar_card["body_text"]
        assert "KES" not in uar_card["body_text"]
        assert "applied_transport_rate" not in uar_card["structured_payload"]

        for m in msgs:
            assert "KES" not in m["body_text"].upper(), f"{label} chat leaked KES in {m['message_kind']}: {m['body_text']}"
            leaked_keys = _collect_keys(m.get("structured_payload", {})) & forbidden_operator_keys
            assert not leaked_keys, f"{label} chat leaked payload keys in {m['message_kind']}: {leaked_keys}"


def test_scrub_all_pricing_text_eliminates_every_currency_and_transport_pattern():
    samples = [
        "Transport Receipts Updated (2 item(s)) by Tech • Total: KES 3,500.00 • Range [KES 2,000.00 - KES 5,000.00]: Within Range.",
        "✅ Unified Request Approved (JC-01). Work order & parts approved. Transport fee (KES 2,500.00) attached to Job Card.",
        "Additional Part ARRIVED (JC-01): PP 5M @ KES 2,400 • Delivery Fee: KES 1,500.00",
        "Asset Commissioned: RO-01 • Build Value: KES 450,000.00 • ERPNext BOM: BOM-001",
        "Job Card Approved [Approved KES 2,000–5,000] (Line Total KES 8,500.00)",
    ]
    for sample in samples:
        scrubbed = scrub_all_pricing_text(sample)
        assert "KES" not in scrubbed.upper(), f"KES survived scrubbing: {scrubbed}"
        assert "2,500" not in scrubbed
        assert "3,500" not in scrubbed
        assert "5,000" not in scrubbed
        assert "450,000" not in scrubbed
        assert "8,500" not in scrubbed


def test_operator_service_request_asset_scoping_and_datasheet_upload_guard(privacy_env):
    client: TestClient = privacy_env["client"]
    admin_headers = privacy_env["admin_headers"]
    op_headers = privacy_env["op_headers"]

    # Seed one service request on the Operator's scoped asset and one on another client's asset
    r_own = client.post(
        "/api/ops/assets/RO-PRIVACY-01/service-requests",
        headers=admin_headers,
        json={
            "idempotency_key": "sr-own-001",
            "category": "BREAKDOWN",
            "urgency": "High",
            "description": "Own asset low permeate flow",
        },
    )
    assert r_own.status_code == 200, r_own.text

    r_other = client.post(
        "/api/ops/assets/RO-OTHER-CLIENT-99/service-requests",
        headers=admin_headers,
        json={
            "idempotency_key": "sr-other-001",
            "category": "BREAKDOWN",
            "urgency": "High",
            "description": "Confidential other client breakdown",
        },
    )
    assert r_other.status_code == 200, r_other.text

    # 1. Operator can read/create service requests on their own scoped asset
    own_list = client.get("/api/ops/assets/RO-PRIVACY-01/service-requests", headers=op_headers)
    assert own_list.status_code == 200, own_list.text
    assert own_list.json()["count"] == 1

    # 2. Operator is blocked (403) from reading or creating service requests on another asset
    other_get = client.get("/api/ops/assets/RO-OTHER-CLIENT-99/service-requests", headers=op_headers)
    assert other_get.status_code == 403, other_get.text

    other_post = client.post(
        "/api/ops/assets/RO-OTHER-CLIENT-99/service-requests",
        headers=op_headers,
        json={
            "idempotency_key": "sr-op-cross-001",
            "category": "BREAKDOWN",
            "urgency": "Normal",
            "description": "Cross-asset injection attempt",
        },
    )
    assert other_post.status_code == 403, other_post.text

    # 3. GET /api/ops/service-requests auto-scopes Operator to RO-PRIVACY-01 and blocks cross-asset filter
    all_list = client.get("/api/ops/service-requests", headers=op_headers)
    assert all_list.status_code == 200, all_list.text
    returned_assets = {sr["asset_id"] for sr in all_list.json()["service_requests"]}
    assert returned_assets == {"RO-PRIVACY-01"}

    cross_filter = client.get("/api/ops/service-requests?asset_id=RO-OTHER-CLIENT-99", headers=op_headers)
    assert cross_filter.status_code == 403, cross_filter.text

    # 4. Operator is blocked (403) from uploading technical datasheets
    ds_resp = client.post(
        "/api/ops/assets/RO-PRIVACY-01/datasheets",
        headers=op_headers,
        data={"title": "Unauthorized Datasheet"},
        files={"file": ("spec.pdf", b"%PDF-1.4 dummy", "application/pdf")},
    )
    assert ds_resp.status_code == 403, ds_resp.text
    assert ds_resp.json()["error_code"] == "DATASHEET_UPLOAD_FORBIDDEN"


