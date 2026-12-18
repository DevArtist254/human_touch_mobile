"""Departure/Arrival Timer, Transport Receipts List, Site Geolocation Start-Work Gate & Channel Cards.

Enforces:
1. Live departure -> arrival lifecycle with server time, device timestamp, and monotonic elapsed clock.
2. Accuracy-aware + mock-location-aware site geofence matching before unlocking on-site work.
3. Itemized transport receipt list with Docker volume photo storage, live sum, and [min, max] range check.
4. Authoritative Start-Work Gate (`transition_to_in_progress`) blocking In_Progress until arrived + geo matched (or admin override).
5. Idempotent structured channel cards (`TRAVEL_DEPARTED`, `TRAVEL_ARRIVED`, `TRANSPORT_COST_UPDATE`)
   posted to `#asset-<asset_id>` or `#job-<job_card_no>`.
"""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from .chat_service import AssetChatService, ChatMessageKind
from .config import AuthConfig
from .database import PurveyorDatabase
from .geo import evaluate_geofence
from .media_storage import MediaVolumeStorageService
from .models import AuditActionType, VerificationStatus
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


def _parse_iso(value: Any, fallback: datetime) -> datetime:
    if isinstance(value, datetime):
        return ensure_utc(value)
    if isinstance(value, str) and value.strip():
        return ensure_utc(datetime.fromisoformat(value.strip().replace("Z", "+00:00")))
    return ensure_utc(fallback)


class GeoSyncStatus(str, Enum):
    PENDING_SYNC = "PENDING_SYNC"
    MATCHED = "MATCHED"
    OUT_OF_RANGE = "OUT_OF_RANGE"
    MOCK_FLAGGED = "MOCK_FLAGGED"
    ADMIN_OVERRIDE = "ADMIN_OVERRIDE"


class TransportRangeStatus(str, Enum):
    WITHIN_RANGE = "WITHIN_RANGE"
    BELOW_MIN = "BELOW_MIN"
    ABOVE_MAX_FLAGGED = "ABOVE_MAX_FLAGGED"


class ReceiptCategory(str, Enum):
    FUEL = "Fuel"
    FARE = "Fare"
    TOLL = "Toll"
    PARKING = "Parking"
    OTHER = "Other"


class ReceiptUploadStatus(str, Enum):
    QUEUED = "Queued"
    UPLOADING = "Uploading"
    SYNCED = "Synced"
    FAILED = "Failed"


class DepartForSiteRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    departed_at_device: Optional[datetime] = None
    departed_monotonic_ms: int = Field(default=0, ge=0)
    departed_lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    departed_lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    site_lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    site_lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    geofence_radius_m: Optional[float] = Field(default=None, gt=0.0, le=5000.0)
    note: str = ""
    is_offline_queued: bool = False


class MarkArrivedRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    arrived_at_device: Optional[datetime] = None
    arrived_monotonic_ms: int = Field(default=0, ge=0)
    lat: float = Field(..., ge=-90.0, le=90.0)
    lng: float = Field(..., ge=-180.0, le=180.0)
    accuracy_m: float = Field(default=10.0, ge=0.0)
    is_mock_location: bool = False
    site_lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    site_lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    geofence_radius_m: Optional[float] = Field(default=None, gt=0.0, le=5000.0)
    is_offline_queued: bool = False


class GeoOverrideRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    reason: str = Field(..., min_length=5, max_length=400)
    approved_by: str = Field(default="Supervisor / Admin", min_length=2, max_length=120)
    lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    accuracy_m: Optional[float] = Field(default=None, ge=0.0)


class TransportReceiptCreateRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    amount: float = Field(..., gt=0.0)
    currency: str = Field(default="KES", min_length=3, max_length=8)
    category_label: ReceiptCategory = ReceiptCategory.OTHER
    note: str = ""
    local_photo_uri: Optional[str] = None
    compressed_photo_uri: Optional[str] = None
    captured_at_device: Optional[datetime] = None


class StartWorkTransitionRequest(BaseModel):
    idempotency_key: Optional[str] = None
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: int = Field(default=0, ge=0)


def evaluate_transport_range_status(
    total_amount: float,
    min_amount: Optional[float],
    max_amount: Optional[float],
) -> TransportRangeStatus:
    rounded = round(max(0.0, float(total_amount)), 2)
    if max_amount is not None and rounded > float(max_amount) + 1e-6:
        return TransportRangeStatus.ABOVE_MAX_FLAGGED
    if min_amount is not None and rounded < float(min_amount) - 1e-6:
        return TransportRangeStatus.BELOW_MIN
    return TransportRangeStatus.WITHIN_RANGE


