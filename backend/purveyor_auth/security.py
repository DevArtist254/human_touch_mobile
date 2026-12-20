"""Cryptographic helpers for passwords, signed access tokens, refresh tokens, and OTPs."""

from __future__ import annotations

import base64
from datetime import datetime, timezone
import hashlib
import hmac
import json
import secrets
from typing import Any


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

