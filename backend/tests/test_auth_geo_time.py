"""Automated tests for Purveyor Geo-Bound Refresh Tokens, Server Time Authority & Scoped Auth."""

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
# ~222m north of SITE_LAT (1 deg lat ~= 111,195 m -> 0.002 deg ~= 222.4m)
DRIFT_EDGE_LAT = SITE_LAT + 0.0020
# ~1.1km north of SITE_LAT
FAR_OFFSITE_LAT = SITE_LAT + 0.0100


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


@pytest.fixture()
def env():
    clock = MutableClock(datetime(2026, 12, 9, 12, 0, 0, tzinfo=timezone.utc))
    config = AuthConfig(
        signing_secret="test-secret-key-256bit",
        database_path=":memory:",
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
        clock_skew_threshold_seconds=300.0,
        max_gps_accuracy_m=500.0,
    )
    app = create_app(config=config, time_provider=clock)
    service = app.state.service
    db = app.state.db

    # Seed technician + approved device + two assets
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
    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr_asset_100",
            asset_id="ASSET-100",
            site_name="Nairobi Industrial Plant A",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(
                    contact_name="Samuel Operator",
                    phone="+254700111222",
                    email="sam.op@client.co",
                    role=SubjectType.OPERATOR,
                ),
                AllowedContact(
                    contact_name="Claire Signer",
                    phone="+254700333444",
                    email="claire.sign@client.co",
                    role=SubjectType.CLIENT_SIGNER,
                ),
            ],
        )
    )
    service.register_asset_qr_access(
        RegisterAssetQrRequest(
            qr_token_id="qr_asset_200",
            asset_id="ASSET-200",
            site_name="Mombasa Depot B",
            site_lat=-4.0435,
            site_lng=39.6682,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(
                    contact_name="Other Op",
                    phone="+254799000111",
                    role=SubjectType.OPERATOR,
                ),
            ],
        )
    )

    client = TestClient(app)
    yield {"client": client, "clock": clock, "service": service, "db": db, "admin_headers": {"X-Admin-Key": "test-admin-key"}}
    db.close()


def _login_technician(client: TestClient, clock: MutableClock, device_id: str = "dev-android-001", device_ts: datetime | None = None):
    return client.post(
        "/auth/technician/login",
        headers={"X-Device-Id": device_id},
        json={
            "username": "jdoe",
            "password": "StrongPassword!2026",
            "app_version": "2.4.0",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            "site_lat": SITE_LAT,
            "site_lng": SITE_LNG,
            "geofence_radius_m": 200.0,
            "device_timestamp": (device_ts or clock()).isoformat(),
            "monotonic_elapsed_ms": 100_000,
        },
    )


def _login_qr_scoped(client: TestClient, clock: MutableClock, contact: str, lat: float = SITE_LAT, lng: float = SITE_LNG, accuracy_m: float = 15.0, is_mock: bool = False):
    ch = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": "qr_asset_100",
            "asset_id": "ASSET-100",
            "contact": contact,
            "channel": "sms",
        },
    )
    assert ch.status_code == 200, ch.text
    challenge_data = ch.json()
    return client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": challenge_data["challenge_id"],
            "otp_code": challenge_data["debug_otp"],
            "location": {"lat": lat, "lng": lng, "accuracy_m": accuracy_m, "is_mock_location": is_mock},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 50_000,
        },
    )


