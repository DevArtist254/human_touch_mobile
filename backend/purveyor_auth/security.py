"""Cryptographic helpers for passwords, signed access tokens, refresh tokens, and OTPs."""

from __future__ import annotations

import base64
from datetime import datetime, timezone
import hashlib
import hmac
import json
import re
import secrets
from typing import Any, Optional


def _b64url_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(encoded: str) -> bytes:
    padding = "=" * (-len(encoded) % 4)
    return base64.urlsafe_b64decode((encoded + padding).encode("ascii"))


def hash_password(password: str, salt: str | None = None) -> str:
    salt_bytes = bytes.fromhex(salt) if salt else secrets.token_bytes(16)
    derived = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt_bytes, 120_000)
    return f"pbkdf2_sha256${salt_bytes.hex()}${derived.hex()}"


def verify_password(password: str, stored_hash: str) -> bool:
    try:
        scheme, salt_hex, expected_hex = stored_hash.split("$", 2)
        if scheme != "pbkdf2_sha256":
            return False
        candidate = hash_password(password, salt=salt_hex)
        return hmac.compare_digest(candidate, stored_hash)
    except ValueError:
        return False


def hash_opaque_token(raw_token: str, secret: str) -> str:
    return hmac.new(secret.encode("utf-8"), raw_token.encode("utf-8"), hashlib.sha256).hexdigest()


def generate_opaque_token(prefix: str = "rt") -> str:
    return f"{prefix}_{secrets.token_urlsafe(32)}"


def generate_numeric_otp(length: int = 6) -> str:
    return "".join(str(secrets.randbelow(10)) for _ in range(length))


def issue_access_token(claims: dict[str, Any], secret: str) -> str:
    header = {"alg": "HS256", "typ": "JWT"}
    header_part = _b64url_encode(json.dumps(header, separators=(",", ":")).encode("utf-8"))
    payload_part = _b64url_encode(json.dumps(claims, separators=(",", ":")).encode("utf-8"))
    signing_input = f"{header_part}.{payload_part}".encode("ascii")
    signature = hmac.new(secret.encode("utf-8"), signing_input, hashlib.sha256).digest()
    return f"{header_part}.{payload_part}.{_b64url_encode(signature)}"


class TokenVerificationError(Exception):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


def verify_access_token(token: str, secret: str, now_utc: datetime) -> dict[str, Any]:
    parts = token.split(".")
    if len(parts) != 3:
        raise TokenVerificationError("INVALID_TOKEN", "Malformed access token")

    header_part, payload_part, signature_part = parts
    signing_input = f"{header_part}.{payload_part}".encode("ascii")
    expected_sig = hmac.new(secret.encode("utf-8"), signing_input, hashlib.sha256).digest()
    try:
        actual_sig = _b64url_decode(signature_part)
    except Exception as exc:
        raise TokenVerificationError("INVALID_TOKEN", "Invalid token signature encoding") from exc

    if not hmac.compare_digest(expected_sig, actual_sig):
        raise TokenVerificationError("INVALID_TOKEN", "Access token signature verification failed")

    try:
        claims = json.loads(_b64url_decode(payload_part).decode("utf-8"))
    except Exception as exc:
        raise TokenVerificationError("INVALID_TOKEN", "Invalid token payload") from exc

    exp_ts = claims.get("exp")
    if exp_ts is None or now_utc.astimezone(timezone.utc).timestamp() >= float(exp_ts):
        raise TokenVerificationError("TOKEN_EXPIRED", "Access token has expired")

    return claims


def _derive_secret_keys(master_secret: str) -> tuple[bytes, bytes]:
    secret_bytes = master_secret.encode("utf-8")
    enc_key = hmac.new(secret_bytes, b"purveyor-secret-enc-v1", hashlib.sha256).digest()
    mac_key = hmac.new(secret_bytes, b"purveyor-secret-mac-v1", hashlib.sha256).digest()
    return enc_key, mac_key


def _xor_keystream(data: bytes, enc_key: bytes, nonce: bytes) -> bytes:
    out = bytearray(len(data))
    counter = 0
    offset = 0
    while offset < len(data):
        block = hmac.new(enc_key, nonce + counter.to_bytes(4, "big"), hashlib.sha256).digest()
        chunk_len = min(len(block), len(data) - offset)
        for idx in range(chunk_len):
            out[offset + idx] = data[offset + idx] ^ block[idx]
        offset += chunk_len
        counter += 1
    return bytes(out)


def encrypt_secret(plaintext: str, master_secret: str) -> str:
    """Encrypts a sensitive credential at rest using Encrypt-then-MAC (HMAC-SHA256 CTR)."""
    if not plaintext:
        return ""
    enc_key, mac_key = _derive_secret_keys(master_secret)
    nonce = secrets.token_bytes(16)
    ct_bytes = _xor_keystream(plaintext.encode("utf-8"), enc_key, nonce)
    tag = hmac.new(mac_key, b"v1" + nonce + ct_bytes, hashlib.sha256).digest()
    return f"v1${_b64url_encode(nonce)}${_b64url_encode(ct_bytes)}${_b64url_encode(tag)}"


