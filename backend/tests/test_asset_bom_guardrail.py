"""Integration tests for Asset BOM Guardrails across Job Dispatch, Billing Rules, Part Orders & Work Done."""

from __future__ import annotations

from pathlib import Path
import sys
import pytest
from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.models import RegisterDeviceRequest


@pytest.fixture()
def bom_env():
    config = AuthConfig(
        signing_secret="test-secret-key-bom-guardrail",
        database_path=":memory:",
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
    )
    app = create_app(config=config)
    service = app.state.service
    service.register_technician(
        technician_id="tech_bom_01",
        username="bomtech",
        full_name="BOM Technician",
        password="StrongPassword!2026",
    )
    service.register_device(
        RegisterDeviceRequest(
            device_id="dev-bom-01",
            device_label="Field Phone",
            assigned_technician="tech_bom_01",
            platform="Android",
            app_version="2.4.0",
            auto_approve=True,
        )
    )
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}

    # Commission an RO Plant Asset with specific BOM components
    comm = client.post(
        "/api/admin/asset-builder/commission",
        headers=admin_headers,
        json={
            "asset_id": "RO-EMBAKASI-BOM",
            "asset_name": "Embakasi 1000LPH RO Plant",
            "system_type": "RO_PLANT",
            "client_name": "Embakasi Water Ltd",
            "erpnext_customer_id": "CUST-EMB",
            "site_name": "Embakasi Plant",
            "site_location": "Embakasi, Nairobi",
            "components": [
                {
                    "erpnext_item_code": "PART-PP-5M",
                    "item_name": '5-Micron PP Sediment Cartridge (20")',
                    "qty": 2,
                    "uom": "Nos",
                    "valuation_rate": 1800,
                    "is_filter_consumable": True,
                    "technology_type": "Cartridge_Filter",
                    "rated_volume_capacity_m3": 400,
                },
                {
                    "erpnext_item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "qty": 1,
                    "uom": "Nos",
                    "valuation_rate": 28500,
                    "is_filter_consumable": True,
                    "technology_type": "RO_Membrane",
                    "rated_volume_capacity_m3": 5000,
                },
            ],
        },
    )
    assert comm.status_code == 200, comm.text
    return {"client": client, "admin_headers": admin_headers}


def test_allowed_items_and_bom_dispatch_guardrail(bom_env):
    client = bom_env["client"]
    headers = bom_env["admin_headers"]

    # 1. Endpoint returns assigned BOM components + derived work templates
    allowed_resp = client.get("/api/ops/assets/RO-EMBAKASI-BOM/allowed-items", headers=headers)
    assert allowed_resp.status_code == 200
    allowed = allowed_resp.json()
    assert allowed["has_bom"] is True
    codes = {c["erpnext_item_code"] for c in allowed["components"]}
    assert codes == {"PART-PP-5M", "PART-MEM-4040"}
    assert len(allowed["work_done_templates"]) >= 2

    # 2. Dispatching a wrong consumable (Milk ATM Seal on an RO Plant) WITHOUT override is blocked with 422
    bad_dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=headers,
        json={
            "job_card_no": "JC-BOM-BAD-01",
            "asset_id": "RO-EMBAKASI-BOM",
            "client_name": "Embakasi Water Ltd",
            "site_location": "Embakasi, Nairobi",
            "assigned_technician": "tech_bom_01",
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-MILK",
                    "item_name": "Food-Grade Milk ATM Dispense Valve Seal",
                    "qty": 1,
                    "uom": "Nos",
                    "erp_unit_price": 2400,
                    "dashboard_unit_price": 2400,
                }
            ],
        },
    )
    assert bad_dispatch.status_code == 422
    assert "BOM_ITEM_MISMATCH" in bad_dispatch.text

    # 3. Dispatching an assigned Asset BOM item succeeds & enriched listing includes asset_bom_guardrail
    ok_dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=headers,
        json={
            "job_card_no": "JC-BOM-OK-01",
            "asset_id": "RO-EMBAKASI-BOM",
            "client_name": "Embakasi Water Ltd",
            "site_location": "Embakasi, Nairobi",
            "assigned_technician": "tech_bom_01",
            "parts_used": [
                {
                    "erpnext_item_code": "PART-PP-5M",
                    "item_name": '5-Micron PP Sediment Cartridge (20")',
                    "qty": 2,
                    "uom": "Nos",
                    "erp_unit_price": 1800,
                    "dashboard_unit_price": 1800,
                }
            ],
        },
    )
    assert ok_dispatch.status_code == 200, ok_dispatch.text
    jc_id = ok_dispatch.json()["job_card"]["id"]

    # 4. Updating billing-rules with out-of-BOM item requires BOTH override=True AND a non-blank reason
    no_reason = client.patch(
        f"/api/admin/job-cards/{jc_id}/billing-rules",
        headers=headers,
        json={
            "billing_config": {"currency": "KES"},
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-MILK",
                    "item_name": "Milk ATM Valve Seal",
                    "qty": 1,
                    "uom": "Nos",
                    "erp_unit_price": 2400,
                    "dashboard_unit_price": 2400,
                    "out_of_bom_override": True,
                    "out_of_bom_reason": "   ",
                }
            ],
        },
    )
    assert no_reason.status_code == 422
    assert "OUT_OF_BOM_REASON_REQUIRED" in no_reason.text

    with_reason = client.patch(
        f"/api/admin/job-cards/{jc_id}/billing-rules",
        headers=headers,
        json={
            "billing_config": {"currency": "KES"},
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-MILK",
                    "item_name": "Milk ATM Valve Seal",
                    "qty": 1,
                    "uom": "Nos",
                    "erp_unit_price": 2400,
                    "dashboard_unit_price": 2400,
                    "out_of_bom_override": True,
                    "out_of_bom_reason": "Emergency retrofit approved by client manager",
                }
            ],
        },
    )
    assert with_reason.status_code == 200, with_reason.text
    assert len(with_reason.json()["bom_warnings"]) == 1

    # 5. Additional Work Done request for non-BOM work is flagged as is_bom_matched=False with bom_warning
    wd_req = client.post(
        f"/api/ops/job-cards/{jc_id}/work-done/additional-request",
        headers=headers,
        json={
            "idempotency_key": "wd-bom-flag-01",
            "title": "Repair Milk ATM Chiller Compressor",
            "description": "Unrelated chiller compressor check",
            "category": "Corrective",
            "qty": 1,
            "out_of_bom_reason": "Client asked tech to inspect nearby chiller",
        },
    )
    assert wd_req.status_code == 200, wd_req.text
    wd_body = wd_req.json()
    assert wd_body["bom_validation"]["is_bom_matched"] is False
    assert "OUT OF ASSET BOM" in (wd_body["bom_validation"]["warning"] or "")

    # 6. Standalone job (no asset_id) bypasses BOM restriction cleanly
    standalone = client.post(
        "/api/admin/job-cards/dispatch",
        headers=headers,
        json={
            "job_card_no": "JC-STANDALONE-01",
            "asset_id": None,
            "client_name": "Walk-In Client",
            "site_location": "Westlands",
            "assigned_technician": "tech_bom_01",
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-MILK",
                    "item_name": "Food-Grade Milk ATM Dispense Valve Seal",
                    "qty": 1,
                    "uom": "Nos",
                    "erp_unit_price": 2400,
                    "dashboard_unit_price": 2400,
                }
            ],
        },
    )
    assert standalone.status_code == 200, standalone.text
