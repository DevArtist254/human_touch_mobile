"""Domain enums and Pydantic schemas for Purveyor Auth, Geo, Time & Audit."""

from __future__ import annotations

from datetime import datetime
from enum import Enum
from typing import Any, Optional
from pydantic import BaseModel, Field


class DeviceStatus(str, Enum):
    PENDING_APPROVAL = "Pending_Approval"
    ACTIVE = "Active"
    REVOKED = "Revoked"
    LOST_STOLEN = "Lost_Stolen"


class SubjectType(str, Enum):
    TECHNICIAN = "Technician"
    OPERATOR = "Operator"
    CLIENT_SIGNER = "Client_Signer"
    INVENTORY_MANAGER = "Inventory_Manager"
    ADMIN = "Admin"


class ServiceRequestCategory(str, Enum):
    BREAKDOWN = "BREAKDOWN"
    CONSUMABLE_REFILL = "CONSUMABLE_REFILL"
    TECHNICAL_ASSISTANCE = "TECHNICAL_ASSISTANCE"
    OTHER = "OTHER"


class ServiceRequestStatus(str, Enum):
    OPEN = "OPEN"
    ACKNOWLEDGED = "ACKNOWLEDGED"
    DISPATCHED_TO_JOB_CARD = "DISPATCHED_TO_JOB_CARD"
    RESOLVED = "RESOLVED"
    CANCELLED = "CANCELLED"


class AuditActionType(str, Enum):
    LOGIN = "LOGIN"
    TOKEN_REFRESH = "TOKEN_REFRESH"
    GEO_MISMATCH = "GEO_MISMATCH"
    CLOCK_SKEW_FLAGGED = "CLOCK_SKEW_FLAGGED"
    TRAVEL_MILESTONE = "TRAVEL_MILESTONE"
    TIMER_EVENT = "TIMER_EVENT"
    METER_LOG = "METER_LOG"
    JOB_CARD_SUBMIT = "JOB_CARD_SUBMIT"
    CLIENT_SIGN_OFF = "CLIENT_SIGN_OFF"
    DEVICE_REVOKED = "DEVICE_REVOKED"


class VerificationStatus(str, Enum):
    VERIFIED = "Verified"
    FLAGGED_REVIEW = "Flagged_Review"
    REJECTED = "Rejected"


class LocationSample(BaseModel):
    lat: float = Field(..., ge=-90.0, le=90.0)
    lng: float = Field(..., ge=-180.0, le=180.0)
    accuracy_m: float = Field(..., ge=0.0)
    is_mock_location: bool = False


class AllowedContact(BaseModel):
    contact_name: str
    phone: Optional[str] = None
    email: Optional[str] = None
    role: SubjectType = SubjectType.OPERATOR


class RegisterDeviceRequest(BaseModel):
    device_id: str
    device_label: str
    assigned_technician: str
    platform: str = "Android"
    app_version: str = "1.0.0"
    auto_approve: bool = False


class RevokeDeviceRequest(BaseModel):
    status: DeviceStatus = DeviceStatus.REVOKED
    reason: str = "Revoked by administrator"


class RegisterAssetQrRequest(BaseModel):
    asset_id: str
    site_name: str = ""
    site_lat: float = Field(..., ge=-90.0, le=90.0)
    site_lng: float = Field(..., ge=-180.0, le=180.0)
    geofence_radius_m: float = Field(default=200.0, gt=0.0)
    allowed_contacts: list[AllowedContact] = Field(default_factory=list)
    qr_token_id: Optional[str] = None
    expires_at: Optional[datetime] = None


class AdminCreateUserRequest(BaseModel):
    username: str = Field(..., min_length=2)
    full_name: str = Field(..., min_length=2)
    password: str = Field(..., min_length=6)
    role: str = Field(default="Technician", pattern="^(Technician|Inventory_Manager|Admin)$")
    technician_id: Optional[str] = None
    profile_photo_url: Optional[str] = None
    device_id: Optional[str] = None
    device_label: Optional[str] = None
    platform: str = "Android"
    app_version: str = "1.0.0"
    auto_approve_device: bool = False


