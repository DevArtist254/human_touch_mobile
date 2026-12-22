"""Phase 1 Operator QR Login security, revocation, rate-limiting & normalization tests."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path
import sys
from fastapi.testclient import TestClient
import pytest

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.models import AllowedContact, RegisterAssetQrRequest, SubjectType
from purveyor_auth.security import normalize_phone


SITE_LAT = -1.1136
SITE_LNG = 36.6421
OFFSITE_LAT = -1.2921
OFFSITE_LNG = 36.8219
ADMIN_HEADERS = {"X-Admin-Key": "purveyor-admin-key"}


class MutableClock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


def _build_env(
    *,
    resend_cooldown_s: int = 60,
    max_per_hour: int = 10,
    absolute_ttl_s: int = 24 * 3600,
    qr_expires_at: datetime | None = None,
):
    clock = MutableClock(datetime(2026, 6, 1, 8, 0, 0, tzinfo=timezone.utc))
    db = PurveyorDatabase(":memory:")
    cfg = AuthConfig(
        expose_debug_otp=True,
        qr_otp_resend_cooldown_seconds=resend_cooldown_s,
        qr_otp_max_challenges_per_hour=max_per_hour,
        qr_session_absolute_ttl_seconds=absolute_ttl_s,
    )
    app = create_app(config=cfg, db=db, time_provider=clock)
    client = TestClient(app)
    service = app.state.auth_service

    qr = service.register_asset_qr_access(
        RegisterAssetQrRequest(
            asset_id="RO-SEC-01",
            site_name="Limuru Plant",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=250.0,
            expires_at=qr_expires_at,
            allowed_contacts=[
                AllowedContact(
                    contact_name="Grace Operator",
                    phone="0712 345 678",
                    role=SubjectType.OPERATOR,
                ),
                AllowedContact(
                    contact_name="Peter Signer",
                    email="Peter.Signer@Client.co.ke",
                    role=SubjectType.CLIENT_SIGNER,
                ),
            ],
        )
    )
    return client, clock, db, qr["qr_token_id"]


def _login_operator(
    client: TestClient,
    clock: MutableClock,
    qr_token_id: str,
    contact: str = "+254712345678",
    channel: str = "sms",
) -> dict:
    ch = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-SEC-01",
            "contact": contact,
            "channel": channel,
        },
    )
    assert ch.status_code == 200, ch.text
    ch_body = ch.json()
    ver = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch_body["challenge_id"],
            "otp_code": ch_body["debug_otp"],
            "location": {
                "lat": SITE_LAT,
                "lng": SITE_LNG,
                "accuracy_m": 12.0,
                "is_mock_location": False,
            },
            "device_timestamp": clock().isoformat(),
        },
    )
    assert ver.status_code == 200, ver.text
    return ver.json()


def test_kenyan_phone_normalization_and_cross_format_login():
    assert normalize_phone("0712 345 678") == "+254712345678"
    assert normalize_phone("0110-123-456") == "+254110123456"
    assert normalize_phone("254712345678") == "+254712345678"
    assert normalize_phone("+2540712345678") == "+254712345678"
    assert normalize_phone("00254 712 345 678") == "+254712345678"
    assert normalize_phone("712345678") == "+254712345678"

    client, clock, _, qr_token_id = _build_env()

    # Registered as "0712 345 678", operator signs in using "254712345678"
    tokens = _login_operator(client, clock, qr_token_id, contact="254712345678", channel="sms")
    assert tokens["subject_id"] == "+254712345678"
    assert tokens["qr_token_id"] == qr_token_id
    assert tokens["geofence_radius_m"] == pytest.approx(250.0)
    assert tokens["site_lat"] == pytest.approx(SITE_LAT)
    assert tokens["site_lng"] == pytest.approx(SITE_LNG)


def test_qr_deactivation_immediately_revokes_active_operator_session():
    client, clock, _, qr_token_id = _build_env()
    tokens = _login_operator(client, clock, qr_token_id)
    headers = {"Authorization": f"Bearer {tokens['access_token']}"}

    assert client.get("/assets/RO-SEC-01/status", headers=headers).status_code == 200

    # Admin deactivates QR token -> active session must be revoked immediately
    res = client.patch(
        f"/api/admin/assets/qr-access/{qr_token_id}/status",
        headers=ADMIN_HEADERS,
        json={"is_active": False},
    )
    assert res.status_code == 200, res.text
    assert res.json()["revoked_sessions"] == 1

    # Existing access token rejected immediately
    after_access = client.get("/assets/RO-SEC-01/status", headers=headers)
    assert after_access.status_code == 403
    assert after_access.json()["error_code"] == "QR_ACCESS_REVOKED"

    # Refresh token rejected immediately
    after_refresh = client.post(
        "/auth/refresh",
        json={
            "refresh_token": tokens["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert after_refresh.status_code == 403
    assert after_refresh.json()["error_code"] == "QR_ACCESS_REVOKED"


def test_qr_token_rotation_generates_opaque_token_and_revokes_old_sessions():
    client, clock, _, old_qr = _build_env()
    tokens = _login_operator(client, clock, old_qr)
    old_headers = {"Authorization": f"Bearer {tokens['access_token']}"}

    rot = client.post(
        f"/api/admin/assets/qr-access/{old_qr}/rotate",
        headers=ADMIN_HEADERS,
        json={"reason": "Sticker replaced"},
    )
    assert rot.status_code == 200, rot.text
    body = rot.json()
    new_qr = body["qr_access"]["qr_token_id"]
    assert new_qr != old_qr
    assert new_qr.startswith("qr_")
    assert len(new_qr) >= 32
    assert body["revoked_sessions"] == 1

    # Old access token rejected
    assert client.get("/assets/RO-SEC-01/status", headers=old_headers).status_code == 403
    # Old QR cannot issue new challenges
    old_chal = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": old_qr, "asset_id": "RO-SEC-01", "contact": "+254712345678", "channel": "sms"},
    )
    assert old_chal.status_code == 404

    # New QR works seamlessly for existing authorized contacts
    new_tokens = _login_operator(client, clock, new_qr, contact="0712345678")
    assert client.get(
        "/assets/RO-SEC-01/status",
        headers={"Authorization": f"Bearer {new_tokens['access_token']}"},
    ).status_code == 200


def test_contact_removal_revokes_only_removed_contact_session():
    client, clock, _, qr_token_id = _build_env()
    op_tokens = _login_operator(client, clock, qr_token_id, contact="0712345678", channel="sms")
    signer_tokens = _login_operator(
        client, clock, qr_token_id, contact="peter.signer@client.co.ke", channel="email"
    )

    # Admin removes Grace using local format
    rem = client.delete(
        "/api/admin/assets/RO-SEC-01/qr-contacts",
        headers=ADMIN_HEADERS,
        params={"contact": "0712 345 678"},
    )
    assert rem.status_code == 200, rem.text
    assert rem.json()["revoked_sessions"] == 1

    # Grace's access & refresh tokens are revoked
    op_check = client.get(
        "/assets/RO-SEC-01/status",
        headers={"Authorization": f"Bearer {op_tokens['access_token']}"},
    )
    assert op_check.status_code == 403
    assert op_check.json()["error_code"] == "CONTACT_ACCESS_REVOKED"

    # Peter remains unaffected
    signer_check = client.get(
        "/assets/RO-SEC-01/status",
        headers={"Authorization": f"Bearer {signer_tokens['access_token']}"},
    )
    assert signer_check.status_code == 200


def test_qr_absolute_session_ttl_caps_sliding_refresh():
    client, clock, _, qr_token_id = _build_env(absolute_ttl_s=18 * 3600)
    tokens = _login_operator(client, clock, qr_token_id)

    # After 10 hours, refresh works and refresh_expires_at is capped to the 18h absolute ceiling
    clock.advance(hours=10)
    r1 = client.post(
        "/auth/refresh",
        json={
            "refresh_token": tokens["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert r1.status_code == 200, r1.text
    t2 = r1.json()
    assert datetime.fromisoformat(t2["refresh_expires_at"]) <= datetime(2026, 6, 2, 2, 0, 0, tzinfo=timezone.utc)

    # Advance past the 18-hour absolute ceiling -> refresh MUST fail with 401 SESSION_EXPIRED
    clock.advance(hours=9)
    r2 = client.post(
        "/auth/refresh",
        json={
            "refresh_token": t2["refresh_token"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert r2.status_code == 401
    assert r2.json()["error_code"] == "SESSION_EXPIRED"


def test_qr_expiry_blocks_active_session():
    start = datetime(2026, 6, 1, 8, 0, 0, tzinfo=timezone.utc)
    client, clock, _, qr_token_id = _build_env(qr_expires_at=start + timedelta(minutes=10))
    tokens = _login_operator(client, clock, qr_token_id)
    headers = {"Authorization": f"Bearer {tokens['access_token']}"}

    assert client.get("/assets/RO-SEC-01/status", headers=headers).status_code == 200

    # QR expires after 10 minutes (before 15-min access token expiry!)
    clock.advance(minutes=11)
    expired = client.get("/assets/RO-SEC-01/status", headers=headers)
    assert expired.status_code == 403
    assert expired.json()["error_code"] == "QR_ACCESS_EXPIRED"


def test_otp_resend_cooldown_prior_invalidation_and_hourly_rate_limit():
    client, clock, _, qr_token_id = _build_env(resend_cooldown_s=60, max_per_hour=3)

    # Dead magic_link channel is rejected
    bad_chan = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-SEC-01",
            "contact": "0712345678",
            "channel": "magic_link",
        },
    )
    assert bad_chan.status_code == 422

    # 1st challenge succeeds
    c1 = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "0712345678", "channel": "sms"},
    )
    assert c1.status_code == 200
    assert c1.json()["resend_available_at"] is not None

    # Immediate resend hits cooldown
    c_too_fast = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "+254712345678", "channel": "sms"},
    )
    assert c_too_fast.status_code == 429
    assert c_too_fast.json()["error_code"] == "OTP_RESEND_COOLDOWN"

    # After cooldown, 2nd challenge succeeds and invalidates 1st challenge
    clock.advance(seconds=61)
    c2 = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "+254712345678", "channel": "sms"},
    )
    assert c2.status_code == 200

    old_verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": c1.json()["challenge_id"],
            "otp_code": c1.json()["debug_otp"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert old_verify.status_code == 401
    assert old_verify.json()["error_code"] == "INVALID_CHALLENGE"

    # 3rd challenge succeeds; 4th within the hour hits hourly rate limit
    clock.advance(seconds=61)
    c3 = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "+254712345678", "channel": "sms"},
    )
    assert c3.status_code == 200

    clock.advance(seconds=61)
    c4 = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "+254712345678", "channel": "sms"},
    )
    assert c4.status_code == 429
    assert c4.json()["error_code"] == "OTP_RATE_LIMITED"


def test_geofence_checked_before_otp_prevents_offsite_oracle_and_enforces_attempt_cap():
    client, _, _, qr_token_id = _build_env()
    ch = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": qr_token_id, "asset_id": "RO-SEC-01", "contact": "0712345678", "channel": "sms"},
    ).json()

    # Off-site with WRONG OTP -> must return 403 OUTSIDE_GEOFENCE (NOT 401 INVALID_OTP)
    offsite_wrong = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch["challenge_id"],
            "otp_code": "000000",
            "location": {"lat": OFFSITE_LAT, "lng": OFFSITE_LNG, "accuracy_m": 15.0, "is_mock_location": False},
        },
    )
    assert offsite_wrong.status_code == 403
    assert offsite_wrong.json()["error_code"] == "OUTSIDE_GEOFENCE"

    # On-site wrong OTPs consume up to 5 attempts; 6th returns 429 OTP_TOO_MANY_ATTEMPTS
    wrong_code = "999999" if ch["debug_otp"] != "999999" else "888888"
    for _ in range(5):
        bad = client.post(
            "/auth/qr/verify",
            json={
                "challenge_id": ch["challenge_id"],
                "otp_code": wrong_code,
                "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            },
        )
        assert bad.status_code == 401
        assert bad.json()["error_code"] == "INVALID_OTP"

    locked = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch["challenge_id"],
            "otp_code": ch["debug_otp"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
        },
    )
    assert locked.status_code == 429
    assert locked.json()["error_code"] == "OTP_TOO_MANY_ATTEMPTS"


def test_admin_qr_contact_deduplication_and_explicit_coordinates_required():
    client, _, _, _ = _build_env()

    # Duplicate contact in local format rejected with 409
    dup = client.post(
        "/api/admin/assets/RO-SEC-01/qr-contacts",
        headers=ADMIN_HEADERS,
        json={"contact_name": "Grace Duplicate", "phone": "+254712345678", "role": "Operator"},
    )
    assert dup.status_code == 409
    assert dup.json()["error_code"] == "DUPLICATE_QR_CONTACT"

    # Uncommissioned asset without site_lat/site_lng rejected (no silent Nairobi default)
    missing_coords = client.post(
        "/api/admin/assets/UNCOMMISSIONED-99/qr-contacts",
        headers=ADMIN_HEADERS,
        json={"contact_name": "New Op", "phone": "0722111222", "role": "Operator"},
    )
    assert missing_coords.status_code == 400
    assert missing_coords.json()["error_code"] == "SITE_COORDINATES_REQUIRED"


def test_commissioned_asset_generates_opaque_qr_token():
    client, _, _, _ = _build_env()
    res = client.post(
        "/api/admin/asset-builds",
        headers=ADMIN_HEADERS,
        params={"commission_now": "true"},
        json={
            "asset_id": "RO-OPAQUE-07",
            "asset_name": "Opaque RO Plant",
            "system_type": "RO_Plant",
            "client_name": "Nakuru Bottlers Ltd",
            "erpnext_customer_id": "CUST-NAKURU-BOTTLERS",
            "site_name": "Nakuru Plant",
            "site_lat": -0.3031,
            "site_lng": 36.0800,
            "geofence_radius_m": 200.0,
            "allowed_contacts": [
                {"name": "John Op", "contact": "0722 999 888", "role": "Operator"},
            ],
            "components": [
                {
                    "erpnext_item_code": "MEM-4040",
                    "item_name": "4040 RO Membrane",
                    "qty": 2,
                    "uom": "Pcs",
                    "valuation_rate": 15000.0,
                }
            ],
        },
    )
    assert res.status_code == 200, res.text
    qr_access = res.json()["asset_qr_access"]
    token_id = qr_access["qr_token_id"]
    assert token_id.startswith("qr_")
    assert len(token_id) >= 32
    assert "OPAQUE" not in token_id
    assert qr_access["allowed_contacts"][0]["phone"] == "+254722999888"


def test_outside_geofence_returns_rich_diagnostic_details():
    client, clock, _, qr_token_id = _build_env()
    mukuru_lat, mukuru_lng = -1.3028, 36.8843

    ch = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-SEC-01",
            "contact": "+254712345678",
            "channel": "sms",
        },
    )
    assert ch.status_code == 200, ch.text
    challenge_id = ch.json()["challenge_id"]
    otp_code = ch.json()["debug_otp_code"]

    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": challenge_id,
            "otp_code": otp_code,
            "device_id": "dev-mukuru-01",
            "device_timestamp_utc": clock().isoformat(),
            "location": {
                "lat": mukuru_lat,
                "lng": mukuru_lng,
                "accuracy_m": 14.0,
                "is_mock_location": False,
            },
        },
    )
    assert verify.status_code == 403, verify.text
    payload = verify.json()
    assert payload["error_code"] == "OUTSIDE_GEOFENCE"
    details = payload["details"]
    assert details["distance_from_site_m"] > 30_000.0
    assert details["distance_m"] == details["distance_from_site_m"]
    assert details["geofence_radius_m"] == 250.0
    assert details["allowed_radius_m"] == 250.0
    assert details["site_lat"] == SITE_LAT
    assert details["site_lng"] == SITE_LNG
    assert details["device_lat"] == mukuru_lat
    assert details["device_lng"] == mukuru_lng
    assert details["accuracy_m"] == 14.0


def test_admin_update_asset_geofence_fixes_mukuru_kwa_njenga_operator_login():
    client, clock, _, qr_token_id = _build_env()
    mukuru_lat, mukuru_lng = -1.3028, 36.8843

    patch = client.patch(
        "/api/admin/assets/RO-SEC-01/geofence",
        headers=ADMIN_HEADERS,
        json={
            "site_lat": mukuru_lat,
            "site_lng": mukuru_lng,
            "geofence_radius_m": 300.0,
            "site_name": "Mukuru Kwa Njenga Site",
        },
    )
    assert patch.status_code == 200, patch.text
    patch_body = patch.json()
    assert patch_body["updated_qr_rows"] >= 1
    assert patch_body["site_lat"] == mukuru_lat
    assert patch_body["site_lng"] == mukuru_lng

    users_res = client.get("/api/admin/users", headers=ADMIN_HEADERS)
    assert users_res.status_code == 200, users_res.text
    matching = [
        c for c in users_res.json()["qr_contacts"] if c["asset_id"] == "RO-SEC-01"
    ]
    assert matching
    assert matching[0]["site_lat"] == mukuru_lat
    assert matching[0]["site_lng"] == mukuru_lng
    assert matching[0]["geofence_radius_m"] == 300.0

    ch = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-SEC-01",
            "contact": "+254712345678",
            "channel": "sms",
        },
    )
    assert ch.status_code == 200, ch.text

    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch.json()["challenge_id"],
            "otp_code": ch.json()["debug_otp_code"],
            "device_id": "dev-mukuru-02",
            "device_timestamp_utc": clock().isoformat(),
            "location": {
                "lat": mukuru_lat,
                "lng": mukuru_lng,
                "accuracy_m": 18.0,
                "is_mock_location": False,
            },
        },
    )
    assert verify.status_code == 200, verify.text
    assert verify.json()["scoped_asset_id"] == "RO-SEC-01"