def decrypt_secret(ciphertext: str, master_secret: str) -> str:
    """Verifies integrity and decrypts a secret produced by encrypt_secret."""
    if not ciphertext:
        return ""
    parts = ciphertext.split("$")
    if len(parts) != 4 or parts[0] != "v1":
        raise ValueError("Unsupported encrypted secret format")
    nonce = _b64url_decode(parts[1])
    ct_bytes = _b64url_decode(parts[2])
    actual_tag = _b64url_decode(parts[3])
    enc_key, mac_key = _derive_secret_keys(master_secret)
    expected_tag = hmac.new(mac_key, b"v1" + nonce + ct_bytes, hashlib.sha256).digest()
    if not hmac.compare_digest(expected_tag, actual_tag):
        raise ValueError("Encrypted secret integrity check failed")
    return _xor_keystream(ct_bytes, enc_key, nonce).decode("utf-8")


_PHONE_STRIP_RE = re.compile(r"[\s\-().]+")


def normalize_email(raw: Optional[str]) -> Optional[str]:
    if not raw:
        return None
    cleaned = raw.strip().lower()
    return cleaned or None


def normalize_phone(raw: Optional[str]) -> Optional[str]:
    """Normalizes Kenyan and international phone numbers to E.164 format.

    Examples:
    - '0712 345 678'   -> '+254712345678'
    - '0110-123-456'   -> '+254110123456'
    - '254712345678'   -> '+254712345678'
    - '+2540712345678' -> '+254712345678'
    - '00254712345678' -> '+254712345678'
    - '+1 (555) 123-4567' -> '+15551234567'
    """
    if not raw:
        return None
    compact = _PHONE_STRIP_RE.sub("", raw.strip())
    if not compact:
        return None

    if compact.startswith("00"):
        compact = "+" + compact[2:]

    if compact.startswith("+"):
        digits = compact[1:]
        if not digits.isdigit():
            return compact.lower()
        # Handle common Kenyan typo "+25407..." or "+25401..."
        if len(digits) == 13 and digits.startswith("2540") and digits[4] in ("7", "1"):
            return f"+254{digits[4:]}"
        if 7 <= len(digits) <= 15:
            return f"+{digits}"
        return compact.lower()

    if compact.isdigit():
        # Kenyan local mobile (07xxxxxxxx / 01xxxxxxxx)
        if len(compact) == 10 and compact.startswith(("07", "01")):
            return f"+254{compact[1:]}"
        # Kenyan local without leading zero (7xxxxxxxx / 1xxxxxxxx)
        if len(compact) == 9 and compact.startswith(("7", "1")):
            return f"+254{compact}"
        # Kenyan with country code but missing '+' (2547xxxxxxxx / 2541xxxxxxxx)
        if len(compact) == 12 and compact.startswith(("2547", "2541")):
            return f"+{compact}"
        # Kenyan with country code and stray zero (25407xxxxxxxx / 25401xxxxxxxx)
        if len(compact) == 13 and compact.startswith(("25407", "25401")):
            return f"+254{compact[4:]}"
        return compact

    return compact.lower()


def normalize_contact_identifier(raw: Optional[str]) -> str:
    """Normalizes an email address or phone number for canonical lookup/comparison."""
    if not raw:
        return ""
    stripped = raw.strip()
    if not stripped:
        return ""
    if "@" in stripped:
        return normalize_email(stripped) or ""
    return normalize_phone(stripped) or ""


def contact_dedup_keys(entry: dict[str, Any]) -> set[str]:
    """Returns canonical phone/email identifiers present on an allowed_contacts entry."""
    keys: set[str] = set()
    phone = normalize_phone(entry.get("phone"))
    if phone:
        keys.add(phone)
    email = normalize_email(entry.get("email"))
    if email:
        keys.add(email)
    raw_contact = entry.get("contact")
    if isinstance(raw_contact, str) and raw_contact.strip():
        norm = normalize_contact_identifier(raw_contact)
        if norm:
            keys.add(norm)
    return keys


def contacts_match(entry: dict[str, Any], raw_contact: str) -> bool:
    normalized = normalize_contact_identifier(raw_contact)
    if not normalized:
        return False
    return normalized in contact_dedup_keys(entry)


def normalize_allowed_contact_dict(entry: dict[str, Any]) -> dict[str, Any]:
    """Normalizes phone/email fields on an allowed_contacts entry while preserving metadata."""
    out = dict(entry)
    raw_contact = str(out.get("contact") or "").strip()
    raw_phone = out.get("phone")
    raw_email = out.get("email")

    if not raw_phone and raw_contact and "@" not in raw_contact:
        raw_phone = raw_contact
    if not raw_email and raw_contact and "@" in raw_contact:
        raw_email = raw_contact

    norm_phone = normalize_phone(str(raw_phone)) if raw_phone else None
    norm_email = normalize_email(str(raw_email)) if raw_email else None

    out["phone"] = norm_phone
    out["email"] = norm_email
    if "contact" in out:
        out["contact"] = norm_phone or norm_email or ""
    if "contact_name" in out and isinstance(out["contact_name"], str):
        out["contact_name"] = out["contact_name"].strip()
    return out