class AdminUpdateUserRequest(BaseModel):
    full_name: Optional[str] = Field(default=None, min_length=2)
    role: Optional[str] = Field(default=None, pattern="^(Technician|Inventory_Manager|Admin)$")
    is_active: Optional[bool] = None
    password: Optional[str] = Field(default=None, min_length=6)
    profile_photo_url: Optional[str] = None
    clear_profile_photo: bool = False


class UpdateTechnicianProfileRequest(BaseModel):
    full_name: Optional[str] = Field(default=None, min_length=2)
    profile_photo_url: Optional[str] = None
    clear_profile_photo: bool = False


class UpdateSiteImageRequest(BaseModel):
    site_image_url: Optional[str] = None
    asset_id: Optional[str] = None
    build_id: Optional[str] = None
    job_card_id: Optional[str] = None
    site_name: Optional[str] = None


class AdminAddQrContactRequest(BaseModel):
    contact_name: str = Field(..., min_length=2)
    phone: Optional[str] = None
    email: Optional[str] = None
    role: SubjectType = SubjectType.OPERATOR
    site_name: Optional[str] = None
    site_lat: Optional[float] = Field(default=None, ge=-90.0, le=90.0)
    site_lng: Optional[float] = Field(default=None, ge=-180.0, le=180.0)
    geofence_radius_m: float = Field(default=200.0, gt=0.0)


class AdminQrStatusRequest(BaseModel):
    is_active: bool


class AdminDeleteQrContactRequest(BaseModel):
    contact: str = Field(..., min_length=2)


class AdminRotateQrTokenRequest(BaseModel):
    reason: str = "Rotated by administrator"


class AdminUpdateAssetGeofenceRequest(BaseModel):
    site_lat: float = Field(..., ge=-90.0, le=90.0)
    site_lng: float = Field(..., ge=-180.0, le=180.0)
    geofence_radius_m: float = Field(default=200.0, ge=25.0, le=5000.0)
    site_name: Optional[str] = None


class TechnicianLoginRequest(BaseModel):
    username: str
    password: str
    device_id: Optional[str] = None
    app_version: Optional[str] = None
    location: LocationSample
    site_lat: Optional[float] = None
    site_lng: Optional[float] = None
    geofence_radius_m: Optional[float] = None
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    idempotency_key: Optional[str] = None


class QrChallengeRequest(BaseModel):
    qr_token_id: str
    asset_id: str
    contact: str
    channel: str = Field(default="sms", pattern="^(sms|email|sandbox_app)$")


class QrChallengeResponse(BaseModel):
    challenge_id: str
    asset_id: str
    role: SubjectType
    channel: str
    expires_at: datetime
    server_issued_at: datetime
    resend_available_at: Optional[datetime] = None
    delivery_status: Optional[str] = None
    delivery_provider: Optional[str] = None
    debug_otp: Optional[str] = None


class QrVerifyRequest(BaseModel):
    challenge_id: str
    otp_code: str
    location: LocationSample
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    idempotency_key: Optional[str] = None


class RefreshRequest(BaseModel):
    refresh_token: str
    location: LocationSample
    device_id: Optional[str] = None
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    idempotency_key: Optional[str] = None


class AuthTokenResponse(BaseModel):
    session_id: str
    subject_type: SubjectType
    subject_id: str
    role: SubjectType
    device_id: Optional[str] = None
    scoped_asset_id: Optional[str] = None
    qr_token_id: Optional[str] = None
    site_lat: Optional[float] = None
    site_lng: Optional[float] = None
    geofence_radius_m: Optional[float] = None
    access_token: str
    refresh_token: str
    access_expires_at: datetime
    refresh_expires_at: datetime
    server_issued_at: datetime
    within_geofence: Optional[bool] = None
    distance_from_site_m: Optional[float] = None
    verification_status: VerificationStatus = VerificationStatus.VERIFIED
    clock_skew_flagged: bool = False
    clock_skew_seconds: Optional[float] = None