def format_duration_hms(duration_ms: int) -> str:
    total_sec = max(0, int(duration_ms) // 1000)
    hours = total_sec // 3600
    minutes = (total_sec % 3600) // 60
    seconds = total_sec % 60
    return f"{hours:02d}:{minutes:02d}:{seconds:02d}"


class TravelExpenseService:
    """Authoritative backend coordinator for Travel Timer, Geo Gate, Receipts & Channel Cards."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        chat_service: AssetChatService,
        config: AuthConfig,
        media_storage: Optional[MediaVolumeStorageService] = None,
        realtime_hub: Optional[Any] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.chat = chat_service
        self.config = config
        self.media_storage = media_storage
        self.realtime_hub = realtime_hub

    def _publish_realtime_travel(
        self,
        jc: dict[str, Any],
        travel: Optional[dict[str, Any]],
        action: str,
        now: datetime,
    ) -> None:
        if self.realtime_hub is None:
            return
        try:
            from .realtime import RealtimeEventType

            asset_id, channel_id = self._resolve_channel_target(jc)
            raw_targets = jc.get("assigned_technicians") or (
                [jc["assigned_technician"]] if jc.get("assigned_technician") else []
            )
            targets = [str(t) for t in raw_targets if t]
            self.realtime_hub.publish(
                event_type=RealtimeEventType.BILLING_RULES_UPDATED,
                job_card_id=jc["id"],
                asset_id=asset_id,
                channel_id=channel_id,
                target_technicians=targets or None,
                payload={
                    "travel_action": action,
                    "travel_session": travel,
                    "start_work_gate": self._build_gate_status(travel),
                    "job_status": jc.get("status"),
                    "updated_at": now.isoformat(),
                },
                occurred_at=now,
            )
        except Exception:
            pass

    def _require_job_card(self, job_card_id: str) -> dict[str, Any]:
        jc = self.db.get_job_card_by_id(job_card_id)
        if not jc:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job card {job_card_id} not found")
        return jc

    def _resolve_site_geofence(
        self,
        jc: dict[str, Any],
        req_site_lat: Optional[float] = None,
        req_site_lng: Optional[float] = None,
        req_radius_m: Optional[float] = None,
    ) -> tuple[Optional[float], Optional[float], float]:
        asset_id = jc.get("asset_id")
        site_lat = req_site_lat
        site_lng = req_site_lng
        radius_m = req_radius_m

        if asset_id:
            qr = self.db.get_asset_qr_by_asset_id(asset_id)
            if qr:
                if site_lat is None and qr.get("site_lat") is not None:
                    site_lat = float(qr["site_lat"])
                if site_lng is None and qr.get("site_lng") is not None:
                    site_lng = float(qr["site_lng"])
                if radius_m is None and qr.get("geofence_radius_m") is not None:
                    radius_m = float(qr["geofence_radius_m"])
            build = self.db.get_asset_system_build_by_asset_id(asset_id)
            if build:
                if site_lat is None and build.get("site_lat") is not None:
                    site_lat = float(build["site_lat"])
                if site_lng is None and build.get("site_lng") is not None:
                    site_lng = float(build["site_lng"])
                if radius_m is None and build.get("geofence_radius_m") is not None:
                    radius_m = float(build["geofence_radius_m"])

        return site_lat, site_lng, float(radius_m or self.config.default_geofence_radius_m)

    def _resolve_channel_target(self, jc: dict[str, Any]) -> tuple[Optional[str], str]:
        asset_id = str(jc.get("asset_id") or "").strip() or None
        job_card_no = str(jc.get("job_card_no") or jc["id"])
        channel_id = str(jc.get("channel_id") or (f"asset-{asset_id}" if asset_id else f"job-{job_card_no}"))
        return asset_id, channel_id

    def _resolve_technician_identity(
        self,
        session: Optional[dict[str, Any]],
        jc: dict[str, Any],
    ) -> tuple[str, str]:
        tech_id = str((session or {}).get("subject_id") or jc.get("assigned_technician") or "admin")
        tech_record = self.db.get_technician_by_id(tech_id) or self.db.get_technician_by_username(tech_id)
        tech_name = str(tech_record["full_name"]) if tech_record and tech_record.get("full_name") else tech_id
        return tech_id, tech_name

    def _transport_bounds_for_job(self, jc: dict[str, Any]) -> tuple[Optional[float], Optional[float]]:
        cfg = jc.get("billing_config") or {}
        t_min = cfg.get("transport_min_amount")
        t_max = cfg.get("transport_max_amount")
        return (
            float(t_min) if t_min is not None else None,
            float(t_max) if t_max is not None else None,
        )

    def _build_gate_status(self, travel: Optional[dict[str, Any]]) -> dict[str, Any]:
        if not travel:
            return {
                "departed": False,
                "arrived": False,
                "geo_sync_status": GeoSyncStatus.PENDING_SYNC.value,
                "work_start_unlocked": False,
                "distance_to_site_m": None,
                "geofence_radius_m": self.config.default_geofence_radius_m,
                "blocking_reason": "Tap 'Depart for Site' and confirm arrival within the site geofence before starting work.",
            }
        departed = bool(travel.get("departed_server_at") or travel.get("departed_at_device"))
        arrived = bool(travel.get("arrived_server_at") or travel.get("arrived_at_device"))
        geo_status = str(travel.get("geo_sync_status") or GeoSyncStatus.PENDING_SYNC.value)
        unlocked = bool(travel.get("work_start_unlocked"))
        dist = travel.get("distance_to_site_m")
        radius = float(travel.get("geofence_radius_m") or self.config.default_geofence_radius_m)

        reason: Optional[str] = None
        if not unlocked:
            if not departed and geo_status != GeoSyncStatus.ADMIN_OVERRIDE.value:
                reason = "Departure has not been recorded yet."
            elif geo_status == GeoSyncStatus.MOCK_FLAGGED.value:
                reason = "Mock location spoof detected — disable mock GPS provider and re-sync at site."
            elif geo_status == GeoSyncStatus.OUT_OF_RANGE.value:
                dist_txt = f"{round(float(dist))}m" if dist is not None else "outside range"
                reason = f"{dist_txt} from site — move within {round(radius)}m to sync location or request supervisor override."
            elif not arrived:
                reason = "Site arrival and geolocation match must be logged before starting on-site work."
            else:
                reason = "Site geolocation has not synced and matched the target site yet."

        return {
            "departed": departed,
            "arrived": arrived,
            "geo_sync_status": geo_status,
            "work_start_unlocked": unlocked,
            "distance_to_site_m": dist,
            "geofence_radius_m": radius,
            "blocking_reason": reason,
        }

    def get_travel_session(self, job_card_id: str) -> dict[str, Any]:
        jc = self._require_job_card(job_card_id)
        travel = self.db.get_travel_session_by_job_card(job_card_id)
        site_lat, site_lng, radius_m = self._resolve_site_geofence(jc)
        t_min, t_max = self._transport_bounds_for_job(jc)
        return {
            "job_card_id": job_card_id,
            "job_card_no": jc["job_card_no"],
            "job_status": jc["status"],
            "site_geofence": {
                "site_lat": site_lat,
                "site_lng": site_lng,
                "geofence_radius_m": radius_m,
            },
            "transport_bounds": {
                "transport_min_amount": t_min,
                "transport_max_amount": t_max,
            },
            "travel_session": travel,
            "start_work_gate": self._build_gate_status(travel),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def depart_for_site(
        self,
        session: dict[str, Any],
        job_card_id: str,
        req: DepartForSiteRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, channel_id = self._resolve_channel_target(jc)
        tech_id, tech_name = self._resolve_technician_identity(session, jc)
        t_min, t_max = self._transport_bounds_for_job(jc)

        existing_by_key = self.db.get_travel_session_by_idempotency_key(req.idempotency_key)
        if existing_by_key and existing_by_key.get("departed_server_at"):
            return {
                "travel_session": existing_by_key,
                "start_work_gate": self._build_gate_status(existing_by_key),
                "job_status": jc["status"],
                "deduplicated": True,
                "server_time_utc": now.isoformat(),
            }

        existing = self.db.get_travel_session_by_job_card(job_card_id)
        site_lat, site_lng, radius_m = self._resolve_site_geofence(
            jc, req.site_lat, req.site_lng, req.geofence_radius_m
        )
        departed_device = ensure_utc(req.departed_at_device) if req.departed_at_device else now

        travel_id = existing["travel_id"] if existing else f"trv-{uuid.uuid4().hex[:12]}"
        total_receipts = float(existing["total_receipts_amount"]) if existing else 0.0
        range_status = evaluate_transport_range_status(total_receipts, t_min, t_max)

        record = {
            "travel_id": travel_id,
            "idempotency_key": existing["idempotency_key"] if existing else req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": asset_id,
            "channel_id": channel_id,
            "technician_id": tech_id,
            "technician_name": tech_name,
            "departed_at_device": existing["departed_at_device"] if (existing and existing.get("departed_at_device")) else departed_device,
            "departed_monotonic_ms": existing["departed_monotonic_ms"] if (existing and existing.get("departed_monotonic_ms") is not None) else req.departed_monotonic_ms,
            "departed_lat": existing["departed_lat"] if (existing and existing.get("departed_lat") is not None) else req.departed_lat,
            "departed_lng": existing["departed_lng"] if (existing and existing.get("departed_lng") is not None) else req.departed_lng,
            "departed_server_at": existing["departed_server_at"] if (existing and existing.get("departed_server_at")) else now,
            "arrived_at_device": existing.get("arrived_at_device") if existing else None,
            "arrived_monotonic_ms": existing.get("arrived_monotonic_ms") if existing else None,
            "arrived_lat": existing.get("arrived_lat") if existing else None,
            "arrived_lng": existing.get("arrived_lng") if existing else None,
            "arrived_accuracy_m": existing.get("arrived_accuracy_m") if existing else None,
            "arrived_server_at": existing.get("arrived_server_at") if existing else None,
            "travel_duration_ms": existing.get("travel_duration_ms", 0) if existing else 0,
            "site_lat": site_lat if site_lat is not None else (existing.get("site_lat") if existing else None),
            "site_lng": site_lng if site_lng is not None else (existing.get("site_lng") if existing else None),
            "geofence_radius_m": radius_m,
            "distance_to_site_m": existing.get("distance_to_site_m") if existing else None,
            "is_mock_location": existing.get("is_mock_location", False) if existing else False,
            "geo_sync_status": existing.get("geo_sync_status", GeoSyncStatus.PENDING_SYNC.value) if existing else GeoSyncStatus.PENDING_SYNC.value,
            "geo_override_reason": existing.get("geo_override_reason") if existing else None,
            "geo_override_by": existing.get("geo_override_by") if existing else None,
            "work_start_unlocked": existing.get("work_start_unlocked", False) if existing else False,
            "total_receipts_amount": total_receipts,
            "transport_min_amount": t_min,
            "transport_max_amount": t_max,
            "transport_range_status": range_status.value,
            "created_at": existing["created_at"] if existing else now,
            "updated_at": now,
        }
        saved = self.db.upsert_travel_session(record)

        # Advance Job Card to En_Route if currently Assigned, Accepted, or Pre_Checklist
        if jc["status"] in ("Assigned", "Accepted", "Pre_Checklist"):
            jc["status"] = "En_Route"
            jc["updated_at"] = now
            self.db.save_job_card(jc)

        # Emit TRAVEL_DEPARTED card idempotently into #asset-<id> or #job-<no>
        loc_text = (
            f" ({req.departed_lat:.5f}, {req.departed_lng:.5f})"
            if req.departed_lat is not None and req.departed_lng is not None
            else ""
        )
        body = (
            f"{tech_name} departed for {jc.get('site_name') or jc.get('site_location') or 'site'} "
            f"on Job Card {jc['job_card_no']}{loc_text}."
        )
        if req.note.strip():
            body = f"{body} Note: {req.note.strip()}"

        chat_msg = self.chat.emit_engine_chat_card(
            asset_id=asset_id,
            channel_id=channel_id,
            job_card_id=job_card_id,
            job_card_no=jc["job_card_no"],
            assigned_members=list(jc.get("assigned_technicians") or [tech_id]),
            message_kind=ChatMessageKind.TRAVEL_DEPARTED,
            body_text=body,
            structured_payload={
                "travel_id": saved["travel_id"],
                "job_card_id": job_card_id,
                "job_card_no": jc["job_card_no"],
                "technician_id": tech_id,
                "technician_name": tech_name,
                "departed_at_device": saved["departed_at_device"],
                "departed_server_at": saved["departed_server_at"],
                "departed_lat": saved["departed_lat"],
                "departed_lng": saved["departed_lng"],
                "site_name": jc.get("site_name") or jc.get("site_location") or "",
                "status_label": "En Route to Site",
            },
            occurred_at=departed_device,
            idempotency_key=f"travel-depart:{req.idempotency_key}",
            site_name=jc.get("site_name") or jc.get("site_location"),
            system_type=jc.get("system_type"),
        )

        self.db.append_audit_log(
            event_id=f"aud-{uuid.uuid4().hex[:12]}",
            idempotency_key=f"travel-depart-aud:{req.idempotency_key}",
            session_id=session.get("session_id"),
            subject_id=tech_id,
            role=session.get("role", "Technician"),
            device_id=session.get("device_id"),
            asset_id=asset_id,
            action_type=AuditActionType.TRAVEL_MILESTONE.value,
            device_timestamp=departed_device,
            monotonic_offset_ms=req.departed_monotonic_ms,
            server_received_at=now,
            clock_skew_seconds=0.0,
            lat=req.departed_lat,
            lng=req.departed_lng,
            accuracy_m=None,
            distance_from_site_m=None,
            within_geofence=None,
            is_mock_location=False,
            verification_status=VerificationStatus.VERIFIED.value,
            metadata={"event": "TRAVEL_DEPARTED", "job_card_id": job_card_id, "travel_id": saved["travel_id"]},
        )

        self._publish_realtime_travel(jc, saved, "TRAVEL_DEPARTED", now)
        return {
            "travel_session": saved,
            "start_work_gate": self._build_gate_status(saved),
            "job_status": jc["status"],
            "chat_message": chat_msg,
            "deduplicated": False,
            "server_time_utc": now.isoformat(),
        }

    def mark_arrived_and_sync_geo(
        self,
        session: dict[str, Any],
        job_card_id: str,
        req: MarkArrivedRequest,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, channel_id = self._resolve_channel_target(jc)
        tech_id, tech_name = self._resolve_technician_identity(session, jc)
        t_min, t_max = self._transport_bounds_for_job(jc)

        existing = self.db.get_travel_session_by_job_card(job_card_id)
        if not existing or not (existing.get("departed_server_at") or existing.get("departed_at_device")):
            raise AuthServiceError(
                409,
                "DEPARTURE_REQUIRED",
                "Departure must be logged ('Depart for Site') before marking arrival.",
            )

        site_lat, site_lng, radius_m = self._resolve_site_geofence(
            jc,
            req.site_lat if req.site_lat is not None else existing.get("site_lat"),
            req.site_lng if req.site_lng is not None else existing.get("site_lng"),
            req.geofence_radius_m if req.geofence_radius_m is not None else existing.get("geofence_radius_m"),
        )

        # Evaluate accuracy-aware & mock-location-aware geofence match
        distance_to_site_m: Optional[float] = None
        if req.is_mock_location:
            geo_status = GeoSyncStatus.MOCK_FLAGGED
            if site_lat is not None and site_lng is not None:
                geo_eval = evaluate_geofence(
                    lat=req.lat,
                    lng=req.lng,
                    accuracy_m=req.accuracy_m,
                    is_mock_location=True,
                    site_lat=site_lat,
                    site_lng=site_lng,
                    geofence_radius_m=radius_m,
                    max_accuracy_m=self.config.max_gps_accuracy_m,
                )
                distance_to_site_m = geo_eval.distance_from_site_m
        elif site_lat is not None and site_lng is not None:
            geo_eval = evaluate_geofence(
                lat=req.lat,
                lng=req.lng,
                accuracy_m=req.accuracy_m,
                is_mock_location=False,
                site_lat=site_lat,
                site_lng=site_lng,
                geofence_radius_m=radius_m,
                max_accuracy_m=self.config.max_gps_accuracy_m,
            )
            distance_to_site_m = geo_eval.distance_from_site_m
            geo_status = GeoSyncStatus.MATCHED if geo_eval.within_geofence else GeoSyncStatus.OUT_OF_RANGE
        else:
            # No geofence coordinates registered on site/asset yet -> non-mock GPS fix satisfies match
            distance_to_site_m = 0.0
            geo_status = GeoSyncStatus.MATCHED

        arrived_device = ensure_utc(req.arrived_at_device) if req.arrived_at_device else now

        # Compute authoritative travel duration (prefer monotonic delta when valid, else server timestamp delta)
        dep_mono = existing.get("departed_monotonic_ms")
        if dep_mono is not None and req.arrived_monotonic_ms > int(dep_mono):
            duration_ms = int(req.arrived_monotonic_ms) - int(dep_mono)
        else:
            dep_srv = _parse_iso(existing.get("departed_server_at"), now)
            duration_ms = max(0, int((now - dep_srv).total_seconds() * 1000))

        matched = geo_status == GeoSyncStatus.MATCHED
        work_start_unlocked = matched or existing.get("geo_sync_status") == GeoSyncStatus.ADMIN_OVERRIDE.value

        total_receipts = float(existing.get("total_receipts_amount") or 0.0)
        range_status = evaluate_transport_range_status(total_receipts, t_min, t_max)

        updated_record = {
            **existing,
            "site_lat": site_lat,
            "site_lng": site_lng,
            "geofence_radius_m": radius_m,
            "distance_to_site_m": distance_to_site_m,
            "is_mock_location": req.is_mock_location,
            "geo_sync_status": geo_status.value,
            "work_start_unlocked": work_start_unlocked,
            "arrived_at_device": arrived_device if matched else existing.get("arrived_at_device"),
            "arrived_monotonic_ms": req.arrived_monotonic_ms if matched else existing.get("arrived_monotonic_ms"),
            "arrived_lat": req.lat,
            "arrived_lng": req.lng,
            "arrived_accuracy_m": req.accuracy_m,
            "arrived_server_at": now if matched else existing.get("arrived_server_at"),
            "travel_duration_ms": duration_ms if matched else existing.get("travel_duration_ms", 0),
            "transport_min_amount": t_min,
            "transport_max_amount": t_max,
            "transport_range_status": range_status.value,
            "updated_at": now,
        }
        saved = self.db.upsert_travel_session(updated_record)

        chat_msg = None
        if matched:
            if jc["status"] in ("Assigned", "Accepted", "Pre_Checklist", "En_Route"):
                jc["status"] = "Arrived"
                jc["updated_at"] = now
                self.db.save_job_card(jc)

            duration_label = format_duration_hms(saved["travel_duration_ms"])
            dist_note = f"{round(distance_to_site_m)}m from pin" if distance_to_site_m is not None else "site verified"
            body = (
                f"{tech_name} arrived at {jc.get('site_name') or jc.get('site_location') or 'site'} "
                f"for Job Card {jc['job_card_no']} • Travel Time: {duration_label} • "
                f"Site Geo Sync: Matched ({dist_note}, ±{round(req.accuracy_m)}m)."
            )
            chat_msg = self.chat.emit_engine_chat_card(
                asset_id=asset_id,
                channel_id=channel_id,
                job_card_id=job_card_id,
                job_card_no=jc["job_card_no"],
                assigned_members=list(jc.get("assigned_technicians") or [tech_id]),
                message_kind=ChatMessageKind.TRAVEL_ARRIVED,
                body_text=body,
                structured_payload={
                    "travel_id": saved["travel_id"],
                    "job_card_id": job_card_id,
                    "job_card_no": jc["job_card_no"],
                    "technician_id": tech_id,
                    "technician_name": tech_name,
                    "arrived_at_device": saved["arrived_at_device"],
                    "arrived_server_at": saved["arrived_server_at"],
                    "travel_duration_ms": saved["travel_duration_ms"],
                    "travel_duration_label": duration_label,
                    "distance_to_site_m": distance_to_site_m,
                    "geofence_radius_m": radius_m,
                    "geo_sync_status": geo_status.value,
                    "work_start_unlocked": True,
                },
                occurred_at=arrived_device,
                idempotency_key=f"travel-arrive:{req.idempotency_key}",
                site_name=jc.get("site_name") or jc.get("site_location"),
                system_type=jc.get("system_type"),
            )

        self.db.append_audit_log(
            event_id=f"aud-{uuid.uuid4().hex[:12]}",
            idempotency_key=f"travel-arrive-aud:{req.idempotency_key}",
            session_id=session.get("session_id"),
            subject_id=tech_id,
            role=session.get("role", "Technician"),
            device_id=session.get("device_id"),
            asset_id=asset_id,
            action_type=AuditActionType.TRAVEL_MILESTONE.value,
            device_timestamp=arrived_device,
            monotonic_offset_ms=req.arrived_monotonic_ms,
            server_received_at=now,
            clock_skew_seconds=0.0,
            lat=req.lat,
            lng=req.lng,
            accuracy_m=req.accuracy_m,
            distance_from_site_m=distance_to_site_m,
            within_geofence=matched,
            is_mock_location=req.is_mock_location,
            verification_status=(
                VerificationStatus.VERIFIED.value if matched else VerificationStatus.FLAGGED_REVIEW.value
            ),
            metadata={
                "event": "TRAVEL_ARRIVED" if matched else "ARRIVAL_GEO_MISMATCH",
                "geo_sync_status": geo_status.value,
                "job_card_id": job_card_id,
                "travel_id": saved["travel_id"],
            },
        )

        self._publish_realtime_travel(jc, saved, "TRAVEL_ARRIVED", now)
        return {
            "travel_session": saved,
            "start_work_gate": self._build_gate_status(saved),
            "job_status": jc["status"],
            "chat_message": chat_msg,
            "server_time_utc": now.isoformat(),
        }

    def apply_admin_geo_override(
        self,
        job_card_id: str,
        req: GeoOverrideRequest,
        actor_id: str = "admin",
    ) -> dict[str, Any]:
        """Supervisor / Admin escalation when genuine GPS/signal obstruction prevents auto-match."""
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, channel_id = self._resolve_channel_target(jc)
        tech_id, tech_name = self._resolve_technician_identity(None, jc)
        t_min, t_max = self._transport_bounds_for_job(jc)
        site_lat, site_lng, radius_m = self._resolve_site_geofence(jc)

        existing = self.db.get_travel_session_by_job_card(job_card_id)
        travel_id = existing["travel_id"] if existing else f"trv-{uuid.uuid4().hex[:12]}"
        dep_server = existing.get("departed_server_at") if existing else now.isoformat()
        dep_dt = _parse_iso(dep_server, now)
        duration_ms = max(0, int((now - dep_dt).total_seconds() * 1000))
        total_receipts = float(existing.get("total_receipts_amount") or 0.0) if existing else 0.0
        range_status = evaluate_transport_range_status(total_receipts, t_min, t_max)

        record = {
            "travel_id": travel_id,
            "idempotency_key": existing["idempotency_key"] if existing else req.idempotency_key,
            "job_card_id": job_card_id,
            "asset_id": asset_id,
            "channel_id": channel_id,
            "technician_id": existing["technician_id"] if existing else tech_id,
            "technician_name": existing["technician_name"] if existing else tech_name,
            "departed_at_device": existing.get("departed_at_device") if existing else now,
            "departed_monotonic_ms": existing.get("departed_monotonic_ms", 0) if existing else 0,
            "departed_lat": existing.get("departed_lat") if existing else None,
            "departed_lng": existing.get("departed_lng") if existing else None,
            "departed_server_at": existing.get("departed_server_at") if existing else now,
            "arrived_at_device": now,
            "arrived_monotonic_ms": existing.get("arrived_monotonic_ms") if existing else None,
            "arrived_lat": req.lat if req.lat is not None else (existing.get("arrived_lat") if existing else None),
            "arrived_lng": req.lng if req.lng is not None else (existing.get("arrived_lng") if existing else None),
            "arrived_accuracy_m": req.accuracy_m if req.accuracy_m is not None else (existing.get("arrived_accuracy_m") if existing else None),
            "arrived_server_at": now,
            "travel_duration_ms": existing.get("travel_duration_ms") or duration_ms if existing else duration_ms,
            "site_lat": existing.get("site_lat") if existing else site_lat,
            "site_lng": existing.get("site_lng") if existing else site_lng,
            "geofence_radius_m": existing.get("geofence_radius_m", radius_m) if existing else radius_m,
            "distance_to_site_m": existing.get("distance_to_site_m") if existing else None,
            "is_mock_location": existing.get("is_mock_location", False) if existing else False,
            "geo_sync_status": GeoSyncStatus.ADMIN_OVERRIDE.value,
            "geo_override_reason": req.reason.strip(),
            "geo_override_by": req.approved_by.strip() or actor_id,
            "work_start_unlocked": True,
            "total_receipts_amount": total_receipts,
            "transport_min_amount": t_min,
            "transport_max_amount": t_max,
            "transport_range_status": range_status.value,
            "created_at": existing["created_at"] if existing else now,
            "updated_at": now,
        }
        saved = self.db.upsert_travel_session(record)

        if jc["status"] in ("Assigned", "Accepted", "Pre_Checklist", "En_Route"):
            jc["status"] = "Arrived"
            jc["updated_at"] = now
            self.db.save_job_card(jc)

        body = (
            f"Supervisor Geo Override approved by {saved['geo_override_by']} for {saved['technician_name']} "
            f"on Job Card {jc['job_card_no']}. Reason: {saved['geo_override_reason']}. Start-Work Gate unlocked."
        )
        chat_msg = self.chat.emit_engine_chat_card(
            asset_id=asset_id,
            channel_id=channel_id,
            job_card_id=job_card_id,
            job_card_no=jc["job_card_no"],
            assigned_members=list(jc.get("assigned_technicians") or [saved["technician_id"]]),
            message_kind=ChatMessageKind.TRAVEL_ARRIVED,
            body_text=body,
            structured_payload={
                "travel_id": saved["travel_id"],
                "job_card_id": job_card_id,
                "job_card_no": jc["job_card_no"],
                "technician_id": saved["technician_id"],
                "technician_name": saved["technician_name"],
                "arrived_server_at": saved["arrived_server_at"],
                "travel_duration_ms": saved["travel_duration_ms"],
                "travel_duration_label": format_duration_hms(saved["travel_duration_ms"]),
                "geo_sync_status": GeoSyncStatus.ADMIN_OVERRIDE.value,
                "geo_override_reason": saved["geo_override_reason"],
                "geo_override_by": saved["geo_override_by"],
                "work_start_unlocked": True,
            },
            occurred_at=now,
            idempotency_key=f"travel-override:{req.idempotency_key}",
            site_name=jc.get("site_name") or jc.get("site_location"),
            system_type=jc.get("system_type"),
        )

        self._publish_realtime_travel(jc, saved, "GEO_OVERRIDE_APPLIED", now)
        return {
            "travel_session": saved,
            "start_work_gate": self._build_gate_status(saved),
            "job_status": jc["status"],
            "chat_message": chat_msg,
            "server_time_utc": now.isoformat(),
        }

    def add_transport_receipt(
        self,
        session: dict[str, Any],
        job_card_id: str,
        req: TransportReceiptCreateRequest,
        *,
        file_bytes: Optional[bytes] = None,
        filename: Optional[str] = None,
        content_type: Optional[str] = None,
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        asset_id, channel_id = self._resolve_channel_target(jc)
        tech_id, tech_name = self._resolve_technician_identity(session, jc)
        t_min, t_max = self._transport_bounds_for_job(jc)
        site_lat, site_lng, radius_m = self._resolve_site_geofence(jc)

        # Ensure a TravelSession exists for this job card
        travel = self.db.get_travel_session_by_job_card(job_card_id)
        if not travel:
            travel = self.db.upsert_travel_session(
                {
                    "travel_id": f"trv-{uuid.uuid4().hex[:12]}",
                    "idempotency_key": f"trv-auto-{job_card_id}",
                    "job_card_id": job_card_id,
                    "asset_id": asset_id,
                    "channel_id": channel_id,
                    "technician_id": tech_id,
                    "technician_name": tech_name,
                    "site_lat": site_lat,
                    "site_lng": site_lng,
                    "geofence_radius_m": radius_m,
                    "geo_sync_status": GeoSyncStatus.PENDING_SYNC.value,
                    "work_start_unlocked": False,
                    "total_receipts_amount": 0.0,
                    "transport_min_amount": t_min,
                    "transport_max_amount": t_max,
                    "transport_range_status": evaluate_transport_range_status(0.0, t_min, t_max).value,
                    "created_at": now,
                    "updated_at": now,
                }
            )

        receipt_id = f"rcpt-{uuid.uuid4().hex[:12]}"
        remote_photo_url: Optional[str] = None
        thumbnail_url: Optional[str] = None
        storage_rel_path: Optional[str] = None

        if file_bytes and len(file_bytes) > 0 and self.media_storage is not None:
            uploaded = self.media_storage.upload_photo(
                asset_id=asset_id or job_card_id,
                category="job_evidence",
                actor_id=tech_id,
                actor_role=session.get("role", "Technician"),
                scoped_asset_id=session.get("scoped_asset_id"),
                file_bytes=file_bytes,
                filename=filename or f"{receipt_id}.jpg",
            )
            photo_id = uploaded["photo"]["photo_id"]
            storage_rel_path = f"photo:{photo_id}"
            remote_photo_url = f"/api/ops/travel/receipts/{receipt_id}/photo"
            thumbnail_url = remote_photo_url

        captured_at = ensure_utc(req.captured_at_device) if req.captured_at_device else now
        receipt_record = {
            "receipt_id": receipt_id,
            "idempotency_key": req.idempotency_key,
            "travel_id": travel["travel_id"],
            "job_card_id": job_card_id,
            "amount": round(float(req.amount), 2),
            "currency": req.currency.upper(),
            "category_label": req.category_label.value,
            "note": req.note.strip(),
            "local_photo_uri": req.local_photo_uri,
            "compressed_photo_uri": req.compressed_photo_uri,
            "remote_photo_url": remote_photo_url,
            "thumbnail_url": thumbnail_url,
            "storage_rel_path": storage_rel_path,
            "captured_at_device": captured_at,
            "server_received_at": now,
            "upload_status": ReceiptUploadStatus.SYNCED.value,
            "created_at": now,
        }
        stored_receipt, is_duplicate = self.db.create_transport_receipt_idempotent(receipt_record)

        # Recompute aggregate total & range status
        updated_travel, chat_msg = self._recompute_receipts_and_emit_card(
            jc=jc,
            travel=travel,
            actor_name=tech_name,
            actor_id=tech_id,
            idempotency_key=f"transport-cost:{req.idempotency_key}",
            occurred_at=captured_at,
            emit_card=not is_duplicate,
        )

        if not is_duplicate:
            self._publish_realtime_travel(jc, updated_travel, "RECEIPT_ADDED", now)
        return {
            "receipt": stored_receipt,
            "travel_session": updated_travel,
            "chat_message": chat_msg,
            "deduplicated": is_duplicate,
            "server_time_utc": now.isoformat(),
        }

    def delete_transport_receipt(
        self,
        job_card_id: str,
        receipt_id: str,
        actor_name: str = "Technician",
        actor_id: str = "tech",
    ) -> dict[str, Any]:
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        travel = self.db.get_travel_session_by_job_card(job_card_id)
        if not travel:
            raise AuthServiceError(404, "TRAVEL_SESSION_NOT_FOUND", f"No travel session for job card {job_card_id}")
        existing = self.db.get_transport_receipt(receipt_id)
        if not existing or existing["job_card_id"] != job_card_id:
            raise AuthServiceError(404, "RECEIPT_NOT_FOUND", f"Receipt {receipt_id} not found on job card {job_card_id}")

        self.db.delete_transport_receipt(receipt_id)
        updated_travel, chat_msg = self._recompute_receipts_and_emit_card(
            jc=jc,
            travel=travel,
            actor_name=actor_name,
            actor_id=actor_id,
            idempotency_key=f"transport-cost-del:{receipt_id}",
            occurred_at=now,
            emit_card=True,
        )
        self._publish_realtime_travel(jc, updated_travel, "RECEIPT_DELETED", now)
        return {
            "deleted_receipt_id": receipt_id,
            "travel_session": updated_travel,
            "chat_message": chat_msg,
            "server_time_utc": now.isoformat(),
        }

    def _recompute_receipts_and_emit_card(
        self,
        *,
        jc: dict[str, Any],
        travel: dict[str, Any],
        actor_name: str,
        actor_id: str,
        idempotency_key: str,
        occurred_at: datetime,
        emit_card: bool,
    ) -> tuple[dict[str, Any], Optional[dict[str, Any]]]:
        now = ensure_utc(self.auth.now())
        asset_id, channel_id = self._resolve_channel_target(jc)
        t_min, t_max = self._transport_bounds_for_job(jc)

        receipts = self.db.list_transport_receipts(travel_id=travel["travel_id"])
        total_amount = round(sum(float(r["amount"]) for r in receipts), 2)
        range_status = evaluate_transport_range_status(total_amount, t_min, t_max)

        updated_travel = self.db.upsert_travel_session(
            {
                **travel,
                "total_receipts_amount": total_amount,
                "transport_min_amount": t_min,
                "transport_max_amount": t_max,
                "transport_range_status": range_status.value,
                "updated_at": now,
            }
        )

        # Keep Job Card billing_config.actual_receipt_cost in sync
        billing_cfg = dict(jc.get("billing_config") or {})
        billing_cfg["actual_receipt_cost"] = total_amount
        jc["billing_config"] = billing_cfg
        jc["updated_at"] = now
        self.db.save_job_card(jc)

        chat_msg = None
        if emit_card:
            range_note = ""
            if t_min is not None or t_max is not None:
                lo = f"KES {t_min:,.2f}" if t_min is not None else "0"
                hi = f"KES {t_max:,.2f}" if t_max is not None else "unbounded"
                range_note = f" • Range [{lo} - {hi}]: {range_status.value.replace('_', ' ')}"

            body = (
                f"Transport Receipts Updated ({len(receipts)} item(s)) by {actor_name} "
                f"for Job Card {jc['job_card_no']} • Total: KES {total_amount:,.2f}{range_note}."
            )
            thumb_urls = [r["thumbnail_url"] for r in receipts if r.get("thumbnail_url")]
            chat_msg = self.chat.emit_engine_chat_card(
                asset_id=asset_id,
                channel_id=channel_id,
                job_card_id=jc["id"],
                job_card_no=jc["job_card_no"],
                assigned_members=list(jc.get("assigned_technicians") or [actor_id]),
                message_kind=ChatMessageKind.TRANSPORT_COST_UPDATE,
                body_text=body,
                attachment_url=thumb_urls[-1] if thumb_urls else None,
                structured_payload={
                    "travel_id": updated_travel["travel_id"],
                    "job_card_id": jc["id"],
                    "job_card_no": jc["job_card_no"],
                    "technician_id": actor_id,
                    "technician_name": actor_name,
                    "receipt_count": len(receipts),
                    "currency": "KES",
                    # Redacted for external QR Operator / Client viewers by chat_service._strip_billing_fields:
                    "total_receipts_amount": total_amount,
                    "transport_min_amount": t_min,
                    "transport_max_amount": t_max,
                    "transport_range_status": range_status.value,
                    "receipts": [
                        {
                            "receipt_id": r["receipt_id"],
                            "category_label": r["category_label"],
                            "amount": float(r["amount"]),
                            "currency": r["currency"],
                            "note": r["note"],
                            "thumbnail_url": r["thumbnail_url"],
                            "upload_status": r["upload_status"],
                        }
                        for r in receipts
                    ],
                    "status_label": "Transport receipts recorded",
                },
                occurred_at=occurred_at,
                idempotency_key=idempotency_key,
                site_name=jc.get("site_name") or jc.get("site_location"),
                system_type=jc.get("system_type"),
            )

        return updated_travel, chat_msg

    def transition_to_in_progress(
        self,
        session: dict[str, Any],
        job_card_id: str,
        req: Optional[StartWorkTransitionRequest] = None,
    ) -> dict[str, Any]:
        """Authoritative Start-Work Gate: blocks starting on-site work unless departure & arrival
        have been logged and site geolocation matched (or Supervisor/Admin override granted)."""
        now = ensure_utc(self.auth.now())
        jc = self._require_job_card(job_card_id)
        travel = self.db.get_travel_session_by_job_card(job_card_id)
        gate = self._build_gate_status(travel)

        allowed_geo = gate["geo_sync_status"] in {
            GeoSyncStatus.MATCHED.value,
            GeoSyncStatus.ADMIN_OVERRIDE.value,
        }
        if not travel or not gate["work_start_unlocked"] or not allowed_geo or not gate["arrived"]:
            raise AuthServiceError(
                409,
                "START_WORK_GATE_BLOCKED",
                gate["blocking_reason"] or "Cannot start work until arrival and site geolocation match are confirmed.",
                details={
                    "job_card_id": job_card_id,
                    "start_work_gate": gate,
                },
            )

        jc["status"] = "In_Progress"
        jc["updated_at"] = now
        saved_jc = self.db.save_job_card(jc)
        self._publish_realtime_travel(saved_jc, travel, "WORK_STARTED", now)
        return {
            "job_card": saved_jc,
            "travel_session": travel,
            "start_work_gate": gate,
            "server_time_utc": now.isoformat(),
        }

    def get_receipt_photo_bytes(self, receipt_id: str) -> tuple[bytes, str]:
        receipt = self.db.get_transport_receipt(receipt_id)
        if not receipt:
            raise AuthServiceError(404, "RECEIPT_NOT_FOUND", f"Receipt {receipt_id} not found")
        rel_path = receipt.get("storage_rel_path")
        if not rel_path or self.media_storage is None:
            raise AuthServiceError(404, "RECEIPT_PHOTO_NOT_FOUND", f"No photo stored for receipt {receipt_id}")
        if str(rel_path).startswith("photo:"):
            photo_id = str(rel_path).split("photo:", 1)[1]
            data, mime, _filename = self.media_storage.get_photo_content(
                photo_id=photo_id,
                actor_role="Technician",
                scoped_asset_id=None,
            )
            return data, mime
        raise AuthServiceError(404, "RECEIPT_PHOTO_MISSING", f"Photo file missing for receipt {receipt_id}")
