"""Production OTP Delivery Integrator (SMS & Email) + Dashboard Admin Test Generator.

Supports:
- SMS / Text providers: Africa's Talking (Live & Sandbox), Twilio, Custom HTTP Webhook
- Email providers: SMTP (STARTTLS / SSL), Resend API, SendGrid API, Custom HTTP Webhook
- Encrypted secret storage at rest (Encrypt-then-MAC via `security.encrypt_secret`)
- Delivery audit logging with masked recipients (never logs plaintext OTP codes)
- Admin OTP Test Generator on `/settings` supporting both real verifiable Operator QR
  challenges and standalone provider sandbox tests.
"""

from __future__ import annotations

import base64
from dataclasses import dataclass
from datetime import datetime, timedelta
from email.message import EmailMessage
import html
import json
import os
import smtplib
import ssl
import time
from typing import Any, Callable, Optional
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
import uuid

from pydantic import BaseModel, Field

from .config import AuthConfig
from .database import PurveyorDatabase, from_iso
from .models import SubjectType
from .security import (
    contacts_match,
    decrypt_secret,
    encrypt_secret,
    generate_numeric_otp,
    hash_opaque_token,
    normalize_contact_identifier,
    normalize_email,
    normalize_phone,
)
from .time_authority import TimeProvider, ensure_utc, utc_now


SMS_PROVIDERS = {"africas_talking", "twilio", "custom_http"}
EMAIL_PROVIDERS = {"smtp", "resend", "sendgrid", "custom_http"}

DEFAULT_SMS_TEMPLATE = (
    "Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share."
)
DEFAULT_EMAIL_SUBJECT_TEMPLATE = "Purveyor Operator Login Code ({asset_id})"


class OtpSettingsUpdateRequest(BaseModel):
    sms_enabled: Optional[bool] = None
    sms_provider: Optional[str] = Field(default=None, pattern="^(africas_talking|twilio|custom_http)$")
    sms_api_url: Optional[str] = None
    sms_username_or_sid: Optional[str] = None
    sms_api_key: Optional[str] = None
    clear_sms_api_key: bool = False
    sms_sender_id: Optional[str] = None
    sms_sandbox: Optional[bool] = None

    email_enabled: Optional[bool] = None
    email_provider: Optional[str] = Field(default=None, pattern="^(smtp|resend|sendgrid|custom_http)$")
    email_api_url: Optional[str] = None
    email_smtp_host: Optional[str] = None
    email_smtp_port: Optional[int] = Field(default=None, ge=1, le=65535)
    email_smtp_use_tls: Optional[bool] = None
    email_username: Optional[str] = None
    email_secret: Optional[str] = None
    clear_email_secret: bool = False
    email_from_address: Optional[str] = None
    email_from_name: Optional[str] = None

    allow_test_generator: Optional[bool] = None
    sandbox_approved_contacts: Optional[list[str]] = None
    otp_template_sms: Optional[str] = None
    otp_template_email_subject: Optional[str] = None


class OtpTestProviderRequest(BaseModel):
    channel: str = Field(..., pattern="^(sms|email)$")
    recipient: str = Field(..., min_length=3)
    asset_id: str = "TEST-ASSET"
    # Optional unsaved form overrides so admin can test before saving
    override: Optional[OtpSettingsUpdateRequest] = None


class OtpGenerateTestRequest(BaseModel):
    mode: str = Field(default="asset_qr", pattern="^(asset_qr|standalone)$")
    channel: str = Field(default="sms", pattern="^(sms|email|sandbox_app)$")
    asset_id: Optional[str] = None
    qr_token_id: Optional[str] = None
    contact: Optional[str] = None
    deliver_via_provider: bool = False


@dataclass
class OtpDispatchResult:
    ok: bool
    channel: str
    provider: str
    status: str  # SENT | FAILED | GENERATED_ONLY
    provider_message_id: Optional[str] = None
    latency_ms: int = 0
    message: str = ""
    error: Optional[str] = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "ok": self.ok,
            "channel": self.channel,
            "provider": self.provider,
            "status": self.status,
            "provider_message_id": self.provider_message_id,
            "latency_ms": self.latency_ms,
            "message": self.message,
            "error": self.error,
        }


HttpSender = Callable[[str, bytes, dict[str, str], float], tuple[int, str]]
SmtpSender = Callable[[str, int, bool, str, str, EmailMessage, float], None]


def _default_http_sender(url: str, body: bytes, headers: dict[str, str], timeout: float) -> tuple[int, str]:
    req = Request(url=url, data=body, headers=headers, method="POST")
    try:
        with urlopen(req, timeout=timeout) as resp:
            status_code = int(getattr(resp, "status", 200))
            raw = resp.read().decode("utf-8", errors="replace")
            return status_code, raw
    except HTTPError as exc:
        raw = ""
        try:
            raw = exc.read().decode("utf-8", errors="replace")
        except Exception:
            raw = str(exc)
        return int(exc.code), raw
    except URLError as exc:
        raise RuntimeError(f"Network error contacting provider: {exc.reason}") from exc


def _default_smtp_sender(
    host: str,
    port: int,
    use_tls: bool,
    username: str,
    password: str,
    msg: EmailMessage,
    timeout: float,
) -> None:
    context = ssl.create_default_context()
    if port == 465:
        with smtplib.SMTP_SSL(host, port, timeout=timeout, context=context) as server:
            if username:
                server.login(username, password)
            server.send_message(msg)
    else:
        with smtplib.SMTP(host, port, timeout=timeout) as server:
            server.ehlo()
            if use_tls:
                server.starttls(context=context)
                server.ehlo()
            if username:
                server.login(username, password)
            server.send_message(msg)


def mask_recipient(channel: str, recipient: str) -> str:
    clean = (recipient or "").strip()
    if not clean:
        return "***"
    if channel == "email" or "@" in clean:
        local, _, domain = clean.partition("@")
        if not domain:
            return "***"
        prefix = local[:2] if len(local) > 2 else local[:1]
        return f"{prefix}***@{domain}"
    if len(clean) <= 6:
        return "***" + clean[-2:]
    return f"{clean[:4]}***{clean[-3:]}"