def test_refresh_token_rotation_and_reuse_revokes_entire_family(env):
    client, clock, db = env["client"], env["clock"], env["db"]

    login_resp = _login_technician(client, clock)
    assert login_resp.status_code == 200
    t1 = login_resp.json()

    # Rotate refresh token once (t1 -> t2)
    clock.advance(minutes=10)
    r1 = client.post(
        "/auth/refresh",
        headers={"X-Device-Id": "dev-android-001"},
        json={
            "refresh_token": t1["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 700_000,
        },
    )
    assert r1.status_code == 200
    t2 = r1.json()
    assert t2["refresh_token"] != t1["refresh_token"]

    # Replay / reuse the already rotated t1 refresh token -> must revoke entire family!
    replay = client.post(
        "/auth/refresh",
        headers={"X-Device-Id": "dev-android-001"},
        json={
            "refresh_token": t1["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert replay.status_code == 401
    assert replay.json()["error_code"] == "REFRESH_TOKEN_REUSE_DETECTED"

    # Even the previously valid descendant token t2 is now revoked
    subsequent = client.post(
        "/auth/refresh",
        headers={"X-Device-Id": "dev-android-001"},
        json={
            "refresh_token": t2["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert subsequent.status_code == 401
    assert subsequent.json()["error_code"] == "REFRESH_TOKEN_REUSE_DETECTED"

    # Active access token from that session is also immediately rejected
    status_resp = client.get(
        "/assets/ASSET-100/status",
        headers={"Authorization": f"Bearer {t2['access_token']}", "X-Device-Id": "dev-android-001"},
    )
    assert status_resp.status_code == 401
    assert status_resp.json()["error_code"] == "SESSION_REVOKED"

    # Security alert recorded in immutable audit trail
    logs = db.list_audit_logs(session_id=t1["session_id"], action_type="TOKEN_REFRESH")
    assert any(l["verification_status"] == "Rejected" and l["metadata"].get("security_alert") == "REFRESH_TOKEN_REUSE_DETECTED" for l in logs)


def test_geofence_accuracy_tolerance_mock_flagging_and_outside_rejection(env):
    client, clock, db = env["client"], env["clock"], env["db"]

    # 1. Machine-scoped operator slightly past 200m (~222m), but accuracy_m=30m -> (222 - 30) = 192 <= 200 -> ALLOWED
    op_resp = _login_qr_scoped(client, clock, "+254700111222", lat=DRIFT_EDGE_LAT, lng=SITE_LNG, accuracy_m=30.0)
    assert op_resp.status_code == 200, op_resp.text
    op_tokens = op_resp.json()
    assert op_tokens["within_geofence"] is True

    # 2. Refresh outside geofence (~1.1km away) -> 403 OUTSIDE_GEOFENCE + GEO_MISMATCH logged
    offsite_refresh = client.post(
        "/auth/refresh",
        json={
            "refresh_token": op_tokens["refresh_token"],
            "location": {"lat": FAR_OFFSITE_LAT, "lng": SITE_LNG, "accuracy_m": 15.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert offsite_refresh.status_code == 403
    assert offsite_refresh.json()["error_code"] == "OUTSIDE_GEOFENCE"

    # 3. Refresh with GPS accuracy exceeding cap (> 500m) -> rejected
    low_acc_refresh = client.post(
        "/auth/refresh",
        json={
            "refresh_token": op_tokens["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 750.0, "is_mock_location": False},
        },
    )
    assert low_acc_refresh.status_code == 403
    assert low_acc_refresh.json()["error_code"] == "LOCATION_ACCURACY_TOO_LOW"

    # 4. Refresh with mock location -> rejected with MOCK_LOCATION_DETECTED
    mock_refresh = client.post(
        "/auth/refresh",
        json={
            "refresh_token": op_tokens["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 5.0, "is_mock_location": True},
        },
    )
    assert mock_refresh.status_code == 403
    assert mock_refresh.json()["error_code"] == "MOCK_LOCATION_DETECTED"

    # Verify GEO_MISMATCH entries were logged with mock flag preserved
    geo_logs = db.list_audit_logs(asset_id="ASSET-100", action_type="GEO_MISMATCH")
    assert len(geo_logs) >= 3
    assert any(g["is_mock_location"] is True and g["verification_status"] == "Rejected" for g in geo_logs)


def test_technician_offsite_travel_allowed_but_false_site_arrival_flagged(env):
    client, clock, db = env["client"], env["clock"], env["db"]

    tech = _login_technician(client, clock).json()
    headers = {"Authorization": f"Bearer {tech['access_token']}", "X-Device-Id": "dev-android-001"}

    # Travel milestone off-site is allowed & Verified
    travel = client.post(
        "/technician/travel-milestones",
        headers=headers,
        json={
            "idempotency_key": "travel-001",
            "milestone_type": "TRAVEL_MILESTONE",
            "asset_id": "ASSET-100",
            "location": {"lat": FAR_OFFSITE_LAT, "lng": SITE_LNG, "accuracy_m": 20.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 150_000,
        },
    )
    assert travel.status_code == 200
    assert travel.json()["verification_status"] == "Verified"
    assert travel.json()["distance_from_site_m"] > 900

    # Claiming SITE_ARRIVAL far from site is NOT hard-bricked, but Flagged_Review + GEO_MISMATCH logged
    arrival = client.post(
        "/technician/travel-milestones",
        headers=headers,
        json={
            "idempotency_key": "arrival-001",
            "milestone_type": "SITE_ARRIVAL",
            "asset_id": "ASSET-100",
            "location": {"lat": FAR_OFFSITE_LAT, "lng": SITE_LNG, "accuracy_m": 20.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 200_000,
        },
    )
    assert arrival.status_code == 200
    assert arrival.json()["verification_status"] == "Flagged_Review"
    geo_logs = db.list_audit_logs(session_id=tech["session_id"], action_type="GEO_MISMATCH")
    assert len(geo_logs) == 1
    assert geo_logs[0]["verification_status"] == "Flagged_Review"


def test_revoked_technician_device_rejected_everywhere(env):
    client, clock, admin_headers = env["client"], env["clock"], env["admin_headers"]

    login_resp = _login_technician(client, clock)
    assert login_resp.status_code == 200
    tokens = login_resp.json()

    # Admin marks device Lost_Stolen
    revoke_resp = client.post(
        "/admin/devices/dev-android-001/revoke",
        headers=admin_headers,
        json={"status": "Lost_Stolen", "reason": "Reported stolen in field"},
    )
    assert revoke_resp.status_code == 200
    assert revoke_resp.json()["revoked_sessions"] == 1

    # 1. Existing access token immediately returns 403 DEVICE_REVOKED
    api_resp = client.get(
        "/erp/billing-rates",
        headers={"Authorization": f"Bearer {tokens['access_token']}", "X-Device-Id": "dev-android-001"},
    )
    assert api_resp.status_code == 403
    assert api_resp.json()["error_code"] == "DEVICE_REVOKED"

    # 2. Refresh attempt returns 403 DEVICE_REVOKED
    ref_resp = client.post(
        "/auth/refresh",
        headers={"X-Device-Id": "dev-android-001"},
        json={
            "refresh_token": tokens["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert ref_resp.status_code == 403
    assert ref_resp.json()["error_code"] == "DEVICE_REVOKED"

    # 3. Fresh login attempt returns 403 DEVICE_REVOKED
    relogin = _login_technician(client, clock)
    assert relogin.status_code == 403
    assert relogin.json()["error_code"] == "DEVICE_REVOKED"


def test_cross_asset_and_internal_erp_rejected_for_qr_scoped_tokens(env):
    client, clock = env["client"], env["clock"]

    op_tokens = _login_qr_scoped(client, clock, "sam.op@client.co").json()
    op_headers = {"Authorization": f"Bearer {op_tokens['access_token']}"}

    # Allowed: own asset status & meter log
    own_status = client.get("/assets/ASSET-100/status", headers=op_headers)
    assert own_status.status_code == 200

    own_meter = client.post(
        "/assets/ASSET-100/meter-logs",
        headers=op_headers,
        json={
            "idempotency_key": "meter-100-1",
            "meter_reading": 4821.5,
            "unit": "kWh",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 60_000,
        },
    )
    assert own_meter.status_code == 200
    assert own_meter.json()["verification_status"] == "Verified"

    # Blocked: cross-asset status & meter log on ASSET-200
    cross_status = client.get("/assets/ASSET-200/status", headers=op_headers)
    assert cross_status.status_code == 403
    assert cross_status.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    cross_meter = client.post(
        "/assets/ASSET-200/meter-logs",
        headers=op_headers,
        json={
            "idempotency_key": "meter-200-1",
            "meter_reading": 99.0,
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert cross_meter.status_code == 403
    assert cross_meter.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    # Blocked: internal ERP billing rates, stock/invoices, and client sign-off (operator != client_signer)
    assert client.get("/erp/billing-rates", headers=op_headers).status_code == 403
    assert client.get("/erp/stock-invoices", headers=op_headers).status_code == 403
    sign_attempt = client.post(
        "/assets/ASSET-100/client-sign-off",
        headers=op_headers,
        json={
            "idempotency_key": "sign-op-1",
            "job_card_id": "JC-01",
            "signer_name": "Sam",
            "signature_hash": "abc",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert sign_attempt.status_code == 403
    assert sign_attempt.json()["error_code"] == "FORBIDDEN_ROLE"

    # Client_Signer CAN sign off on ASSET-100 within geofence, NOT on ASSET-200
    signer_tokens = _login_qr_scoped(client, clock, "claire.sign@client.co").json()
    signer_headers = {"Authorization": f"Bearer {signer_tokens['access_token']}"}
    ok_sign = client.post(
        "/assets/ASSET-100/client-sign-off",
        headers=signer_headers,
        json={
            "idempotency_key": "sign-claire-1",
            "job_card_id": "JC-01",
            "signer_name": "Claire Signer",
            "signature_hash": "sha256:deadbeef",
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert ok_sign.status_code == 200
    assert ok_sign.json()["verification_status"] == "Verified"


def test_server_time_authority_clock_skew_flagging_and_offline_monotonic_reconstruction(env):
    client, clock, db = env["client"], env["clock"], env["db"]

    tech = _login_technician(client, clock).json()
    headers = {"Authorization": f"Bearer {tech['access_token']}", "X-Device-Id": "dev-android-001"}

    # 1. Real-time request with backdated phone clock (2 hours behind server) -> flagged CLOCK_SKEW_FLAGGED, data STILL preserved!
    backdated_ts = clock() - timedelta(hours=2)
    skewed_meter = client.post(
        "/assets/ASSET-100/meter-logs",
        headers=headers,
        json={
            "idempotency_key": "meter-skew-001",
            "meter_reading": 5000.0,
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": backdated_ts.isoformat(),
            "monotonic_elapsed_ms": 200_000,
            "is_offline_queued": False,
        },
    )
    assert skewed_meter.status_code == 200
    body = skewed_meter.json()
    assert body["clock_skew_flagged"] is True
    assert body["clock_skew_seconds"] == pytest.approx(7200.0, abs=1.0)
    assert body["verification_status"] == "Flagged_Review"
    assert datetime.fromisoformat(body["server_received_at"]) == clock()

    skew_logs = db.list_audit_logs(session_id=tech["session_id"], action_type="CLOCK_SKEW_FLAGGED")
    assert len(skew_logs) >= 1

    # 2. Offline queue synced 45 minutes later after user manipulated phone clock backwards mid-job!
    # Access token (15m TTL) has expired -> client refreshes via geo-bound /auth/refresh first.
    clock.advance(minutes=45)
    expired_attempt = client.post("/sync/events", headers=headers, json={"events": []})
    assert expired_attempt.status_code == 401
    assert expired_attempt.json()["error_code"] == "TOKEN_EXPIRED"

    refreshed = client.post(
        "/auth/refresh",
        headers={"X-Device-Id": "dev-android-001"},
        json={
            "refresh_token": tech["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 3_700_000,
        },
    )
    assert refreshed.status_code == 200
    headers = {"Authorization": f"Bearer {refreshed.json()['access_token']}", "X-Device-Id": "dev-android-001"}

    # Monotonic intervals: 1_000_000 -> 2_800_000 (30 min active) -> 3_400_000 (10 min break)
    # Even though device_timestamp jumped backwards by 3 hours, reconstructed durations must be exact!
    sync_payload = {
        "events": [
            {
                "idempotency_key": "offline-evt-1",
                "action_type": "TIMER_EVENT",
                "asset_id": "ASSET-100",
                "device_timestamp": (clock() - timedelta(minutes=45)).isoformat(),
                "monotonic_elapsed_ms": 1_000_000,
                "state_transition": "ACTIVE_START",
                "is_offline_queued": True,
                "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            },
            {
                "idempotency_key": "offline-evt-2",
                "action_type": "TIMER_EVENT",
                "asset_id": "ASSET-100",
                # Tampered wall clock jumped backwards 3 hours!
                "device_timestamp": (clock() - timedelta(hours=3, minutes=45)).isoformat(),
                "monotonic_elapsed_ms": 2_800_000,
                "state_transition": "BREAK_START",
                "is_offline_queued": True,
                "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            },
            {
                "idempotency_key": "offline-evt-3",
                "action_type": "TIMER_EVENT",
                "asset_id": "ASSET-100",
                "device_timestamp": (clock() - timedelta(hours=3, minutes=35)).isoformat(),
                "monotonic_elapsed_ms": 3_400_000,
                "state_transition": "ACTIVE_RESUME",
                "is_offline_queued": True,
                "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            },
        ]
    }
    sync_resp = client.post("/sync/events", headers=headers, json=sync_payload)
    assert sync_resp.status_code == 200
    sync_data = sync_resp.json()
    assert sync_data["total_reconstructed_duration_ms"] == 2_400_000  # 1_800_000 + 600_000
    events = sync_data["events"]
    assert events[0]["reconstructed_duration_ms"] is None
    assert events[1]["reconstructed_duration_ms"] == 1_800_000
    assert events[2]["reconstructed_duration_ms"] == 600_000

    # 3. Retrying the exact same batch is idempotent (deduplicated=True, same event_id)
    retry_resp = client.post("/sync/events", headers=headers, json=sync_payload)
    assert retry_resp.status_code == 200
    retry_events = retry_resp.json()["events"]
    assert all(e["deduplicated"] is True for e in retry_events)
    assert retry_events[1]["event_id"] == events[1]["event_id"]

    # 4. Server time authority endpoint returns authoritative UTC timestamp
    time_resp = client.get("/time/authority")
    assert time_resp.status_code == 200
    assert datetime.fromisoformat(time_resp.json()["server_time_utc"]) == clock()
