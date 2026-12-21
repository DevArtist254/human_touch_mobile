"""Integration tests for Unified Work Order & Part Requests with Automatic Transport Billing."""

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
from purveyor_auth.models import (
    RegisterAssetQrRequest,
    RegisterDeviceRequest,
)


@pytest.fixture()
def env():
    config = AuthConfig(
        signing_secret="test-secret-key-unified-requests",
        database_path=":memory:",
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
    )
    app = create_app(config=config)
    db = app.state.db
    service = app.state.service

    # Seed technician + approved device + asset + job card
    service.register_technician(
        technician_id="tech_001",
        username="jdoe",
        full_name="Jane Doe",
        password="StrongPassword!2026",
    )
    service.register_device(
        RegisterDeviceRequest(
            device_id="dev-android-001",
            device_label="Pixel 9 Field Unit",
            assigned_technician="tech_001",
            platform="Android",
            app_version="2.4.0",
            auto_approve=True,
        )
    )

    # Seed a Job Card directly in DB
    now_str = datetime.now(timezone.utc).isoformat()
    db.save_job_card(
        {
            "id": "JC-UNIFIED-001",
            "job_card_no": "JC-2026-9999",
            "asset_id": "ASSET-UNIFIED-01",
            "channel_id": "asset-ASSET-UNIFIED-01",
            "channel_scope": "ASSET",
            "client_name": "Dairy Farm Ltd",
            "erpnext_customer_id": "CUST-001",
            "site_name": "Dairy Plant Site",
            "site_location": "Nairobi Plant",
            "system_type": "RO Plant",
            "job_type": "Complains/Faults",
            "urgency": "High",
            "status": "In_Progress",
            "assigned_technician": "jdoe",
            "assigned_technicians": ["jdoe"],
            "scheduled_at": now_str,
            "device_id": "dev-android-001",
            "idempotency_key": "jc-idem-unified-001",
            "device_timestamp": now_str,
            "server_received_at": now_str,
            "updated_at": now_str,
            "verification_status": "Verified",
            "currency": "KES",
            "billing_config": {
                "hourly_labor_rate": 1000.0,
                "technician_count": 1,
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 2000.0,
                "transport_billed_amount": None, # Unset initially
                "currency": "KES",
            },
            "cost_breakdown": {"grand_total": 0.0},
        }
    )

    client = TestClient(app)
    return {
        "app": app,
        "db": db,
        "service": service,
        "client": client,
        "admin_headers": {"X-Admin-Key": "test-admin-key"},
    }


def test_unified_additional_request_flow(env):
    client = env["client"]
    admin_headers = env["admin_headers"]

    # 1. Submit unified request (Work order items + Parts + transport rate fed by tech)
    req_payload = {
        "idempotency_key": "uar-idem-100",
        "reason": "Discovered broken RO membrane vessel and faulty high pressure gauge during inspection.",
        "work_items": [
            {
                "title": "Replace RO Membrane Vessel",
                "description": "Remove cracked pressure vessel and re-pipe feed line.",
                "category": "Repair",
                "qty": 1.0,
                "unit_rate": 2500.0,
            }
        ],
        "part_items": [
            {
                "part_number": "MEM-VESSEL-8040",
                "item_name": "8040 FRP Pressure Vessel",
                "qty": 1.0,
                "unit_price": 18500.0,
            }
        ],
        "transport_rate": 2200.0, # Transport rate fed by tech
    }

    resp = client.post("/api/ops/job-cards/JC-UNIFIED-001/unified-additional-requests", json=req_payload, headers=admin_headers)
    assert resp.status_code == 200, resp.text
    data = resp.json()
    assert "request" in data
    uar = data["request"]
    assert uar["job_card_id"] == "JC-UNIFIED-001"
    assert uar["approval_status"] == "PENDING_APPROVAL"
    assert len(uar["work_items"]) == 1
    assert len(uar["part_items"]) == 1
    assert uar["transport_rate"] == 2200.0

    # 2. List unified requests
    list_resp = client.get("/api/ops/job-cards/JC-UNIFIED-001/unified-additional-requests", headers=admin_headers)
    assert list_resp.status_code == 200
    assert list_resp.json()["count"] == 1

    # 3. Approve request and verify automatic transport fee calculation
    approve_payload = {
        "approved_transport_rate": 2200.0,
    }
    request_id = uar["request_id"]
    app_resp = client.post(
        f"/api/ops/job-cards/JC-UNIFIED-001/unified-additional-requests/{request_id}/approve",
        json=approve_payload,
        headers=admin_headers,
    )
    assert app_resp.status_code == 200, app_resp.text
    app_data = app_resp.json()
    assert app_data["applied_transport_rate"] == 2200.0
    assert app_data["request"]["approval_status"] == "APPROVED"

    # 4. Verify Job Card's billing config has transport_billed_amount attached
    updated_jc = env["db"].get_job_card_by_id("JC-UNIFIED-001")
    bc = updated_jc["billing_config"]
    assert bc["transport_billed_amount"] == 2200.0
    assert bc["transport_admin_override"] is True