class MeterLogRequest(BaseModel):
    idempotency_key: str
    meter_reading: float
    unit: str = "kWh"
    notes: str = ""
    location: LocationSample
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class ClientSignOffRequest(BaseModel):
    idempotency_key: str
    job_card_id: str
    signer_name: str
    signature_hash: str
    remarks: str = ""
    location: LocationSample
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class TravelMilestoneRequest(BaseModel):
    idempotency_key: str
    milestone_type: str = Field(..., pattern="^(DEPART_BASE|TRAVEL_MILESTONE|REST_REQUEST|SITE_ARRIVAL)$")
    asset_id: Optional[str] = None
    site_lat: Optional[float] = None
    site_lng: Optional[float] = None
    geofence_radius_m: float = 200.0
    location: LocationSample
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class JobCardSubmitRequest(BaseModel):
    idempotency_key: str
    job_card_id: str
    asset_id: str
    summary: str
    active_duration_ms: int = Field(..., ge=0)
    break_duration_ms: int = Field(default=0, ge=0)
    location: LocationSample
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: Optional[int] = None
    is_offline_queued: bool = False


class OfflineSyncEventItem(BaseModel):
    idempotency_key: str
    action_type: AuditActionType
    asset_id: Optional[str] = None
    device_timestamp: datetime
    monotonic_elapsed_ms: int = Field(..., ge=0)
    previous_monotonic_ms: Optional[int] = Field(default=None, ge=0)
    state_transition: Optional[str] = None  # e.g. ACTIVE_START, BREAK_START, ACTIVE_RESUME, STOP
    is_offline_queued: bool = True
    location: Optional[LocationSample] = None
    payload: dict[str, Any] = Field(default_factory=dict)


class OfflineSyncBatchRequest(BaseModel):
    events: list[OfflineSyncEventItem]


class OperationalEventResponse(BaseModel):
    event_id: str
    idempotency_key: str
    action_type: AuditActionType
    asset_id: Optional[str] = None
    server_received_at: datetime
    clock_skew_seconds: Optional[float] = None
    clock_skew_flagged: bool = False
    reconstructed_duration_ms: Optional[int] = None
    distance_from_site_m: Optional[float] = None
    within_geofence: Optional[bool] = None
    verification_status: VerificationStatus
    deduplicated: bool = False


class TimeAuthorityResponse(BaseModel):
    server_time_utc: datetime
    server_epoch_ms: int


class ServiceRequestCreateRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4)
    category: ServiceRequestCategory = ServiceRequestCategory.TECHNICAL_ASSISTANCE
    urgency: str = Field(default="Normal", pattern="^(Low|Normal|High|Critical)$")
    description: str = Field(..., min_length=5)
    photo_attachment_ids: list[str] = Field(default_factory=list)
    location: Optional[LocationSample] = None


class ServiceRequestStatusUpdateRequest(BaseModel):
    status: ServiceRequestStatus
    resolution_notes: Optional[str] = None
    job_card_id: Optional[str] = None


class ServiceRequestResponse(BaseModel):
    request_id: str
    idempotency_key: str
    asset_id: str
    site_name: Optional[str] = None
    requested_by_contact: str
    requested_by_role: str
    category: ServiceRequestCategory
    urgency: str
    description: str
    photo_attachment_ids: list[str] = Field(default_factory=list)
    status: ServiceRequestStatus
    job_card_id: Optional[str] = None
    resolution_notes: Optional[str] = None
    created_at: str
    updated_at: str


class UnifiedWorkItemPayload(BaseModel):
    title: str = Field(..., min_length=2)
    description: str = ""
    category: str = "Service"
    service_item_code: str = "SVC-WORK"
    qty: float = Field(default=1.0, gt=0.0)
    unit_rate: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True
    coverage_type: str = "Billable"


class UnifiedPartItemPayload(BaseModel):
    part_number: str = Field(..., min_length=2)
    item_name: str = Field(..., min_length=2)
    qty: float = Field(default=1.0, gt=0.0)
    unit_price: Optional[float] = Field(default=None, ge=0.0)
    is_billable: bool = True


class UnifiedAdditionalRequestCreate(BaseModel):
    idempotency_key: str = Field(..., min_length=4)
    reason: str = Field(..., min_length=3)
    work_items: list[UnifiedWorkItemPayload] = Field(default_factory=list)
    part_items: list[UnifiedPartItemPayload] = Field(default_factory=list)
    transport_rate: Optional[float] = Field(default=None, ge=0.0)
    evidence_photo_id: Optional[str] = None


class UnifiedAdditionalRequestApprovePayload(BaseModel):
    approved_work_item_indices: Optional[list[int]] = None
    approved_part_item_indices: Optional[list[int]] = None
    approved_transport_rate: Optional[float] = Field(default=None, ge=0.0)
