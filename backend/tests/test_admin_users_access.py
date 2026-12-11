"""Tests for Admin Identity, Device MDM & Geofenced QR Contact Governance APIs."""

from __future__ import annotations

from datetime import datetime, timezone
from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


ADMIN_HEADERS = {"X-Admin-Key": "test-admin-key"}


def _build_client() -> TestClient:
    cfg = AuthConfig(
        signing_secret="test-jwt-secret-key-for-users-access-governance",
        admin_api_key="test-admin-key",
        database_path=":memory:",
    )
    db = PurveyorDatabase(":memory:")
    now_holder = [datetime(2026, 7, 10, 9, 0, 0, tzinfo=timezone.utc)]
    app = create_app(config=cfg, db=db, time_provider=lambda: now_holder[0])
    return TestClient(app)


def test_admin_user_lifecycle_device_approval_and_session_revocation():
    client = _build_client()

    # 1. Create a Technician with a Pending_Approval Android device
    create_res = client.post(
        "/api/admin/users",
        headers=ADMIN_HEADERS,
        json={
            "username": "kamau.tech",
            "full_name": "James Kamau",
            "password": "StrongPassword123!",
            "role": "Technician",
            "device_id": "android-pixel-kamau-01",
            "device_label": "Samsung XCover Pro (Nairobi)",
            "auto_approve_device": False,
        },
    )
    assert create_res.status_code == 200, create_res.text
    payload = create_res.json()
    tech_id = payload["account"]["technician_id"]
    assert payload["account"]["role"] == "Technician"
    assert "password_hash" not in payload["account"]
    assert payload["device"]["status"] == "Pending_Approval"

    # Duplicate username blocked with 409
    dup_res = client.post(
        "/api/admin/users",
        headers=ADMIN_HEADERS,
        json={
            "username": "kamau.tech",
            "full_name": "Duplicate User",
            "password": "StrongPassword123!",
            "role": "Technician",
        },
    )
    assert dup_res.status_code == 409

    # 2. Directory lists account + pending device
    dir_res = client.get("/api/admin/users", headers=ADMIN_HEADERS)
    assert dir_res.status_code == 200
    dir_data = dir_res.json()
    assert dir_data["summary"]["total_accounts"] == 1
    assert dir_data["summary"]["pending_devices"] == 1
    assert dir_data["accounts"][0]["primary_device_status"] == "Pending_Approval"

    # 3. Approve device and log in as technician
    approve_res = client.post(
        "/admin/devices/android-pixel-kamau-01/approve",
        headers=ADMIN_HEADERS,
    )
    assert approve_res.status_code == 200
    assert approve_res.json()["status"] == "Active"

    login_res = client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": "android-pixel-kamau-01"},
        json={
            "username": "kamau.tech",
            "password": "StrongPassword123!",
            "location": {
                "lat": -1.2921,
                "lng": 36.8219,
                "accuracy_m": 12.0,
                "is_mock_location": False,
            },
        },
    )
    assert login_res.status_code == 200, login_res.text

    dir_after_login = client.get("/api/admin/users", headers=ADMIN_HEADERS).json()
    assert dir_after_login["summary"]["active_sessions_count"] == 1
    assert dir_after_login["accounts"][0]["active_sessions_count"] == 1

    # 4. Suspend user -> immediately revokes active sessions
    suspend_res = client.patch(
        f"/api/admin/users/{tech_id}",
        headers=ADMIN_HEADERS,
        json={"is_active": False, "role": "Inventory_Manager"},
    )
    assert suspend_res.status_code == 200
    assert suspend_res.json()["account"]["is_active"] is False
    assert suspend_res.json()["account"]["role"] == "Inventory_Manager"
    assert suspend_res.json()["revoked_sessions"] == 1

    dir_after_suspend = client.get("/api/admin/users", headers=ADMIN_HEADERS).json()
    assert dir_after_suspend["summary"]["suspended_accounts"] == 1
    assert dir_after_suspend["summary"]["active_sessions_count"] == 0


def test_admin_qr_contacts_creation_and_deactivation():
    client = _build_client()

    # Add an Operator and a Client_Signer to RO-PLANT-01
    r1 = client.post(
        "/api/admin/assets/RO-PLANT-01/qr-contacts",
        headers=ADMIN_HEADERS,
        json={
            "contact_name": "Grace Wanjiku",
            "phone": "+254712345678",
            "role": "Operator",
            "site_name": "Limuru Bottling Plant",
            "site_lat": -1.1136,
            "site_lng": 36.6421,
            "geofence_radius_m": 200,
        },
    )
    assert r1.status_code == 200, r1.text
    qr_token_id = r1.json()["qr_access"]["qr_token_id"]

    r2 = client.post(
        "/api/admin/assets/RO-PLANT-01/qr-contacts",
        headers=ADMIN_HEADERS,
        json={
            "contact_name": "Peter Kamau",
            "email": "ops@highlandsdairy.co.ke",
            "role": "Client_Signer",
        },
    )
    assert r2.status_code == 200
    assert r2.json()["qr_access"]["qr_token_id"] == qr_token_id
    assert len(r2.json()["qr_access"]["allowed_contacts"]) == 2

    # Directory returns flattened QR contacts with #asset-RO-PLANT-01 channel handle
    dir_data = client.get("/api/admin/users", headers=ADMIN_HEADERS).json()
    assert dir_data["summary"]["qr_contacts_count"] == 2
    assert dir_data["summary"]["active_qr_contacts_count"] == 2
    assert all(c["channel_handle"] == "#asset-RO-PLANT-01" for c in dir_data["qr_contacts"])

    # Deactivate QR access token
    toggle = client.patch(
        f"/api/admin/assets/qr-access/{qr_token_id}/status",
        headers=ADMIN_HEADERS,
        json={"is_active": False},
    )
    assert toggle.status_code == 200
    assert toggle.json()["qr_access"]["is_active"] is False

    dir_after = client.get("/api/admin/users", headers=ADMIN_HEADERS).json()
    assert dir_after["summary"]["active_qr_contacts_count"] == 0
