"""Configuration settings for Purveyor security, geo, and time authority."""

from __future__ import annotations

from dataclasses import dataclass
import os

_DEFAULT_DEV_SIGNING_SECRET = "purveyor-dev-secret-change-in-prod-256bit"
_DEFAULT_DEV_ADMIN_KEY = "purveyor-admin-key"
_DEFAULT_DEV_INVENTORY_KEY = "purveyor-inventory-manager-key"


_DEFAULT_CORS_ORIGINS = (
    "https://dashboard.devartist.art,"
    "https://backend.devartist.art,"
    "http://localhost:3000,"
    "http://127.0.0.1:3000"
)


def _parse_cors_origins(raw: str) -> tuple[str, ...]:
    return tuple(origin.strip().rstrip("/") for origin in raw.split(",") if origin.strip())


@dataclass(frozen=True)
class AuthConfig:
    environment: str = os.getenv("PURVEYOR_ENV", "development").strip().lower()
    signing_secret: str = os.getenv("PURVEYOR_SIGNING_SECRET", _DEFAULT_DEV_SIGNING_SECRET)
    access_token_ttl_seconds: int = 15 * 60           # 15 minutes
    refresh_token_ttl_seconds: int = 7 * 24 * 3600    # 7 days
    qr_session_ttl_seconds: int = 12 * 3600           # 12 hours per refresh window
    qr_session_absolute_ttl_seconds: int = 24 * 3600  # 24 hours hard ceiling before fresh QR + OTP required
    otp_ttl_seconds: int = 5 * 60                     # 5 minutes
    max_otp_attempts: int = 5
    qr_otp_resend_cooldown_seconds: int = 60          # minimum seconds between OTP requests per (QR, contact)
    qr_otp_max_challenges_per_hour: int = 10          # maximum OTP challenges per hour per (QR, contact)
    clock_skew_threshold_seconds: float = 300.0       # 5 minutes
    max_gps_accuracy_m: float = 500.0                 # reject/flag accuracy > 500m
    default_geofence_radius_m: float = 200.0
    max_upload_bytes: int = int(os.getenv("PURVEYOR_MAX_UPLOAD_BYTES", str(25 * 1024 * 1024)))  # 25 MB (supports 30s video clips)
    max_datasheet_bytes: int = int(os.getenv("PURVEYOR_MAX_DATASHEET_BYTES", str(25 * 1024 * 1024)))  # 25 MB
    database_path: str = os.getenv("PURVEYOR_SQLITE_PATH", "./purveyor_ops.db")
    photos_dir: str = os.getenv("PURVEYOR_PHOTOS_DIR", "").strip()
    datasheets_dir: str = os.getenv("PURVEYOR_DATASHEETS_DIR", "").strip()
    public_base_url: str = os.getenv("PURVEYOR_PUBLIC_BASE_URL", "").strip().rstrip("/")
    admin_api_key: str = os.getenv("PURVEYOR_ADMIN_API_KEY", _DEFAULT_DEV_ADMIN_KEY)
    inventory_manager_api_key: str = os.getenv(
        "PURVEYOR_INVENTORY_MANAGER_API_KEY",
        _DEFAULT_DEV_INVENTORY_KEY,
    )
    expose_debug_otp: bool = os.getenv("PURVEYOR_EXPOSE_DEBUG_OTP", "false").lower() == "true"
    cors_allowed_origins: tuple[str, ...] = _parse_cors_origins(
        os.getenv("PURVEYOR_CORS_ORIGINS", _DEFAULT_CORS_ORIGINS)
    )

    def validate_for_runtime(self) -> None:
        """Fail fast in staging/production if insecure dev secrets or debug OTP exposure remain enabled."""
        if self.environment in {"production", "prod", "staging"}:
            if not self.signing_secret or self.signing_secret == _DEFAULT_DEV_SIGNING_SECRET or len(self.signing_secret) < 32:
                raise RuntimeError("PURVEYOR_SIGNING_SECRET must be set to a >=32-char secret in production/staging")
            if not self.admin_api_key or self.admin_api_key == _DEFAULT_DEV_ADMIN_KEY:
                raise RuntimeError("PURVEYOR_ADMIN_API_KEY must be overridden in production/staging")
            if not self.inventory_manager_api_key or self.inventory_manager_api_key == _DEFAULT_DEV_INVENTORY_KEY:
                raise RuntimeError("PURVEYOR_INVENTORY_MANAGER_API_KEY must be overridden in production/staging")
            if self.expose_debug_otp:
                raise RuntimeError("PURVEYOR_EXPOSE_DEBUG_OTP must be disabled in production/staging")
