"""FastAPI application exposing Purveyor Auth, Geo-Refresh, Time Authority & Scoped Ops APIs."""

from __future__ import annotations

import asyncio
from datetime import datetime, timedelta
import hmac
import re
import uuid
from typing import Any, Optional
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, Response, StreamingResponse
from pydantic import BaseModel, Field

from .config import AuthConfig
from .database import PurveyorDatabase
from .models import (
    AdminAddQrContactRequest,
    AdminCreateUserRequest,
    AdminDeleteQrContactRequest,
    AdminQrStatusRequest,
    AdminRotateQrTokenRequest,
    AdminUpdateAssetGeofenceRequest,
    AdminUpdateUserRequest,
    AllowedContact,
    AuthTokenResponse,
    ClientSignOffRequest,
    JobCardSubmitRequest,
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
    ServiceRequestCategory,
    ServiceRequestCreateRequest,
    ServiceRequestResponse,
    ServiceRequestStatus,
    ServiceRequestStatusUpdateRequest,
    SubjectType,
    TechnicianLoginRequest,
    TimeAuthorityResponse,
    TravelMilestoneRequest,
    UnifiedAdditionalRequestApprovePayload,
    UnifiedAdditionalRequestCreate,
    UpdateSiteImageRequest,
    UpdateTechnicianProfileRequest,
)
from .security import (
    contact_dedup_keys,
    hash_password,
    normalize_email,
    normalize_phone,
)
from .service import AuthServiceError, PurveyorAuthService
from .job_cards import (
    ApproveJobCardRequest,
    AssignJobCardRequest,
    DEFAULT_ERPNEXT_CONSUMABLE_CATALOG,
    DashboardDispatchJobCardRequest,
    FilterUnitCreateRequest,
    JobCardService,
    JobCardSubmissionRequest,
    ResetJobCardsRequest,
    UpdateBillingRulesRequest,
    UpdateChecklistsRequest,
)
from .realtime import RealtimeEventHub, RealtimeEventType
from .volume_lifecycle import (
    VolumeCaptureRequest,
    VolumeLifecycleService,
)
from .admin_filter_decision import (
    AdminFilterDecisionService,
    CreateReplacementJobCardRequest,
    MaintenanceCycleRequest,
    UpdatePromptStatusRequest,
)
from .calendar_service import OperationsCalendarService
from .pricing_policy import (
    redact_asset_bom_guardrail_for_technician,
    redact_chat_message_for_technician,
    redact_inventory_request_for_technician,
    redact_job_card_for_technician,
    redact_part_order_response_for_technician,
    redact_realtime_event_for_technician,
    redact_stock_entry_for_technician,
    redact_unified_additional_requests_response_for_technician,
    redact_work_done_response_for_technician,
    strip_non_transport_pricing_fields,
)
from .chat_service import (
    AssetChatService,
    FollowUpCallReminderRequest,
    PostChatMessageRequest,
)
from .inventory_attachments import (
    AttachmentVisibility,
    CreateInventoryPartRequest,
    InventoryDecisionRequest,
    JobAttachmentAndInventoryService,
    PhotoTag,
)
from .asset_builder import (
    AssetBuilderService,
    AssetSystemBuildRequest,
    CommissionAssetBuildOptions,
    OperatorChecklistSubmissionRequest,
    SaveAssetBuildTemplateRequest,
)
from .asset_analytics import AssetAnalyticsService
from .media_storage import MediaVolumeStorageService
from .overview_analytics import OverviewAnalyticsService
from .quote_pdf import (
    JobCardQuotePdfRequest,
    QuotePrintingMode,
    build_quote_filename,
    build_quote_request_from_job_card,
    render_job_card_quote_pdf,
)
from .delivery_note_pdf import (
    JobCardDeliveryNotePdfRequest,
    build_delivery_note_filename,
    build_delivery_note_request_from_job_card,
    render_job_card_delivery_note_pdf,
)
from .part_order_service import (
    ApproveAdditionalPartRequest,
    LockPreDeparturePartsRequest,
    PartOrderService,
    RejectAdditionalPartRequest,
    RequestAdditionalPartRequest,
    StageBaselinePartRequest,
    StopDeliveryTimerOnArrivalRequest,
    UpdatePartOrderLineRequest,
)
from .legacy_import import (
    CreateJobCardFromLegacyRequest,
    LegacyBulkDeleteRequest,
    LegacyClientUpdateRequest,
    LegacyImportRequest,
    LegacyImportService,
)
from .erpnext_sync import (
    ErpNextRunSyncRequest,
    ErpNextSettingsUpdateRequest,
    ErpNextSyncService,
    ErpNextTestConnectionRequest,
)
from .otp_delivery import (
    OtpDeliveryService,
    OtpGenerateTestRequest,
    OtpSettingsUpdateRequest,
    OtpTestProviderRequest,
)
from .work_done_service import (
    ApproveAdditionalWorkDoneRequest,
    CompleteWorkDoneWithPhotoRequest,
    LockPreDepartureWorkDoneRequest,
    RejectAdditionalWorkDoneRequest,
    RequestAdditionalWorkDoneRequest,
    StageBaselineWorkDoneRequest,
    UpdateWorkDoneItemRequest,
    WorkDoneService,
)
from .travel_service import (
    DepartForSiteRequest,
    GeoOverrideRequest,
    MarkArrivedRequest,
    ReceiptCategory,
    StartWorkTransitionRequest,
    TransportReceiptCreateRequest,
    TravelExpenseService,
)
from .plant_health_service import (
    CompletePmTaskRequest,
    RecordMajorServiceRequest,
    RecordShiftReadingRequest,
    RoPlantHealthService,
    UpdateConsumableStockRequest,
)
from .plant_health_report import (
    build_report_filename,
    render_ro_plant_health_pdf,
    render_ro_plant_health_xlsx,
)
from .time_authority import TimeProvider, ensure_utc, utc_now


ALLOWED_QUOTE_STATUSES = {
    "SENT",
    "FOLLOW_UP_ACTIVE",
    "APPROVED_LPO",
    "DECLINED",
    "EXPIRED",
    "CONVERTED_INVOICE",
}

ALLOWED_QUOTE_OUTCOMES = {
    "PENDING_CALL",
    "CALLED_NO_ANSWER",
    "AWAITING_LPO",
    "PRICE_NEGOTIATION",
    "CLIENT_DEFERRED",
    "CLIENT_APPROVED",
    "CLIENT_DECLINED",
}


class UpdateQuoteFollowUpRequest(BaseModel):
    status: Optional[str] = None
    lpo_number: Optional[str] = None
    follow_up_outcome: Optional[str] = None
    client_feedback: Optional[str] = None
    next_reminder_at: Optional[datetime] = None
    clear_next_reminder: bool = False
    contact_name: Optional[str] = None
    contact_phone: Optional[str] = None
    assigned_to: str = Field(default="Purveyor Support Desk")
    post_follow_up_card: bool = True