def _mask_secret_display(has_secret: bool) -> str:
    return "••••••••••••" if has_secret else ""


def _safe_format_template(template: str, *, asset_id: str, otp: str, ttl_minutes: int) -> str:
    base = (template or DEFAULT_SMS_TEMPLATE).strip()
    rendered = (
        base.replace("{asset_id}", asset_id)
        .replace("{otp}", otp)
        .replace("{ttl_minutes}", str(ttl_minutes))
    )
    if otp not in rendered:
        rendered = f"{rendered} Code: {otp}"
    return rendered


class OtpDeliveryService:
    """Manages Email & SMS OTP delivery configuration, live dispatch, and admin test generation."""

    def __init__(
        self,
        db: PurveyorDatabase,
        config: AuthConfig,
        time_provider: TimeProvider = utc_now,
        http_sender: Optional[HttpSender] = None,
        smtp_sender: Optional[SmtpSender] = None,
    ) -> None:
        self.db = db
        self.config = config
        self.now = time_provider
        self._http_sender = http_sender or _default_http_sender
        self._smtp_sender = smtp_sender or _default_smtp_sender

    def _default_settings_row(self) -> dict[str, Any]:
        env_sms_key = os.getenv("PURVEYOR_SMS_API_KEY", "").strip()
        env_email_secret = os.getenv("PURVEYOR_EMAIL_SECRET", "").strip() or os.getenv("PURVEYOR_SMTP_PASSWORD", "").strip()
        return {
            "sms_enabled": os.getenv("PURVEYOR_SMS_ENABLED", "false").lower() == "true",
            "sms_provider": os.getenv("PURVEYOR_SMS_PROVIDER", "africas_talking").strip().lower() or "africas_talking",
            "sms_api_url": os.getenv("PURVEYOR_SMS_API_URL", "").strip(),
            "sms_username_or_sid": os.getenv("PURVEYOR_SMS_USERNAME", "").strip(),
            "sms_api_key_encrypted": encrypt_secret(env_sms_key, self.config.signing_secret) if env_sms_key else "",
            "sms_sender_id": os.getenv("PURVEYOR_SMS_SENDER_ID", "PURVEYOR").strip() or "PURVEYOR",
            "sms_sandbox": os.getenv("PURVEYOR_SMS_SANDBOX", "false").lower() == "true",
            "sms_last_test_at": None,
            "sms_last_test_status": "NEVER_TESTED",
            "sms_last_test_message": "",
            "email_enabled": os.getenv("PURVEYOR_EMAIL_ENABLED", "false").lower() == "true",
            "email_provider": os.getenv("PURVEYOR_EMAIL_PROVIDER", "smtp").strip().lower() or "smtp",
            "email_api_url": os.getenv("PURVEYOR_EMAIL_API_URL", "").strip(),
            "email_smtp_host": os.getenv("PURVEYOR_SMTP_HOST", "").strip(),
            "email_smtp_port": int(os.getenv("PURVEYOR_SMTP_PORT", "587") or 587),
            "email_smtp_use_tls": os.getenv("PURVEYOR_SMTP_USE_TLS", "true").lower() == "true",
            "email_username": os.getenv("PURVEYOR_SMTP_USERNAME", "").strip(),
            "email_secret_encrypted": encrypt_secret(env_email_secret, self.config.signing_secret) if env_email_secret else "",
            "email_from_address": os.getenv("PURVEYOR_EMAIL_FROM", "").strip(),
            "email_from_name": os.getenv("PURVEYOR_EMAIL_FROM_NAME", "Purveyor Operations").strip() or "Purveyor Operations",
            "email_last_test_at": None,
            "email_last_test_status": "NEVER_TESTED",
            "email_last_test_message": "",
            "allow_test_generator": True,
            "sandbox_approved_contacts": [],
            "otp_template_sms": DEFAULT_SMS_TEMPLATE,
            "otp_template_email_subject": DEFAULT_EMAIL_SUBJECT_TEMPLATE,
            "updated_at": None,
            "updated_by": "system_default",
        }

    @staticmethod
    def _normalize_approved_contacts(raw_contacts: Any) -> list[str]:
        if not isinstance(raw_contacts, list):
            return []
        seen: set[str] = set()
        normalized: list[str] = []
        for entry in raw_contacts:
            raw = str(entry or "").strip()
            if not raw:
                continue
            canonical = normalize_contact_identifier(raw)
            if not canonical or canonical in seen:
                continue
            seen.add(canonical)
            normalized.append(canonical)
        return normalized

    def is_contact_approved_for_sandbox(self, contact: str) -> bool:
        row = self._load_raw_settings()
        if not bool(row.get("allow_test_generator", True)):
            return False
        canonical = normalize_contact_identifier((contact or "").strip())
        if not canonical:
            return False
        approved = self._normalize_approved_contacts(row.get("sandbox_approved_contacts"))
        return canonical in approved

    def _load_raw_settings(self) -> dict[str, Any]:
        stored = self.db.get_otp_delivery_settings()
        if stored is not None:
            return stored
        return self._default_settings_row()

    def _decrypt(self, ciphertext: str) -> str:
        if not ciphertext:
            return ""
        try:
            return decrypt_secret(ciphertext, self.config.signing_secret)
        except Exception:
            return ""

    def _is_sms_configured(self, row: dict[str, Any]) -> bool:
        provider = str(row.get("sms_provider") or "africas_talking")
        has_key = bool(row.get("sms_api_key_encrypted"))
        if provider == "africas_talking":
            return bool(str(row.get("sms_username_or_sid") or "").strip()) and has_key
        if provider == "twilio":
            return (
                bool(str(row.get("sms_username_or_sid") or "").strip())
                and has_key
                and bool(str(row.get("sms_sender_id") or "").strip())
            )
        if provider == "custom_http":
            return bool(str(row.get("sms_api_url") or "").strip())
        return False

    def _is_email_configured(self, row: dict[str, Any]) -> bool:
        provider = str(row.get("email_provider") or "smtp")
        has_secret = bool(row.get("email_secret_encrypted"))
        has_from = bool(str(row.get("email_from_address") or "").strip())
        if provider == "smtp":
            return bool(str(row.get("email_smtp_host") or "").strip()) and has_from
        if provider in ("resend", "sendgrid"):
            return has_secret and has_from
        if provider == "custom_http":
            return bool(str(row.get("email_api_url") or "").strip()) and has_from
        return False

    def is_channel_ready(self, channel: str) -> bool:
        row = self._load_raw_settings()
        if channel == "sms":
            return bool(row.get("sms_enabled")) and self._is_sms_configured(row)
        if channel == "email":
            return bool(row.get("email_enabled")) and self._is_email_configured(row)
        return False

    def _sanitize_settings(self, row: dict[str, Any]) -> dict[str, Any]:
        has_sms_key = bool(row.get("sms_api_key_encrypted"))
        has_email_secret = bool(row.get("email_secret_encrypted"))
        return {
            "sms_enabled": bool(row.get("sms_enabled")),
            "sms_provider": str(row.get("sms_provider") or "africas_talking"),
            "sms_api_url": str(row.get("sms_api_url") or ""),
            "sms_username_or_sid": str(row.get("sms_username_or_sid") or ""),
            "has_sms_api_key": has_sms_key,
            "sms_api_key_masked": _mask_secret_display(has_sms_key),
            "sms_sender_id": str(row.get("sms_sender_id") or "PURVEYOR"),
            "sms_sandbox": bool(row.get("sms_sandbox")),
            "sms_is_configured": self._is_sms_configured(row),
            "sms_last_test_at": row.get("sms_last_test_at"),
            "sms_last_test_status": str(row.get("sms_last_test_status") or "NEVER_TESTED"),
            "sms_last_test_message": str(row.get("sms_last_test_message") or ""),
            "email_enabled": bool(row.get("email_enabled")),
            "email_provider": str(row.get("email_provider") or "smtp"),
            "email_api_url": str(row.get("email_api_url") or ""),
            "email_smtp_host": str(row.get("email_smtp_host") or ""),
            "email_smtp_port": int(row.get("email_smtp_port") or 587),
            "email_smtp_use_tls": bool(row.get("email_smtp_use_tls", True)),
            "email_username": str(row.get("email_username") or ""),
            "has_email_secret": has_email_secret,
            "email_secret_masked": _mask_secret_display(has_email_secret),
            "email_from_address": str(row.get("email_from_address") or ""),
            "email_from_name": str(row.get("email_from_name") or "Purveyor Operations"),
            "email_is_configured": self._is_email_configured(row),
            "email_last_test_at": row.get("email_last_test_at"),
            "email_last_test_status": str(row.get("email_last_test_status") or "NEVER_TESTED"),
            "email_last_test_message": str(row.get("email_last_test_message") or ""),
            "allow_test_generator": bool(row.get("allow_test_generator", True)),
            "sandbox_approved_contacts": self._normalize_approved_contacts(
                row.get("sandbox_approved_contacts")
            ),
            "otp_template_sms": str(row.get("otp_template_sms") or DEFAULT_SMS_TEMPLATE),
            "otp_template_email_subject": str(
                row.get("otp_template_email_subject") or DEFAULT_EMAIL_SUBJECT_TEMPLATE
            ),
            "otp_ttl_seconds": self.config.otp_ttl_seconds,
            "updated_at": row.get("updated_at"),
            "updated_by": str(row.get("updated_by") or "dashboard_admin"),
        }

    def _merge_update(self, base: dict[str, Any], req: OtpSettingsUpdateRequest) -> dict[str, Any]:
        merged = dict(base)
        if req.sms_enabled is not None:
            merged["sms_enabled"] = req.sms_enabled
        if req.sms_provider is not None:
            merged["sms_provider"] = req.sms_provider.strip().lower()
        if req.sms_api_url is not None:
            merged["sms_api_url"] = req.sms_api_url.strip()
        if req.sms_username_or_sid is not None:
            merged["sms_username_or_sid"] = req.sms_username_or_sid.strip()
        if req.clear_sms_api_key:
            merged["sms_api_key_encrypted"] = ""
        elif req.sms_api_key is not None and req.sms_api_key.strip():
            merged["sms_api_key_encrypted"] = encrypt_secret(
                req.sms_api_key.strip(), self.config.signing_secret
            )
        if req.sms_sender_id is not None:
            merged["sms_sender_id"] = req.sms_sender_id.strip()
        if req.sms_sandbox is not None:
            merged["sms_sandbox"] = req.sms_sandbox

        if req.email_enabled is not None:
            merged["email_enabled"] = req.email_enabled
        if req.email_provider is not None:
            merged["email_provider"] = req.email_provider.strip().lower()
        if req.email_api_url is not None:
            merged["email_api_url"] = req.email_api_url.strip()
        if req.email_smtp_host is not None:
            merged["email_smtp_host"] = req.email_smtp_host.strip()
        if req.email_smtp_port is not None:
            merged["email_smtp_port"] = int(req.email_smtp_port)
        if req.email_smtp_use_tls is not None:
            merged["email_smtp_use_tls"] = req.email_smtp_use_tls
        if req.email_username is not None:
            merged["email_username"] = req.email_username.strip()
        if req.clear_email_secret:
            merged["email_secret_encrypted"] = ""
        elif req.email_secret is not None and req.email_secret.strip():
            merged["email_secret_encrypted"] = encrypt_secret(
                req.email_secret.strip(), self.config.signing_secret
            )
        if req.email_from_address is not None:
            merged["email_from_address"] = req.email_from_address.strip()
        if req.email_from_name is not None:
            merged["email_from_name"] = req.email_from_name.strip() or "Purveyor Operations"

        if req.allow_test_generator is not None:
            merged["allow_test_generator"] = req.allow_test_generator
        if req.sandbox_approved_contacts is not None:
            merged["sandbox_approved_contacts"] = self._normalize_approved_contacts(
                req.sandbox_approved_contacts
            )
        if req.otp_template_sms is not None and req.otp_template_sms.strip():
            merged["otp_template_sms"] = req.otp_template_sms.strip()
        if req.otp_template_email_subject is not None and req.otp_template_email_subject.strip():
            merged["otp_template_email_subject"] = req.otp_template_email_subject.strip()
        return merged

    def _list_active_qr_targets(self) -> list[dict[str, Any]]:
        targets: list[dict[str, Any]] = []
        for qr in self.db.list_asset_qr_access():
            if not qr.get("is_active"):
                continue
            contacts = []
            for c in qr.get("allowed_contacts") or []:
                if not isinstance(c, dict):
                    continue
                contacts.append(
                    {
                        "contact_name": str(c.get("contact_name") or c.get("name") or "Operator"),
                        "phone": c.get("phone"),
                        "email": c.get("email"),
                        "role": str(c.get("role") or "Operator"),
                    }
                )
            targets.append(
                {
                    "asset_id": str(qr.get("asset_id") or ""),
                    "qr_token_id": str(qr.get("qr_token_id") or ""),
                    "site_name": str(qr.get("site_name") or qr.get("asset_id") or ""),
                    "geofence_radius_m": float(qr.get("geofence_radius_m") or 200.0),
                    "contacts": contacts,
                }
            )
        return targets

    def get_settings_overview(self, logs_limit: int = 20) -> dict[str, Any]:
        now = ensure_utc(self.now())
        raw = self._load_raw_settings()
        return {
            "settings": self._sanitize_settings(raw),
            "stats": self.db.get_otp_delivery_stats(since=now - timedelta(hours=24)),
            "logs": self.db.list_otp_delivery_logs(limit=logs_limit),
            "qr_targets": self._list_active_qr_targets(),
            "server_time_utc": now.isoformat(),
        }

    def update_settings(
        self,
        req: OtpSettingsUpdateRequest,
        updated_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        now = ensure_utc(self.now())
        base = self._load_raw_settings()
        merged = self._merge_update(base, req)
        merged["updated_at"] = now.isoformat()
        merged["updated_by"] = updated_by
        self.db.upsert_otp_delivery_settings(merged)
        overview = self.get_settings_overview()
        overview["message"] = "OTP delivery integrator settings saved."
        return overview

    def _dispatch_sms(
        self,
        row: dict[str, Any],
        recipient: str,
        otp_code: str,
        asset_id: str,
        ttl_minutes: int,
    ) -> tuple[bool, Optional[str], str, Optional[str]]:
        provider = str(row.get("sms_provider") or "africas_talking")
        api_key = self._decrypt(str(row.get("sms_api_key_encrypted") or ""))
        username_or_sid = str(row.get("sms_username_or_sid") or "").strip()
        sender_id = str(row.get("sms_sender_id") or "").strip()
        message_body = _safe_format_template(
            str(row.get("otp_template_sms") or DEFAULT_SMS_TEMPLATE),
            asset_id=asset_id,
            otp=otp_code,
            ttl_minutes=ttl_minutes,
        )
        canonical_phone = normalize_phone(recipient) or recipient.strip()

        if provider == "africas_talking":
            if not username_or_sid or not api_key:
                return False, None, "Africa's Talking credentials incomplete", "Username and API key are required"
            default_url = (
                "https://api.sandbox.africastalking.com/version1/messaging"
                if bool(row.get("sms_sandbox"))
                else "https://api.africastalking.com/version1/messaging"
            )
            url = str(row.get("sms_api_url") or "").strip() or default_url
            form_fields = {
                "username": username_or_sid,
                "to": canonical_phone,
                "message": message_body,
            }
            if sender_id and not bool(row.get("sms_sandbox")):
                form_fields["from"] = sender_id
            headers = {
                "apiKey": api_key,
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded",
            }
            status_code, resp_text = self._http_sender(url, urlencode(form_fields).encode("utf-8"), headers, 12.0)
            if 200 <= status_code < 300:
                msg_id = None
                try:
                    parsed = json.loads(resp_text)
                    recipients = parsed.get("SMSMessageData", {}).get("Recipients", [])
                    if recipients:
                        msg_id = recipients[0].get("messageId")
                        rec_status = str(recipients[0].get("status") or "")
                        if rec_status and rec_status.lower() not in ("success", "sent", "queued"):
                            return False, msg_id, f"Africa's Talking rejected SMS ({rec_status})", rec_status
                except Exception:
                    pass
                return True, msg_id, f"SMS accepted by Africa's Talking ({'sandbox' if row.get('sms_sandbox') else 'live'})", None
            return False, None, f"Africa's Talking HTTP {status_code}", resp_text[:300]

        if provider == "twilio":
            if not username_or_sid or not api_key or not sender_id:
                return False, None, "Twilio credentials incomplete", "Account SID, Auth Token, and From Number are required"
            url = (
                str(row.get("sms_api_url") or "").strip()
                or f"https://api.twilio.com/2010-04-01/Accounts/{username_or_sid}/Messages.json"
            )
            auth_b64 = base64.b64encode(f"{username_or_sid}:{api_key}".encode("utf-8")).decode("ascii")
            form_fields = {
                "To": canonical_phone,
                "From": sender_id,
                "Body": message_body,
            }
            headers = {
                "Authorization": f"Basic {auth_b64}",
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded",
            }
            status_code, resp_text = self._http_sender(url, urlencode(form_fields).encode("utf-8"), headers, 12.0)
            if 200 <= status_code < 300:
                msg_id = None
                try:
                    msg_id = json.loads(resp_text).get("sid")
                except Exception:
                    pass
                return True, msg_id, "SMS queued by Twilio", None
            return False, None, f"Twilio HTTP {status_code}", resp_text[:300]

        if provider == "custom_http":
            url = str(row.get("sms_api_url") or "").strip()
            if not url:
                return False, None, "Custom SMS API URL not configured", "sms_api_url is required"
            payload = {
                "to": canonical_phone,
                "from": sender_id or "PURVEYOR",
                "message": message_body,
                "asset_id": asset_id,
                "otp": otp_code,
            }
            headers = {
                "Content-Type": "application/json",
                "Accept": "application/json",
            }
            if api_key:
                headers["Authorization"] = f"Bearer {api_key}"
                headers["X-Api-Key"] = api_key
            status_code, resp_text = self._http_sender(
                url, json.dumps(payload).encode("utf-8"), headers, 12.0
            )
            if 200 <= status_code < 300:
                msg_id = None
                try:
                    parsed = json.loads(resp_text)
                    msg_id = str(parsed.get("message_id") or parsed.get("id") or "") or None
                except Exception:
                    pass
                return True, msg_id, f"SMS accepted by Custom HTTP API (HTTP {status_code})", None
            return False, None, f"Custom SMS HTTP {status_code}", resp_text[:300]

        return False, None, f"Unsupported SMS provider '{provider}'", f"Unsupported SMS provider '{provider}'"

    def _build_email_bodies(self, asset_id: str, otp_code: str, ttl_minutes: int) -> tuple[str, str]:
        plain = (
            f"Purveyor Operations — Operator Verification Code\n\n"
            f"Asset: {asset_id}\n"
            f"Verification Code: {otp_code}\n"
            f"Expires in: {ttl_minutes} minutes\n\n"
            f"If you did not request this code while on-site at the machine, ignore this email."
        )
        safe_asset = html.escape(asset_id)
        safe_otp = html.escape(otp_code)
        html_body = f"""<!doctype html>
<html>
<body style="font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background:#f8fafc; padding:24px; color:#0f172a;">
  <div style="max-width:480px; margin:0 auto; background:#ffffff; border:1px solid #e2e8f0; border-radius:14px; overflow:hidden;">
    <div style="background:#0B1220; padding:18px 24px; border-bottom:3px solid #22B8DC;">
      <div style="color:#22B8DC; font-size:11px; letter-spacing:1.4px; font-weight:700; text-transform:uppercase;">Purveyor Operations</div>
      <div style="color:#ffffff; font-size:17px; font-weight:700; margin-top:4px;">Operator QR Verification Code</div>
    </div>
    <div style="padding:24px;">
      <p style="margin:0 0 12px; font-size:14px; color:#334155;">Use this one-time verification code to sign in to machine <strong>{safe_asset}</strong>:</p>
      <div style="background:#f1f5f9; border:1px dashed #22B8DC; border-radius:10px; padding:16px; text-align:center; margin:16px 0;">
        <span style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size:32px; font-weight:800; letter-spacing:8px; color:#0B1220;">{safe_otp}</span>
      </div>
      <p style="margin:0; font-size:12px; color:#64748b;">This code expires in <strong>{ttl_minutes} minutes</strong> and requires on-site GPS verification. Do not share this code.</p>
    </div>
  </div>
</body>
</html>"""
        return plain, html_body

    def _dispatch_email(
        self,
        row: dict[str, Any],
        recipient: str,
        otp_code: str,
        asset_id: str,
        ttl_minutes: int,
    ) -> tuple[bool, Optional[str], str, Optional[str]]:
        provider = str(row.get("email_provider") or "smtp")
        secret = self._decrypt(str(row.get("email_secret_encrypted") or ""))
        from_addr = str(row.get("email_from_address") or "").strip()
        from_name = str(row.get("email_from_name") or "Purveyor Operations").strip()
        from_header = f"{from_name} <{from_addr}>" if from_name and from_addr else from_addr
        canonical_email = normalize_email(recipient) or recipient.strip()
        subject = (
            str(row.get("otp_template_email_subject") or DEFAULT_EMAIL_SUBJECT_TEMPLATE)
            .replace("{asset_id}", asset_id)
            .replace("{otp}", otp_code)
            .replace("{ttl_minutes}", str(ttl_minutes))
        )
        plain_body, html_body = self._build_email_bodies(asset_id, otp_code, ttl_minutes)

        if not from_addr:
            return False, None, "Email sender address not configured", "email_from_address is required"

        if provider == "smtp":
            host = str(row.get("email_smtp_host") or "").strip()
            port = int(row.get("email_smtp_port") or 587)
            use_tls = bool(row.get("email_smtp_use_tls", True))
            username = str(row.get("email_username") or "").strip()
            if not host:
                return False, None, "SMTP host not configured", "email_smtp_host is required"
            msg = EmailMessage()
            msg["Subject"] = subject
            msg["From"] = from_header
            msg["To"] = canonical_email
            msg.set_content(plain_body)
            msg.add_alternative(html_body, subtype="html")
            self._smtp_sender(host, port, use_tls, username, secret, msg, 12.0)
            return True, f"smtp-{uuid.uuid4().hex[:10]}", f"Email sent via SMTP ({host}:{port})", None

        if provider == "resend":
            if not secret:
                return False, None, "Resend API key missing", "email_secret (Resend API key) is required"
            url = str(row.get("email_api_url") or "").strip() or "https://api.resend.com/emails"
            payload = {
                "from": from_header,
                "to": [canonical_email],
                "subject": subject,
                "text": plain_body,
                "html": html_body,
            }
            headers = {
                "Authorization": f"Bearer {secret}",
                "Content-Type": "application/json",
                "Accept": "application/json",
            }
            status_code, resp_text = self._http_sender(
                url, json.dumps(payload).encode("utf-8"), headers, 12.0
            )
            if 200 <= status_code < 300:
                msg_id = None
                try:
                    msg_id = json.loads(resp_text).get("id")
                except Exception:
                    pass
                return True, msg_id, "Email accepted by Resend API", None
            return False, None, f"Resend HTTP {status_code}", resp_text[:300]

        if provider == "sendgrid":
            if not secret:
                return False, None, "SendGrid API key missing", "email_secret (SendGrid API key) is required"
            url = str(row.get("email_api_url") or "").strip() or "https://api.sendgrid.com/v3/mail/send"
            payload = {
                "personalizations": [{"to": [{"email": canonical_email}]}],
                "from": {"email": from_addr, "name": from_name},
                "subject": subject,
                "content": [
                    {"type": "text/plain", "value": plain_body},
                    {"type": "text/html", "value": html_body},
                ],
            }
            headers = {
                "Authorization": f"Bearer {secret}",
                "Content-Type": "application/json",
            }
            status_code, resp_text = self._http_sender(
                url, json.dumps(payload).encode("utf-8"), headers, 12.0
            )
            if 200 <= status_code < 300:
                return True, f"sg-{uuid.uuid4().hex[:10]}", "Email accepted by SendGrid API", None
            return False, None, f"SendGrid HTTP {status_code}", resp_text[:300]

        if provider == "custom_http":
            url = str(row.get("email_api_url") or "").strip()
            if not url:
                return False, None, "Custom Email API URL not configured", "email_api_url is required"
            payload = {
                "from": from_header,
                "from_email": from_addr,
                "from_name": from_name,
                "to": canonical_email,
                "subject": subject,
                "text": plain_body,
                "html": html_body,
                "asset_id": asset_id,
                "otp": otp_code,
            }
            headers = {
                "Content-Type": "application/json",
                "Accept": "application/json",
            }
            if secret:
                headers["Authorization"] = f"Bearer {secret}"
                headers["X-Api-Key"] = secret
            status_code, resp_text = self._http_sender(
                url, json.dumps(payload).encode("utf-8"), headers, 12.0
            )
            if 200 <= status_code < 300:
                msg_id = None
                try:
                    parsed = json.loads(resp_text)
                    msg_id = str(parsed.get("message_id") or parsed.get("id") or "") or None
                except Exception:
                    pass
                return True, msg_id, f"Email accepted by Custom HTTP API (HTTP {status_code})", None
            return False, None, f"Custom Email HTTP {status_code}", resp_text[:300]

        return False, None, f"Unsupported email provider '{provider}'", f"Unsupported email provider '{provider}'"

    def send_otp(
        self,
        *,
        channel: str,
        recipient: str,
        otp_code: str,
        asset_id: str,
        ttl_minutes: int,
        challenge_id: Optional[str] = None,
        purpose: str = "OPERATOR_LOGIN",
        triggered_by: str = "system",
        override_row: Optional[dict[str, Any]] = None,
    ) -> OtpDispatchResult:
        row = override_row if override_row is not None else self._load_raw_settings()
        provider = str(row.get("sms_provider") if channel == "sms" else row.get("email_provider") or "unknown")
        started = time.perf_counter()
        try:
            if channel == "sms":
                ok, msg_id, msg, err = self._dispatch_sms(row, recipient, otp_code, asset_id, ttl_minutes)
            elif channel == "email":
                ok, msg_id, msg, err = self._dispatch_email(row, recipient, otp_code, asset_id, ttl_minutes)
            else:
                ok, msg_id, msg, err = False, None, f"Unsupported channel '{channel}'", f"Unsupported channel '{channel}'"
        except Exception as exc:
            ok, msg_id, msg, err = False, None, f"Provider error: {exc}", str(exc)

        latency_ms = max(0, int((time.perf_counter() - started) * 1000))
        result = OtpDispatchResult(
            ok=ok,
            channel=channel,
            provider=provider,
            status="SENT" if ok else "FAILED",
            provider_message_id=msg_id,
            latency_ms=latency_ms,
            message=msg,
            error=err,
        )
        now = ensure_utc(self.now())
        self.db.append_otp_delivery_log(
            {
                "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                "channel": channel,
                "provider": provider,
                "recipient_masked": mask_recipient(channel, recipient),
                "asset_id": asset_id,
                "challenge_id": challenge_id,
                "purpose": purpose,
                "status": result.status,
                "provider_message_id": result.provider_message_id,
                "latency_ms": result.latency_ms,
                "message": result.message if ok else (result.error or result.message),
                "triggered_by": triggered_by,
                "created_at": now.isoformat(),
            }
        )
        return result

    def test_provider(
        self,
        req: OtpTestProviderRequest,
        triggered_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        now = ensure_utc(self.now())
        base = self._load_raw_settings()
        effective = self._merge_update(base, req.override) if req.override is not None else dict(base)
        test_code = generate_numeric_otp(6)
        ttl_minutes = max(1, int(round(self.config.otp_ttl_seconds / 60)))

        result = self.send_otp(
            channel=req.channel,
            recipient=req.recipient,
            otp_code=test_code,
            asset_id=req.asset_id or "TEST-ASSET",
            ttl_minutes=ttl_minutes,
            purpose="PROVIDER_TEST",
            triggered_by=triggered_by,
            override_row=effective,
        )

        # Persist last test status on saved row
        saved = dict(base)
        status_label = "CONNECTED" if result.ok else "FAILED"
        if req.channel == "sms":
            saved["sms_last_test_at"] = now.isoformat()
            saved["sms_last_test_status"] = status_label
            saved["sms_last_test_message"] = result.message if result.ok else (result.error or result.message)
        else:
            saved["email_last_test_at"] = now.isoformat()
            saved["email_last_test_status"] = status_label
            saved["email_last_test_message"] = result.message if result.ok else (result.error or result.message)
        saved["updated_at"] = saved.get("updated_at") or now.isoformat()
        self.db.upsert_otp_delivery_settings(saved)

        overview = self.get_settings_overview()
        overview["test_result"] = {
            **result.to_dict(),
            "test_otp_preview": test_code,
            "recipient_masked": mask_recipient(req.channel, req.recipient),
        }
        return overview

    def generate_test_otp(
        self,
        req: OtpGenerateTestRequest,
        triggered_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        from .service import AuthServiceError

        now = ensure_utc(self.now())
        raw = self._load_raw_settings()
        if not bool(raw.get("allow_test_generator", True)):
            raise AuthServiceError(
                403,
                "TEST_GENERATOR_DISABLED",
                "Admin OTP Test Generator is disabled in Settings",
            )

        otp_code = generate_numeric_otp(6)
        ttl_seconds = self.config.otp_ttl_seconds
        ttl_minutes = max(1, int(round(ttl_seconds / 60)))
        expires_at = now + timedelta(seconds=ttl_seconds)

        if req.mode == "asset_qr":
            qr_record = None
            if req.qr_token_id and req.qr_token_id.strip():
                qr_record = self.db.get_asset_qr_access(req.qr_token_id.strip())
            elif req.asset_id and req.asset_id.strip():
                qr_record = self.db.get_asset_qr_by_asset_id(req.asset_id.strip())

            if not qr_record or not qr_record.get("is_active"):
                raise AuthServiceError(
                    404,
                    "QR_ACCESS_NOT_FOUND",
                    "Select an active Asset with QR access to generate a live test challenge",
                )

            qr_expires = from_iso(qr_record.get("expires_at"))
            if qr_expires and now >= qr_expires:
                raise AuthServiceError(403, "QR_ACCESS_EXPIRED", "QR access for this asset has expired")

            contact_input = (req.contact or "").strip()
            matched_contact: Optional[dict[str, Any]] = None
            allowed = qr_record.get("allowed_contacts") or []
            if contact_input:
                canonical = normalize_contact_identifier(contact_input)
                for entry in allowed:
                    if isinstance(entry, dict) and contacts_match(entry, canonical):
                        matched_contact = entry
                        break
                if not matched_contact:
                    raise AuthServiceError(
                        403,
                        "CONTACT_NOT_AUTHORIZED",
                        f"Contact '{contact_input}' is not authorized on asset '{qr_record['asset_id']}'",
                    )
            else:
                # Default to first authorized contact on the asset
                for entry in allowed:
                    if isinstance(entry, dict):
                        matched_contact = entry
                        break
                if not matched_contact:
                    raise AuthServiceError(
                        400,
                        "NO_AUTHORIZED_CONTACTS",
                        f"Asset '{qr_record['asset_id']}' has no authorized QR contacts yet",
                    )
                canonical = normalize_contact_identifier(
                    str(matched_contact.get("phone") or matched_contact.get("email") or matched_contact.get("contact") or "")
                )

            role = SubjectType(matched_contact.get("role", SubjectType.OPERATOR.value))
            if req.channel == "sandbox_app" and not self.is_contact_approved_for_sandbox(canonical):
                raise AuthServiceError(
                    403,
                    "SANDBOX_CONTACT_NOT_APPROVED",
                    f"Contact '{canonical}' is not approved for Sandbox Direct Code login. Approve this phone or email under Approved Sandbox Contacts first.",
                )

            qr_token_id = str(qr_record["qr_token_id"])
            asset_id = str(qr_record["asset_id"])
            challenge_id = f"chal_{uuid.uuid4().hex[:16]}"
            otp_hash = hash_opaque_token(otp_code, self.config.signing_secret)

            # Invalidate prior unconsumed challenges for this contact so the newly generated test OTP is authoritative
            self.db.invalidate_unconsumed_otp_challenges(qr_token_id, canonical)
            self.db.create_otp_challenge(
                challenge_id=challenge_id,
                qr_token_id=qr_token_id,
                asset_id=asset_id,
                contact=canonical,
                contact_name=str(matched_contact.get("contact_name") or matched_contact.get("name") or canonical),
                role=role.value,
                channel=req.channel,
                otp_hash=otp_hash,
                expires_at=expires_at,
                server_created_at=now,
            )

            delivery_result: OtpDispatchResult
            if req.channel == "sandbox_app":
                delivery_result = OtpDispatchResult(
                    ok=True,
                    channel="sandbox_app",
                    provider="sandbox_app",
                    status="SANDBOX_DIRECT",
                    message="Ready for direct entry in the Purveyor Android app (no SMS or Email sent).",
                )
                self.db.append_otp_delivery_log(
                    {
                        "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                        "channel": "sandbox_app",
                        "provider": "sandbox_app",
                        "recipient_masked": mask_recipient("sandbox_app", canonical),
                        "asset_id": asset_id,
                        "challenge_id": challenge_id,
                        "purpose": "SANDBOX_DIRECT_OTP",
                        "status": "SANDBOX_DIRECT",
                        "provider_message_id": None,
                        "latency_ms": 0,
                        "message": "Approved sandbox direct-input OTP generated for live QR login",
                        "triggered_by": triggered_by,
                        "created_at": now.isoformat(),
                    }
                )
            elif req.deliver_via_provider:
                recipient = (
                    str(matched_contact.get("email") or canonical)
                    if req.channel == "email"
                    else str(matched_contact.get("phone") or canonical)
                )
                delivery_result = self.send_otp(
                    channel=req.channel,
                    recipient=recipient,
                    otp_code=otp_code,
                    asset_id=asset_id,
                    ttl_minutes=ttl_minutes,
                    challenge_id=challenge_id,
                    purpose="ADMIN_TEST_GENERATOR",
                    triggered_by=triggered_by,
                )
            else:
                delivery_result = OtpDispatchResult(
                    ok=True,
                    channel=req.channel,
                    provider="admin_test_generator",
                    status="GENERATED_ONLY",
                    message="Live verifiable challenge created on server (not dispatched externally)",
                )
                self.db.append_otp_delivery_log(
                    {
                        "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                        "channel": req.channel,
                        "provider": "admin_test_generator",
                        "recipient_masked": mask_recipient(req.channel, canonical),
                        "asset_id": asset_id,
                        "challenge_id": challenge_id,
                        "purpose": "ADMIN_TEST_GENERATOR",
                        "status": "GENERATED_ONLY",
                        "provider_message_id": None,
                        "latency_ms": 0,
                        "message": "Live verifiable QR OTP generated via Settings test tool",
                        "triggered_by": triggered_by,
                        "created_at": now.isoformat(),
                    }
                )

            overview = self.get_settings_overview()
            overview["generated"] = {
                "mode": "asset_qr",
                "verifiable_on_login": True,
                "sandbox_id": None,
                "sandbox_approved": self.is_contact_approved_for_sandbox(canonical),
                "challenge_id": challenge_id,
                "qr_token_id": qr_token_id,
                "asset_id": asset_id,
                "site_name": qr_record.get("site_name") or asset_id,
                "site_lat": qr_record.get("site_lat"),
                "site_lng": qr_record.get("site_lng"),
                "geofence_radius_m": qr_record.get("geofence_radius_m"),
                "qr_payload": f"{asset_id}|{qr_token_id}",
                "contact": canonical,
                "contact_name": str(matched_contact.get("contact_name") or matched_contact.get("name") or canonical),
                "role": role.value,
                "channel": req.channel,
                "otp_code": otp_code,
                "expires_at": expires_at.isoformat(),
                "ttl_seconds": ttl_seconds,
                "server_issued_at": now.isoformat(),
                "delivery": delivery_result.to_dict(),
            }
            return overview

        # Standalone sandbox OTP mode
        recipient = (req.contact or "").strip()
        asset_label = (req.asset_id or "SANDBOX-TEST").strip()

        if req.channel == "sandbox_app":
            if not recipient:
                raise AuthServiceError(
                    400,
                    "RECIPIENT_REQUIRED",
                    "Enter an approved phone number or email address to generate a Sandbox Direct App OTP",
                )
            canonical = normalize_contact_identifier(recipient)
            if not self.is_contact_approved_for_sandbox(canonical):
                raise AuthServiceError(
                    403,
                    "SANDBOX_CONTACT_NOT_APPROVED",
                    f"Contact '{recipient}' is not approved for Sandbox Direct Code login. Approve this phone or email under Approved Sandbox Contacts first.",
                )

            sandbox_id = f"sbx_{uuid.uuid4().hex[:14]}"
            otp_hash = hash_opaque_token(otp_code, self.config.signing_secret)
            self.db.invalidate_unconsumed_sandbox_otps(canonical)
            self.db.create_sandbox_otp(
                sandbox_id=sandbox_id,
                contact_normalized=canonical,
                contact_display=recipient,
                otp_hash=otp_hash,
                expires_at=expires_at,
                created_by=triggered_by,
                created_at=now,
                asset_id=None,
            )
            delivery_result = OtpDispatchResult(
                ok=True,
                channel="sandbox_app",
                provider="sandbox_app",
                status="SANDBOX_DIRECT",
                message="No SMS or Email sent. Approved user can scan a machine QR in the Android app, request OTP, and type this 6-digit code directly.",
            )
            self.db.append_otp_delivery_log(
                {
                    "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                    "channel": "sandbox_app",
                    "provider": "sandbox_app",
                    "recipient_masked": mask_recipient("sandbox_app", canonical),
                    "asset_id": asset_label,
                    "challenge_id": sandbox_id,
                    "purpose": "SANDBOX_DIRECT_OTP",
                    "status": "SANDBOX_DIRECT",
                    "provider_message_id": None,
                    "latency_ms": 0,
                    "message": "Standalone sandbox direct-input OTP ready for app login (no SMS/Email)",
                    "triggered_by": triggered_by,
                    "created_at": now.isoformat(),
                }
            )
            overview = self.get_settings_overview()
            overview["generated"] = {
                "mode": "standalone",
                "verifiable_on_login": True,
                "sandbox_id": sandbox_id,
                "sandbox_approved": True,
                "challenge_id": None,
                "qr_token_id": None,
                "asset_id": asset_label,
                "contact": canonical,
                "role": None,
                "channel": "sandbox_app",
                "otp_code": otp_code,
                "expires_at": expires_at.isoformat(),
                "ttl_seconds": ttl_seconds,
                "server_issued_at": now.isoformat(),
                "delivery": delivery_result.to_dict(),
            }
            return overview

        if req.deliver_via_provider:
            if not recipient:
                raise AuthServiceError(
                    400,
                    "RECIPIENT_REQUIRED",
                    "Enter a phone number or email address to deliver the test OTP",
                )
            delivery_result = self.send_otp(
                channel=req.channel,
                recipient=recipient,
                otp_code=otp_code,
                asset_id=asset_label,
                ttl_minutes=ttl_minutes,
                purpose="ADMIN_TEST_GENERATOR",
                triggered_by=triggered_by,
            )
        else:
            delivery_result = OtpDispatchResult(
                ok=True,
                channel=req.channel,
                provider="admin_test_generator",
                status="GENERATED_ONLY",
                message="Standalone sandbox OTP generated (not dispatched externally)",
            )
            self.db.append_otp_delivery_log(
                {
                    "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                    "channel": req.channel,
                    "provider": "admin_test_generator",
                    "recipient_masked": mask_recipient(req.channel, recipient or "sandbox"),
                    "asset_id": asset_label,
                    "challenge_id": None,
                    "purpose": "ADMIN_TEST_GENERATOR",
                    "status": "GENERATED_ONLY",
                    "provider_message_id": None,
                    "latency_ms": 0,
                    "message": "Standalone test OTP generated via Settings test tool",
                    "triggered_by": triggered_by,
                    "created_at": now.isoformat(),
                }
            )

        overview = self.get_settings_overview()
        overview["generated"] = {
            "mode": "standalone",
            "verifiable_on_login": False,
            "sandbox_id": None,
            "sandbox_approved": bool(recipient and self.is_contact_approved_for_sandbox(recipient)),
            "challenge_id": None,
            "qr_token_id": None,
            "asset_id": asset_label,
            "contact": recipient or None,
            "role": None,
            "channel": req.channel,
            "otp_code": otp_code,
            "expires_at": expires_at.isoformat(),
            "ttl_seconds": ttl_seconds,
            "server_issued_at": now.isoformat(),
            "delivery": delivery_result.to_dict(),
        }
        return overview
