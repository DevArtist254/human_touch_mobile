"""Phase 2 tests: OTP Email/SMS Delivery Integrators + Dashboard Admin OTP Test Generator."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from email.message import EmailMessage
import json
from pathlib import Path
import re
import sys
from urllib.parse import parse_qs

from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.models import AllowedContact, RegisterAssetQrRequest, SubjectType


SITE_LAT = -1.1136
SITE_LNG = 36.6421
ADMIN_HEADERS = {"X-Admin-Key": "purveyor-admin-key"}


class MutableClock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


def _setup_env(*, expose_debug_otp: bool = False):
    clock = MutableClock(datetime(2026, 6, 2, 9, 0, 0, tzinfo=timezone.utc))
    db = PurveyorDatabase(":memory:")
    cfg = AuthConfig(
        expose_debug_otp=expose_debug_otp,
        qr_otp_resend_cooldown_seconds=0,
    )
    http_calls: list[dict] = []
    smtp_calls: list[dict] = []
    http_next_response = {"status": 200, "body": '{"SMSMessageData":{"Recipients":[{"status":"Success","messageId":"AT-MSG-001"}]}}'}

    def fake_http_sender(url: str, body: bytes, headers: dict[str, str], timeout: float) -> tuple[int, str]:
        http_calls.append({"url": url, "body": body.decode("utf-8"), "headers": headers, "timeout": timeout})
        return int(http_next_response["status"]), str(http_next_response["body"])

    def fake_smtp_sender(
        host: str,
        port: int,
        use_tls: bool,
        username: str,
        password: str,
        msg: EmailMessage,
        timeout: float,
    ) -> None:
        smtp_calls.append(
            {
                "host": host,
                "port": port,
                "use_tls": use_tls,
                "username": username,
                "password": password,
                "from": msg["From"],
                "to": msg["To"],
                "subject": msg["Subject"],
                "body": msg.get_body(preferencelist=("plain",)).get_content(),
            }
        )

    app = create_app(
        config=cfg,
        db=db,
        time_provider=clock,
        otp_http_sender=fake_http_sender,
        otp_smtp_sender=fake_smtp_sender,
    )
    client = TestClient(app)
    qr = app.state.auth_service.register_asset_qr_access(
        RegisterAssetQrRequest(
            asset_id="RO-OTP-01",
            site_name="Limuru Plant",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(
                    contact_name="Grace Operator",
                    phone="+254712345678",
                    email="grace@limuru.co.ke",
                    role=SubjectType.OPERATOR,
                ),
            ],
        )
    )
    return client, clock, db, qr["qr_token_id"], http_calls, smtp_calls, http_next_response


def test_prod_mode_fails_closed_when_no_provider_configured():
    client, _, _, qr_token_id, _, _, _ = _setup_env(expose_debug_otp=False)

    res = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "0712345678",
            "channel": "sms",
        },
    )
    assert res.status_code == 503
    assert res.json()["error_code"] == "OTP_PROVIDER_NOT_CONFIGURED"


def test_settings_encrypts_secrets_and_dispatches_africas_talking_sms():
    client, clock, db, qr_token_id, http_calls, _, _ = _setup_env(expose_debug_otp=False)

    save = client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={
            "sms_enabled": True,
            "sms_provider": "africas_talking",
            "sms_username_or_sid": "purveyor_live",
            "sms_api_key": "at_super_secret_key_999",
            "sms_sender_id": "PURVEYOR",
            "sms_sandbox": False,
        },
    )
    assert save.status_code == 200, save.text
    settings = save.json()["settings"]
    assert settings["sms_enabled"] is True
    assert settings["sms_is_configured"] is True
    assert settings["has_sms_api_key"] is True
    # Plaintext key must never be returned in API response or stored raw in DB
    assert "at_super_secret_key_999" not in save.text
    raw_row = db.get_otp_delivery_settings()
    assert raw_row is not None
    assert raw_row["sms_api_key_encrypted"].startswith("v1$")
    assert "at_super_secret_key_999" not in raw_row["sms_api_key_encrypted"]

    # Operator requests SMS OTP in production mode (expose_debug_otp=False)
    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "0712345678",
            "channel": "sms",
        },
    )
    assert chal.status_code == 200, chal.text
    chal_body = chal.json()
    assert chal_body["debug_otp"] is None
    assert chal_body["delivery_status"] == "SENT"
    assert chal_body["delivery_provider"] == "africas_talking"

    # Verify HTTP call sent to Africa's Talking
    assert len(http_calls) == 1
    assert http_calls[0]["url"] == "https://api.africastalking.com/version1/messaging"
    assert http_calls[0]["headers"]["apiKey"] == "at_super_secret_key_999"
    form = parse_qs(http_calls[0]["body"])
    assert form["to"] == ["+254712345678"]
    assert form["from"] == ["PURVEYOR"]
    otp_match = re.search(r"\b(\d{6})\b", form["message"][0])
    assert otp_match is not None
    delivered_otp = otp_match.group(1)

    # Delivery log masks recipient and never contains plaintext OTP
    logs = db.list_otp_delivery_logs()
    assert len(logs) == 1
    assert logs[0]["status"] == "SENT"
    assert logs[0]["recipient_masked"] == "+254***678"
    assert delivered_otp not in logs[0]["message"]

    # Operator signs in with the SMS-delivered OTP
    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal_body["challenge_id"],
            "otp_code": delivered_otp,
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert verify.status_code == 200, verify.text


def test_smtp_and_resend_email_otp_delivery_and_provider_failure():
    client, clock, _, qr_token_id, http_calls, smtp_calls, http_next = _setup_env(expose_debug_otp=False)

    # 1. Configure SMTP email integrator
    save = client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={
            "email_enabled": True,
            "email_provider": "smtp",
            "email_smtp_host": "smtp.purveyor.co.ke",
            "email_smtp_port": 587,
            "email_smtp_use_tls": True,
            "email_username": "noreply@purveyor.co.ke",
            "email_secret": "smtp_app_password_123",
            "email_from_address": "noreply@purveyor.co.ke",
            "email_from_name": "Purveyor Ops",
        },
    )
    assert save.status_code == 200, save.text

    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "grace@limuru.co.ke",
            "channel": "email",
        },
    )
    assert chal.status_code == 200, chal.text
    assert chal.json()["delivery_provider"] == "smtp"
    assert len(smtp_calls) == 1
    assert smtp_calls[0]["host"] == "smtp.purveyor.co.ke"
    assert smtp_calls[0]["password"] == "smtp_app_password_123"
    assert smtp_calls[0]["to"] == "grace@limuru.co.ke"
    otp_match = re.search(r"\b(\d{6})\b", smtp_calls[0]["body"])
    assert otp_match is not None

    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": otp_match.group(1),
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert verify.status_code == 200

    # 2. Switch to Resend API and simulate HTTP 500 failure -> must fail closed (502 OTP_DELIVERY_FAILED)
    client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={
            "email_provider": "resend",
            "email_secret": "re_test_key_abc",
        },
    )
    http_next["status"] = 500
    http_next["body"] = '{"message":"Upstream email failure"}'

    failed = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "grace@limuru.co.ke",
            "channel": "email",
        },
    )
    assert failed.status_code == 502
    assert failed.json()["error_code"] == "OTP_DELIVERY_FAILED"
    assert len(http_calls) == 1
    assert http_calls[0]["url"] == "https://api.resend.com/emails"


def test_admin_otp_test_generator_creates_live_verifiable_challenge_and_supports_sandbox():
    client, clock, _, qr_token_id, http_calls, _, http_next = _setup_env(expose_debug_otp=False)

    # 1. Live Asset QR mode (screen-only, no external dispatch needed)
    gen = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={
            "mode": "asset_qr",
            "asset_id": "RO-OTP-01",
            "contact": "0712 345 678",
            "channel": "sms",
            "deliver_via_provider": False,
        },
    )
    assert gen.status_code == 200, gen.text
    generated = gen.json()["generated"]
    assert generated["verifiable_on_login"] is True
    assert generated["qr_token_id"] == qr_token_id
    assert generated["qr_payload"] == f"RO-OTP-01|{qr_token_id}"
    assert generated["contact"] == "+254712345678"
    assert len(generated["otp_code"]) == 6
    assert generated["delivery"]["status"] == "GENERATED_ONLY"

    # The generated test OTP actually works on /auth/qr/verify!
    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": generated["challenge_id"],
            "otp_code": generated["otp_code"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 10.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert verify.status_code == 200, verify.text

    # 2. Test provider with unsaved custom_http override
    http_next["status"] = 200
    http_next["body"] = '{"id":"custom-sms-42"}'
    test_res = client.post(
        "/api/admin/settings/otp/test",
        headers=ADMIN_HEADERS,
        json={
            "channel": "sms",
            "recipient": "0712345678",
            "override": {
                "sms_provider": "custom_http",
                "sms_api_url": "https://sms.internal.purveyor.co.ke/send",
                "sms_api_key": "bearer_tok_123",
                "sms_sender_id": "PURVTEST",
            },
        },
    )
    assert test_res.status_code == 200, test_res.text
    assert test_res.json()["test_result"]["ok"] is True
    assert test_res.json()["settings"]["sms_last_test_status"] == "CONNECTED"
    sent_payload = json.loads(http_calls[-1]["body"])
    assert sent_payload["to"] == "+254712345678"
    assert sent_payload["from"] == "PURVTEST"

    # 3. Standalone sandbox OTP generation
    sb = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={
            "mode": "standalone",
            "asset_id": "QA-SANDBOX",
            "contact": "+254700000111",
            "channel": "sms",
            "deliver_via_provider": False,
        },
    )
    assert sb.status_code == 200
    assert sb.json()["generated"]["verifiable_on_login"] is False
    assert len(sb.json()["generated"]["otp_code"]) == 6

    # 4. Disabling allow_test_generator blocks test OTP generation with 403
    client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={"allow_test_generator": False},
    )
    blocked = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={"mode": "standalone", "channel": "sms"},
    )
    assert blocked.status_code == 403
    assert blocked.json()["error_code"] == "TEST_GENERATOR_DISABLED"


def test_sandbox_direct_app_channel_requires_approval_and_works_without_sms_or_email():
    client, clock, _, qr_token_id, http_calls, smtp_calls, _ = _setup_env(expose_debug_otp=False)

    # 1. Unapproved contact cannot generate a sandbox_app direct OTP
    denied = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={
            "mode": "standalone",
            "asset_id": "QA-DIRECT",
            "contact": "0712 345 678",
            "channel": "sandbox_app",
        },
    )
    assert denied.status_code == 403, denied.text
    assert denied.json()["error_code"] == "SANDBOX_CONTACT_NOT_APPROVED"

    # 2. Approve phone and email contacts for Sandbox Direct Code (normalized & deduplicated)
    save = client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={
            "sandbox_approved_contacts": ["0712 345 678", "+254712345678", "Grace@Limuru.co.ke"],
        },
    )
    assert save.status_code == 200, save.text
    approved = save.json()["settings"]["sandbox_approved_contacts"]
    assert approved == ["+254712345678", "grace@limuru.co.ke"]

    # 3. Generate Standalone Sandbox OTP with channel=sandbox_app (no SMS/Email provider configured!)
    gen = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={
            "mode": "standalone",
            "asset_id": "QA-DIRECT",
            "contact": "0712345678",
            "channel": "sandbox_app",
        },
    )
    assert gen.status_code == 200, gen.text
    generated = gen.json()["generated"]
    assert generated["verifiable_on_login"] is True
    assert generated["channel"] == "sandbox_app"
    assert generated["sandbox_id"]
    assert generated["contact"] == "+254712345678"
    assert generated["delivery"]["status"] == "SANDBOX_DIRECT"
    assert generated["delivery"]["provider"] == "sandbox_app"
    assert len(generated["otp_code"]) == 6
    assert len(http_calls) == 0
    assert len(smtp_calls) == 0

    # 4. Android app requests /auth/qr/challenge (auto-inferred sms channel) -> seamlessly binds sandbox_app code!
    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "0712345678",
            "channel": "sms",
        },
    )
    assert chal.status_code == 200, chal.text
    chal_body = chal.json()
    assert chal_body["channel"] == "sandbox_app"
    assert chal_body["delivery_status"] == "SANDBOX_DIRECT"
    assert chal_body["delivery_provider"] == "sandbox_app"
    assert chal_body["debug_otp"] is None
    assert len(http_calls) == 0
    assert len(smtp_calls) == 0

    # 5. Operator enters the 6-digit sandbox code on /auth/qr/verify -> succeeds!
    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal_body["challenge_id"],
            "otp_code": generated["otp_code"],
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert verify.status_code == 200, verify.text
    assert verify.json()["scoped_asset_id"] == "RO-OTP-01"
    assert verify.json()["access_token"]

    # 6. Single-use: after consumption, another /auth/qr/challenge without a new sandbox code fails closed (503)
    replay_chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "0712345678",
            "channel": "sms",
        },
    )
    assert replay_chal.status_code == 503
    assert replay_chal.json()["error_code"] == "OTP_PROVIDER_NOT_CONFIGURED"

    # 7. Revoking approval immediately blocks verification of a previously generated sandbox challenge
    gen2 = client.post(
        "/api/admin/settings/otp/generate-test",
        headers=ADMIN_HEADERS,
        json={
            "mode": "standalone",
            "contact": "grace@limuru.co.ke",
            "channel": "sandbox_app",
        },
    )
    assert gen2.status_code == 200, gen2.text
    otp2 = gen2.json()["generated"]["otp_code"]

    chal2 = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-OTP-01",
            "contact": "grace@limuru.co.ke",
            "channel": "email",
        },
    )
    assert chal2.status_code == 200, chal2.text
    assert chal2.json()["delivery_status"] == "SANDBOX_DIRECT"

    # Revoke approval before verification
    revoke = client.put(
        "/api/admin/settings/otp",
        headers=ADMIN_HEADERS,
        json={"sandbox_approved_contacts": []},
    )
    assert revoke.status_code == 200

    blocked_verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal2.json()["challenge_id"],
            "otp_code": otp2,
            "location": {"lat": SITE_LAT, "lng": SITE_LNG, "accuracy_m": 12.0, "is_mock_location": False},
            "device_timestamp": clock().isoformat(),
        },
    )
    assert blocked_verify.status_code == 403
    assert blocked_verify.json()["error_code"] == "SANDBOX_CONTACT_NOT_APPROVED"

