"""Integration tests for Asset Service Requests & Assistance Tickets."""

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
    AllowedContact,
    RegisterAssetQrRequest,
    SubjectType,
)


@pytest.fixture()
def env():
    config = AuthConfig(
        signing_secret="test-secret-key-service-requests",
        database_path=":memory:",
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
    )
    app = create_app(config=config)
    db = app.state.db
    service = app.state.service

    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr_asset_test",
            asset_id="ASSET-RO-001",
            site_name="Dairy Factory Site",
            site_lat=-1.292100,
            site_lng=36.821900,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(contact_name="Site Operator", phone="+254700000000", role=SubjectType.OPERATOR)
            ],
        )
    )

    client = TestClient(app)
    return {
        "app": app,
        "db": db,
        "service": service,
        "client": client,
        "admin_headers": {"X-Admin-Key": "test-admin-key"},
    }


def test_create_and_list_service_requests(env):
    client = env["client"]
    admin_headers = env["admin_headers"]

    # 1. Create a service request using Admin Key
    req_payload = {
        "idempotency_key": "sr-idem-001",
        "category": "BREAKDOWN",
        "urgency": "High",
        "description": "High pressure pump tripped on over-current fault.",
        "photo_attachment_ids": ["photo_123"],
    }
    resp = client.post("/api/ops/assets/ASSET-RO-001/service-requests", json=req_payload, headers=admin_headers)
    assert resp.status_code == 200, resp.text
    data = resp.json()
    assert "service_request" in data
    sr = data["service_request"]
    assert sr["asset_id"] == "ASSET-RO-001"
    assert sr["category"] == "BREAKDOWN"
    assert sr["urgency"] == "High"
    assert sr["status"] == "OPEN"

    # 2. Duplicate submission with same idempotency key returns deduplicated result
    resp_dup = client.post("/api/ops/assets/ASSET-RO-001/service-requests", json=req_payload, headers=admin_headers)
    assert resp_dup.status_code == 200
    assert resp_dup.json()["deduplicated"] is True

    # 3. Verify auto-posted message in the Asset Chat Channel
    messages_resp = client.get("/api/ops/chat/messages?channel_id=asset-ASSET-RO-001", headers=admin_headers)
    assert messages_resp.status_code == 200
    msg_data = messages_resp.json()
    assert msg_data["count"] >= 1
    contents = [m.get("body_text") or m.get("content") or "" for m in msg_data["messages"]]
    assert any("High pressure pump tripped" in c for c in contents)

    # 4. List service requests for asset
    list_resp = client.get("/api/ops/assets/ASSET-RO-001/service-requests", headers=admin_headers)
    assert list_resp.status_code == 200
    assert list_resp.json()["count"] == 1

    # 5. Update service request status
    request_id = sr["request_id"]
    update_resp = client.patch(
        f"/api/ops/service-requests/{request_id}/status",
        json={"status": "DISPATCHED_TO_JOB_CARD", "job_card_id": "JC-2026-001"},
        headers=admin_headers,
    )
    assert update_resp.status_code == 200
    updated_sr = update_resp.json()["service_request"]
    assert updated_sr["status"] == "DISPATCHED_TO_JOB_CARD"
    assert updated_sr["job_card_id"] == "JC-2026-001"