def create_app(
    config: Optional[AuthConfig] = None,
    time_provider: TimeProvider = utc_now,
    db: Optional[PurveyorDatabase] = None,
    erpnext_transport: Optional[Any] = None,
    otp_http_sender: Optional[Any] = None,
    otp_smtp_sender: Optional[Any] = None,
) -> FastAPI:
    cfg = config or AuthConfig()
    database = db or PurveyorDatabase(cfg.database_path)
    otp_delivery_service = OtpDeliveryService(
        db=database,
        config=cfg,
        time_provider=time_provider,
        http_sender=otp_http_sender,
        smtp_sender=otp_smtp_sender,
    )
    service = PurveyorAuthService(
        db=database,
        config=cfg,
        time_provider=time_provider,
        otp_delivery=otp_delivery_service,
    )
    erpnext_sync_service = ErpNextSyncService(
        db=database,
        config=cfg,
        time_provider=time_provider,
        transport=erpnext_transport,
    )
    realtime_hub = RealtimeEventHub(db=database, time_provider=time_provider)
    chat_service = AssetChatService(auth_service=service, db=database, realtime_hub=realtime_hub)
    job_card_service = JobCardService(
        auth_service=service,
        db=database,
        config=cfg,
        frappe_sync=erpnext_sync_service.adapter,
        chat_service=chat_service,
        realtime_hub=realtime_hub,
    )
    volume_lifecycle_service = VolumeLifecycleService(
        auth_service=service,
        db=database,
        config=cfg,
        chat_service=chat_service,
    )
    admin_decision_service = AdminFilterDecisionService(
        auth_service=service,
        db=database,
        chat_service=chat_service,
    )
    calendar_service = OperationsCalendarService(auth_service=service, db=database)
    inventory_service = JobAttachmentAndInventoryService(
        auth_service=service,
        db=database,
        chat_service=chat_service,
        frappe_sync=erpnext_sync_service.adapter,
    )
    media_storage_service = MediaVolumeStorageService(
        auth_service=service,
        db=database,
    )
    asset_builder_service = AssetBuilderService(
        auth_service=service,
        db=database,
        frappe_sync=erpnext_sync_service.adapter,
        chat_service=chat_service,
    )
    overview_analytics_service = OverviewAnalyticsService(
        db=database,
        time_provider=time_provider,
    )
    asset_analytics_service = AssetAnalyticsService(
        db=database,
        time_provider=time_provider,
    )
    travel_service = TravelExpenseService(
        auth_service=service,
        db=database,
        chat_service=chat_service,
        config=cfg,
        media_storage=media_storage_service,
        realtime_hub=realtime_hub,
    )
    part_order_service = PartOrderService(
        auth_service=service,
        db=database,
        config=cfg,
        chat_service=chat_service,
        realtime_hub=realtime_hub,
        inventory_service=inventory_service,
    )
    work_done_service = WorkDoneService(
        auth_service=service,
        db=database,
        config=cfg,
        chat_service=chat_service,
        realtime_hub=realtime_hub,
    )
    plant_health_service = RoPlantHealthService(
        db=database,
        time_provider=time_provider,
        realtime_hub=realtime_hub,
        chat_service=chat_service,
    )
    asset_builder_service.plant_health_service = plant_health_service

    app = FastAPI(
        title="Purveyor Security, Time-Authority, Job Card Dispatch, Filter Lifecycle, Calendar, Chat, Inventory & Asset Builder API",
        version="1.9.0",
    )
    app.add_middleware(
        CORSMiddleware,
        allow_origins=list(cfg.cors_allowed_origins),
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )
    app.state.service = service
    app.state.auth_service = service
    app.state.otp_delivery_service = otp_delivery_service
    app.state.realtime_hub = realtime_hub
    app.state.chat_service = chat_service
    app.state.media_storage_service = media_storage_service
    app.state.inventory_service = inventory_service
    app.state.asset_builder_service = asset_builder_service
    app.state.overview_analytics_service = overview_analytics_service
    app.state.asset_analytics_service = asset_analytics_service
    app.state.travel_service = travel_service
    app.state.part_order_service = part_order_service
    app.state.work_done_service = work_done_service
    app.state.plant_health_service = plant_health_service
    app.state.job_card_service = job_card_service
    app.state.volume_lifecycle_service = volume_lifecycle_service
    app.state.admin_decision_service = admin_decision_service
    app.state.calendar_service = calendar_service
    legacy_import_service = LegacyImportService(
        database=database,
        auth_service=service,
        job_card_service=job_card_service,
        chat_service=chat_service,
    )
    app.state.legacy_import_service = legacy_import_service
    app.state.db = database
    app.state.config = cfg

    @app.exception_handler(AuthServiceError)
    async def auth_service_error_handler(_: Request, exc: AuthServiceError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={
                "error_code": exc.error_code,
                "message": exc.message,
                "details": exc.details,
                "server_time_utc": ensure_utc(service.now()).isoformat(),
            },
        )

    cfg.validate_for_runtime()

    def _keys_match(provided: Optional[str], expected: str) -> bool:
        return bool(provided) and hmac.compare_digest(provided, expected)

    async def _read_upload_bounded(upload: Optional[UploadFile], max_bytes: int) -> bytes:
        if upload is None:
            return b""
        chunks: list[bytes] = []
        total = 0
        chunk_size = 64 * 1024
        while True:
            chunk = await upload.read(chunk_size)
            if not chunk:
                break
            total += len(chunk)
            if total > max_bytes:
                raise AuthServiceError(
                    413,
                    "ATTACHMENT_TOO_LARGE",
                    f"Attachment exceeds maximum allowed size of {max_bytes} bytes",
                )
            chunks.append(chunk)
        return b"".join(chunks)

    def require_admin(x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key")) -> None:
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            raise HTTPException(status_code=403, detail="Admin key required")

    def require_session(
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        if not authorization or not authorization.startswith("Bearer "):
            raise AuthServiceError(401, "MISSING_BEARER_TOKEN", "Authorization Bearer token is required")
        token = authorization.removeprefix("Bearer ").strip()
        return service.authenticate_access_token(token, header_device_id=x_device_id)

    # --- Time Authority ---

    @app.get("/time/authority", response_model=TimeAuthorityResponse)
    def get_server_time() -> TimeAuthorityResponse:
        now = ensure_utc(service.now())
        return TimeAuthorityResponse(
            server_time_utc=now,
            server_epoch_ms=int(now.timestamp() * 1000),
        )

    # --- Admin Device & Asset QR Management ---

    @app.post("/admin/devices/register", dependencies=[Depends(require_admin)])
    def admin_register_device(req: RegisterDeviceRequest) -> dict[str, Any]:
        return service.register_device(req)

    @app.post("/admin/devices/{device_id}/approve", dependencies=[Depends(require_admin)])
    def admin_approve_device(device_id: str) -> dict[str, Any]:
        return service.approve_device(device_id)

    @app.post("/admin/devices/{device_id}/revoke", dependencies=[Depends(require_admin)])
    def admin_revoke_device(device_id: str, req: RevokeDeviceRequest) -> dict[str, Any]:
        return service.revoke_device(device_id, req)

    @app.post("/admin/assets/qr-access", dependencies=[Depends(require_admin)])
    def admin_create_asset_qr(req: RegisterAssetQrRequest) -> dict[str, Any]:
        return service.register_asset_qr_access(req)

    # --- Auth Endpoints (Technician + QR/OTP Scoped + Geo-Bound Refresh) ---

    @app.post("/auth/technician/login", response_model=AuthTokenResponse)
    def technician_login(
        req: TechnicianLoginRequest,
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> AuthTokenResponse:
        return service.login_technician(req, header_device_id=x_device_id)

    @app.post("/auth/qr/challenge", response_model=QrChallengeResponse)
    def qr_challenge(req: QrChallengeRequest) -> QrChallengeResponse:
        return service.request_qr_challenge(req)

    @app.post("/auth/qr/verify", response_model=AuthTokenResponse)
    def qr_verify(req: QrVerifyRequest) -> AuthTokenResponse:
        return service.verify_qr_challenge(req)

    @app.post("/auth/refresh", response_model=AuthTokenResponse)
    def refresh_tokens(
        req: RefreshRequest,
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> AuthTokenResponse:
        return service.refresh_session(req, header_device_id=x_device_id)

    # --- Asset-Scoped Endpoints (Operator / Client_Signer / Technician) ---

    @app.get("/assets/{asset_id}/status")
    def get_asset_status(
        asset_id: str,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_asset_scope(session, asset_id)
        qr = database.get_asset_qr_by_asset_id(asset_id)
        if not qr:
            raise AuthServiceError(404, "ASSET_NOT_FOUND", f"Asset {asset_id} not found")
        return {
            "asset_id": asset_id,
            "site_name": qr["site_name"],
            "health_status": "Operational",
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.post("/assets/{asset_id}/meter-logs", response_model=OperationalEventResponse)
    def post_meter_log(
        asset_id: str,
        req: MeterLogRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> OperationalEventResponse:
        return service.submit_meter_log(session, asset_id, req)

    @app.post("/assets/{asset_id}/client-sign-off", response_model=OperationalEventResponse)
    def post_client_sign_off(
        asset_id: str,
        req: ClientSignOffRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> OperationalEventResponse:
        return service.submit_client_sign_off(session, asset_id, req)

    # --- Technician-Only & ERPNext Internal Endpoints (Blocked for Operator / Client_Signer) ---

    @app.post("/technician/travel-milestones", response_model=OperationalEventResponse)
    def post_travel_milestone(
        req: TravelMilestoneRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> OperationalEventResponse:
        return service.submit_travel_milestone(session, req)

    @app.post("/technician/job-cards", response_model=OperationalEventResponse)
    def post_job_card(
        req: JobCardSubmitRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> OperationalEventResponse:
        return service.submit_job_card(session, req)

    def _require_admin_or_technician(
        x_admin_key: Optional[str],
        authorization: Optional[str],
        x_device_id: Optional[str],
    ) -> tuple[Optional[dict[str, Any]], bool]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return None, True
        session = require_session(authorization=authorization, x_device_id=x_device_id)
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return session, False

    def _require_admin_for_internal_pricing(
        x_admin_key: Optional[str],
        authorization: Optional[str],
        x_device_id: Optional[str],
    ) -> None:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return
        # Authenticate token first so revoked devices / invalid tokens return exact auth errors
        require_session(authorization=authorization, x_device_id=x_device_id)
        raise AuthServiceError(
            403,
            "INTERNAL_PRICING_FORBIDDEN",
            "Internal Purveyor pricing, labor rates, and invoices are restricted to Admin/Dashboard accounts.",
        )

    @app.get("/erp/billing-rates")
    def get_internal_billing_rates(
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _require_admin_for_internal_pricing(x_admin_key, authorization, x_device_id)
        return {
            "currency": "KES",
            "hourly_labor_rate": 3500.0,
            "emergency_multiplier": 1.5,
            "after_hours_multiplier": 1.25,
            "labor_tiers": [
                {"code": "LAB-STD", "label": "Standard Field Technician", "hourly_rate_kes": 3500.0, "multiplier": 1.0},
                {"code": "LAB-SENIOR", "label": "Senior RO / Dialysis Engineer", "hourly_rate_kes": 5200.0, "multiplier": 1.0},
                {"code": "LAB-EMERG", "label": "Emergency Call-Out (1.5x)", "hourly_rate_kes": 5250.0, "multiplier": 1.5},
                {"code": "LAB-COMM", "label": "Plant Assembly & Commissioning", "hourly_rate_kes": 4500.0, "multiplier": 1.0},
            ],
            "transport_zones": [
                {"zone_ref": "Nairobi Metro", "min_kes": 1500.0, "max_kes": 4500.0, "default_kes": 2500.0},
                {"zone_ref": "Kiambu / Ruiru / Thika", "min_kes": 2500.0, "max_kes": 6500.0, "default_kes": 4000.0},
                {"zone_ref": "Machakos / Tala / Athi", "min_kes": 3500.0, "max_kes": 9500.0, "default_kes": 5500.0},
                {"zone_ref": "Nakuru / Rift Valley", "min_kes": 7500.0, "max_kes": 18000.0, "default_kes": 12000.0},
                {"zone_ref": "Mombasa / Coast Region", "min_kes": 12000.0, "max_kes": 32000.0, "default_kes": 18500.0},
            ],
            "consumable_catalog": erpnext_sync_service.get_effective_consumables_catalog(),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/erp/stock-invoices")
    def get_erp_stock_invoices(
        limit: int = 100,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _require_admin_for_internal_pricing(x_admin_key, authorization, x_device_id)
        sales_invoices = database.list_erpnext_sales_invoices(limit=limit)
        stock_entries = database.list_erpnext_stock_entries(limit=limit)
        warehouses = sorted(
            {
                "Main Depot - PURV",
                *(str(se.get("warehouse")) for se in stock_entries if se.get("warehouse")),
            }
        )
        pending_invoices = [inv for inv in sales_invoices if int(inv.get("docstatus", 0)) == 0]
        total_billed_kes = round(sum(float(inv.get("grand_total") or 0.0) for inv in sales_invoices), 2)
        return {
            "currency": "KES",
            "warehouses": warehouses,
            "sales_invoices": sales_invoices,
            "pending_invoices": pending_invoices,
            "stock_entries": stock_entries,
            "totals": {
                "sales_invoices_count": len(sales_invoices),
                "pending_invoices_count": len(pending_invoices),
                "stock_entries_count": len(stock_entries),
                "total_billed_kes": total_billed_kes,
            },
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    # --- Offline Sync & Immutable Audit Trail ---

    @app.post("/sync/events")
    def post_offline_sync_events(
        req: OfflineSyncBatchRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        return service.ingest_offline_sync_batch(session, req)

    @app.get("/audit/time-geo-logs")
    def list_audit_logs(
        session_id: Optional[str] = None,
        asset_id: Optional[str] = None,
        action_type: Optional[str] = None,
        verification_status: Optional[str] = None,
        limit: int = 150,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        logs = database.list_audit_logs(
            session_id=session_id,
            asset_id=asset_id,
            action_type=action_type,
            limit=limit,
        )
        if verification_status and verification_status != "ALL":
            logs = [log for log in logs if log.get("verification_status") == verification_status]
        return {
            "logs": logs,
            "summary": {
                "total": len(logs),
                "flagged_count": sum(1 for log in logs if log.get("verification_status") == "Flagged_Review"),
                "clock_skew_count": sum(1 for log in logs if bool(log.get("clock_skew_flagged"))),
                "mock_location_count": sum(1 for log in logs if bool(log.get("is_mock_location"))),
            },
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    # --- End-to-End Job Card & ERPNext Handoff Endpoints ---

    @app.post("/admin/assets/{asset_id}/filter-units", dependencies=[Depends(require_admin)])
    def admin_upsert_filter_unit(asset_id: str, req: FilterUnitCreateRequest) -> dict[str, Any]:
        return database.upsert_filter_unit(
            unit_id=req.unit_id,
            asset_id=asset_id,
            unit_name=req.unit_name,
            media_type=req.media_type,
            service_interval_days=req.service_interval_days,
            cycles_since_reset=req.cycles_since_reset,
            rated_capacity_m3=req.rated_capacity_m3,
            backwash_volume_threshold_m3=req.backwash_volume_threshold_m3,
            bed_volume_m3=req.bed_volume_m3,
            nominal_flow_rate_m3h=req.nominal_flow_rate_m3h,
            max_turbidity_ntu=req.max_turbidity_ntu,
            technology_type=req.technology_type,
            head_type=req.head_type,
            auto_head_recommended_schedule=req.auto_head_recommended_schedule,
            auto_head_configured_schedule=req.auto_head_configured_schedule,
            auto_head_last_checked_at=req.auto_head_last_checked_at,
            auto_head_check_interval_days=req.auto_head_check_interval_days,
            max_delta_p_bar=req.max_delta_p_bar,
            replacement_part_item_code=req.replacement_part_item_code,
        )

    # --- Camera-Captured Volume (m³) & Filter Lifecycle / RUL Endpoints ---

    @app.post("/assets/{asset_id}/volume-captures")
    def ingest_volume_capture(
        asset_id: str,
        req: VolumeCaptureRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        return volume_lifecycle_service.ingest_volume_capture(session, asset_id, req)

    @app.get("/assets/{asset_id}/volume-captures")
    def list_volume_captures(
        asset_id: str,
        filter_unit_id: Optional[str] = None,
        limit: int = 50,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(
            session,
            {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER},
        )
        service.enforce_asset_scope(session, asset_id)
        return {
            "readings": database.list_volume_capture_readings(
                asset_id=asset_id,
                filter_unit_id=filter_unit_id,
                limit=limit,
            ),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/assets/{asset_id}/filter-lifecycle")
    def get_asset_filter_lifecycle(
        asset_id: str,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        return volume_lifecycle_service.get_asset_lifecycle_summary(session, asset_id)

    @app.post("/assets/{asset_id}/filter-units/{unit_id}/backwash")
    def record_filter_backwash(
        asset_id: str,
        unit_id: str,
        req: Optional[MaintenanceCycleRequest] = None,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        if req is not None:
            return admin_decision_service.record_maintenance_cycle_and_evaluate(session, asset_id, unit_id, req)
        return volume_lifecycle_service.record_backwash_completed(session, asset_id, unit_id)

    # --- System Admin Filter-Change Decision & Prompting Endpoints ---

    @app.post("/admin/filter-decision/evaluate", dependencies=[Depends(require_admin)])
    def admin_evaluate_filter_decisions(
        asset_id: Optional[str] = None,
        unit_id: Optional[str] = None,
    ) -> dict[str, Any]:
        if unit_id:
            return admin_decision_service.evaluate_unit(unit_id)
        return admin_decision_service.evaluate_asset_or_fleet(asset_id=asset_id)

    @app.get("/admin/prompts", dependencies=[Depends(require_admin)])
    def list_admin_prompts(
        asset_id: Optional[str] = None,
        filter_unit_id: Optional[str] = None,
        status: Optional[str] = None,
        limit: int = 100,
    ) -> dict[str, Any]:
        now_utc = ensure_utc(service.now())
        prompts = database.list_admin_action_prompts(
            asset_id=asset_id,
            filter_unit_id=filter_unit_id,
            status=status,
            limit=limit,
        )
        all_prompts = database.list_admin_action_prompts(
            asset_id=asset_id,
            filter_unit_id=filter_unit_id,
            status=None,
            limit=500,
        )
        reminders_due = 0
        for p in all_prompts:
            if p.get("status") in {"OPEN", "ACKNOWLEDGED"} and p.get("next_reminder_at"):
                rem_dt = datetime.fromisoformat(str(p["next_reminder_at"]).replace("Z", "+00:00"))
                if ensure_utc(rem_dt) <= now_utc:
                    reminders_due += 1

        from .admin_filter_decision import build_billable_work_done_template_for_prompt

        enriched_prompts = [
            {
                **p,
                "billable_work_template": build_billable_work_done_template_for_prompt(p),
            }
            for p in prompts
        ]
        return {
            "prompts": enriched_prompts,
            "summary": {
                "total": len(all_prompts),
                "open_count": sum(1 for p in all_prompts if p.get("status") == "OPEN"),
                "acknowledged_count": sum(1 for p in all_prompts if p.get("status") == "ACKNOWLEDGED"),
                "declined_or_deferred_count": sum(
                    1
                    for p in all_prompts
                    if p.get("follow_up_outcome") in {"CLIENT_DECLINED_SERVICE", "CLIENT_DEFERRED"}
                    and p.get("status") in {"OPEN", "ACKNOWLEDGED"}
                ),
                "reminders_due_count": reminders_due,
                "critical_count": sum(
                    1 for p in all_prompts if p.get("severity") == "CRITICAL" and p.get("status") in {"OPEN", "ACKNOWLEDGED"}
                ),
                "job_card_created_count": sum(1 for p in all_prompts if p.get("status") == "JOB_CARD_CREATED"),
                "resolved_count": sum(1 for p in all_prompts if p.get("status") == "RESOLVED"),
            },
            "server_time_utc": now_utc.isoformat(),
        }

    @app.patch("/admin/prompts/{prompt_id}/status", dependencies=[Depends(require_admin)])
    def update_admin_prompt_status(
        prompt_id: str,
        req: UpdatePromptStatusRequest,
    ) -> dict[str, Any]:
        return admin_decision_service.update_prompt_with_follow_up(prompt_id, req)

    @app.post("/admin/prompts/{prompt_id}/create-replacement-job-card", dependencies=[Depends(require_admin)])
    def create_replacement_job_card_from_prompt(
        prompt_id: str,
        req: CreateReplacementJobCardRequest,
    ) -> dict[str, Any]:
        return admin_decision_service.create_replacement_job_card_from_prompt(prompt_id, req)

    # --- Operations Calendar Overview (Role & Asset Scoped) ---

    @app.get("/api/ops/calendar-summary")
    def get_operations_calendar_summary(
        start_date: str,
        end_date: str,
        asset_id: Optional[str] = None,
        site_id: Optional[str] = None,
        technician_id: Optional[str] = None,
        system_type: Optional[str] = None,
        event_category: str = "ALL",
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return calendar_service.get_calendar_summary(
                start_date=start_date,
                end_date=end_date,
                is_admin=True,
                asset_id=asset_id,
                site_id=site_id,
                technician_id=technician_id,
                system_type=system_type,
                event_category=event_category,
            )
        if not authorization or not authorization.startswith("Bearer "):
            raise AuthServiceError(401, "MISSING_BEARER_TOKEN", "Admin key or Authorization Bearer token is required")
        token = authorization.removeprefix("Bearer ").strip()
        session = service.authenticate_access_token(token, header_device_id=x_device_id)
        return calendar_service.get_calendar_summary(
            start_date=start_date,
            end_date=end_date,
            session=session,
            is_admin=False,
            asset_id=asset_id,
            site_id=site_id,
            technician_id=technician_id,
            system_type=system_type,
            event_category=event_category,
        )

    # --- Asset & Job Card Chat Layer (Operator, Engine Program & Tech/Admin Sync) ---

    def _resolve_chat_actor(
        x_admin_key: Optional[str],
        authorization: Optional[str],
        x_device_id: Optional[str],
    ) -> tuple[Optional[dict[str, Any]], bool]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return None, True
        if not authorization or not authorization.startswith("Bearer "):
            raise AuthServiceError(401, "MISSING_BEARER_TOKEN", "Admin key or Authorization Bearer token is required")
        token = authorization.removeprefix("Bearer ").strip()
        session = service.authenticate_access_token(token, header_device_id=x_device_id)
        return session, False

    @app.get("/api/ops/chat/channels")
    def list_chat_channels(
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _resolve_chat_actor(x_admin_key, authorization, x_device_id)
        return chat_service.list_channels(session=session, is_admin=is_admin)

    @app.get("/api/ops/chat/messages")
    def list_chat_messages(
        channel_id: str,
        job_card_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        before: Optional[str] = None,
        limit: int = 100,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _resolve_chat_actor(x_admin_key, authorization, x_device_id)
        return chat_service.list_messages(
            channel_id=channel_id,
            session=session,
            is_admin=is_admin,
            job_card_id=job_card_id,
            parent_message_id=parent_message_id,
            before=before,
            limit=limit,
        )

    @app.post("/api/ops/chat/messages")
    def post_chat_message(
        req: PostChatMessageRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _resolve_chat_actor(x_admin_key, authorization, x_device_id)
        return chat_service.post_message(req=req, session=session, is_admin=is_admin)

    @app.post("/api/ops/chat/follow-up-call")
    def emit_follow_up_call_reminder(
        req: FollowUpCallReminderRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _resolve_chat_actor(x_admin_key, authorization, x_device_id)
        if not is_admin:
            assert session is not None
            service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return chat_service.emit_follow_up_call_reminder(req)

    # --- Job Image Sharing (JobAttachment) & Inventory Manager Product Requests ---

    def _resolve_ops_actor(
        x_admin_key: Optional[str],
        x_inventory_manager_key: Optional[str],
        authorization: Optional[str],
        x_device_id: Optional[str],
    ) -> dict[str, Any]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return {
                "actor_id": "admin",
                "actor_role": "Admin",
                "actor_name": "Purveyor Admin",
                "scoped_asset_id": None,
                "session": None,
            }
        if _keys_match(x_inventory_manager_key, cfg.inventory_manager_api_key):
            return {
                "actor_id": "inventory-mgr-01",
                "actor_role": SubjectType.INVENTORY_MANAGER.value,
                "actor_name": "Inventory Manager",
                "scoped_asset_id": None,
                "session": None,
            }
        if not authorization or not authorization.startswith("Bearer "):
            raise AuthServiceError(
                401,
                "MISSING_BEARER_TOKEN",
                "Admin key, Inventory Manager key, or Authorization Bearer token is required",
            )
        token = authorization.removeprefix("Bearer ").strip()
        session = service.authenticate_access_token(token, header_device_id=x_device_id)
        role = session["role"]
        subject_id = session["subject_id"]
        if role == SubjectType.TECHNICIAN.value:
            display = f"Technician ({subject_id})"
        elif role == SubjectType.INVENTORY_MANAGER.value:
            display = f"Inventory Manager ({subject_id})"
        else:
            display = f"{role} ({subject_id})"
        return {
            "actor_id": subject_id,
            "actor_role": role,
            "actor_name": display,
            "scoped_asset_id": session.get("scoped_asset_id"),
            "session": session,
        }

    _INTERNAL_JOB_OPS_ROLES = frozenset({
        "Admin",
        SubjectType.TECHNICIAN.value,
        SubjectType.INVENTORY_MANAGER.value,
    })
    _UNREDACTED_COMMERCIAL_ROLES = frozenset({
        "Admin",
        SubjectType.INVENTORY_MANAGER.value,
    })

    def _require_internal_job_ops_actor(
        x_admin_key: Optional[str],
        x_inventory_manager_key: Optional[str],
        authorization: Optional[str],
        x_device_id: Optional[str],
    ) -> dict[str, Any]:
        """Resolves an ops actor and strictly blocks QR-scoped Operator / Client_Signer
        sessions (403) from accessing internal job-card operations or commercial pricing."""
        actor = _resolve_ops_actor(
            x_admin_key,
            x_inventory_manager_key,
            authorization,
            x_device_id,
        )
        if actor["actor_role"] not in _INTERNAL_JOB_OPS_ROLES:
            raise AuthServiceError(
                403,
                "ROLE_NOT_PERMITTED",
                f"Role '{actor['actor_role']}' cannot access internal job card operations or pricing endpoints.",
            )
        return actor

    @app.post("/api/ops/chat/attachments")
    async def upload_chat_attachment(
        idempotency_key: str = Form(...),
        asset_id: str = Form(...),
        job_card_id: Optional[str] = Form(default=None),
        parent_message_id: Optional[str] = Form(default=None),
        photo_tag: PhotoTag = Form(default=PhotoTag.GENERAL),
        caption: str = Form(default=""),
        visibility: AttachmentVisibility = Form(default=AttachmentVisibility.SHARED_ASSET_THREAD),
        local_file_uri: Optional[str] = Form(default=None),
        compressed_file_uri: Optional[str] = Form(default=None),
        captured_at_device: Optional[str] = Form(default=None),
        monotonic_elapsed_ms: int = Form(default=0),
        file: Optional[UploadFile] = File(default=None),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        file_bytes = await _read_upload_bounded(file, cfg.max_upload_bytes)
        filename = (file.filename or "photo.jpg") if file is not None else "photo.jpg"
        parsed_captured_at = (
            datetime.fromisoformat(captured_at_device.replace("Z", "+00:00"))
            if captured_at_device
            else None
        )
        return inventory_service.upload_chat_attachment(
            idempotency_key=idempotency_key,
            asset_id=asset_id,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            actor_name=actor["actor_name"],
            scoped_asset_id=actor["scoped_asset_id"],
            photo_tag=photo_tag,
            caption=caption,
            visibility=visibility,
            job_card_id=job_card_id,
            parent_message_id=parent_message_id,
            local_file_uri=local_file_uri,
            compressed_file_uri=compressed_file_uri,
            captured_at_device=parsed_captured_at,
            monotonic_elapsed_ms=monotonic_elapsed_ms,
            file_bytes=file_bytes,
            filename=filename,
        )

    @app.get("/api/ops/chat/attachments")
    def list_chat_attachments(
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        photo_tag: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return inventory_service.list_attachments(
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
            asset_id=asset_id,
            job_card_id=job_card_id,
            photo_tag=photo_tag,
        )

    @app.get("/api/ops/chat/attachments/{attachment_id}/content")
    def get_chat_attachment_content(
        attachment_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> Response:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        data, media_type, filename = inventory_service.get_attachment_content(
            attachment_id=attachment_id,
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
        )
        return Response(
            content=data,
            media_type=media_type,
            headers={
                "Content-Disposition": f'inline; filename="{filename}"',
                "Accept-Ranges": "bytes",
                "Cache-Control": "private, max-age=300",
            },
        )

    @app.get("/api/ops/job-cards/{job_card_id}/attachments")
    def list_job_card_attachments(
        job_card_id: str,
        photo_tag: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return inventory_service.list_attachments(
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
            job_card_id=job_card_id,
            photo_tag=photo_tag,
        )

    # --- Docker Volume Photo & Technical Data Sheet Endpoints ---

    @app.post("/api/ops/photos")
    async def upload_volume_photo(
        asset_id: str = Form(...),
        category: str = Form(default="general"),
        file: UploadFile = File(...),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        file_bytes = await _read_upload_bounded(file, cfg.max_upload_bytes)
        return media_storage_service.upload_photo(
            asset_id=asset_id,
            category=category,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
            file_bytes=file_bytes,
            filename=file.filename or "photo.jpg",
        )

    @app.get("/api/ops/photos")
    def list_volume_photos(
        asset_id: Optional[str] = None,
        category: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return media_storage_service.list_photos(
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
            asset_id=asset_id,
            category=category,
        )

    @app.get("/api/ops/photos/{photo_id}/content")
    def get_volume_photo_content(
        photo_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> Response:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        data, media_type, filename = media_storage_service.get_photo_content(
            photo_id=photo_id,
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
        )
        return Response(
            content=data,
            media_type=media_type,
            headers={
                "Content-Disposition": f'inline; filename="{filename}"',
                "Accept-Ranges": "bytes",
                "Cache-Control": "private, max-age=300",
            },
        )

    @app.post("/api/ops/assets/{asset_id}/datasheets")
    async def upload_asset_datasheet(
        asset_id: str,
        title: str = Form(default=""),
        file: UploadFile = File(...),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        if actor["actor_role"] not in {"Admin", SubjectType.TECHNICIAN.value}:
            raise AuthServiceError(
                403,
                "DATASHEET_UPLOAD_FORBIDDEN",
                f"Role '{actor['actor_role']}' is not allowed to upload asset technical data sheets",
            )
        file_bytes = await _read_upload_bounded(file, cfg.max_datasheet_bytes)
        return media_storage_service.upload_datasheet(
            asset_id=asset_id,
            title=title,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            file_bytes=file_bytes,
            filename=file.filename or "datasheet.pdf",
        )

    @app.get("/api/ops/assets/{asset_id}/datasheets")
    def list_asset_datasheets(
        asset_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return media_storage_service.list_datasheets(
            asset_id=asset_id,
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
        )

    @app.get("/api/ops/datasheets/{datasheet_id}/content")
    def get_asset_datasheet_content(
        datasheet_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> Response:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        data, media_type, filename = media_storage_service.get_datasheet_content(
            datasheet_id=datasheet_id,
            actor_role=actor["actor_role"],
            scoped_asset_id=actor["scoped_asset_id"],
        )
        return Response(
            content=data,
            media_type=media_type,
            headers={
                "Content-Disposition": f'inline; filename="{filename}"',
                "Cache-Control": "private, max-age=300",
            },
        )

    @app.post("/api/ops/inventory-requests")
    def create_inventory_request(
        req: CreateInventoryPartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        result = inventory_service.create_inventory_request(
            req,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            actor_name=actor["actor_name"],
        )
        if actor["actor_role"] == SubjectType.TECHNICIAN.value:
            result = {
                **result,
                "request": redact_inventory_request_for_technician(result.get("request")),
                "chat_message": redact_chat_message_for_technician(result.get("chat_message")),
            }
        return result

    @app.get("/api/ops/inventory-requests")
    def list_inventory_requests(
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        status: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        result = inventory_service.list_inventory_requests(
            actor_role=actor["actor_role"],
            asset_id=asset_id,
            job_card_id=job_card_id,
            status=status,
        )
        if actor["actor_role"] == SubjectType.TECHNICIAN.value:
            result = {
                **result,
                "requests": [
                    redact_inventory_request_for_technician(r) for r in (result.get("requests") or [])
                ],
            }
        return result

    @app.post("/api/ops/inventory-requests/{request_id}/decision")
    def decide_inventory_request(
        request_id: str,
        req: InventoryDecisionRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return inventory_service.decide_inventory_request(
            request_id=request_id,
            decision=req,
            reviewer_id=actor["actor_id"],
            reviewer_role=actor["actor_role"],
            reviewer_name=actor["actor_name"],
        )

    @app.get("/api/ops/job-cards/{job_card_id}/approved-parts")
    def get_job_card_approved_parts(
        job_card_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        result = inventory_service.get_approved_parts_for_job_card(
            job_card_id=job_card_id,
            actor_role=actor["actor_role"],
        )
        if actor["actor_role"] == SubjectType.TECHNICIAN.value:
            result = {
                **result,
                "approved_parts": [
                    strip_non_transport_pricing_fields(p) for p in (result.get("approved_parts") or [])
                ],
            }
        return result

    @app.get("/api/ops/inventory-manager/notifications")
    def list_inventory_manager_notifications(
        status: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        if actor["actor_role"] not in {SubjectType.INVENTORY_MANAGER.value, "Admin"}:
            raise AuthServiceError(
                403,
                "INVENTORY_APPROVAL_FORBIDDEN",
                "Only Inventory_Manager or Admin can view Inventory Manager notifications",
            )
        notes = database.list_inventory_manager_notifications(status=status)
        return {
            "notifications": notes,
            "count": len(notes),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/assets/{asset_id}/alerts")
    def list_asset_alerts(
        asset_id: str,
        limit: int = 50,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(
            session,
            {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER},
        )
        service.enforce_asset_scope(session, asset_id)
        return {
            "alerts": database.list_asset_channel_alerts(asset_id=asset_id, limit=limit),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/assets/{asset_id}/data-sheet")
    def get_asset_data_sheet(
        asset_id: str,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        return job_card_service.get_asset_data_sheet(session, asset_id)

    @app.post("/job-cards")
    def submit_full_job_card(
        req: JobCardSubmissionRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        # Server computes & persists authoritative Draft Sales Invoice & billing for Admin/Dashboard,
        # while redacting non-transport internal pricing from the Technician response.
        result = job_card_service.save_or_submit_job_card(session, req)
        return {
            **result,
            "job_card": redact_job_card_for_technician(result.get("job_card")),
            "stock_entry": redact_stock_entry_for_technician(result.get("stock_entry")),
            "sales_invoice": None,
        }

    def _enrich_job_cards(cards: list[dict[str, Any]]) -> list[dict[str, Any]]:
        if not cards:
            return []
        builds = database.list_asset_system_builds()
        asset_name_by_id = {
            str(b["asset_id"]): str(b.get("asset_name") or b["asset_id"])
            for b in builds
            if b.get("asset_id")
        }
        techs = database.list_technicians()
        tech_name_by_key: dict[str, str] = {}
        for t in techs:
            tid = str(t.get("technician_id") or "")
            uname = str(t.get("username") or "")
            label = str(t.get("full_name") or uname or tid)
            if tid:
                tech_name_by_key[tid] = label
            if uname:
                tech_name_by_key[uname] = label
        build_by_asset_id = {
            str(b["asset_id"]): b
            for b in builds
            if b.get("asset_id")
        }
        build_by_site_name = {
            str(b["site_name"]).strip().lower(): b
            for b in builds
            if b.get("site_name") and str(b["site_name"]).strip()
        }
        enriched: list[dict[str, Any]] = []
        for jc in cards:
            aid = jc.get("asset_id")
            assigned_ids = list(jc.get("assigned_technicians") or [])
            if jc.get("assigned_technician") and jc["assigned_technician"] not in assigned_ids:
                assigned_ids.insert(0, jc["assigned_technician"])
            site_lat = jc.get("site_lat")
            site_lng = jc.get("site_lng")
            geofence_radius_m = float(jc.get("geofence_radius_m") or cfg.default_geofence_radius_m)
            resolved_site_image_url = (jc.get("site_image_url") or "").strip() or None
            if aid:
                qr = database.get_asset_qr_by_asset_id(str(aid))
                if qr:
                    if site_lat is None and qr.get("site_lat") is not None:
                        site_lat = float(qr["site_lat"])
                    if site_lng is None and qr.get("site_lng") is not None:
                        site_lng = float(qr["site_lng"])
                    if qr.get("geofence_radius_m") is not None:
                        geofence_radius_m = float(qr["geofence_radius_m"])
                b_rec = build_by_asset_id.get(str(aid))
                if b_rec:
                    if site_lat is None and b_rec.get("site_lat") is not None:
                        site_lat = float(b_rec["site_lat"])
                    if site_lng is None and b_rec.get("site_lng") is not None:
                        site_lng = float(b_rec["site_lng"])
                    if b_rec.get("geofence_radius_m") is not None:
                        geofence_radius_m = float(b_rec["geofence_radius_m"])
                    if not resolved_site_image_url and b_rec.get("site_image_url"):
                        resolved_site_image_url = str(b_rec["site_image_url"]).strip() or None
            if not resolved_site_image_url and jc.get("site_name"):
                site_match = build_by_site_name.get(str(jc["site_name"]).strip().lower())
                if site_match and site_match.get("site_image_url"):
                    resolved_site_image_url = str(site_match["site_image_url"]).strip() or None
            travel_session = database.get_travel_session_by_job_card(str(jc["id"]))
            part_items = part_order_service.ensure_baseline_preloaded(jc)
            delivery_timers = database.list_delivery_timers(str(jc["id"]))
            work_done_orders = database.list_work_done_items(str(jc["id"]))
            from .asset_bom_guardrail import (
                annotate_part_items_with_bom,
                annotate_work_done_items_with_bom,
                build_asset_bom_guardrail,
            )
            asset_guardrail = build_asset_bom_guardrail(
                database,
                str(aid) if aid else None,
                build_record=build_by_asset_id.get(str(aid)) if aid else None,
            )
            annotated_part_items = annotate_part_items_with_bom(part_items, asset_guardrail)
            annotated_work_done_orders = annotate_work_done_items_with_bom(work_done_orders, asset_guardrail)
            pre_departure_locked = bool(
                (jc.get("billing_config") or {}).get("pre_departure_parts_locked")
                or any(
                    i.get("origin_type") == "PRE_DEPARTURE_BASELINE"
                    and i.get("lock_state") == "LOCKED_READ_ONLY"
                    for i in part_items
                )
            )
            work_done_locked = any(
                i.get("origin_type") == "PRE_DEPARTURE_BASELINE"
                and i.get("lock_state") == "LOCKED_READ_ONLY"
                for i in work_done_orders
            )
            enriched.append(
                {
                    **jc,
                    "site_image_url": resolved_site_image_url,
                    "asset_name": (
                        asset_name_by_id.get(str(aid), str(aid))
                        if aid
                        else jc.get("asset_name") or f"Standalone Job ({jc.get('job_card_no', '')})"
                    ),
                    "assigned_technician_names": {
                        tid: tech_name_by_key.get(tid, tid) for tid in assigned_ids
                    },
                    "site_lat": site_lat,
                    "site_lng": site_lng,
                    "geofence_radius_m": geofence_radius_m,
                    "travel_session": travel_session,
                    "asset_bom_guardrail": asset_guardrail,
                    "work_done_summary": {
                        "job_card_id": jc["id"],
                        "pre_departure_locked": work_done_locked,
                        "pre_departure_work_done_locked": work_done_locked,
                        "work_done_items": annotated_work_done_orders,
                    },
                    "part_order_summary": {
                        "pre_departure_locked": pre_departure_locked,
                        "part_order_items": annotated_part_items,
                        "delivery_timers": delivery_timers,
                    },
                }
            )
        return enriched

    @app.get("/api/ops/assets/{asset_id}/allowed-items")
    def get_asset_allowed_items(
        asset_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        from .asset_bom_guardrail import build_asset_bom_guardrail

        actor = _require_internal_job_ops_actor(
            x_admin_key,
            x_inventory_manager_key,
            authorization,
            x_device_id,
        )
        guardrail = build_asset_bom_guardrail(database, asset_id)
        if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES:
            guardrail = redact_asset_bom_guardrail_for_technician(guardrail)
        return {
            **guardrail,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/job-cards")
    def list_job_cards(
        asset_id: Optional[str] = None,
        status: Optional[str] = None,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        subject_id = str(session["subject_id"])
        tech = database.get_technician_by_id(subject_id) or database.get_technician_by_username(subject_id)
        aliases = [subject_id]
        if tech:
            if tech.get("technician_id") and tech["technician_id"] not in aliases:
                aliases.append(str(tech["technician_id"]))
            if tech.get("username") and tech["username"] not in aliases:
                aliases.append(str(tech["username"]))
        cards = database.list_job_cards(
            assigned_technician_aliases=aliases,
            asset_id=asset_id,
            status=status,
        )
        return {
            "job_cards": [redact_job_card_for_technician(c) for c in _enrich_job_cards(cards)],
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/ops/technicians")
    def ops_list_technicians(
        include_inactive: bool = False,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
        accounts = database.list_technicians()
        if not include_inactive:
            accounts = [a for a in accounts if a.get("is_active")]
        return {
            "technicians": [
                {
                    "technician_id": a["technician_id"],
                    "username": a["username"],
                    "full_name": a["full_name"],
                    "role": a["role"],
                    "profile_photo_url": a.get("profile_photo_url"),
                    "is_active": bool(a["is_active"]),
                }
                for a in accounts
            ],
            "count": len(accounts),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/api/ops/profile")
    def ops_update_own_profile(
        req: UpdateTechnicianProfileRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
        subject_id = str(session["subject_id"])
        tech = database.get_technician_by_id(subject_id) or database.get_technician_by_username(subject_id)
        if not tech:
            raise AuthServiceError(404, "USER_NOT_FOUND", f"Technician profile '{subject_id}' not found")
        updated = database.update_technician(
            str(tech["technician_id"]),
            full_name=req.full_name.strip() if req.full_name else None,
            profile_photo_url=req.profile_photo_url,
            clear_profile_photo=req.clear_profile_photo,
        )
        return {
            "profile": updated,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/api/ops/sites/image")
    def ops_update_site_image(
        req: UpdateSiteImageRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        if not any([req.asset_id, req.build_id, req.job_card_id, req.site_name]):
            raise AuthServiceError(
                400,
                "SITE_LINK_REQUIRED",
                "Provide at least one of asset_id, build_id, job_card_id, or site_name to link the site image",
            )
        now = ensure_utc(service.now())
        result = database.update_site_image(
            req.site_image_url,
            asset_id=req.asset_id,
            build_id=req.build_id,
            job_card_id=req.job_card_id,
            site_name=req.site_name,
            updated_at=now,
        )
        return {
            **result,
            "server_time_utc": now.isoformat(),
        }

    @app.get("/api/ops/assets")
    def ops_list_assets(
        status: Optional[str] = None,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        scoped_asset_id: Optional[str] = None
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            if session.get("role") not in (SubjectType.TECHNICIAN.value, SubjectType.INVENTORY_MANAGER.value):
                scoped_asset_id = str(session.get("scoped_asset_id") or "")
        builds = database.list_asset_system_builds(status=status)
        if scoped_asset_id is not None:
            builds = [b for b in builds if str(b.get("asset_id") or "") == scoped_asset_id]
        assets = [
            {
                "build_id": b["build_id"],
                "asset_id": b["asset_id"],
                "asset_name": b.get("asset_name") or b["asset_id"],
                "system_type": b.get("system_type") or "RO Plant",
                "client_name": b.get("client_name") or "",
                "erpnext_customer_id": b.get("erpnext_customer_id") or "",
                "site_name": b.get("site_name") or "",
                "site_location": b.get("site_location") or "",
                "site_image_url": b.get("site_image_url"),
                "status": b.get("status") or "Draft",
                "spec_sheet_url": b.get("spec_sheet_url"),
                "baseline_meter_photo_url": b.get("baseline_meter_photo_url"),
            }
            for b in builds
        ]
        return {
            "assets": assets,
            "count": len(assets),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/job-cards/{job_card_id}")
    def get_job_card(
        job_card_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _, is_admin = _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        jc = database.get_job_card_by_id(job_card_id)
        if not jc:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        stock_entry = database.get_erpnext_stock_entry_for_job(job_card_id)
        sales_invoice = database.get_erpnext_sales_invoice_for_job(job_card_id)
        if not is_admin:
            return {
                "job_card": redact_job_card_for_technician(jc),
                "stock_entry": redact_stock_entry_for_technician(stock_entry),
                "sales_invoice": None,
            }
        return {
            "job_card": jc,
            "stock_entry": stock_entry,
            "sales_invoice": sales_invoice,
        }

    @app.post("/job-cards/{job_card_id}/approve")
    def approve_job_card(
        job_card_id: str,
        req: ApproveJobCardRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        result = job_card_service.approve_and_handoff(session, job_card_id, req, is_admin=is_admin)
        if not is_admin:
            return {
                **result,
                "job_card": redact_job_card_for_technician(result.get("job_card")),
                "stock_entry": redact_stock_entry_for_technician(result.get("stock_entry")),
                "sales_invoice": None,
            }
        return result

    # --- Dashboard Value-Based Asset System Builder (Frappe/ERPNext BOM Valuation + Mobile Sync) ---

    @app.post("/api/admin/asset-builds")
    def save_asset_system_build(
        req: AssetSystemBuildRequest,
        commission_now: bool = False,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        if commission_now:
            return asset_builder_service.create_and_commission_build(req)
        build = asset_builder_service.save_draft_build(req)
        return {
            "build": build,
            "valuation": {
                "currency": build["currency"],
                "components_total_value": build["components_total_value"],
                "assembly_and_commissioning_cost": build["assembly_and_commissioning_cost"],
                "total_asset_build_value": build["total_asset_build_value"],
            },
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/admin/asset-builds")
    def list_asset_system_builds(
        status: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        builds = database.list_asset_system_builds(status=status)
        enriched_builds: list[dict[str, Any]] = []
        for build in builds:
            row = dict(build)
            asset_id = str(row.get("asset_id") or "").strip()
            qr = database.get_asset_qr_by_asset_id(asset_id) if asset_id else None
            if qr:
                row["asset_qr_access"] = qr
                row["qr_token_id"] = qr.get("qr_token_id")
                row["qr_is_active"] = bool(qr.get("is_active", True))
                if qr.get("site_lat") is not None:
                    row["site_lat"] = qr.get("site_lat")
                if qr.get("site_lng") is not None:
                    row["site_lng"] = qr.get("site_lng")
                if qr.get("geofence_radius_m") is not None:
                    row["geofence_radius_m"] = qr.get("geofence_radius_m")
            else:
                row["asset_qr_access"] = None
                row.setdefault("qr_token_id", None)
                row.setdefault("qr_is_active", False)
            enriched_builds.append(row)
        return {
            "builds": enriched_builds,
            "count": len(enriched_builds),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/admin/asset-builds/{build_id}")
    def get_asset_system_build(
        build_id: str,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        build = database.get_asset_system_build(build_id)
        if not build:
            raise AuthServiceError(404, "ASSET_BUILD_NOT_FOUND", f"Asset system build {build_id} not found")
        return {
            "build": build,
            "filter_units": database.list_filter_units(build["asset_id"]),
            "asset_qr_access": database.get_asset_qr_by_asset_id(build["asset_id"]),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.post("/api/admin/asset-builds/{build_id}/commission")
    def commission_asset_system_build(
        build_id: str,
        options: Optional[CommissionAssetBuildOptions] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return asset_builder_service.on_commission_asset_build(build_id, options)

    @app.post("/api/admin/asset-build-templates")
    def save_asset_build_template(
        req: SaveAssetBuildTemplateRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        tpl = asset_builder_service.save_template(req)
        return {
            "template": tpl,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/admin/asset-build-templates")
    def list_asset_build_templates(
        system_type: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        templates = database.list_asset_build_templates(system_type=system_type)
        return {
            "templates": templates,
            "count": len(templates),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/ops/assets/{asset_id}/operator-checklist")
    def get_scoped_operator_checklist(
        asset_id: str,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return asset_builder_service.get_operator_checklist_for_asset(asset_id, is_admin=True)
        session = require_session(authorization=authorization, x_device_id=x_device_id)
        return asset_builder_service.get_operator_checklist_for_asset(asset_id, session=session, is_admin=False)

    @app.post("/api/ops/assets/{asset_id}/operator-checklist/submit")
    def submit_scoped_operator_checklist(
        asset_id: str,
        req: OperatorChecklistSubmissionRequest,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        if _keys_match(x_admin_key, cfg.admin_api_key):
            return asset_builder_service.submit_operator_checklist(asset_id, req, is_admin=True)
        session = require_session(authorization=authorization, x_device_id=x_device_id)
        return asset_builder_service.submit_operator_checklist(asset_id, req, session=session, is_admin=False)

    # --- Service / Assistance Requests ---

    @app.post("/api/ops/assets/{asset_id}/service-requests")
    def create_asset_service_request(
        asset_id: str,
        req: ServiceRequestCreateRequest,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        session: Optional[dict[str, Any]] = None
        if _keys_match(x_admin_key, cfg.admin_api_key):
            requested_by_contact = "Admin"
            requested_by_role = "Admin"
            site_name = None
        else:
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER, SubjectType.INVENTORY_MANAGER, SubjectType.ADMIN})
            if session.get("role") in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}:
                service.enforce_asset_scope(session, asset_id)
            requested_by_contact = session.get("subject_id") or "Operator"
            requested_by_role = session.get("role") or "Operator"
            site_name = session.get("scoped_site_name")

        now_dt = service.now()
        now_str = ensure_utc(now_dt).isoformat()
        date_prefix = now_dt.strftime("%Y%m%d")
        request_id = f"SR-{date_prefix}-{req.idempotency_key[:8].upper()}"

        record = {
            "request_id": request_id,
            "idempotency_key": req.idempotency_key,
            "asset_id": asset_id,
            "site_name": site_name,
            "requested_by_contact": requested_by_contact,
            "requested_by_role": requested_by_role,
            "category": req.category.value if hasattr(req.category, "value") else str(req.category),
            "urgency": req.urgency,
            "description": req.description,
            "photo_attachment_ids": req.photo_attachment_ids,
            "status": ServiceRequestStatus.OPEN.value,
            "job_card_id": None,
            "resolution_notes": None,
            "created_at": now_str,
            "updated_at": now_str,
        }

        saved_record, is_duplicate = database.save_asset_service_request_idempotent(record)

        if not is_duplicate:
            # Auto-post notice into asset chat channel
            try:
                cat_str = req.category.value if hasattr(req.category, "value") else str(req.category)
                chat_req = PostChatMessageRequest(
                    idempotency_key=f"sr-chat-{req.idempotency_key}",
                    asset_id=asset_id,
                    channel_id=f"asset-{asset_id}",
                    body_text=f"⚠️ [SERVICE REQUEST - {req.urgency.upper()}] {cat_str}: {req.description}",
                )
                chat_service.post_message(req=chat_req, session=session, is_admin=bool(_keys_match(x_admin_key, cfg.admin_api_key)))
            except Exception:
                pass

            # Publish realtime event
            realtime_hub.publish(
                event_type=RealtimeEventType.SERVICE_REQUEST_CREATED,
                payload=saved_record,
                asset_id=asset_id,
            )

        return {
            "service_request": saved_record,
            "deduplicated": is_duplicate,
            "server_time_utc": now_str,
        }

    @app.get("/api/ops/assets/{asset_id}/service-requests")
    def list_asset_service_requests(
        asset_id: str,
        status: Optional[str] = None,
        limit: int = 50,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER, SubjectType.INVENTORY_MANAGER, SubjectType.ADMIN})
            if session.get("role") in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}:
                service.enforce_asset_scope(session, asset_id)

        requests = database.list_asset_service_requests(asset_id=asset_id, status=status, limit=limit)
        return {
            "asset_id": asset_id,
            "service_requests": requests,
            "count": len(requests),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/ops/service-requests")
    def list_all_service_requests(
        asset_id: Optional[str] = None,
        status: Optional[str] = None,
        limit: int = 50,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        effective_asset_id = asset_id
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER, SubjectType.INVENTORY_MANAGER, SubjectType.ADMIN})
            if session.get("role") in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}:
                scoped_asset = session.get("scoped_asset_id")
                if not scoped_asset:
                    raise AuthServiceError(403, "ASSET_SCOPE_VIOLATION", "Scoped session is missing asset binding")
                if effective_asset_id and effective_asset_id != scoped_asset:
                    service.enforce_asset_scope(session, effective_asset_id)
                effective_asset_id = scoped_asset

        requests = database.list_asset_service_requests(asset_id=effective_asset_id, status=status, limit=limit)
        return {
            "service_requests": requests,
            "count": len(requests),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/api/ops/service-requests/{request_id}/status")
    def update_service_request_status(
        request_id: str,
        req: ServiceRequestStatusUpdateRequest,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.ADMIN})

        updated = database.update_asset_service_request_status(
            request_id=request_id,
            status=req.status.value if hasattr(req.status, "value") else str(req.status),
            resolution_notes=req.resolution_notes,
            job_card_id=req.job_card_id,
        )
        if not updated:
            raise AuthServiceError(404, "SERVICE_REQUEST_NOT_FOUND", f"Service request '{request_id}' not found")

        realtime_hub.publish(
            event_type=RealtimeEventType.SERVICE_REQUEST_UPDATED,
            payload=updated,
            asset_id=updated.get("asset_id"),
        )

        return {
            "service_request": updated,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    # --- Dashboard Job Card Dispatch, Checklists, Billing Rules & Realtime Sync ---

    @app.get("/api/admin/erpnext/consumables")
    def list_erpnext_consumables(
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return {
            "currency": "KES",
            "items": erpnext_sync_service.get_effective_consumables_catalog(),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/admin/job-cards")
    def admin_list_job_cards(
        status: Optional[str] = None,
        asset_id: Optional[str] = None,
        assigned_technician: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        cards = database.list_job_cards(
            assigned_technician=assigned_technician,
            asset_id=asset_id,
            status=status,
        )
        return {
            "job_cards": _enrich_job_cards(cards),
            "count": len(cards),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.post("/api/admin/job-cards/dispatch")
    def dispatch_job_card(
        req: DashboardDispatchJobCardRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return job_card_service.dispatch_job_card_from_dashboard(req, dispatched_by="admin")

    @app.patch("/api/admin/job-cards/{job_card_id}/checklists")
    def update_job_card_checklists(
        job_card_id: str,
        req: UpdateChecklistsRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return job_card_service.update_job_card_checklists(job_card_id, req)

    @app.patch("/api/admin/job-cards/{job_card_id}/billing-rules")
    def update_job_card_billing_rules(
        job_card_id: str,
        req: UpdateBillingRulesRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return job_card_service.update_job_card_billing_rules(job_card_id, req)

    @app.patch("/api/admin/job-cards/{job_card_id}/assign")
    def assign_job_card(
        job_card_id: str,
        req: AssignJobCardRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return job_card_service.assign_job_card(job_card_id, req)

    @app.post("/api/admin/job-cards/reset")
    def reset_job_cards(
        req: Optional[ResetJobCardsRequest] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        result = job_card_service.reset_job_cards_to_assigned(req)
        result["job_cards"] = _enrich_job_cards(result["job_cards"])
        return result

    @app.delete("/api/admin/job-cards/{job_card_id}")
    def delete_job_card(
        job_card_id: str,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return job_card_service.delete_job_card(job_card_id)

    @app.post("/api/admin/job-cards/quote/pdf")
    def generate_job_card_quote_pdf(
        req: JobCardQuotePdfRequest,
        inline: bool = False,
        _: None = Depends(require_admin),
    ) -> Response:
        effective = req
        if req.job_card_id:
            existing = database.get_job_card_by_id(req.job_card_id)
            if existing:
                enriched = _enrich_job_cards([existing])[0]
                if not effective.customer_name:
                    effective.customer_name = str(enriched.get("client_name") or "Valued Client")
                if not effective.asset_name:
                    effective.asset_name = str(
                        enriched.get("asset_name") or enriched.get("asset_id") or "General Equipment"
                    )
                if not effective.asset_id and enriched.get("asset_id"):
                    effective.asset_id = str(enriched["asset_id"])
                if not effective.job_card_no and enriched.get("job_card_no"):
                    effective.job_card_no = str(enriched["job_card_no"])
                if not effective.site_name and enriched.get("site_name"):
                    effective.site_name = str(enriched["site_name"])
                if not effective.site_location and enriched.get("site_location"):
                    effective.site_location = str(enriched["site_location"])

        if not effective.customer_name.strip():
            raise AuthServiceError(
                422,
                "MISSING_CUSTOMER_NAME",
                "Customer name is required to generate a Job Card Quote PDF",
            )
        if not effective.asset_name.strip():
            effective.asset_name = effective.asset_id or "General Service Equipment"

        now_utc = ensure_utc(service.now())
        pdf_bytes, summary = render_job_card_quote_pdf(effective, now=now_utc)
        persisted = _persist_generated_quote(effective, summary, now_utc)
        filename = build_quote_filename(effective, summary["quote_number"])
        disposition = "inline" if inline else "attachment"
        return Response(
            content=pdf_bytes,
            media_type="application/pdf",
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "X-Quote-Id": str(persisted["quote_id"]),
                "X-Quote-Number": summary["quote_number"],
                "X-Quote-Printing-Mode": str(summary["printing_mode"]),
                "X-Quote-Valid-Until": summary["valid_until"].isoformat(),
                "X-Quote-Total-KES": f"{summary['grand_total']:.2f}",
                "Cache-Control": "no-store",
            },
        )

    def _persist_generated_quote(
        req: JobCardQuotePdfRequest,
        summary: dict[str, Any],
        now_utc: datetime,
    ) -> dict[str, Any]:
        issued_at = ensure_utc(summary["issued_at"])
        valid_until = ensure_utc(summary["valid_until"])
        lead_days = min(3, max(1, req.valid_days - 1)) if req.valid_days > 1 else 0
        next_reminder_at = valid_until - timedelta(days=lead_days) if lead_days > 0 else valid_until
        existing = database.get_job_card_quotation_by_number(summary["quote_number"])
        quote_id = str(existing["quote_id"]) if existing else f"qt-{uuid.uuid4().hex[:12]}"
        payload_snapshot = req.model_dump(mode="json")
        payload_snapshot["quote_number"] = summary["quote_number"]
        record = {
            "quote_id": quote_id,
            "quote_number": summary["quote_number"],
            "job_card_id": (req.job_card_id or "").strip() or None,
            "job_card_no": (req.job_card_no or "").strip() or None,
            "asset_id": (req.asset_id or "").strip() or None,
            "asset_name": req.asset_name.strip(),
            "customer_name": req.customer_name.strip(),
            "erpnext_customer_id": (req.erpnext_customer_id or "").strip() or None,
            "site_name": (req.site_name or "").strip() or None,
            "site_location": (req.site_location or "").strip() or None,
            "job_type": req.job_type.strip(),
            "printing_mode": req.printing_mode.value,
            "subtotal_kes": float(summary["subtotal"]),
            "tax_rate_pct": float(summary["vat_rate_pct"]),
            "tax_amount_kes": float(summary["vat_amount"]),
            "discount_kes": float(summary["discount_kes"]),
            "grand_total_kes": float(summary["grand_total"]),
            "valid_days": int(req.valid_days),
            "issued_at": issued_at,
            "valid_until": valid_until,
            "lpo_number": (req.lpo_number or "").strip(),
            "status": "APPROVED_LPO" if (req.lpo_number or "").strip() else "SENT",
            "follow_up_outcome": "CLIENT_APPROVED" if (req.lpo_number or "").strip() else "PENDING_CALL",
            "client_feedback": "",
            "next_reminder_at": None if (req.lpo_number or "").strip() else next_reminder_at,
            "contact_name": "",
            "contact_phone": "",
            "feedback_history": [],
            "request_payload": payload_snapshot,
            "created_at": now_utc,
            "updated_at": now_utc,
        }
        return database.upsert_job_card_quotation(record)

    def _decorate_quote_expiry(quote: dict[str, Any], now_utc: datetime) -> dict[str, Any]:
        valid_until_raw = quote.get("valid_until")
        valid_dt = ensure_utc(datetime.fromisoformat(str(valid_until_raw).replace("Z", "+00:00")))
        delta_seconds = (valid_dt - now_utc).total_seconds()
        days_until_expiry = int(delta_seconds // 86400) if delta_seconds >= 0 else -int((-delta_seconds + 86399) // 86400)
        status = str(quote.get("status") or "SENT")
        is_open = status in {"SENT", "FOLLOW_UP_ACTIVE"}
        is_expired = delta_seconds < 0
        is_expiring_soon = (not is_expired) and (delta_seconds <= 3 * 86400)
        effective_status = "EXPIRED" if (is_open and is_expired) else status

        next_rem_raw = quote.get("next_reminder_at")
        is_reminder_due = False
        if is_open and next_rem_raw:
            try:
                rem_dt = ensure_utc(datetime.fromisoformat(str(next_rem_raw).replace("Z", "+00:00")))
                is_reminder_due = rem_dt <= now_utc
            except Exception:
                is_reminder_due = False
        elif is_open and is_expired:
            is_reminder_due = True

        return {
            **quote,
            "effective_status": effective_status,
            "days_until_expiry": days_until_expiry,
            "is_expired": is_expired,
            "is_expiring_soon": is_expiring_soon and is_open,
            "is_reminder_due": is_reminder_due,
        }

    @app.get("/api/admin/quotes", dependencies=[Depends(require_admin)])
    def list_persisted_quotations(
        status: Optional[str] = None,
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        limit: int = 200,
    ) -> dict[str, Any]:
        now_utc = ensure_utc(service.now())
        raw_all = database.list_job_card_quotations(
            asset_id=asset_id,
            job_card_id=job_card_id,
            limit=max(limit, 500),
        )
        decorated_all = [_decorate_quote_expiry(q, now_utc) for q in raw_all]

        if status and status.upper() != "ALL":
            wanted = status.upper()
            filtered = [
                q
                for q in decorated_all
                if q["status"] == wanted or q["effective_status"] == wanted
            ]
        else:
            filtered = decorated_all

        active_quotes = [q for q in decorated_all if q["status"] in {"SENT", "FOLLOW_UP_ACTIVE"}]
        expiring_soon_count = sum(1 for q in active_quotes if q["is_expiring_soon"])
        expired_count = sum(1 for q in decorated_all if q["effective_status"] == "EXPIRED")
        approved_count = sum(1 for q in decorated_all if q["status"] in {"APPROVED_LPO", "CONVERTED_INVOICE"})
        declined_count = sum(1 for q in decorated_all if q["status"] == "DECLINED")
        reminders_due_count = sum(1 for q in decorated_all if q["is_reminder_due"])
        active_pipeline_kes = round(
            sum(float(q.get("grand_total_kes") or 0.0) for q in active_quotes if not q["is_expired"]),
            2,
        )

        return {
            "quotes": filtered[:limit],
            "summary": {
                "total": len(decorated_all),
                "active_count": sum(1 for q in active_quotes if not q["is_expired"]),
                "expiring_soon_count": expiring_soon_count,
                "expired_count": expired_count,
                "approved_count": approved_count,
                "declined_count": declined_count,
                "reminders_due_count": reminders_due_count,
                "active_pipeline_kes": active_pipeline_kes,
            },
            "server_time_utc": now_utc.isoformat(),
        }

    @app.get("/api/admin/quotes/{quote_id}/pdf", dependencies=[Depends(require_admin)])
    def download_persisted_quotation_pdf(
        quote_id: str,
        inline: bool = False,
    ) -> Response:
        record = database.get_job_card_quotation(quote_id)
        if not record:
            raise AuthServiceError(404, "QUOTE_NOT_FOUND", f"Quotation {quote_id} not found")
        payload = dict(record.get("request_payload") or {})
        if not payload:
            payload = {
                "quote_number": record["quote_number"],
                "job_card_id": record.get("job_card_id"),
                "job_card_no": record.get("job_card_no"),
                "customer_name": record["customer_name"],
                "erpnext_customer_id": record.get("erpnext_customer_id"),
                "asset_id": record.get("asset_id"),
                "asset_name": record.get("asset_name") or "General Equipment",
                "site_name": record.get("site_name"),
                "site_location": record.get("site_location"),
                "job_type": record.get("job_type") or "Preventive Service",
                "printing_mode": record.get("printing_mode") or QuotePrintingMode.ITEMIZED.value,
                "vat_rate_pct": record.get("tax_rate_pct", 0.0),
                "discount_kes": record.get("discount_kes", 0.0),
                "valid_days": record.get("valid_days", 14),
            }
        if record.get("lpo_number"):
            payload["lpo_number"] = record["lpo_number"]

        quote_req = JobCardQuotePdfRequest.model_validate(payload)
        issued_at = ensure_utc(datetime.fromisoformat(str(record["issued_at"]).replace("Z", "+00:00")))
        pdf_bytes, summary = render_job_card_quote_pdf(quote_req, now=issued_at)
        filename = build_quote_filename(quote_req, summary["quote_number"])
        disposition = "inline" if inline else "attachment"
        return Response(
            content=pdf_bytes,
            media_type="application/pdf",
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "X-Quote-Id": str(record["quote_id"]),
                "X-Quote-Number": summary["quote_number"],
                "X-Quote-Printing-Mode": str(summary["printing_mode"]),
                "X-Quote-Valid-Until": summary["valid_until"].isoformat(),
                "X-Quote-Total-KES": f"{summary['grand_total']:.2f}",
                "Cache-Control": "no-store",
            },
        )

    @app.patch("/api/admin/quotes/{quote_id}/follow-up", dependencies=[Depends(require_admin)])
    def update_persisted_quotation_follow_up(
        quote_id: str,
        req: UpdateQuoteFollowUpRequest,
    ) -> dict[str, Any]:
        existing = database.get_job_card_quotation(quote_id)
        if not existing:
            raise AuthServiceError(404, "QUOTE_NOT_FOUND", f"Quotation {quote_id} not found")

        now_utc = ensure_utc(service.now())
        status_val = req.status.strip().upper() if req.status else None
        if status_val and status_val not in ALLOWED_QUOTE_STATUSES:
            raise AuthServiceError(422, "INVALID_QUOTE_STATUS", f"Unsupported quote status: {status_val}")

        outcome_val = req.follow_up_outcome.strip().upper() if req.follow_up_outcome else None
        if outcome_val and outcome_val not in ALLOWED_QUOTE_OUTCOMES:
            raise AuthServiceError(422, "INVALID_FOLLOW_UP_OUTCOME", f"Unsupported outcome: {outcome_val}")

        lpo_clean = req.lpo_number.strip() if req.lpo_number is not None else None
        if lpo_clean and not status_val and existing.get("status") in {"SENT", "FOLLOW_UP_ACTIVE"}:
            status_val = "APPROVED_LPO"
            if not outcome_val:
                outcome_val = "CLIENT_APPROVED"

        feedback_text = req.client_feedback.strip() if req.client_feedback is not None else None
        contact_name = req.contact_name.strip() if req.contact_name is not None else None
        contact_phone = req.contact_phone.strip() if req.contact_phone is not None else None
        next_rem = ensure_utc(req.next_reminder_at) if req.next_reminder_at is not None else None

        has_details = any(
            [
                bool(outcome_val),
                bool(feedback_text),
                bool(lpo_clean),
                next_rem is not None,
                bool(status_val),
            ]
        )
        feedback_entry = (
            {
                "logged_at_utc": now_utc.isoformat(),
                "status": status_val or existing.get("status"),
                "outcome": outcome_val or existing.get("follow_up_outcome"),
                "lpo_number": lpo_clean if lpo_clean is not None else existing.get("lpo_number", ""),
                "feedback": feedback_text or "",
                "contact_name": contact_name or existing.get("contact_name", ""),
                "contact_phone": contact_phone or existing.get("contact_phone", ""),
                "next_reminder_at": next_rem.isoformat() if next_rem else None,
            }
            if has_details
            else None
        )

        clear_rem = req.clear_next_reminder or (status_val in {"APPROVED_LPO", "DECLINED", "CONVERTED_INVOICE"} and next_rem is None)

        updated = database.update_job_card_quotation_follow_up(
            quote_id=quote_id,
            updated_at=now_utc,
            status=status_val,
            lpo_number=lpo_clean,
            follow_up_outcome=outcome_val,
            client_feedback=feedback_text,
            next_reminder_at=next_rem,
            clear_next_reminder=clear_rem,
            contact_name=contact_name,
            contact_phone=contact_phone,
            feedback_entry=feedback_entry,
        )
        assert updated is not None

        chat_message: Optional[dict[str, Any]] = None
        if req.post_follow_up_card and has_details and updated.get("asset_id"):
            from .chat_service import ChatMessageKind

            outcome_label = (updated.get("follow_up_outcome") or "FOLLOW_UP").replace("_", " ")
            contact_label = updated.get("contact_name") or "Client Contact"
            lpo_suffix = f" • LPO: {updated['lpo_number']}" if updated.get("lpo_number") else ""
            expiry_date = str(updated.get("valid_until") or "")[:10]
            feedback_suffix = f" — Note: {updated['client_feedback']}" if updated.get("client_feedback") else ""
            body = (
                f"Quotation Follow-Up [{outcome_label}] {updated['quote_number']} "
                f"(Valid until {expiry_date}){lpo_suffix}: {contact_label}{feedback_suffix}"
            )
            chat_message = chat_service.emit_engine_chat_card(
                asset_id=str(updated["asset_id"]),
                message_kind=ChatMessageKind.FOLLOW_UP_CALL_CARD,
                body_text=body,
                occurred_at=now_utc,
                idempotency_key=f"quote-followup-{quote_id}-{uuid.uuid4().hex[:8]}",
                structured_payload={
                    "card_title": f"Quote Follow-Up ({outcome_label}): {updated['quote_number']}",
                    "quote_id": quote_id,
                    "quote_number": updated["quote_number"],
                    "valid_until": updated.get("valid_until"),
                    "lpo_number": updated.get("lpo_number") or None,
                    "follow_up_outcome": updated.get("follow_up_outcome"),
                    "client_feedback": updated.get("client_feedback", ""),
                    "contact_name": contact_label,
                    "contact_phone": updated.get("contact_phone") or None,
                    "due_at_utc": updated.get("next_reminder_at") or updated.get("valid_until") or now_utc.isoformat(),
                    "assigned_to": req.assigned_to,
                    "quick_action": "LOG_FOLLOW_UP_CALL",
                    "quick_action_label": "Open Follow-Up Center",
                },
            )

        return {
            "quote": _decorate_quote_expiry(updated, now_utc),
            "chat_message": chat_message,
            "server_time_utc": now_utc.isoformat(),
        }

    # --- Legacy Client & Service History Import / Follow-Up Registry ---

    @app.post("/api/admin/legacy-clients/import/preview", dependencies=[Depends(require_admin)])
    def preview_legacy_clients_import(req: LegacyImportRequest) -> dict[str, Any]:
        return legacy_import_service.preview_import(req.payload)

    @app.post("/api/admin/legacy-clients/import/commit", dependencies=[Depends(require_admin)])
    def commit_legacy_clients_import(req: LegacyImportRequest) -> dict[str, Any]:
        return legacy_import_service.commit_import(req.payload)

    @app.get("/api/admin/legacy-clients", dependencies=[Depends(require_admin)])
    def list_legacy_clients(
        bucket: Optional[str] = None,
        search: Optional[str] = None,
        limit: int = 500,
    ) -> dict[str, Any]:
        return legacy_import_service.list_clients(bucket=bucket, search=search, limit=limit)

    @app.patch("/api/admin/legacy-clients/{legacy_client_id}", dependencies=[Depends(require_admin)])
    def update_legacy_client(
        legacy_client_id: str,
        req: LegacyClientUpdateRequest,
    ) -> dict[str, Any]:
        return legacy_import_service.update_client(legacy_client_id, req)

    @app.delete("/api/admin/legacy-clients/{legacy_client_id}", dependencies=[Depends(require_admin)])
    def delete_legacy_client(legacy_client_id: str) -> dict[str, Any]:
        return legacy_import_service.delete_client(legacy_client_id)

    @app.post("/api/admin/legacy-clients/bulk-delete", dependencies=[Depends(require_admin)])
    def bulk_delete_legacy_clients(req: LegacyBulkDeleteRequest) -> dict[str, Any]:
        return legacy_import_service.bulk_delete_clients(req.legacy_client_ids)

    @app.post("/api/admin/legacy-clients/{legacy_client_id}/create-job-card", dependencies=[Depends(require_admin)])
    def create_job_card_from_legacy_client(
        legacy_client_id: str,
        req: CreateJobCardFromLegacyRequest,
    ) -> dict[str, Any]:
        return legacy_import_service.create_job_card_from_legacy_client(legacy_client_id, req)

    @app.post("/api/admin/job-cards/delivery-note/pdf")
    def generate_job_card_delivery_note_pdf(
        req: JobCardDeliveryNotePdfRequest,
        inline: bool = False,
        _: None = Depends(require_admin),
    ) -> Response:
        effective = req
        if req.job_card_id:
            existing = database.get_job_card_by_id(req.job_card_id)
            if existing:
                enriched = _enrich_job_cards([existing])[0]
                if not effective.customer_name:
                    effective.customer_name = str(enriched.get("client_name") or "Valued Client")
                if not effective.asset_name:
                    effective.asset_name = str(
                        enriched.get("asset_name") or enriched.get("asset_id") or "General Equipment"
                    )
                if not effective.asset_id and enriched.get("asset_id"):
                    effective.asset_id = str(enriched["asset_id"])
                if not effective.job_card_no and enriched.get("job_card_no"):
                    effective.job_card_no = str(enriched["job_card_no"])
                if not effective.site_name and enriched.get("site_name"):
                    effective.site_name = str(enriched["site_name"])
                if not effective.site_location and enriched.get("site_location"):
                    effective.site_location = str(enriched["site_location"])
                if not effective.delivered_by.strip():
                    tech_map = enriched.get("assigned_technician_names") or {}
                    if isinstance(tech_map, dict) and tech_map:
                        effective.delivered_by = ", ".join(str(v) for v in tech_map.values() if v)

        if not effective.customer_name.strip():
            raise AuthServiceError(
                422,
                "MISSING_CUSTOMER_NAME",
                "Customer name is required to generate a Delivery Note PDF",
            )
        if not effective.asset_name.strip():
            effective.asset_name = effective.asset_id or "General Field Equipment"

        pdf_bytes, summary = render_job_card_delivery_note_pdf(effective, now=ensure_utc(service.now()))
        filename = build_delivery_note_filename(effective, summary["delivery_note_number"])
        disposition = "inline" if inline else "attachment"
        return Response(
            content=pdf_bytes,
            media_type="application/pdf",
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "X-Delivery-Note-Number": summary["delivery_note_number"],
                "X-Delivery-Note-Items-Count": str(summary["item_count"]),
                "X-Pricing-Redacted": "true",
                "Cache-Control": "no-store",
            },
        )

    # --- Departure/Arrival Timer, Transport Receipts & Site Geolocation Start-Work Gate ---

    @app.get("/api/ops/job-cards/{job_card_id}/travel")
    def get_job_card_travel_session(
        job_card_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        return travel_service.get_travel_session(job_card_id)

    @app.post("/api/ops/job-cards/{job_card_id}/travel/depart")
    def post_travel_depart(
        job_card_id: str,
        req: DepartForSiteRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return travel_service.depart_for_site(session, job_card_id, req)

    @app.post("/api/ops/job-cards/{job_card_id}/travel/arrive")
    def post_travel_arrive(
        job_card_id: str,
        req: MarkArrivedRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return travel_service.mark_arrived_and_sync_geo(session, job_card_id, req)

    @app.post("/api/ops/job-cards/{job_card_id}/travel/geo-override")
    def post_travel_geo_override(
        job_card_id: str,
        req: GeoOverrideRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        actor = "admin" if is_admin else str((session or {}).get("subject_id") or "supervisor")
        return travel_service.apply_admin_geo_override(job_card_id, req, actor_id=actor)

    @app.post("/api/ops/job-cards/{job_card_id}/travel/receipts")
    async def post_travel_receipt(
        job_card_id: str,
        request: Request,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        eff_session = session or {
            "session_id": None,
            "subject_id": "admin",
            "role": "Admin",
            "device_id": x_device_id,
        }
        content_type = (request.headers.get("content-type") or "").lower()
        file_bytes: Optional[bytes] = None
        filename: Optional[str] = None
        file_content_type: Optional[str] = None

        if "multipart/form-data" in content_type:
            form = await request.form()
            idem = str(form.get("idempotency_key") or "").strip()
            raw_amt = form.get("amount")
            try:
                amount = float(str(raw_amt or "0"))
            except ValueError as exc:
                raise AuthServiceError(422, "INVALID_RECEIPT_AMOUNT", "Receipt amount must be numeric") from exc
            cat_raw = str(form.get("category_label") or "Other").strip()
            try:
                category = ReceiptCategory(cat_raw)
            except ValueError:
                category = ReceiptCategory.OTHER
            captured_raw = form.get("captured_at_device")
            captured_dt = datetime.fromisoformat(str(captured_raw).replace("Z", "+00:00")) if captured_raw else None
            req = TransportReceiptCreateRequest(
                idempotency_key=idem,
                amount=amount,
                currency=str(form.get("currency") or "KES").strip(),
                category_label=category,
                note=str(form.get("note") or ""),
                local_photo_uri=str(form.get("local_photo_uri")) if form.get("local_photo_uri") else None,
                compressed_photo_uri=str(form.get("compressed_photo_uri")) if form.get("compressed_photo_uri") else None,
                captured_at_device=captured_dt,
            )
            upload = form.get("file")
            if upload is not None and hasattr(upload, "read"):
                file_bytes = await upload.read()
                filename = getattr(upload, "filename", None) or "receipt.jpg"
                file_content_type = getattr(upload, "content_type", None) or "image/jpeg"
        else:
            body = await request.json()
            req = TransportReceiptCreateRequest(**body)

        return travel_service.add_transport_receipt(
            eff_session,
            job_card_id,
            req,
            file_bytes=file_bytes,
            filename=filename,
            content_type=file_content_type,
        )

    @app.delete("/api/ops/job-cards/{job_card_id}/travel/receipts/{receipt_id}")
    def delete_travel_receipt(
        job_card_id: str,
        receipt_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        session, is_admin = _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        actor_id = "admin" if is_admin else str((session or {}).get("subject_id") or "tech")
        return travel_service.delete_transport_receipt(
            job_card_id,
            receipt_id,
            actor_name=actor_id,
            actor_id=actor_id,
        )

    @app.get("/api/ops/travel/receipts/{receipt_id}/photo")
    def get_travel_receipt_photo(
        receipt_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> Response:
        _require_admin_or_technician(x_admin_key, authorization, x_device_id)
        raw, mime = travel_service.get_receipt_photo_bytes(receipt_id)
        return Response(
            content=raw,
            media_type=mime,
            headers={"Cache-Control": "private, max-age=300"},
        )

    @app.post("/api/ops/job-cards/{job_card_id}/start-work")
    def post_start_work_transition(
        job_card_id: str,
        req: Optional[StartWorkTransitionRequest] = None,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        res = travel_service.transition_to_in_progress(session, job_card_id, req)
        if isinstance(res, dict) and "job_card" in res:
            res = {**res, "job_card": redact_job_card_for_technician(res["job_card"])}
        return res

    @app.get("/api/admin/job-cards/{job_card_id}/quote/pdf")
    def get_job_card_quote_pdf(
        job_card_id: str,
        inline: bool = False,
        vat_rate_pct: float = 0.0,
        discount_kes: float = 0.0,
        printing_mode: QuotePrintingMode = QuotePrintingMode.ITEMIZED,
        _: None = Depends(require_admin),
    ) -> Response:
        existing = database.get_job_card_by_id(job_card_id)
        if not existing:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job card {job_card_id} not found")
        enriched = _enrich_job_cards([existing])[0]
        quote_req = build_quote_request_from_job_card(
            enriched,
            printing_mode=printing_mode,
            discount_kes=max(0.0, discount_kes),
        )
        if vat_rate_pct > 0:
            quote_req.vat_rate_pct = min(max(vat_rate_pct, 0.0), 100.0)
        now_utc = ensure_utc(service.now())
        pdf_bytes, summary = render_job_card_quote_pdf(quote_req, now=now_utc)
        persisted = _persist_generated_quote(quote_req, summary, now_utc)
        filename = build_quote_filename(quote_req, summary["quote_number"])
        disposition = "inline" if inline else "attachment"
        return Response(
            content=pdf_bytes,
            media_type="application/pdf",
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "X-Quote-Id": str(persisted["quote_id"]),
                "X-Quote-Number": summary["quote_number"],
                "X-Quote-Printing-Mode": str(summary["printing_mode"]),
                "X-Quote-Valid-Until": summary["valid_until"].isoformat(),
                "X-Quote-Total-KES": f"{summary['grand_total']:.2f}",
                "Cache-Control": "no-store",
            },
        )

    @app.get("/api/admin/job-cards/{job_card_id}/delivery-note/pdf")
    def get_job_card_delivery_note_pdf(
        job_card_id: str,
        inline: bool = False,
        _: None = Depends(require_admin),
    ) -> Response:
        existing = database.get_job_card_by_id(job_card_id)
        if not existing:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job card {job_card_id} not found")
        enriched = _enrich_job_cards([existing])[0]
        tech_map = enriched.get("assigned_technician_names") or {}
        tech_names = [str(v) for v in tech_map.values() if v] if isinstance(tech_map, dict) else []
        dn_req = build_delivery_note_request_from_job_card(enriched, technician_names=tech_names)
        pdf_bytes, summary = render_job_card_delivery_note_pdf(dn_req, now=ensure_utc(service.now()))
        filename = build_delivery_note_filename(dn_req, summary["delivery_note_number"])
        disposition = "inline" if inline else "attachment"
        return Response(
            content=pdf_bytes,
            media_type="application/pdf",
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "X-Delivery-Note-Number": summary["delivery_note_number"],
                "X-Delivery-Note-Items-Count": str(summary["item_count"]),
                "X-Pricing-Redacted": "true",
                "Cache-Control": "no-store",
            },
        )

    # --- Locked Pre-Departure Part Order, Approval Delivery Timer & Job Card Billing ---

    @app.get("/api/ops/job-cards/{job_card_id}/part-orders")
    def get_job_card_part_orders(
        job_card_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.get_summary(job_card_id)
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/part-orders/baseline")
    def post_stage_baseline_part(
        job_card_id: str,
        req: StageBaselinePartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.stage_baseline_part(job_card_id=job_card_id, req=req)
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.patch("/api/ops/job-cards/{job_card_id}/part-orders/{part_order_line_id}")
    @app.put("/api/ops/job-cards/{job_card_id}/part-orders/{part_order_line_id}")
    def patch_part_order_line(
        job_card_id: str,
        part_order_line_id: str,
        req: UpdatePartOrderLineRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.update_part_order_item(
            job_card_id=job_card_id,
            part_order_line_id=part_order_line_id,
            req=req,
        )
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.delete("/api/ops/job-cards/{job_card_id}/part-orders/{part_order_line_id}")
    def delete_part_order_line(
        job_card_id: str,
        part_order_line_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.delete_part_order_item(
            job_card_id=job_card_id,
            part_order_line_id=part_order_line_id,
        )
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/part-orders/lock-pre-departure")
    def post_lock_pre_departure_parts(
        job_card_id: str,
        req: LockPreDeparturePartsRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.confirm_pre_site_checklist_and_lock(
            job_card_id=job_card_id,
            req=req,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            actor_name=actor["actor_name"],
        )
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/part-orders/additional")
    def post_request_additional_part(
        job_card_id: str,
        req: RequestAdditionalPartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.request_additional_part(
            job_card_id=job_card_id,
            req=req,
        )
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/part-orders/{part_order_line_id}/approve")
    def post_approve_additional_part(
        job_card_id: str,
        part_order_line_id: str,
        req: ApproveAdditionalPartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES:
            raise AuthServiceError(
                403,
                "PART_APPROVAL_FORBIDDEN",
                "Only Admin, Supervisor, or Inventory Manager can approve additional part orders.",
            )
        return part_order_service.approve_additional_part(
            job_card_id=job_card_id,
            part_order_line_id=part_order_line_id,
            req=req,
        )

    @app.post("/api/ops/job-cards/{job_card_id}/part-orders/{part_order_line_id}/reject")
    def post_reject_additional_part(
        job_card_id: str,
        part_order_line_id: str,
        req: RejectAdditionalPartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES:
            raise AuthServiceError(
                403,
                "PART_APPROVAL_FORBIDDEN",
                "Only Admin, Supervisor, or Inventory Manager can reject additional part orders.",
            )
        return part_order_service.reject_additional_part(
            job_card_id=job_card_id,
            part_order_line_id=part_order_line_id,
            req=req,
        )

    @app.post("/api/ops/job-cards/{job_card_id}/delivery-timers/{delivery_timer_id}/arrive")
    def post_stop_delivery_timer_on_arrival(
        job_card_id: str,
        delivery_timer_id: str,
        req: StopDeliveryTimerOnArrivalRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = part_order_service.stop_delivery_timer_on_site_arrival(
            job_card_id=job_card_id,
            delivery_timer_id=delivery_timer_id,
            req=req,
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_part_order_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    # --- Locked Pre-Departure Work Done, Dashboard-Priced Orders & Photo-Gated Completion ---

    @app.get("/api/ops/job-cards/{job_card_id}/work-done")
    def get_job_card_work_done(
        job_card_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.get_summary(job_card_id)
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/baseline")
    def post_stage_baseline_work_done(
        job_card_id: str,
        req: StageBaselineWorkDoneRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.stage_baseline_work_item(
            job_card_id=job_card_id,
            req=req,
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.patch("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}")
    @app.put("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}")
    def patch_work_done_item(
        job_card_id: str,
        work_item_id: str,
        req: UpdateWorkDoneItemRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.update_work_done_item(
            job_card_id=job_card_id,
            work_item_id=work_item_id,
            req=req,
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.delete("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}")
    def delete_work_done_item(
        job_card_id: str,
        work_item_id: str,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.delete_work_done_item(
            job_card_id=job_card_id,
            work_item_id=work_item_id,
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/lock-pre-departure")
    def post_lock_pre_departure_work_done(
        job_card_id: str,
        req: LockPreDepartureWorkDoneRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.confirm_pre_site_checklist_and_lock(
            job_card_id=job_card_id,
            req=req,
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/additional")
    def post_request_additional_work_done(
        job_card_id: str,
        req: RequestAdditionalWorkDoneRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.request_additional_work_order(
            job_card_id=job_card_id,
            req=req,
            actor_id=str(actor["actor_id"]),
            actor_name=str(actor["actor_name"]),
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}/approve")
    def post_approve_additional_work_done(
        job_card_id: str,
        work_item_id: str,
        req: ApproveAdditionalWorkDoneRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return work_done_service.approve_additional_work_order(
            job_card_id=job_card_id,
            work_item_id=work_item_id,
            req=req,
            is_admin=(actor["actor_role"] == "Admin"),
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}/reject")
    def post_reject_additional_work_done(
        job_card_id: str,
        work_item_id: str,
        req: RejectAdditionalWorkDoneRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return work_done_service.reject_additional_work_order(
            job_card_id=job_card_id,
            work_item_id=work_item_id,
            req=req,
            is_admin=(actor["actor_role"] == "Admin"),
        )

    @app.post("/api/ops/job-cards/{job_card_id}/work-done/{work_item_id}/complete")
    def post_complete_work_done_with_photo(
        job_card_id: str,
        work_item_id: str,
        req: CompleteWorkDoneWithPhotoRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.complete_work_done_with_photo(
            job_card_id=job_card_id,
            work_item_id=work_item_id,
            req=req,
            actor_id=str(actor["actor_id"]),
            actor_name=str(actor["actor_name"]),
        )
        return (
            redact_work_done_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/unified-additional-requests")
    def post_submit_unified_additional_request(
        job_card_id: str,
        req: UnifiedAdditionalRequestCreate,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        res = work_done_service.submit_unified_additional_request(
            job_card_id=job_card_id,
            req=req,
            actor_id=str(actor["actor_id"]),
            actor_name=str(actor["actor_name"]),
            is_admin=(actor["actor_role"] == "Admin"),
        )
        return (
            redact_unified_additional_requests_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.get("/api/ops/job-cards/{job_card_id}/unified-additional-requests")
    def list_unified_additional_requests(
        job_card_id: str,
        status: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        requests = database.list_unified_additional_requests(job_card_id=job_card_id, status=status)
        res = {
            "job_card_id": job_card_id,
            "requests": requests,
            "count": len(requests),
        }
        return (
            redact_unified_additional_requests_response_for_technician(res)
            if actor["actor_role"] not in _UNREDACTED_COMMERCIAL_ROLES
            else res
        )

    @app.post("/api/ops/job-cards/{job_card_id}/unified-additional-requests/{request_id}/approve")
    def post_approve_unified_additional_request(
        job_card_id: str,
        request_id: str,
        req: UnifiedAdditionalRequestApprovePayload,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _require_internal_job_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        if actor["actor_role"] != "Admin":
            raise AuthServiceError(403, "UNIFIED_REQUEST_APPROVAL_FORBIDDEN", "Only Admin can approve unified requests.")

        return work_done_service.approve_unified_additional_request(
            job_card_id=job_card_id,
            request_id=request_id,
            req=req,
            is_admin=True,
        )

    @app.get("/api/admin/overview/analytics")
    def get_overview_analytics(
        days: int = 30,
        system_type: Optional[str] = None,
        channel_scope: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return overview_analytics_service.get_overview_analytics(
            days=days,
            system_type=system_type,
            channel_scope=channel_scope,
        )

    @app.get("/api/admin/assets/analytics")
    def get_single_asset_analytics_query(
        asset_id: Optional[str] = None,
        days: int = 30,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return asset_analytics_service.get_single_asset_analytics(
            asset_id=asset_id,
            days=days,
        )

    @app.get("/api/admin/assets/{asset_id}/analytics")
    def get_single_asset_analytics_path(
        asset_id: str,
        days: int = 30,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return asset_analytics_service.get_single_asset_analytics(
            asset_id=asset_id,
            days=days,
        )

    # --- Admin Identity, Device & QR Access Governance ---

    @app.get("/api/admin/users")
    def admin_list_users_and_access(
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        now = ensure_utc(service.now())
        accounts_raw = database.list_technicians()

        try:
            devices_raw = database.list_devices()
        except Exception:
            devices_raw = []
        try:
            qr_records = database.list_asset_qr_access()
        except Exception:
            qr_records = []
        try:
            active_sessions = database.list_active_sessions(now)
        except Exception:
            active_sessions = []
        try:
            job_cards = database.list_job_cards()
        except Exception:
            job_cards = []
        try:
            security_flags_30d = database.count_recent_security_flags(now - timedelta(days=30))
        except Exception:
            security_flags_30d = 0

        tech_by_id = {
            str(acc.get("technician_id") or ""): acc
            for acc in accounts_raw
            if acc.get("technician_id")
        }
        devices_by_tech: dict[str, list[dict[str, Any]]] = {}
        enriched_devices: list[dict[str, Any]] = []
        for dev in devices_raw:
            assigned_tid = str(dev.get("assigned_technician") or "")
            tech = tech_by_id.get(assigned_tid)
            item = {
                **dev,
                "technician_name": (tech.get("full_name") if tech else None) or assigned_tid,
                "technician_username": (tech.get("username") if tech else None) or assigned_tid,
            }
            enriched_devices.append(item)
            if assigned_tid:
                devices_by_tech.setdefault(assigned_tid, []).append(item)

        sessions_by_subject: dict[str, int] = {}
        for sess in active_sessions:
            sid = str(sess.get("subject_id") or "")
            if sid:
                sessions_by_subject[sid] = sessions_by_subject.get(sid, 0) + 1

        open_statuses = {"Draft", "Assigned", "Accepted", "Dispatched", "En_Route", "Arrived", "In_Progress", "Pending_Review"}
        jobs_by_tech: dict[str, int] = {}
        for jc in job_cards:
            if str(jc.get("status") or "") in open_statuses:
                assigned = str(jc.get("assigned_technician") or "")
                if assigned:
                    jobs_by_tech[assigned] = jobs_by_tech.get(assigned, 0) + 1

        enriched_accounts: list[dict[str, Any]] = []
        for acc in accounts_raw:
            tid = str(acc.get("technician_id") or "")
            uname = str(acc.get("username") or tid)
            bound = devices_by_tech.get(tid, [])
            primary_device = bound[0] if bound else None
            is_active = bool(acc.get("is_active", True))
            enriched_accounts.append(
                {
                    **acc,
                    "is_active": is_active,
                    "status": "Active" if is_active else "Suspended",
                    "devices_count": len(bound),
                    "primary_device_id": primary_device.get("device_id") if primary_device else None,
                    "primary_device_label": primary_device.get("device_label") if primary_device else None,
                    "primary_device_status": primary_device.get("status", "Unbound") if primary_device else "Unbound",
                    "active_job_cards_count": jobs_by_tech.get(tid, 0) + (jobs_by_tech.get(uname, 0) if uname != tid else 0),
                    "active_sessions_count": sessions_by_subject.get(tid, 0) + (sessions_by_subject.get(uname, 0) if uname != tid else 0),
                }
            )

        qr_contacts: list[dict[str, Any]] = []
        for qr in qr_records:
            asset_id = str(qr.get("asset_id") or "")
            qr_token_id = str(qr.get("qr_token_id") or f"qr-{asset_id}")
            contacts = qr.get("allowed_contacts")
            if not isinstance(contacts, list):
                contacts = []
            try:
                geofence_radius = float(qr.get("geofence_radius_m") or 200.0)
            except (TypeError, ValueError):
                geofence_radius = 200.0
            for idx, contact in enumerate(contacts):
                if isinstance(contact, dict):
                    contact_name = str(contact.get("contact_name") or contact.get("name") or "Site Contact")
                    raw_contact = str(contact.get("contact") or "")
                    phone = contact.get("phone") or (raw_contact if raw_contact and "@" not in raw_contact else None)
                    email = contact.get("email") or (raw_contact if "@" in raw_contact else None)
                    role = str(contact.get("role") or "Operator")
                elif isinstance(contact, str) and contact.strip():
                    raw_contact = contact.strip()
                    contact_name = raw_contact
                    phone = raw_contact if "@" not in raw_contact else None
                    email = raw_contact if "@" in raw_contact else None
                    role = "Operator"
                else:
                    continue
                qr_contacts.append(
                    {
                        "id": f"{qr_token_id}-{idx}",
                        "qr_token_id": qr_token_id,
                        "asset_id": asset_id,
                        "channel_handle": f"#asset-{asset_id}",
                        "site_name": qr.get("site_name") or asset_id,
                        "site_lat": qr.get("site_lat"),
                        "site_lng": qr.get("site_lng"),
                        "geofence_radius_m": geofence_radius,
                        "contact_name": contact_name,
                        "phone": phone,
                        "email": email,
                        "role": role,
                        "is_active": bool(qr.get("is_active")),
                        "status": "Active" if qr.get("is_active") else "Revoked",
                        "expires_at": qr.get("expires_at"),
                        "created_at": qr.get("created_at"),
                    }
                )

        summary = {
            "total_accounts": len(enriched_accounts),
            "active_accounts": sum(1 for a in enriched_accounts if a["is_active"]),
            "suspended_accounts": sum(1 for a in enriched_accounts if not a["is_active"]),
            "total_devices": len(enriched_devices),
            "active_devices": sum(1 for d in enriched_devices if d.get("status") == "Active"),
            "pending_devices": sum(1 for d in enriched_devices if d.get("status") == "Pending_Approval"),
            "revoked_devices": sum(1 for d in enriched_devices if d.get("status") in ("Revoked", "Lost_Stolen")),
            "qr_contacts_count": len(qr_contacts),
            "active_qr_contacts_count": sum(1 for c in qr_contacts if c["is_active"]),
            "active_sessions_count": len(active_sessions),
            "security_flags_30d": security_flags_30d,
        }

        return {
            "has_live_data": bool(enriched_accounts or enriched_devices or qr_contacts),
            "accounts": enriched_accounts,
            "devices": enriched_devices,
            "qr_contacts": qr_contacts,
            "summary": summary,
            "server_time_utc": now.isoformat(),
        }

    @app.post("/api/admin/users")
    def admin_create_user(
        req: AdminCreateUserRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        username = req.username.strip().lower()
        if database.get_technician_by_username(username):
            raise AuthServiceError(409, "USERNAME_EXISTS", f"Account '{username}' already exists")

        now = ensure_utc(service.now())
        slug = re.sub(r"[^a-z0-9]+", "-", username).strip("-") or "user"
        technician_id = (req.technician_id or f"tech-{slug}-{int(now.timestamp()) % 10000}").strip()
        if database.get_technician_by_id(technician_id):
            technician_id = f"{technician_id}-{int(now.timestamp()) % 1000}"

        created = database.create_technician(
            technician_id=technician_id,
            username=username,
            full_name=req.full_name.strip(),
            password_hash=hash_password(req.password),
            created_at=now,
            role=req.role,
            profile_photo_url=req.profile_photo_url,
        )
        created.pop("password_hash", None)
        created["is_active"] = bool(created["is_active"])

        device_record = None
        if req.device_id and req.device_id.strip():
            device_record = service.register_device(
                RegisterDeviceRequest(
                    device_id=req.device_id.strip(),
                    device_label=(req.device_label or f"{req.full_name.strip()} Android").strip(),
                    assigned_technician=technician_id,
                    platform=req.platform,
                    app_version=req.app_version,
                    auto_approve=req.auto_approve_device,
                )
            )

        return {
            "account": created,
            "device": device_record,
            "server_time_utc": now.isoformat(),
        }

    @app.patch("/api/admin/users/{technician_id}")
    def admin_update_user(
        technician_id: str,
        req: AdminUpdateUserRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        existing = database.get_technician_by_id(technician_id)
        if not existing:
            raise AuthServiceError(404, "USER_NOT_FOUND", f"Account '{technician_id}' not found")

        updated = database.update_technician(
            technician_id,
            full_name=req.full_name.strip() if req.full_name else None,
            role=req.role,
            is_active=req.is_active,
            password_hash=hash_password(req.password) if req.password else None,
            profile_photo_url=req.profile_photo_url,
            clear_profile_photo=req.clear_profile_photo,
        )
        revoked_sessions = 0
        if req.is_active is False:
            revoked_sessions = database.revoke_all_sessions_for_subject(
                technician_id, "Account suspended by administrator"
            )

        return {
            "account": updated,
            "revoked_sessions": revoked_sessions,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.post("/api/admin/assets/{asset_id}/qr-contacts")
    def admin_add_asset_qr_contact(
        asset_id: str,
        req: AdminAddQrContactRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        norm_phone = normalize_phone(req.phone) if req.phone and req.phone.strip() else None
        norm_email = normalize_email(req.email) if req.email and req.email.strip() else None
        if not norm_phone and not norm_email:
            raise AuthServiceError(400, "CONTACT_REQUIRED", "Provide at least a phone number or email address")

        if req.role not in (SubjectType.OPERATOR, SubjectType.CLIENT_SIGNER):
            raise AuthServiceError(400, "INVALID_QR_ROLE", "QR contacts must have role Operator or Client_Signer")

        new_contact = AllowedContact(
            contact_name=req.contact_name.strip(),
            phone=norm_phone,
            email=norm_email,
            role=req.role,
        ).model_dump(mode="json")
        new_keys = contact_dedup_keys(new_contact)

        existing_qr = database.get_asset_qr_by_asset_id(asset_id)
        if existing_qr:
            contacts = list(existing_qr.get("allowed_contacts") or [])
            for existing_entry in contacts:
                if isinstance(existing_entry, dict) and (contact_dedup_keys(existing_entry) & new_keys):
                    raise AuthServiceError(
                        409,
                        "DUPLICATE_QR_CONTACT",
                        f"Contact is already authorized on asset '{asset_id}'",
                    )
            contacts.append(new_contact)
            updated_qr = database.update_asset_qr_contacts(existing_qr["qr_token_id"], contacts)
            if req.site_lat is not None and req.site_lng is not None:
                geo_update = database.update_asset_geofence_by_asset_id(
                    asset_id=asset_id,
                    site_lat=req.site_lat,
                    site_lng=req.site_lng,
                    geofence_radius_m=req.geofence_radius_m or float(existing_qr.get("geofence_radius_m") or 200.0),
                    site_name=req.site_name or existing_qr.get("site_name"),
                )
                updated_qr = geo_update.get("qr_access") or updated_qr
            return {
                "qr_access": updated_qr,
                "server_time_utc": ensure_utc(service.now()).isoformat(),
            }

        # Use commissioned asset build coordinates or require explicit site_lat & site_lng
        builds = database.list_asset_system_builds()
        matched_build = next((b for b in builds if str(b.get("asset_id")) == asset_id), None)
        site_name = req.site_name or (matched_build["site_name"] if matched_build else asset_id)
        site_lat = (
            req.site_lat
            if req.site_lat is not None
            else (float(matched_build["site_lat"]) if matched_build else None)
        )
        site_lng = (
            req.site_lng
            if req.site_lng is not None
            else (float(matched_build["site_lng"]) if matched_build else None)
        )
        if site_lat is None or site_lng is None:
            raise AuthServiceError(
                400,
                "SITE_COORDINATES_REQUIRED",
                f"Asset '{asset_id}' is not commissioned yet; provide explicit site_lat and site_lng for geofencing",
            )
        radius = req.geofence_radius_m or (float(matched_build["geofence_radius_m"]) if matched_build else 200.0)

        created_qr = service.register_asset_qr_access(
            RegisterAssetQrRequest(
                asset_id=asset_id,
                site_name=site_name,
                site_lat=site_lat,
                site_lng=site_lng,
                geofence_radius_m=radius,
                allowed_contacts=[AllowedContact(**new_contact)],
            )
        )
        return {
            "qr_access": created_qr,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.delete("/api/admin/assets/{asset_id}/qr-contacts")
    def admin_delete_asset_qr_contact(
        asset_id: str,
        contact: Optional[str] = None,
        req: Optional[AdminDeleteQrContactRequest] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        target_contact = (req.contact if req is not None else contact) or ""
        result = service.remove_asset_qr_contact(asset_id=asset_id, raw_contact=target_contact)
        return {
            **result,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/api/admin/assets/qr-access/{qr_token_id}/status")
    def admin_set_asset_qr_status(
        qr_token_id: str,
        req: AdminQrStatusRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        result = service.set_asset_qr_status(qr_token_id=qr_token_id, is_active=req.is_active)
        return {
            **result,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/api/admin/assets/{asset_id}/geofence")
    def admin_update_asset_geofence(
        asset_id: str,
        req: AdminUpdateAssetGeofenceRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        result = database.update_asset_geofence_by_asset_id(
            asset_id=asset_id,
            site_lat=req.site_lat,
            site_lng=req.site_lng,
            geofence_radius_m=req.geofence_radius_m,
            site_name=req.site_name,
        )
        if result["updated_qr_rows"] == 0 and result["updated_build_rows"] == 0:
            raise AuthServiceError(
                404,
                "ASSET_NOT_FOUND",
                f"No commissioned asset or QR access record found for '{asset_id}'",
            )
        return {
            **result,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.post("/api/admin/assets/qr-access/{qr_token_id}/rotate")
    def admin_rotate_asset_qr_token(
        qr_token_id: str,
        req: Optional[AdminRotateQrTokenRequest] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        reason = req.reason if req is not None else "Rotated by administrator"
        result = service.rotate_asset_qr_access(qr_token_id=qr_token_id, reason=reason)
        return {
            **result,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/realtime/events")
    def pull_realtime_events(
        since_seq: int = 0,
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        limit: int = 200,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
    ) -> dict[str, Any]:
        technician_filter: Optional[str] = None
        is_technician = False
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
            if session["role"] == SubjectType.TECHNICIAN.value:
                technician_filter = session["subject_id"]
                is_technician = True
        events, latest_seq = realtime_hub.list_events_with_cursor(
            since_seq=since_seq,
            technician_id=technician_filter,
            job_card_id=job_card_id,
            channel_id=channel_id,
            limit=limit,
        )
        if is_technician:
            events = [redact_realtime_event_for_technician(ev) for ev in events]
        return {
            "events": events,
            "latest_seq": latest_seq,
            "count": len(events),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/realtime/stream")
    async def sse_realtime_stream(
        request: Request,
        since_seq: int = 0,
        channel_id: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        admin_key: Optional[str] = None,
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> StreamingResponse:
        role = "Admin"
        subject_id: Optional[str] = None
        if _keys_match(x_admin_key or admin_key, cfg.admin_api_key):
            role = "Admin"
        else:
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
            role = session["role"]
            subject_id = session["subject_id"]

        sub = realtime_hub.subscribe(role=role, subject_id=subject_id, channel_id=channel_id)
        is_technician = role == SubjectType.TECHNICIAN.value

        async def event_generator():
            try:
                backlog = realtime_hub.list_events(
                    since_seq=since_seq,
                    technician_id=subject_id if is_technician else None,
                    channel_id=channel_id,
                )
                for ev in backlog:
                    out_ev = redact_realtime_event_for_technician(ev) if is_technician else ev
                    yield realtime_hub.format_sse(out_ev)
                while True:
                    if await request.is_disconnected():
                        break
                    try:
                        ev = await asyncio.wait_for(sub.queue.get(), timeout=15.0)
                        out_ev = redact_realtime_event_for_technician(ev) if is_technician else ev
                        yield realtime_hub.format_sse(out_ev)
                    except asyncio.TimeoutError:
                        yield ": keepalive\n\n"
            finally:
                realtime_hub.unsubscribe(sub.subscriber_id)

        return StreamingResponse(event_generator(), media_type="text/event-stream")

    @app.websocket("/ws/realtime")
    async def ws_realtime_stream(
        websocket: WebSocket,
        since_seq: int = 0,
        channel_id: Optional[str] = None,
        admin_key: Optional[str] = None,
        token: Optional[str] = None,
        device_id: Optional[str] = None,
    ) -> None:
        header_admin_key = websocket.headers.get("x-admin-key")
        header_auth = websocket.headers.get("authorization")
        header_device_id = websocket.headers.get("x-device-id") or device_id

        role = "Admin"
        subject_id: Optional[str] = None
        if _keys_match(header_admin_key or admin_key, cfg.admin_api_key):
            role = "Admin"
        else:
            bearer = token
            if not bearer and header_auth and header_auth.lower().startswith("bearer "):
                bearer = header_auth[7:].strip()
            if not bearer:
                await websocket.close(code=4401)
                return
            try:
                session = service.authenticate_access_token(bearer, header_device_id=header_device_id)
                service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
                role = session["role"]
                subject_id = session["subject_id"]
            except AuthServiceError:
                await websocket.close(code=4403)
                return

        await websocket.accept()
        sub = realtime_hub.subscribe(role=role, subject_id=subject_id, channel_id=channel_id)
        is_technician = role == SubjectType.TECHNICIAN.value
        try:
            if since_seq >= 0:
                backlog = realtime_hub.list_events(
                    since_seq=since_seq,
                    technician_id=subject_id if is_technician else None,
                    channel_id=channel_id,
                )
                for ev in backlog:
                    out_ev = redact_realtime_event_for_technician(ev) if is_technician else ev
                    await websocket.send_json(out_ev)

            async def _sender() -> None:
                while True:
                    ev = await sub.queue.get()
                    out_ev = redact_realtime_event_for_technician(ev) if is_technician else ev
                    await websocket.send_json(out_ev)

            async def _receiver() -> None:
                while True:
                    msg = await websocket.receive_text()
                    if msg.strip().lower() == "ping":
                        await websocket.send_json({"event_type": "PONG"})

            sender_task = asyncio.create_task(_sender())
            receiver_task = asyncio.create_task(_receiver())
            done, pending = await asyncio.wait(
                {sender_task, receiver_task},
                return_when=asyncio.FIRST_COMPLETED,
            )
            for task in pending:
                task.cancel()
            for task in done:
                exc = task.exception()
                if exc and not isinstance(exc, WebSocketDisconnect):
                    raise exc
        except WebSocketDisconnect:
            pass
        finally:
            realtime_hub.unsubscribe(sub.subscriber_id)

    # --- Dashboard Settings: ERPNext URL, API Email & API Password Sync ---

    @app.get("/api/admin/settings/erpnext")
    def admin_get_erpnext_settings(
        logs_limit: int = 15,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return erpnext_sync_service.get_settings_overview(logs_limit=logs_limit)

    @app.put("/api/admin/settings/erpnext")
    def admin_update_erpnext_settings(
        req: ErpNextSettingsUpdateRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return erpnext_sync_service.update_settings(req, updated_by="dashboard_admin")

    @app.post("/api/admin/settings/erpnext/test")
    def admin_test_erpnext_connection(
        req: Optional[ErpNextTestConnectionRequest] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return erpnext_sync_service.test_connection(req, triggered_by="dashboard_admin")

    @app.post("/api/admin/settings/erpnext/sync")
    def admin_run_erpnext_sync(
        req: Optional[ErpNextRunSyncRequest] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return erpnext_sync_service.run_sync(req, triggered_by="dashboard_admin")

    @app.get("/api/admin/settings/erpnext/items")
    def admin_list_erpnext_synced_items(
        search: Optional[str] = None,
        limit: int = 200,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        items = database.list_erpnext_synced_items(search=search, limit=limit)
        return {
            "items": items,
            "count": len(items),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/api/admin/settings/erpnext/customers")
    def admin_list_erpnext_synced_customers(
        search: Optional[str] = None,
        limit: int = 200,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        customers = database.list_erpnext_synced_customers(search=search, limit=limit)
        return {
            "customers": customers,
            "count": len(customers),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    # --- Dashboard Settings: Operator OTP Delivery Integrator (Email & SMS) + Test Generator ---

    @app.get("/api/admin/settings/otp")
    def admin_get_otp_settings(
        logs_limit: int = 20,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return otp_delivery_service.get_settings_overview(logs_limit=logs_limit)

    @app.put("/api/admin/settings/otp")
    def admin_update_otp_settings(
        req: OtpSettingsUpdateRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return otp_delivery_service.update_settings(req, updated_by="dashboard_admin")

    @app.post("/api/admin/settings/otp/test")
    def admin_test_otp_provider(
        req: OtpTestProviderRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return otp_delivery_service.test_provider(req, triggered_by="dashboard_admin")

    @app.post("/api/admin/settings/otp/generate-test")
    def admin_generate_test_otp(
        req: OtpGenerateTestRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return otp_delivery_service.generate_test_otp(req, triggered_by="dashboard_admin")

    # --- 1000 LPH RO Plant Health, Shift Readings, PM-01..18 & Major Service History ---

    def _assert_plant_health_asset_scope(actor: dict[str, Any], asset_id: str) -> None:
        scoped = actor.get("scoped_asset_id")
        if scoped and str(scoped).strip() != str(asset_id).strip():
            raise AuthServiceError(
                403,
                "ASSET_SCOPE_VIOLATION",
                f"Session is scoped strictly to asset {scoped} and cannot access {asset_id}.",
            )

    @app.get("/api/assets/{asset_id}/plant-health")
    def get_asset_plant_health(
        asset_id: str,
        review_date_iso: Optional[str] = None,
        site_name: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        return plant_health_service.get_dashboard_snapshot(
            asset_id=asset_id,
            review_date_iso=review_date_iso,
            site_name=site_name,
        )

    @app.post("/api/assets/{asset_id}/plant-health/shift-readings")
    def post_asset_shift_reading(
        asset_id: str,
        req: RecordShiftReadingRequest,
        x_idempotency_key: Optional[str] = Header(default=None, alias="X-Idempotency-Key"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        if x_idempotency_key and not req.idempotency_key:
            req = req.model_copy(update={"idempotency_key": x_idempotency_key})
        return plant_health_service.record_shift_reading(
            asset_id=asset_id,
            req=req,
            actor=actor["actor_name"],
        )

    @app.post("/api/assets/{asset_id}/plant-health/pm-tasks/{task_code}/complete")
    def post_asset_complete_pm_task(
        asset_id: str,
        task_code: str,
        req: CompletePmTaskRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        return plant_health_service.complete_pm_task(
            asset_id=asset_id,
            task_code=task_code,
            req=req,
            actor=actor["actor_name"],
        )

    @app.post("/api/assets/{asset_id}/plant-health/consumables/update")
    def post_asset_update_consumable(
        asset_id: str,
        req: UpdateConsumableStockRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        return plant_health_service.update_consumable_stock(
            asset_id=asset_id,
            req=req,
            actor=actor["actor_name"],
        )

    @app.post("/api/assets/{asset_id}/plant-health/service-history")
    def post_asset_major_service(
        asset_id: str,
        req: RecordMajorServiceRequest,
        x_idempotency_key: Optional[str] = Header(default=None, alias="X-Idempotency-Key"),
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        if x_idempotency_key and not req.idempotency_key:
            req = req.model_copy(update={"idempotency_key": x_idempotency_key})
        return plant_health_service.record_or_verify_major_service(
            asset_id=asset_id,
            req=req,
            actor=actor["actor_name"],
        )

    @app.get("/api/admin/plant-health/assets")
    def admin_list_plant_health_assets(
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.list_assets_overview()

    @app.get("/api/admin/plant-health/{asset_id}")
    def admin_get_plant_health_snapshot(
        asset_id: str,
        review_date_iso: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.get_dashboard_snapshot(
            asset_id=asset_id,
            review_date_iso=review_date_iso,
        )

    @app.post("/api/admin/plant-health/{asset_id}/shift-readings")
    def admin_record_plant_shift_reading(
        asset_id: str,
        req: RecordShiftReadingRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.record_shift_reading(
            asset_id=asset_id,
            req=req,
            actor="dashboard_admin",
        )

    @app.post("/api/admin/plant-health/{asset_id}/pm-tasks/{task_code}/complete")
    def admin_complete_plant_pm_task(
        asset_id: str,
        task_code: str,
        req: CompletePmTaskRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.complete_pm_task(
            asset_id=asset_id,
            task_code=task_code,
            req=req,
            actor="dashboard_admin",
        )

    @app.post("/api/admin/plant-health/{asset_id}/consumables/update")
    def admin_update_plant_consumable(
        asset_id: str,
        req: UpdateConsumableStockRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.update_consumable_stock(
            asset_id=asset_id,
            req=req,
            actor="dashboard_admin",
        )

    @app.post("/api/admin/plant-health/{asset_id}/service-history")
    def admin_record_plant_major_service(
        asset_id: str,
        req: RecordMajorServiceRequest,
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return plant_health_service.record_or_verify_major_service(
            asset_id=asset_id,
            req=req,
            actor="dashboard_admin",
        )

    def _build_plant_health_report_response(
        asset_id: str,
        fmt: str,
        inline: bool,
        review_date_iso: Optional[str] = None,
    ) -> Response:
        snapshot = plant_health_service.get_dashboard_snapshot(
            asset_id=asset_id,
            review_date_iso=review_date_iso,
        )
        normalized_fmt = "pdf" if str(fmt or "").strip().lower() == "pdf" else "xlsx"
        filename = build_report_filename(snapshot, fmt=normalized_fmt)
        disposition = "inline" if (inline and normalized_fmt == "pdf") else "attachment"
        if normalized_fmt == "pdf":
            content = render_ro_plant_health_pdf(snapshot)
            media_type = "application/pdf"
        else:
            content = render_ro_plant_health_xlsx(snapshot)
            media_type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        return Response(
            content=content,
            media_type=media_type,
            headers={
                "Content-Disposition": f'{disposition}; filename="{filename}"',
                "Cache-Control": "no-store",
                "X-Report-Asset-Id": str(snapshot["asset_id"]),
                "X-Report-Format": normalized_fmt,
            },
        )

    @app.get("/api/assets/{asset_id}/plant-health/report")
    def get_asset_plant_health_report(
        asset_id: str,
        format: str = "xlsx",
        inline: bool = False,
        review_date_iso: Optional[str] = None,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> Response:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        _assert_plant_health_asset_scope(actor, asset_id)
        return _build_plant_health_report_response(
            asset_id=asset_id,
            fmt=format,
            inline=inline,
            review_date_iso=review_date_iso,
        )

    @app.get("/api/admin/plant-health/{asset_id}/report")
    def admin_get_plant_health_report(
        asset_id: str,
        format: str = "xlsx",
        inline: bool = False,
        review_date_iso: Optional[str] = None,
        _: None = Depends(require_admin),
    ) -> Response:
        return _build_plant_health_report_response(
            asset_id=asset_id,
            fmt=format,
            inline=inline,
            review_date_iso=review_date_iso,
        )

    return app


app = create_app()

