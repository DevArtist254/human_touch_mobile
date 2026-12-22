"""Core business logic for Purveyor Auth, Geo-Bound Refresh, Time Authority & Audit."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
import math
from typing import Any, Optional
import uuid

from .config import AuthConfig
from .database import PurveyorDatabase, from_iso
from .geo import GeofenceEvaluation, evaluate_geofence
from .models import (
    AuditActionType,
    AuthTokenResponse,
    ClientSignOffRequest,
    DeviceStatus,
    JobCardSubmitRequest,
    LocationSample,
    MeterLogRequest,
    OfflineSyncBatchRequest,
    OperationalEventResponse,
    QrChallengeRequest,
    QrChallengeResponse,
    QrVerifyRequest,
    RefreshRequest,
    RegisterAssetQrRequest,
    RegisterDeviceRequest,
    RevokeDeviceRequest,
    SubjectType,
    TechnicianLoginRequest,
    TravelMilestoneRequest,
    VerificationStatus,
)
from .security import (
    TokenVerificationError,
    contact_dedup_keys,
    contacts_match,
    generate_numeric_otp,
    generate_opaque_token,
    hash_opaque_token,
    hash_password,
    issue_access_token,
    normalize_allowed_contact_dict,
    normalize_contact_identifier,
    verify_access_token,
    verify_password,
)
from .time_authority import (
    TimeProvider,
    ensure_utc,
    evaluate_clock_skew,
    reconstruct_monotonic_duration_ms,
    utc_now,
)


class AuthServiceError(Exception):
    def __init__(
        self,
        status_code: int,
        error_code: str,
        message: str,
        details: Optional[dict[str, Any]] = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.error_code = error_code
        self.message = message
        self.details = details or {}


class PurveyorAuthService:
    """Implements Purveyor's dual-mode auth, geofence verification, time authority, and audit trail."""

    def __init__(
        self,
        db: PurveyorDatabase,
        config: Optional[AuthConfig] = None,
        time_provider: TimeProvider = utc_now,
        otp_delivery: Optional[Any] = None,
    ) -> None:
        self.db = db
        self.config = config or AuthConfig()
        self.now: TimeProvider = time_provider
        self.otp_delivery = otp_delivery

    def _new_id(self, prefix: str) -> str:
        return f"{prefix}_{uuid.uuid4().hex}"

    # --- Setup / Admin Helpers ---

    def register_technician(
        self,
        technician_id: str,
        username: str,
        full_name: str,
        password: str,
    ) -> dict[str, Any]:
        return self.db.create_technician(
            technician_id=technician_id,
            username=username,
            full_name=full_name,
            password_hash=hash_password(password),
            created_at=ensure_utc(self.now()),
        )

    def register_device(self, req: RegisterDeviceRequest) -> dict[str, Any]:
        status = DeviceStatus.ACTIVE.value if req.auto_approve else DeviceStatus.PENDING_APPROVAL.value
        return self.db.upsert_device(
            device_id=req.device_id,
            device_label=req.device_label,
            assigned_technician=req.assigned_technician,
            platform=req.platform,
            app_version=req.app_version,
            status=status,
            registered_at=ensure_utc(self.now()),
        )

    def approve_device(self, device_id: str) -> dict[str, Any]:
        device = self.db.get_device(device_id)
        if not device:
            raise AuthServiceError(404, "DEVICE_NOT_FOUND", f"Unknown device: {device_id}")
        updated = self.db.update_device_status(device_id, DeviceStatus.ACTIVE.value)
        assert updated is not None
        return updated

    def revoke_device(self, device_id: str, req: RevokeDeviceRequest) -> dict[str, Any]:
        if req.status not in (DeviceStatus.REVOKED, DeviceStatus.LOST_STOLEN):
            raise AuthServiceError(400, "INVALID_REVOCATION_STATUS", "Status must be Revoked or Lost_Stolen")
        device = self.db.get_device(device_id)
        if not device:
            raise AuthServiceError(404, "DEVICE_NOT_FOUND", f"Unknown device: {device_id}")

        now = ensure_utc(self.now())
        updated = self.db.update_device_status(
            device_id=device_id,
            status=req.status.value,
            revoked_at=now,
            revoked_reason=req.reason,
        )
        revoked_sessions = self.db.revoke_all_sessions_for_device(device_id, req.reason)
        self.db.append_audit_log(
            event_id=self._new_id("evt"),
            idempotency_key=self._new_id("revoke"),
            session_id=None,
            subject_id=device["assigned_technician"],
            role=SubjectType.TECHNICIAN.value,
            device_id=device_id,
            asset_id=None,
            action_type=AuditActionType.DEVICE_REVOKED.value,
            device_timestamp=None,
            monotonic_offset_ms=None,
            server_received_at=now,
            clock_skew_seconds=None,
            lat=device.get("last_lat"),
            lng=device.get("last_lng"),
            accuracy_m=None,
            distance_from_site_m=None,
            within_geofence=None,
            is_mock_location=False,
            verification_status=VerificationStatus.VERIFIED.value,
            metadata={"status": req.status.value, "reason": req.reason, "revoked_sessions": revoked_sessions},
        )
        assert updated is not None
        return {**updated, "revoked_sessions": revoked_sessions}

    def register_asset_qr_access(self, req: RegisterAssetQrRequest) -> dict[str, Any]:
        qr_token_id = req.qr_token_id or generate_opaque_token("qr")
        contacts: list[dict[str, Any]] = []
        seen_keys: set[str] = set()
        for c in req.allowed_contacts:
            normalized_entry = normalize_allowed_contact_dict(c.model_dump(mode="json"))
            keys = contact_dedup_keys(normalized_entry)
            if keys and (keys & seen_keys):
                continue
            seen_keys.update(keys)
            contacts.append(normalized_entry)
        return self.db.create_asset_qr_access(
            qr_token_id=qr_token_id,
            asset_id=req.asset_id,
            site_name=req.site_name,
            site_lat=req.site_lat,
            site_lng=req.site_lng,
            geofence_radius_m=req.geofence_radius_m,
            allowed_contacts=contacts,
            is_active=True,
            expires_at=req.expires_at,
            created_at=ensure_utc(self.now()),
        )

    def set_asset_qr_status(self, qr_token_id: str, is_active: bool) -> dict[str, Any]:
        existing = self.db.get_asset_qr_access(qr_token_id)
        if not existing:
            raise AuthServiceError(404, "QR_ACCESS_NOT_FOUND", f"QR access token '{qr_token_id}' not found")
        updated = self.db.set_asset_qr_active(qr_token_id, is_active)
        revoked_sessions = 0
        if not is_active:
            revoked_sessions = self.db.revoke_all_sessions_for_qr_token(
                qr_token_id=qr_token_id,
                reason="QR access deactivated by administrator",
                asset_id=existing["asset_id"],
            )
        return {
            "qr_access": updated,
            "revoked_sessions": revoked_sessions,
        }

    def rotate_asset_qr_access(
        self,
        qr_token_id: str,
        reason: str = "Rotated by administrator",
    ) -> dict[str, Any]:
        existing = self.db.get_asset_qr_access(qr_token_id)
        if not existing:
            raise AuthServiceError(404, "QR_ACCESS_NOT_FOUND", f"QR access token '{qr_token_id}' not found")
        now = ensure_utc(self.now())
        new_qr_token_id = generate_opaque_token("qr")
        rotated = self.db.rotate_asset_qr_token(
            old_qr_token_id=qr_token_id,
            new_qr_token_id=new_qr_token_id,
            now=now,
        )
        revoked_sessions = self.db.revoke_all_sessions_for_qr_token(
            qr_token_id=qr_token_id,
            reason=reason,
            asset_id=existing["asset_id"],
        )
        return {
            "old_qr_token_id": qr_token_id,
            "qr_access": rotated,
            "revoked_sessions": revoked_sessions,
        }

    def remove_asset_qr_contact(self, asset_id: str, raw_contact: str) -> dict[str, Any]:
        existing_qr = self.db.get_asset_qr_by_asset_id(asset_id)
        if not existing_qr:
            raise AuthServiceError(404, "QR_ACCESS_NOT_FOUND", f"No active QR access found for asset '{asset_id}'")
        canonical = normalize_contact_identifier(raw_contact)
        if not canonical:
            raise AuthServiceError(400, "CONTACT_REQUIRED", "Provide a phone number or email address to remove")

        kept: list[dict[str, Any]] = []
        removed_keys: set[str] = set()
        for entry in existing_qr.get("allowed_contacts") or []:
            if isinstance(entry, dict) and contacts_match(entry, canonical):
                removed_keys.update(contact_dedup_keys(entry))
                removed_keys.add(canonical)
            else:
                kept.append(entry)

        if not removed_keys:
            raise AuthServiceError(
                404,
                "QR_CONTACT_NOT_FOUND",
                f"Contact '{raw_contact}' is not registered on asset '{asset_id}'",
            )

        updated_qr = self.db.update_asset_qr_contacts(existing_qr["qr_token_id"], kept)
        for key in removed_keys:
            self.db.invalidate_unconsumed_otp_challenges(existing_qr["qr_token_id"], key)
        revoked_sessions = self.db.revoke_all_sessions_for_qr_contact(
            asset_id=asset_id,
            normalized_contacts=removed_keys,
            reason="Contact removed from authorized QR list by administrator",
            qr_token_id=existing_qr["qr_token_id"],
        )
        return {
            "qr_access": updated_qr,
            "removed_contact": canonical,
            "revoked_sessions": revoked_sessions,
        }

    # --- Technician Login ---

    def login_technician(
        self,
        req: TechnicianLoginRequest,
        header_device_id: Optional[str] = None,
    ) -> AuthTokenResponse:
        now = ensure_utc(self.now())
        device_id = header_device_id or req.device_id
        if not device_id:
            raise AuthServiceError(400, "DEVICE_ID_REQUIRED", "Technician authentication requires a registered device_id")

        tech = self.db.get_technician_by_username(req.username)
        if not tech or not tech["is_active"] or not verify_password(req.password, tech["password_hash"]):
            raise AuthServiceError(401, "INVALID_CREDENTIALS", "Invalid technician username or password")

        device = self.db.get_device(device_id)
        if not device:
            raise AuthServiceError(403, "DEVICE_NOT_REGISTERED", "Device is not enrolled in Purveyor registry")
        if device["assigned_technician"] != tech["technician_id"]:
            raise AuthServiceError(403, "DEVICE_TECHNICIAN_MISMATCH", "Device is not assigned to this technician")

        status = DeviceStatus(device["status"])
        if status in (DeviceStatus.REVOKED, DeviceStatus.LOST_STOLEN):
            self.db.revoke_all_sessions_for_device(device_id, f"Login rejected: {status.value}")
            self.db.append_audit_log(
                event_id=self._new_id("evt"),
                idempotency_key=req.idempotency_key or self._new_id("devrev"),
                session_id=None,
                subject_id=tech["technician_id"],
                role=SubjectType.TECHNICIAN.value,
                device_id=device_id,
                asset_id=None,
                action_type=AuditActionType.DEVICE_REVOKED.value,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                server_received_at=now,
                clock_skew_seconds=None,
                lat=req.location.lat,
                lng=req.location.lng,
                accuracy_m=req.location.accuracy_m,
                distance_from_site_m=None,
                within_geofence=None,
                is_mock_location=req.location.is_mock_location,
                verification_status=VerificationStatus.REJECTED.value,
                metadata={"device_status": status.value},
            )
            raise AuthServiceError(403, "DEVICE_REVOKED", f"Device status is {status.value}")

        if status != DeviceStatus.ACTIVE:
            raise AuthServiceError(403, "DEVICE_PENDING_APPROVAL", "Device has not been approved by an administrator")

        skew = evaluate_clock_skew(now, req.device_timestamp, self.config.clock_skew_threshold_seconds)

        bound_lat = req.site_lat if req.site_lat is not None else req.location.lat
        bound_lng = req.site_lng if req.site_lng is not None else req.location.lng
        geofence_radius = req.geofence_radius_m or self.config.default_geofence_radius_m

        geo_eval = evaluate_geofence(
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            is_mock_location=req.location.is_mock_location,
            site_lat=bound_lat,
            site_lng=bound_lng,
            geofence_radius_m=geofence_radius,
            max_accuracy_m=self.config.max_gps_accuracy_m,
        )

        verification_status = (
            VerificationStatus.FLAGGED_REVIEW
            if (skew.clock_skew_flagged or geo_eval.is_mock_location or not geo_eval.within_geofence)
            else VerificationStatus.VERIFIED
        )

        session_id = self._new_id("sess")
        refresh_expires = now + timedelta(seconds=self.config.refresh_token_ttl_seconds)
        self.db.create_session(
            session_id=session_id,
            subject_type=SubjectType.TECHNICIAN.value,
            subject_id=tech["technician_id"],
            role=SubjectType.TECHNICIAN.value,
            device_id=device_id,
            scoped_asset_id=None,
            bound_lat=bound_lat,
            bound_lng=bound_lng,
            geofence_radius_m=geofence_radius,
            last_verified_lat=req.location.lat,
            last_verified_lng=req.location.lng,
            expires_at=refresh_expires,
            server_created_at=now,
        )

        self.db.update_device_last_seen(
            device_id=device_id,
            last_seen_at=now,
            lat=req.location.lat,
            lng=req.location.lng,
            app_version=req.app_version,
        )

        access_token, access_expires, raw_refresh = self._mint_token_pair(
            session_id=session_id,
            subject_type=SubjectType.TECHNICIAN,
            subject_id=tech["technician_id"],
            role=SubjectType.TECHNICIAN,
            device_id=device_id,
            scoped_asset_id=None,
            token_family_id=self._new_id("fam"),
            parent_token_id=None,
            refresh_expires=refresh_expires,
            lat=req.location.lat,
            lng=req.location.lng,
            now=now,
        )

        self.db.append_audit_log(
            event_id=self._new_id("evt"),
            idempotency_key=req.idempotency_key or self._new_id("login"),
            session_id=session_id,
            subject_id=tech["technician_id"],
            role=SubjectType.TECHNICIAN.value,
            device_id=device_id,
            asset_id=None,
            action_type=AuditActionType.LOGIN.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m,
            within_geofence=geo_eval.within_geofence,
            is_mock_location=req.location.is_mock_location,
            verification_status=verification_status.value,
        )

        if skew.clock_skew_flagged:
            self._log_clock_skew(
                session_id=session_id,
                subject_id=tech["technician_id"],
                role=SubjectType.TECHNICIAN.value,
                device_id=device_id,
                asset_id=None,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                location=req.location,
            )

        return AuthTokenResponse(
            session_id=session_id,
            subject_type=SubjectType.TECHNICIAN,
            subject_id=tech["technician_id"],
            role=SubjectType.TECHNICIAN,
            device_id=device_id,
            scoped_asset_id=None,
            access_token=access_token,
            refresh_token=raw_refresh,
            access_expires_at=access_expires,
            refresh_expires_at=refresh_expires,
            server_issued_at=now,
            within_geofence=geo_eval.within_geofence,
            distance_from_site_m=geo_eval.distance_from_site_m,
            verification_status=verification_status,
            clock_skew_flagged=skew.clock_skew_flagged,
            clock_skew_seconds=skew.clock_skew_seconds,
        )

    # --- Client / Operator QR + Phone/Email Scoped Flow ---

    def _get_session_absolute_expiry(self, session: dict[str, Any]) -> datetime:
        explicit = from_iso(session.get("absolute_expires_at"))
        if explicit is not None:
            return explicit
        created = from_iso(session.get("server_created_at")) or ensure_utc(self.now())
        return created + timedelta(seconds=self.config.qr_session_absolute_ttl_seconds)

    def _validate_qr_session_access(
        self,
        session: dict[str, Any],
        now: datetime,
    ) -> dict[str, Any]:
        """Re-validates active QR token, QR expiry, contact membership, and absolute session TTL."""
        abs_exp = self._get_session_absolute_expiry(session)
        if now >= abs_exp:
            if not session.get("is_revoked"):
                self.db.revoke_session(session["session_id"], "QR session exceeded maximum lifetime")
            raise AuthServiceError(
                401,
                "SESSION_EXPIRED",
                "Machine session has reached its maximum duration; scan the QR code to sign in again",
            )

        qr_token_id = session.get("qr_token_id")
        if qr_token_id:
            qr_record = self.db.get_asset_qr_access(qr_token_id)
        else:
            qr_record = self.db.get_asset_qr_by_asset_id(session.get("scoped_asset_id") or "")

        if not qr_record or not qr_record.get("is_active"):
            if not session.get("is_revoked"):
                self.db.revoke_session(session["session_id"], "Asset QR access deactivated or rotated")
            raise AuthServiceError(
                403,
                "QR_ACCESS_REVOKED",
                "QR access for this machine has been revoked or rotated",
            )

        qr_expires = from_iso(qr_record.get("expires_at"))
        if qr_expires and now >= qr_expires:
            if not session.get("is_revoked"):
                self.db.revoke_session(session["session_id"], "Asset QR access expired")
            raise AuthServiceError(
                403,
                "QR_ACCESS_EXPIRED",
                "QR access for this machine has expired",
            )

        subject_contact = str(session.get("subject_id") or "")
        still_authorized = any(
            isinstance(entry, dict) and contacts_match(entry, subject_contact)
            for entry in (qr_record.get("allowed_contacts") or [])
        )
        if not still_authorized:
            if not session.get("is_revoked"):
                self.db.revoke_session(session["session_id"], "Contact removed from authorized QR list")
            raise AuthServiceError(
                403,
                "CONTACT_ACCESS_REVOKED",
                "Your contact is no longer authorized for this machine",
            )

        return qr_record

    def request_qr_challenge(self, req: QrChallengeRequest) -> QrChallengeResponse:
        now = ensure_utc(self.now())
        qr_record = self.db.get_asset_qr_access(req.qr_token_id)
        if not qr_record or not qr_record["is_active"]:
            raise AuthServiceError(404, "QR_ACCESS_INVALID", "QR code is invalid or inactive")
        if qr_record["asset_id"] != req.asset_id:
            raise AuthServiceError(403, "QR_ASSET_MISMATCH", "QR token does not match requested asset")
        expires_at = from_iso(qr_record.get("expires_at"))
        if expires_at and now >= expires_at:
            raise AuthServiceError(403, "QR_ACCESS_EXPIRED", "QR access has expired")

        normalized = normalize_contact_identifier(req.contact)
        matched_contact: Optional[dict[str, Any]] = None
        for entry in qr_record["allowed_contacts"]:
            if isinstance(entry, dict) and contacts_match(entry, normalized):
                matched_contact = entry
                break

        if not matched_contact:
            raise AuthServiceError(403, "CONTACT_NOT_AUTHORIZED", "Contact is not authorized for this machine")

        role = SubjectType(matched_contact["role"])
        if role not in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            raise AuthServiceError(403, "INVALID_SCOPED_ROLE", "Contact role cannot use QR scoped access")

        # Per-(qr_token_id, contact) hourly rate limiting
        recent_challenges = self.db.list_recent_otp_challenges(
            qr_token_id=req.qr_token_id,
            contact=normalized,
            since=now - timedelta(hours=1),
        )
        if len(recent_challenges) >= self.config.qr_otp_max_challenges_per_hour:
            raise AuthServiceError(
                429,
                "OTP_RATE_LIMITED",
                "Too many OTP requests for this contact. Please try again later.",
            )

        # Sandbox Direct App OTP channel (no SMS/Email required for admin-approved contacts)
        is_sandbox_approved = bool(
            self.otp_delivery is not None
            and self.otp_delivery.is_contact_approved_for_sandbox(normalized)
        )
        if is_sandbox_approved:
            active_sandbox_code = self.db.get_active_sandbox_otp_for_contact(
                contact_normalized=normalized,
                now=now,
                asset_id=req.asset_id,
            )
            active_sandbox_challenge = self.db.get_latest_active_sandbox_challenge(
                qr_token_id=req.qr_token_id,
                contact=normalized,
                now=now,
            )
            if active_sandbox_challenge is not None and (
                active_sandbox_code is None
                or active_sandbox_challenge.get("sandbox_id") == active_sandbox_code["sandbox_id"]
                or str(active_sandbox_challenge.get("server_created_at") or "")
                >= str(active_sandbox_code.get("created_at") or "")
            ):
                chal_exp = from_iso(active_sandbox_challenge.get("expires_at")) or (
                    now + timedelta(seconds=self.config.otp_ttl_seconds)
                )
                return QrChallengeResponse(
                    challenge_id=str(active_sandbox_challenge["challenge_id"]),
                    asset_id=req.asset_id,
                    role=role,
                    channel="sandbox_app",
                    expires_at=chal_exp,
                    server_issued_at=now,
                    resend_available_at=now,
                    delivery_status="SANDBOX_DIRECT",
                    delivery_provider="sandbox_app",
                    debug_otp=None,
                )
            if active_sandbox_code is not None:
                self.db.invalidate_unconsumed_otp_challenges(req.qr_token_id, normalized)
                challenge_id = self._new_id("chal")
                sandbox_expires = from_iso(active_sandbox_code.get("expires_at")) or (
                    now + timedelta(seconds=self.config.otp_ttl_seconds)
                )
                self.db.create_otp_challenge(
                    challenge_id=challenge_id,
                    qr_token_id=req.qr_token_id,
                    asset_id=req.asset_id,
                    contact=normalized,
                    contact_name=matched_contact.get("contact_name", normalized),
                    role=role.value,
                    channel="sandbox_app",
                    otp_hash=str(active_sandbox_code["otp_hash"]),
                    expires_at=sandbox_expires,
                    server_created_at=now,
                    sandbox_id=str(active_sandbox_code["sandbox_id"]),
                )
                from .otp_delivery import mask_recipient

                self.db.append_otp_delivery_log(
                    {
                        "log_id": f"otplog_{uuid.uuid4().hex[:14]}",
                        "channel": "sandbox_app",
                        "provider": "sandbox_app",
                        "recipient_masked": mask_recipient("sandbox_app", normalized),
                        "asset_id": req.asset_id,
                        "challenge_id": challenge_id,
                        "purpose": "OPERATOR_LOGIN",
                        "status": "SANDBOX_DIRECT",
                        "provider_message_id": str(active_sandbox_code["sandbox_id"]),
                        "latency_ms": 0,
                        "message": "Bound approved standalone sandbox OTP for direct app input (no SMS/Email)",
                        "triggered_by": normalized,
                        "created_at": now.isoformat(),
                    }
                )
                return QrChallengeResponse(
                    challenge_id=challenge_id,
                    asset_id=req.asset_id,
                    role=role,
                    channel="sandbox_app",
                    expires_at=sandbox_expires,
                    server_issued_at=now,
                    resend_available_at=now,
                    delivery_status="SANDBOX_DIRECT",
                    delivery_provider="sandbox_app",
                    debug_otp=None,
                )

        if req.channel == "sandbox_app":
            if not is_sandbox_approved:
                raise AuthServiceError(
                    403,
                    "SANDBOX_CONTACT_NOT_APPROVED",
                    "This phone number or email is not approved for Sandbox Direct Code login.",
                )
            raise AuthServiceError(
                404,
                "SANDBOX_OTP_NOT_GENERATED",
                "No active sandbox OTP code found for this contact. Generate one under Settings → OTP Test Generator.",
            )

        if recent_challenges and self.config.qr_otp_resend_cooldown_seconds > 0:
            latest_created = from_iso(recent_challenges[0]["server_created_at"])
            if latest_created is not None:
                elapsed_s = (now - latest_created).total_seconds()
                if elapsed_s < self.config.qr_otp_resend_cooldown_seconds:
                    retry_after = max(1, int(math.ceil(self.config.qr_otp_resend_cooldown_seconds - elapsed_s)))
                    raise AuthServiceError(
                        429,
                        "OTP_RESEND_COOLDOWN",
                        f"Please wait {retry_after}s before requesting another OTP code",
                        details={"retry_after_seconds": retry_after},
                    )

        # Ensure a live delivery provider is configured unless debug OTP exposure is enabled
        channel_ready = bool(self.otp_delivery is not None and self.otp_delivery.is_channel_ready(req.channel))
        if not channel_ready and not self.config.expose_debug_otp:
            raise AuthServiceError(
                503,
                "OTP_PROVIDER_NOT_CONFIGURED",
                f"{req.channel.upper()} OTP delivery is not configured. Configure an integrator under Settings → Operator OTP Delivery.",
            )

        delivery_recipient = (
            str(matched_contact.get("email") or normalized)
            if req.channel == "email"
            else str(matched_contact.get("phone") or normalized)
        )
        if channel_ready:
            if req.channel == "email" and "@" not in delivery_recipient:
                raise AuthServiceError(
                    400,
                    "INVALID_DELIVERY_CHANNEL",
                    "This authorized contact does not have an email address for Email OTP delivery",
                )
            if req.channel == "sms" and "@" in delivery_recipient:
                raise AuthServiceError(
                    400,
                    "INVALID_DELIVERY_CHANNEL",
                    "This authorized contact does not have a phone number for SMS OTP delivery",
                )

        # Invalidate any prior unconsumed challenges for this (qr_token_id, contact)
        self.db.invalidate_unconsumed_otp_challenges(req.qr_token_id, normalized)

        otp_code = generate_numeric_otp(6)
        otp_hash = hash_opaque_token(otp_code, self.config.signing_secret)
        challenge_id = self._new_id("chal")
        challenge_expires = now + timedelta(seconds=self.config.otp_ttl_seconds)
        resend_available_at = now + timedelta(seconds=self.config.qr_otp_resend_cooldown_seconds)

        self.db.create_otp_challenge(
            challenge_id=challenge_id,
            qr_token_id=req.qr_token_id,
            asset_id=req.asset_id,
            contact=normalized,
            contact_name=matched_contact.get("contact_name", normalized),
            role=role.value,
            channel=req.channel,
            otp_hash=otp_hash,
            expires_at=challenge_expires,
            server_created_at=now,
        )

        delivery_status = "DEBUG_ONLY"
        delivery_provider = "debug"
        if channel_ready and self.otp_delivery is not None:
            ttl_minutes = max(1, int(round(self.config.otp_ttl_seconds / 60)))
            dispatch = self.otp_delivery.send_otp(
                channel=req.channel,
                recipient=delivery_recipient,
                otp_code=otp_code,
                asset_id=req.asset_id,
                ttl_minutes=ttl_minutes,
                challenge_id=challenge_id,
                purpose="OPERATOR_LOGIN",
                triggered_by=normalized,
            )
            if not dispatch.ok:
                self.db.consume_otp_challenge(challenge_id)
                raise AuthServiceError(
                    502,
                    "OTP_DELIVERY_FAILED",
                    f"Failed to deliver OTP via {req.channel.upper()}: {dispatch.error or dispatch.message}",
                    details={"provider": dispatch.provider, "channel": req.channel},
                )
            delivery_status = dispatch.status
            delivery_provider = dispatch.provider

        return QrChallengeResponse(
            challenge_id=challenge_id,
            asset_id=req.asset_id,
            role=role,
            channel=req.channel,
            expires_at=challenge_expires,
            server_issued_at=now,
            resend_available_at=resend_available_at,
            delivery_status=delivery_status,
            delivery_provider=delivery_provider,
            debug_otp=otp_code if self.config.expose_debug_otp else None,
        )

    def verify_qr_challenge(self, req: QrVerifyRequest) -> AuthTokenResponse:
        now = ensure_utc(self.now())
        challenge = self.db.get_otp_challenge(req.challenge_id)
        if not challenge or challenge["is_consumed"]:
            raise AuthServiceError(401, "INVALID_CHALLENGE", "OTP challenge is invalid or already used")
        challenge_exp = from_iso(challenge["expires_at"])
        if challenge_exp and now >= challenge_exp:
            raise AuthServiceError(401, "OTP_EXPIRED", "OTP challenge has expired")
        if int(challenge["attempts"]) >= self.config.max_otp_attempts:
            raise AuthServiceError(429, "OTP_TOO_MANY_ATTEMPTS", "Maximum OTP verification attempts exceeded")

        qr_record = self.db.get_asset_qr_access(challenge["qr_token_id"])
        if not qr_record or not qr_record["is_active"]:
            raise AuthServiceError(403, "QR_ACCESS_INVALID", "Asset QR access is no longer active")
        qr_expires = from_iso(qr_record.get("expires_at"))
        if qr_expires and now >= qr_expires:
            raise AuthServiceError(403, "QR_ACCESS_EXPIRED", "Asset QR access has expired")
        if not any(
            isinstance(entry, dict) and contacts_match(entry, challenge["contact"])
            for entry in (qr_record.get("allowed_contacts") or [])
        ):
            raise AuthServiceError(403, "CONTACT_NOT_AUTHORIZED", "Contact is no longer authorized for this machine")

        if challenge.get("channel") == "sandbox_app":
            if self.otp_delivery is None or not self.otp_delivery.is_contact_approved_for_sandbox(
                str(challenge["contact"])
            ):
                raise AuthServiceError(
                    403,
                    "SANDBOX_CONTACT_NOT_APPROVED",
                    "Sandbox Direct Code approval has been revoked for this contact",
                )

        # Evaluate geofence & mock GPS BEFORE verifying the OTP so off-site callers cannot probe OTP validity
        geo_eval = evaluate_geofence(
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            is_mock_location=req.location.is_mock_location,
            site_lat=qr_record["site_lat"],
            site_lng=qr_record["site_lng"],
            geofence_radius_m=qr_record["geofence_radius_m"],
            max_accuracy_m=self.config.max_gps_accuracy_m,
        )

        if not geo_eval.within_geofence:
            self._log_geo_mismatch(
                session_id=None,
                subject_id=challenge["contact"],
                role=challenge["role"],
                device_id=None,
                asset_id=challenge["asset_id"],
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                location=req.location,
                geo_eval=geo_eval,
                verification_status=VerificationStatus.REJECTED,
            )
            error_code = geo_eval.reason or "OUTSIDE_GEOFENCE"
            raise AuthServiceError(
                403,
                error_code,
                f"On-site geofence check failed for asset {challenge['asset_id']} ({error_code})",
                details={
                    "distance_from_site_m": geo_eval.distance_from_site_m,
                    "distance_m": geo_eval.distance_from_site_m,
                    "effective_distance_m": geo_eval.effective_distance_m,
                    "geofence_radius_m": qr_record["geofence_radius_m"],
                    "allowed_radius_m": qr_record["geofence_radius_m"],
                    "site_lat": qr_record["site_lat"],
                    "site_lng": qr_record["site_lng"],
                    "device_lat": req.location.lat,
                    "device_lng": req.location.lng,
                    "accuracy_m": req.location.accuracy_m,
                    "is_mock_location": req.location.is_mock_location,
                },
            )

        candidate_hash = hash_opaque_token(req.otp_code.strip(), self.config.signing_secret)
        verify_status, verified_challenge = self.db.verify_and_consume_otp_atomic(
            challenge_id=req.challenge_id,
            candidate_hash=candidate_hash,
            now=now,
            max_attempts=self.config.max_otp_attempts,
        )
        if verify_status == "INVALID_CHALLENGE":
            raise AuthServiceError(401, "INVALID_CHALLENGE", "OTP challenge is invalid or already used")
        if verify_status == "OTP_EXPIRED":
            raise AuthServiceError(401, "OTP_EXPIRED", "OTP challenge has expired")
        if verify_status == "OTP_TOO_MANY_ATTEMPTS":
            raise AuthServiceError(429, "OTP_TOO_MANY_ATTEMPTS", "Maximum OTP verification attempts exceeded")
        if verify_status != "OK" or verified_challenge is None:
            raise AuthServiceError(401, "INVALID_OTP", "OTP verification failed")

        challenge = verified_challenge
        if challenge.get("sandbox_id"):
            self.db.consume_sandbox_otp(str(challenge["sandbox_id"]))
        skew = evaluate_clock_skew(now, req.device_timestamp, self.config.clock_skew_threshold_seconds)
        verification_status = (
            VerificationStatus.FLAGGED_REVIEW if skew.clock_skew_flagged else VerificationStatus.VERIFIED
        )

        role = SubjectType(challenge["role"])
        session_id = self._new_id("sess")
        absolute_expires = now + timedelta(seconds=self.config.qr_session_absolute_ttl_seconds)
        if qr_expires and qr_expires < absolute_expires:
            absolute_expires = qr_expires
        refresh_expires = min(now + timedelta(seconds=self.config.qr_session_ttl_seconds), absolute_expires)

        self.db.create_session(
            session_id=session_id,
            subject_type=role.value,
            subject_id=challenge["contact"],
            role=role.value,
            device_id=None,
            scoped_asset_id=challenge["asset_id"],
            qr_token_id=challenge["qr_token_id"],
            bound_lat=qr_record["site_lat"],
            bound_lng=qr_record["site_lng"],
            geofence_radius_m=qr_record["geofence_radius_m"],
            last_verified_lat=req.location.lat,
            last_verified_lng=req.location.lng,
            expires_at=refresh_expires,
            absolute_expires_at=absolute_expires,
            server_created_at=now,
        )

        access_token, access_expires, raw_refresh = self._mint_token_pair(
            session_id=session_id,
            subject_type=role,
            subject_id=challenge["contact"],
            role=role,
            device_id=None,
            scoped_asset_id=challenge["asset_id"],
            token_family_id=self._new_id("fam"),
            parent_token_id=None,
            refresh_expires=refresh_expires,
            lat=req.location.lat,
            lng=req.location.lng,
            now=now,
        )

        self.db.append_audit_log(
            event_id=self._new_id("evt"),
            idempotency_key=req.idempotency_key or self._new_id("qrlogin"),
            session_id=session_id,
            subject_id=challenge["contact"],
            role=role.value,
            device_id=None,
            asset_id=challenge["asset_id"],
            action_type=AuditActionType.LOGIN.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m,
            within_geofence=geo_eval.within_geofence,
            is_mock_location=req.location.is_mock_location,
            verification_status=verification_status.value,
        )

        if skew.clock_skew_flagged:
            self._log_clock_skew(
                session_id=session_id,
                subject_id=challenge["contact"],
                role=role.value,
                device_id=None,
                asset_id=challenge["asset_id"],
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                location=req.location,
            )

        return AuthTokenResponse(
            session_id=session_id,
            subject_type=role,
            subject_id=challenge["contact"],
            role=role,
            device_id=None,
            scoped_asset_id=challenge["asset_id"],
            qr_token_id=challenge["qr_token_id"],
            site_lat=qr_record["site_lat"],
            site_lng=qr_record["site_lng"],
            geofence_radius_m=qr_record["geofence_radius_m"],
            access_token=access_token,
            refresh_token=raw_refresh,
            access_expires_at=access_expires,
            refresh_expires_at=refresh_expires,
            server_issued_at=now,
            within_geofence=geo_eval.within_geofence,
            distance_from_site_m=geo_eval.distance_from_site_m,
            verification_status=verification_status,
            clock_skew_flagged=skew.clock_skew_flagged,
            clock_skew_seconds=skew.clock_skew_seconds,
        )

    # --- Geo-Bound Refresh with Token Rotation & Reuse Detection ---

    def refresh_session(
        self,
        req: RefreshRequest,
        header_device_id: Optional[str] = None,
    ) -> AuthTokenResponse:
        now = ensure_utc(self.now())
        token_hash = hash_opaque_token(req.refresh_token, self.config.signing_secret)
        record = self.db.get_refresh_token_by_hash(token_hash)
        if not record:
            raise AuthServiceError(401, "INVALID_REFRESH_TOKEN", "Refresh token not recognized")

        session = self.db.get_session(record["session_id"])
        if not session:
            raise AuthServiceError(401, "SESSION_NOT_FOUND", "Session does not exist")

        # 1. Technician device status check first so revoked/stolen devices always get 403 DEVICE_REVOKED
        subject_type = SubjectType(session["subject_type"])
        if subject_type == SubjectType.TECHNICIAN:
            device_id = header_device_id or req.device_id or session["device_id"]
            if not device_id or device_id != session["device_id"]:
                raise AuthServiceError(403, "DEVICE_MISMATCH", "Refresh device_id does not match bound session device")
            device = self.db.get_device(device_id)
            if not device:
                raise AuthServiceError(403, "DEVICE_REVOKED", "Device no longer registered")
            dev_status = DeviceStatus(device["status"])
            if dev_status in (DeviceStatus.REVOKED, DeviceStatus.LOST_STOLEN):
                self.db.revoke_all_sessions_for_device(device_id, f"Refresh blocked: {dev_status.value}")
                self.db.append_audit_log(
                    event_id=self._new_id("evt"),
                    idempotency_key=self._new_id("devrev_ref"),
                    session_id=session["session_id"],
                    subject_id=session["subject_id"],
                    role=session["role"],
                    device_id=device_id,
                    asset_id=None,
                    action_type=AuditActionType.DEVICE_REVOKED.value,
                    device_timestamp=req.device_timestamp,
                    monotonic_offset_ms=req.monotonic_elapsed_ms,
                    server_received_at=now,
                    clock_skew_seconds=None,
                    lat=req.location.lat,
                    lng=req.location.lng,
                    accuracy_m=req.location.accuracy_m,
                    distance_from_site_m=None,
                    within_geofence=None,
                    is_mock_location=req.location.is_mock_location,
                    verification_status=VerificationStatus.REJECTED.value,
                    metadata={"device_status": dev_status.value},
                )
                raise AuthServiceError(403, "DEVICE_REVOKED", f"Device has status {dev_status.value}")
            if dev_status != DeviceStatus.ACTIVE:
                raise AuthServiceError(403, "DEVICE_PENDING_APPROVAL", "Device is not active")

        active_qr_record: Optional[dict[str, Any]] = None
        if subject_type in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            active_qr_record = self._validate_qr_session_access(session, now)

        # 2. Refresh token reuse / replay detection -> revoke entire token family immediately
        if record["is_used"] or record["is_revoked"]:
            self.db.revoke_token_family(
                token_family_id=record["token_family_id"],
                session_id=session["session_id"],
                reason="Refresh token reuse detected",
            )
            self.db.append_audit_log(
                event_id=self._new_id("evt"),
                idempotency_key=self._new_id("reuse"),
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=session.get("scoped_asset_id"),
                action_type=AuditActionType.TOKEN_REFRESH.value,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                server_received_at=now,
                clock_skew_seconds=None,
                lat=req.location.lat,
                lng=req.location.lng,
                accuracy_m=req.location.accuracy_m,
                distance_from_site_m=None,
                within_geofence=None,
                is_mock_location=req.location.is_mock_location,
                verification_status=VerificationStatus.REJECTED.value,
                metadata={
                    "security_alert": "REFRESH_TOKEN_REUSE_DETECTED",
                    "token_family_id": record["token_family_id"],
                    "reused_token_id": record["token_id"],
                },
            )
            raise AuthServiceError(
                401,
                "REFRESH_TOKEN_REUSE_DETECTED",
                "Previously rotated refresh token was reused; entire token family revoked",
            )

        if session["is_revoked"]:
            raise AuthServiceError(401, "SESSION_REVOKED", "Session has been revoked")

        token_expires = from_iso(record["expires_at"])
        if token_expires and now >= token_expires:
            raise AuthServiceError(401, "REFRESH_TOKEN_EXPIRED", "Refresh token has expired")

        # 3. Geofence evaluation (accuracy-aware & mock-aware)
        geo_eval: Optional[GeofenceEvaluation] = None
        if session["bound_lat"] is not None and session["bound_lng"] is not None:
            geo_eval = evaluate_geofence(
                lat=req.location.lat,
                lng=req.location.lng,
                accuracy_m=req.location.accuracy_m,
                is_mock_location=req.location.is_mock_location,
                site_lat=session["bound_lat"],
                site_lng=session["bound_lng"],
                geofence_radius_m=session["geofence_radius_m"] or self.config.default_geofence_radius_m,
                max_accuracy_m=self.config.max_gps_accuracy_m,
            )

            if subject_type in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
                # Machine-scoped sessions MUST remain within the site geofence and cannot use mock locations.
                if not geo_eval.within_geofence:
                    self._log_geo_mismatch(
                        session_id=session["session_id"],
                        subject_id=session["subject_id"],
                        role=session["role"],
                        device_id=None,
                        asset_id=session["scoped_asset_id"],
                        device_timestamp=req.device_timestamp,
                        monotonic_offset_ms=req.monotonic_elapsed_ms,
                        now=now,
                        location=req.location,
                        geo_eval=geo_eval,
                        verification_status=VerificationStatus.REJECTED,
                    )
                    error_code = geo_eval.reason or "OUTSIDE_GEOFENCE"
                    raise AuthServiceError(
                        403,
                        error_code,
                        f"Cannot refresh on-site machine session: {error_code}",
                        details={
                            "distance_from_site_m": geo_eval.distance_from_site_m,
                            "distance_m": geo_eval.distance_from_site_m,
                            "effective_distance_m": geo_eval.effective_distance_m,
                            "geofence_radius_m": session["geofence_radius_m"],
                            "allowed_radius_m": session["geofence_radius_m"],
                            "site_lat": session["bound_lat"],
                            "site_lng": session["bound_lng"],
                            "device_lat": req.location.lat,
                            "device_lng": req.location.lng,
                            "accuracy_m": req.location.accuracy_m,
                            "is_mock_location": req.location.is_mock_location,
                        },
                    )
            else:
                # Technicians travel between sites: never hard-brick refresh, but log GEO_MISMATCH for review
                if not geo_eval.within_geofence:
                    self._log_geo_mismatch(
                        session_id=session["session_id"],
                        subject_id=session["subject_id"],
                        role=session["role"],
                        device_id=session["device_id"],
                        asset_id=None,
                        device_timestamp=req.device_timestamp,
                        monotonic_offset_ms=req.monotonic_elapsed_ms,
                        now=now,
                        location=req.location,
                        geo_eval=geo_eval,
                        verification_status=VerificationStatus.FLAGGED_REVIEW,
                    )

        skew = evaluate_clock_skew(now, req.device_timestamp, self.config.clock_skew_threshold_seconds)
        flagged = skew.clock_skew_flagged or (geo_eval is not None and not geo_eval.within_geofence)
        verification_status = (
            VerificationStatus.FLAGGED_REVIEW if flagged else VerificationStatus.VERIFIED
        )

        # 4. Rotate refresh token & update session / device location
        self.db.mark_refresh_token_used(record["token_id"], used_at=now)
        self.db.update_session_refresh(
            session_id=session["session_id"],
            last_refreshed_at=now,
            last_verified_lat=req.location.lat,
            last_verified_lng=req.location.lng,
        )
        if subject_type == SubjectType.TECHNICIAN and session["device_id"]:
            self.db.update_device_last_seen(
                device_id=session["device_id"],
                last_seen_at=now,
                lat=req.location.lat,
                lng=req.location.lng,
            )

        ttl = (
            self.config.refresh_token_ttl_seconds
            if subject_type == SubjectType.TECHNICIAN
            else self.config.qr_session_ttl_seconds
        )
        new_refresh_expires = now + timedelta(seconds=ttl)
        if subject_type in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            abs_exp = self._get_session_absolute_expiry(session)
            if new_refresh_expires > abs_exp:
                new_refresh_expires = abs_exp
            if active_qr_record is not None:
                qr_exp = from_iso(active_qr_record.get("expires_at"))
                if qr_exp and new_refresh_expires > qr_exp:
                    new_refresh_expires = qr_exp
        access_token, access_expires, new_raw_refresh = self._mint_token_pair(
            session_id=session["session_id"],
            subject_type=subject_type,
            subject_id=session["subject_id"],
            role=SubjectType(session["role"]),
            device_id=session.get("device_id"),
            scoped_asset_id=session.get("scoped_asset_id"),
            token_family_id=record["token_family_id"],
            parent_token_id=record["token_id"],
            refresh_expires=new_refresh_expires,
            lat=req.location.lat,
            lng=req.location.lng,
            now=now,
        )

        self.db.append_audit_log(
            event_id=self._new_id("evt"),
            idempotency_key=req.idempotency_key or self._new_id("refresh"),
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=session.get("scoped_asset_id"),
            action_type=AuditActionType.TOKEN_REFRESH.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            is_mock_location=req.location.is_mock_location,
            verification_status=verification_status.value,
            metadata={"parent_token_id": record["token_id"]},
        )

        if skew.clock_skew_flagged:
            self._log_clock_skew(
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=session.get("scoped_asset_id"),
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                location=req.location,
            )

        return AuthTokenResponse(
            session_id=session["session_id"],
            subject_type=subject_type,
            subject_id=session["subject_id"],
            role=SubjectType(session["role"]),
            device_id=session.get("device_id"),
            scoped_asset_id=session.get("scoped_asset_id"),
            qr_token_id=session.get("qr_token_id"),
            site_lat=session.get("bound_lat"),
            site_lng=session.get("bound_lng"),
            geofence_radius_m=session.get("geofence_radius_m"),
            access_token=access_token,
            refresh_token=new_raw_refresh,
            access_expires_at=access_expires,
            refresh_expires_at=new_refresh_expires,
            server_issued_at=now,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            verification_status=verification_status,
            clock_skew_flagged=skew.clock_skew_flagged,
            clock_skew_seconds=skew.clock_skew_seconds,
        )

    # --- Token Verification & Scope Guards ---

    def authenticate_access_token(
        self,
        raw_token: str,
        header_device_id: Optional[str] = None,
    ) -> dict[str, Any]:
        now = ensure_utc(self.now())
        try:
            claims = verify_access_token(raw_token, self.config.signing_secret, now)
        except TokenVerificationError as exc:
            raise AuthServiceError(401, exc.code, exc.message) from exc

        session = self.db.get_session(claims["sid"])
        if not session:
            raise AuthServiceError(401, "SESSION_NOT_FOUND", "Session no longer exists")

        if session["subject_type"] == SubjectType.TECHNICIAN.value:
            device_id = session["device_id"]
            if header_device_id and header_device_id != device_id:
                raise AuthServiceError(403, "DEVICE_MISMATCH", "X-Device-Id header does not match session device")
            device = self.db.get_device(device_id)
            if not device or DeviceStatus(device["status"]) in (DeviceStatus.REVOKED, DeviceStatus.LOST_STOLEN):
                raise AuthServiceError(403, "DEVICE_REVOKED", "Technician device has been revoked")
            if DeviceStatus(device["status"]) != DeviceStatus.ACTIVE:
                raise AuthServiceError(403, "DEVICE_PENDING_APPROVAL", "Technician device is not active")
        elif session["subject_type"] in (SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value):
            self._validate_qr_session_access(session, now)

        if session["is_revoked"]:
            raise AuthServiceError(401, "SESSION_REVOKED", "Session has been revoked")

        return session

    def enforce_roles(self, session: dict[str, Any], allowed_roles: set[SubjectType]) -> None:
        role = SubjectType(session["role"])
        if role not in allowed_roles:
            raise AuthServiceError(
                403,
                "FORBIDDEN_ROLE",
                f"Role {role.value} is not permitted to access this endpoint",
            )

    def enforce_asset_scope(self, session: dict[str, Any], requested_asset_id: str) -> None:
        role = SubjectType(session["role"])
        if role in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            if session.get("scoped_asset_id") != requested_asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped session for {session.get('scoped_asset_id')} cannot access asset {requested_asset_id}",
                )

    # --- Operational Endpoints with Server Time Authority & Geofence Audits ---

    def submit_meter_log(
        self,
        session: dict[str, Any],
        asset_id: str,
        req: MeterLogRequest,
    ) -> OperationalEventResponse:
        self.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR})
        self.enforce_asset_scope(session, asset_id)
        return self._record_asset_operation(
            session=session,
            asset_id=asset_id,
            idempotency_key=req.idempotency_key,
            action_type=AuditActionType.METER_LOG,
            location=req.location,
            device_timestamp=req.device_timestamp,
            monotonic_elapsed_ms=req.monotonic_elapsed_ms,
            is_offline_queued=req.is_offline_queued,
            strict_geofence_for_scoped=True,
            payload={
                "meter_reading": req.meter_reading,
                "unit": req.unit,
                "notes": req.notes,
            },
        )

    def submit_client_sign_off(
        self,
        session: dict[str, Any],
        asset_id: str,
        req: ClientSignOffRequest,
    ) -> OperationalEventResponse:
        self.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.CLIENT_SIGNER})
        self.enforce_asset_scope(session, asset_id)
        return self._record_asset_operation(
            session=session,
            asset_id=asset_id,
            idempotency_key=req.idempotency_key,
            action_type=AuditActionType.CLIENT_SIGN_OFF,
            location=req.location,
            device_timestamp=req.device_timestamp,
            monotonic_elapsed_ms=req.monotonic_elapsed_ms,
            is_offline_queued=req.is_offline_queued,
            strict_geofence_for_scoped=True,
            payload={
                "job_card_id": req.job_card_id,
                "signer_name": req.signer_name,
                "signature_hash": req.signature_hash,
                "remarks": req.remarks,
            },
        )

    def submit_travel_milestone(
        self,
        session: dict[str, Any],
        req: TravelMilestoneRequest,
    ) -> OperationalEventResponse:
        self.enforce_roles(session, {SubjectType.TECHNICIAN})
        now = ensure_utc(self.now())

        existing = self.db.get_operational_event_by_key(req.idempotency_key)
        if existing:
            return self._to_op_response(existing, deduplicated=True)

        skew = evaluate_clock_skew(
            now,
            req.device_timestamp,
            self.config.clock_skew_threshold_seconds,
            is_offline_queued=req.is_offline_queued,
        )

        geo_eval: Optional[GeofenceEvaluation] = None
        site_lat, site_lng, radius_m = req.site_lat, req.site_lng, req.geofence_radius_m
        if (site_lat is None or site_lng is None) and req.asset_id:
            qr = self.db.get_asset_qr_by_asset_id(req.asset_id)
            if qr:
                site_lat, site_lng, radius_m = qr["site_lat"], qr["site_lng"], qr["geofence_radius_m"]

        if site_lat is not None and site_lng is not None:
            geo_eval = evaluate_geofence(
                lat=req.location.lat,
                lng=req.location.lng,
                accuracy_m=req.location.accuracy_m,
                is_mock_location=req.location.is_mock_location,
                site_lat=site_lat,
                site_lng=site_lng,
                geofence_radius_m=radius_m,
                max_accuracy_m=self.config.max_gps_accuracy_m,
            )

        # Travel/Rest milestones are allowed outside geofence; SITE_ARRIVAL far from site is flagged.
        site_bound_claim = req.milestone_type == "SITE_ARRIVAL"
        geo_flagged = bool(
            req.location.is_mock_location
            or (site_bound_claim and geo_eval is not None and not geo_eval.within_geofence)
        )
        verification_status = (
            VerificationStatus.FLAGGED_REVIEW
            if (skew.clock_skew_flagged or geo_flagged)
            else VerificationStatus.VERIFIED
        )

        event_id = self._new_id("evt")
        saved, deduplicated = self.db.save_operational_event(
            event_id=event_id,
            idempotency_key=req.idempotency_key,
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=req.asset_id,
            action_type=AuditActionType.TRAVEL_MILESTONE.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            reconstructed_duration_ms=None,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            clock_skew_flagged=skew.clock_skew_flagged,
            verification_status=verification_status.value,
            payload={"milestone_type": req.milestone_type},
        )

        self.db.append_audit_log(
            event_id=self._new_id("aud"),
            idempotency_key=f"aud:{req.idempotency_key}",
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=req.asset_id,
            action_type=AuditActionType.TRAVEL_MILESTONE.value,
            device_timestamp=req.device_timestamp,
            monotonic_offset_ms=req.monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=req.location.lat,
            lng=req.location.lng,
            accuracy_m=req.location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            is_mock_location=req.location.is_mock_location,
            verification_status=verification_status.value,
            metadata={"milestone_type": req.milestone_type},
        )

        if geo_flagged and geo_eval is not None:
            self._log_geo_mismatch(
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=req.asset_id,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                location=req.location,
                geo_eval=geo_eval,
                verification_status=VerificationStatus.FLAGGED_REVIEW,
            )

        if skew.clock_skew_flagged:
            self._log_clock_skew(
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=req.asset_id,
                device_timestamp=req.device_timestamp,
                monotonic_offset_ms=req.monotonic_elapsed_ms,
                now=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                location=req.location,
            )

        return OperationalEventResponse(
            event_id=saved["event_id"],
            idempotency_key=saved["idempotency_key"],
            action_type=AuditActionType.TRAVEL_MILESTONE,
            asset_id=req.asset_id,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            clock_skew_flagged=skew.clock_skew_flagged,
            reconstructed_duration_ms=None,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            verification_status=verification_status,
            deduplicated=deduplicated,
        )

    def submit_job_card(
        self,
        session: dict[str, Any],
        req: JobCardSubmitRequest,
    ) -> OperationalEventResponse:
        self.enforce_roles(session, {SubjectType.TECHNICIAN})
        return self._record_asset_operation(
            session=session,
            asset_id=req.asset_id,
            idempotency_key=req.idempotency_key,
            action_type=AuditActionType.JOB_CARD_SUBMIT,
            location=req.location,
            device_timestamp=req.device_timestamp,
            monotonic_elapsed_ms=req.monotonic_elapsed_ms,
            is_offline_queued=req.is_offline_queued,
            strict_geofence_for_scoped=False,
            payload={
                "job_card_id": req.job_card_id,
                "summary": req.summary,
                "active_duration_ms": req.active_duration_ms,
                "break_duration_ms": req.break_duration_ms,
            },
        )

    def ingest_offline_sync_batch(
        self,
        session: dict[str, Any],
        req: OfflineSyncBatchRequest,
    ) -> dict[str, Any]:
        """Reconciles offline-queued events using monotonic elapsed intervals and idempotency keys."""
        now = ensure_utc(self.now())
        results: list[OperationalEventResponse] = []
        last_monotonic_by_asset: dict[str, int] = {}
        total_reconstructed_ms = 0

        for item in req.events:
            if item.asset_id:
                self.enforce_asset_scope(session, item.asset_id)

            existing = self.db.get_operational_event_by_key(item.idempotency_key)
            if existing:
                results.append(self._to_op_response(existing, deduplicated=True))
                key = item.asset_id or "__global__"
                last_monotonic_by_asset[key] = item.monotonic_elapsed_ms
                continue

            key = item.asset_id or "__global__"
            prev_mono = (
                item.previous_monotonic_ms
                if item.previous_monotonic_ms is not None
                else last_monotonic_by_asset.get(key)
            )
            reconstructed_ms = reconstruct_monotonic_duration_ms(item.monotonic_elapsed_ms, prev_mono)
            last_monotonic_by_asset[key] = item.monotonic_elapsed_ms
            if reconstructed_ms is not None:
                total_reconstructed_ms += reconstructed_ms

            skew = evaluate_clock_skew(
                server_received_at=now,
                device_timestamp=item.device_timestamp,
                threshold_seconds=self.config.clock_skew_threshold_seconds,
                is_offline_queued=item.is_offline_queued,
            )

            geo_eval: Optional[GeofenceEvaluation] = None
            if item.location is not None and item.asset_id:
                qr = self.db.get_asset_qr_by_asset_id(item.asset_id)
                if qr:
                    geo_eval = evaluate_geofence(
                        lat=item.location.lat,
                        lng=item.location.lng,
                        accuracy_m=item.location.accuracy_m,
                        is_mock_location=item.location.is_mock_location,
                        site_lat=qr["site_lat"],
                        site_lng=qr["site_lng"],
                        geofence_radius_m=qr["geofence_radius_m"],
                        max_accuracy_m=self.config.max_gps_accuracy_m,
                    )

            flagged = bool(
                skew.clock_skew_flagged
                or (item.location is not None and item.location.is_mock_location)
                or (geo_eval is not None and not geo_eval.within_geofence)
            )
            verification_status = (
                VerificationStatus.FLAGGED_REVIEW if flagged else VerificationStatus.VERIFIED
            )

            saved, deduplicated = self.db.save_operational_event(
                event_id=self._new_id("evt"),
                idempotency_key=item.idempotency_key,
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=item.asset_id,
                action_type=item.action_type.value,
                device_timestamp=item.device_timestamp,
                monotonic_offset_ms=item.monotonic_elapsed_ms,
                reconstructed_duration_ms=reconstructed_ms,
                server_received_at=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                clock_skew_flagged=skew.clock_skew_flagged,
                verification_status=verification_status.value,
                payload={
                    **item.payload,
                    "state_transition": item.state_transition,
                    "is_offline_queued": item.is_offline_queued,
                },
            )

            self.db.append_audit_log(
                event_id=self._new_id("aud"),
                idempotency_key=f"aud:{item.idempotency_key}",
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=item.asset_id,
                action_type=item.action_type.value,
                device_timestamp=item.device_timestamp,
                monotonic_offset_ms=item.monotonic_elapsed_ms,
                server_received_at=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                lat=item.location.lat if item.location else None,
                lng=item.location.lng if item.location else None,
                accuracy_m=item.location.accuracy_m if item.location else None,
                distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
                within_geofence=geo_eval.within_geofence if geo_eval else None,
                is_mock_location=item.location.is_mock_location if item.location else False,
                verification_status=verification_status.value,
                metadata={
                    "reconstructed_duration_ms": reconstructed_ms,
                    "state_transition": item.state_transition,
                    "is_offline_queued": item.is_offline_queued,
                },
            )

            if skew.clock_skew_flagged:
                self._log_clock_skew(
                    session_id=session["session_id"],
                    subject_id=session["subject_id"],
                    role=session["role"],
                    device_id=session.get("device_id"),
                    asset_id=item.asset_id,
                    device_timestamp=item.device_timestamp,
                    monotonic_offset_ms=item.monotonic_elapsed_ms,
                    now=now,
                    clock_skew_seconds=skew.clock_skew_seconds,
                    location=item.location,
                )

            results.append(
                OperationalEventResponse(
                    event_id=saved["event_id"],
                    idempotency_key=saved["idempotency_key"],
                    action_type=item.action_type,
                    asset_id=item.asset_id,
                    server_received_at=now,
                    clock_skew_seconds=skew.clock_skew_seconds,
                    clock_skew_flagged=skew.clock_skew_flagged,
                    reconstructed_duration_ms=reconstructed_ms,
                    distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
                    within_geofence=geo_eval.within_geofence if geo_eval else None,
                    verification_status=verification_status,
                    deduplicated=deduplicated,
                )
            )

        return {
            "server_received_at": now,
            "total_reconstructed_duration_ms": total_reconstructed_ms,
            "events": results,
        }

    # --- Internal Helpers ---

    def _record_asset_operation(
        self,
        session: dict[str, Any],
        asset_id: str,
        idempotency_key: str,
        action_type: AuditActionType,
        location: LocationSample,
        device_timestamp: Optional[datetime],
        monotonic_elapsed_ms: Optional[int],
        is_offline_queued: bool,
        strict_geofence_for_scoped: bool,
        payload: dict[str, Any],
    ) -> OperationalEventResponse:
        now = ensure_utc(self.now())
        existing = self.db.get_operational_event_by_key(idempotency_key)
        if existing:
            return self._to_op_response(existing, deduplicated=True)

        skew = evaluate_clock_skew(
            server_received_at=now,
            device_timestamp=device_timestamp,
            threshold_seconds=self.config.clock_skew_threshold_seconds,
            is_offline_queued=is_offline_queued,
        )

        geo_eval: Optional[GeofenceEvaluation] = None
        qr = self.db.get_asset_qr_by_asset_id(asset_id)
        if qr:
            geo_eval = evaluate_geofence(
                lat=location.lat,
                lng=location.lng,
                accuracy_m=location.accuracy_m,
                is_mock_location=location.is_mock_location,
                site_lat=qr["site_lat"],
                site_lng=qr["site_lng"],
                geofence_radius_m=qr["geofence_radius_m"],
                max_accuracy_m=self.config.max_gps_accuracy_m,
            )

        role = SubjectType(session["role"])
        if strict_geofence_for_scoped and role in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            if geo_eval is not None and not geo_eval.within_geofence:
                self._log_geo_mismatch(
                    session_id=session["session_id"],
                    subject_id=session["subject_id"],
                    role=session["role"],
                    device_id=None,
                    asset_id=asset_id,
                    device_timestamp=device_timestamp,
                    monotonic_offset_ms=monotonic_elapsed_ms,
                    now=now,
                    location=location,
                    geo_eval=geo_eval,
                    verification_status=VerificationStatus.REJECTED,
                )
                error_code = geo_eval.reason or "OUTSIDE_GEOFENCE"
                raise AuthServiceError(403, error_code, f"Action rejected: {error_code}")

        geo_flagged = bool(
            location.is_mock_location or (geo_eval is not None and not geo_eval.within_geofence)
        )
        verification_status = (
            VerificationStatus.FLAGGED_REVIEW
            if (skew.clock_skew_flagged or geo_flagged)
            else VerificationStatus.VERIFIED
        )

        saved, deduplicated = self.db.save_operational_event(
            event_id=self._new_id("evt"),
            idempotency_key=idempotency_key,
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=asset_id,
            action_type=action_type.value,
            device_timestamp=device_timestamp,
            monotonic_offset_ms=monotonic_elapsed_ms,
            reconstructed_duration_ms=None,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            clock_skew_flagged=skew.clock_skew_flagged,
            verification_status=verification_status.value,
            payload=payload,
        )

        self.db.append_audit_log(
            event_id=self._new_id("aud"),
            idempotency_key=f"aud:{idempotency_key}",
            session_id=session["session_id"],
            subject_id=session["subject_id"],
            role=session["role"],
            device_id=session.get("device_id"),
            asset_id=asset_id,
            action_type=action_type.value,
            device_timestamp=device_timestamp,
            monotonic_offset_ms=monotonic_elapsed_ms,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            lat=location.lat,
            lng=location.lng,
            accuracy_m=location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            is_mock_location=location.is_mock_location,
            verification_status=verification_status.value,
            metadata={"event_id": saved["event_id"]},
        )

        if geo_flagged and geo_eval is not None:
            self._log_geo_mismatch(
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=asset_id,
                device_timestamp=device_timestamp,
                monotonic_offset_ms=monotonic_elapsed_ms,
                now=now,
                location=location,
                geo_eval=geo_eval,
                verification_status=VerificationStatus.FLAGGED_REVIEW,
            )

        if skew.clock_skew_flagged:
            self._log_clock_skew(
                session_id=session["session_id"],
                subject_id=session["subject_id"],
                role=session["role"],
                device_id=session.get("device_id"),
                asset_id=asset_id,
                device_timestamp=device_timestamp,
                monotonic_offset_ms=monotonic_elapsed_ms,
                now=now,
                clock_skew_seconds=skew.clock_skew_seconds,
                location=location,
            )

        return OperationalEventResponse(
            event_id=saved["event_id"],
            idempotency_key=saved["idempotency_key"],
            action_type=action_type,
            asset_id=asset_id,
            server_received_at=now,
            clock_skew_seconds=skew.clock_skew_seconds,
            clock_skew_flagged=skew.clock_skew_flagged,
            reconstructed_duration_ms=None,
            distance_from_site_m=geo_eval.distance_from_site_m if geo_eval else None,
            within_geofence=geo_eval.within_geofence if geo_eval else None,
            verification_status=verification_status,
            deduplicated=deduplicated,
        )

    def _mint_token_pair(
        self,
        session_id: str,
        subject_type: SubjectType,
        subject_id: str,
        role: SubjectType,
        device_id: Optional[str],
        scoped_asset_id: Optional[str],
        token_family_id: str,
        parent_token_id: Optional[str],
        refresh_expires: datetime,
        lat: float,
        lng: float,
        now: datetime,
    ) -> tuple[str, datetime, str]:
        access_expires = now + timedelta(seconds=self.config.access_token_ttl_seconds)
        claims = {
            "sid": session_id,
            "sub": subject_id,
            "st": subject_type.value,
            "role": role.value,
            "did": device_id,
            "aid": scoped_asset_id,
            "iat": int(now.timestamp()),
            "exp": int(access_expires.timestamp()),
            "server_issued_at": now.isoformat(),
        }
        access_token = issue_access_token(claims, self.config.signing_secret)

        raw_refresh = generate_opaque_token("rt")
        token_hash = hash_opaque_token(raw_refresh, self.config.signing_secret)
        token_id = self._new_id("rtok")
        self.db.create_refresh_token(
            token_id=token_id,
            token_family_id=token_family_id,
            session_id=session_id,
            refresh_token_hash=token_hash,
            parent_token_id=parent_token_id,
            expires_at=refresh_expires,
            last_verified_lat=lat,
            last_verified_lng=lng,
            server_created_at=now,
        )
        return access_token, access_expires, raw_refresh

    def _log_geo_mismatch(
        self,
        session_id: Optional[str],
        subject_id: str,
        role: str,
        device_id: Optional[str],
        asset_id: Optional[str],
        device_timestamp: Optional[datetime],
        monotonic_offset_ms: Optional[int],
        now: datetime,
        location: LocationSample,
        geo_eval: GeofenceEvaluation,
        verification_status: VerificationStatus,
    ) -> None:
        self.db.append_audit_log(
            event_id=self._new_id("geo"),
            idempotency_key=self._new_id("geomis"),
            session_id=session_id,
            subject_id=subject_id,
            role=role,
            device_id=device_id,
            asset_id=asset_id,
            action_type=AuditActionType.GEO_MISMATCH.value,
            device_timestamp=device_timestamp,
            monotonic_offset_ms=monotonic_offset_ms,
            server_received_at=now,
            clock_skew_seconds=None,
            lat=location.lat,
            lng=location.lng,
            accuracy_m=location.accuracy_m,
            distance_from_site_m=geo_eval.distance_from_site_m,
            within_geofence=geo_eval.within_geofence,
            is_mock_location=location.is_mock_location,
            verification_status=verification_status.value,
            metadata={
                "reason": geo_eval.reason,
                "effective_distance_m": geo_eval.effective_distance_m,
            },
        )

    def _log_clock_skew(
        self,
        session_id: Optional[str],
        subject_id: str,
        role: str,
        device_id: Optional[str],
        asset_id: Optional[str],
        device_timestamp: Optional[datetime],
        monotonic_offset_ms: Optional[int],
        now: datetime,
        clock_skew_seconds: Optional[float],
        location: Optional[LocationSample],
    ) -> None:
        self.db.append_audit_log(
            event_id=self._new_id("skew"),
            idempotency_key=self._new_id("skewkey"),
            session_id=session_id,
            subject_id=subject_id,
            role=role,
            device_id=device_id,
            asset_id=asset_id,
            action_type=AuditActionType.CLOCK_SKEW_FLAGGED.value,
            device_timestamp=device_timestamp,
            monotonic_offset_ms=monotonic_offset_ms,
            server_received_at=now,
            clock_skew_seconds=clock_skew_seconds,
            lat=location.lat if location else None,
            lng=location.lng if location else None,
            accuracy_m=location.accuracy_m if location else None,
            distance_from_site_m=None,
            within_geofence=None,
            is_mock_location=location.is_mock_location if location else False,
            verification_status=VerificationStatus.FLAGGED_REVIEW.value,
            metadata={"threshold_seconds": self.config.clock_skew_threshold_seconds},
        )

    @staticmethod
    def _to_op_response(row: dict[str, Any], deduplicated: bool) -> OperationalEventResponse:
        return OperationalEventResponse(
            event_id=row["event_id"],
            idempotency_key=row["idempotency_key"],
            action_type=AuditActionType(row["action_type"]),
            asset_id=row.get("asset_id"),
            server_received_at=from_iso(row["server_received_at"]) or datetime.now(timezone.utc),
            clock_skew_seconds=row.get("clock_skew_seconds"),
            clock_skew_flagged=bool(row.get("clock_skew_flagged")),
            reconstructed_duration_ms=row.get("reconstructed_duration_ms"),
            distance_from_site_m=None,
            within_geofence=None,
            verification_status=VerificationStatus(row["verification_status"]),
            deduplicated=deduplicated,
        )
