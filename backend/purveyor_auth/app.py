"""FastAPI application exposing Purveyor Auth, Geo-Refresh, Time Authority & Scoped Ops APIs."""

from __future__ import annotations

import asyncio
from datetime import datetime
import hmac
from typing import Any, Optional
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse, StreamingResponse

from .config import AuthConfig
from .database import PurveyorDatabase
from .models import (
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
    SubjectType,
    TechnicianLoginRequest,
    TimeAuthorityResponse,
    TravelMilestoneRequest,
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
    UpdateBillingRulesRequest,
    UpdateChecklistsRequest,
)
from .realtime import RealtimeEventHub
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
from .time_authority import TimeProvider, ensure_utc, utc_now


def create_app(
    config: Optional[AuthConfig] = None,
    time_provider: TimeProvider = utc_now,
    db: Optional[PurveyorDatabase] = None,
) -> FastAPI:
    cfg = config or AuthConfig()
    database = db or PurveyorDatabase(cfg.database_path)
    service = PurveyorAuthService(db=database, config=cfg, time_provider=time_provider)
    realtime_hub = RealtimeEventHub(db=database, time_provider=time_provider)
    chat_service = AssetChatService(auth_service=service, db=database, realtime_hub=realtime_hub)
    job_card_service = JobCardService(
        auth_service=service,
        db=database,
        config=cfg,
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
    )
    asset_builder_service = AssetBuilderService(
        auth_service=service,
        db=database,
        chat_service=chat_service,
    )

    app = FastAPI(
        title="Purveyor Security, Time-Authority, Job Card Dispatch, Filter Lifecycle, Calendar, Chat, Inventory & Asset Builder API",
        version="1.8.0",
    )
    app.state.service = service
    app.state.realtime_hub = realtime_hub
    app.state.chat_service = chat_service
    app.state.inventory_service = inventory_service
    app.state.asset_builder_service = asset_builder_service
    app.state.job_card_service = job_card_service
    app.state.volume_lifecycle_service = volume_lifecycle_service
    app.state.admin_decision_service = admin_decision_service
    app.state.calendar_service = calendar_service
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

    @app.get("/erp/billing-rates")
    def get_internal_billing_rates(
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return {
            "hourly_labor_rate": 145.0,
            "emergency_multiplier": 1.5,
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/erp/stock-invoices")
    def get_erp_stock_invoices(
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return {
            "warehouses": ["Main Depot"],
            "pending_invoices": [],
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
        limit: int = 100,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return {
            "logs": database.list_audit_logs(
                session_id=session_id,
                asset_id=asset_id,
                action_type=action_type,
                limit=limit,
            ),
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
        return {
            "prompts": database.list_admin_action_prompts(
                asset_id=asset_id,
                filter_unit_id=filter_unit_id,
                status=status,
                limit=limit,
            ),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.patch("/admin/prompts/{prompt_id}/status", dependencies=[Depends(require_admin)])
    def update_admin_prompt_status(
        prompt_id: str,
        req: UpdatePromptStatusRequest,
    ) -> dict[str, Any]:
        updated = database.update_admin_prompt_status(
            prompt_id=prompt_id,
            status=req.status,
            updated_at=ensure_utc(service.now()),
        )
        if not updated:
            raise AuthServiceError(404, "ADMIN_PROMPT_NOT_FOUND", f"Admin prompt {prompt_id} not found")
        return {"prompt": updated, "server_time_utc": ensure_utc(service.now()).isoformat()}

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

    @app.post("/api/ops/inventory-requests")
    def create_inventory_request(
        req: CreateInventoryPartRequest,
        x_admin_key: Optional[str] = Header(default=None, alias="X-Admin-Key"),
        x_inventory_manager_key: Optional[str] = Header(default=None, alias="X-Inventory-Manager-Key"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
        x_device_id: Optional[str] = Header(default=None, alias="X-Device-Id"),
    ) -> dict[str, Any]:
        actor = _resolve_ops_actor(x_admin_key, x_inventory_manager_key, authorization, x_device_id)
        return inventory_service.create_inventory_request(
            req,
            actor_id=actor["actor_id"],
            actor_role=actor["actor_role"],
            actor_name=actor["actor_name"],
        )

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
        return inventory_service.list_inventory_requests(
            actor_role=actor["actor_role"],
            asset_id=asset_id,
            job_card_id=job_card_id,
            status=status,
        )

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
        return inventory_service.get_approved_parts_for_job_card(
            job_card_id=job_card_id,
            actor_role=actor["actor_role"],
        )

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
        return job_card_service.save_or_submit_job_card(session, req)

    @app.get("/job-cards")
    def list_job_cards(
        asset_id: Optional[str] = None,
        status: Optional[str] = None,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        return {
            "job_cards": database.list_job_cards(
                assigned_technician=session["subject_id"],
                asset_id=asset_id,
                status=status,
            ),
            "server_time_utc": ensure_utc(service.now()).isoformat(),
        }

    @app.get("/job-cards/{job_card_id}")
    def get_job_card(
        job_card_id: str,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        service.enforce_roles(session, {SubjectType.TECHNICIAN})
        jc = database.get_job_card_by_id(job_card_id)
        if not jc:
            raise AuthServiceError(404, "JOB_CARD_NOT_FOUND", f"Job Card {job_card_id} not found")
        return {
            "job_card": jc,
            "stock_entry": database.get_erpnext_stock_entry_for_job(job_card_id),
            "sales_invoice": database.get_erpnext_sales_invoice_for_job(job_card_id),
        }

    @app.post("/job-cards/{job_card_id}/approve")
    def approve_job_card(
        job_card_id: str,
        req: ApproveJobCardRequest,
        session: dict[str, Any] = Depends(require_session),
    ) -> dict[str, Any]:
        return job_card_service.approve_and_handoff(session, job_card_id, req)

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
        return {
            "builds": builds,
            "count": len(builds),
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

    # --- Dashboard Job Card Dispatch, Checklists, Billing Rules & Realtime Sync ---

    @app.get("/api/admin/erpnext/consumables")
    def list_erpnext_consumables(
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        return {
            "currency": "KES",
            "items": DEFAULT_ERPNEXT_CONSUMABLE_CATALOG,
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
            "job_cards": cards,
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
        if not _keys_match(x_admin_key, cfg.admin_api_key):
            session = require_session(authorization=authorization, x_device_id=x_device_id)
            service.enforce_roles(session, {SubjectType.TECHNICIAN, SubjectType.INVENTORY_MANAGER})
            if session["role"] == SubjectType.TECHNICIAN.value:
                technician_filter = session["subject_id"]
        events = realtime_hub.list_events(
            since_seq=since_seq,
            technician_id=technician_filter,
            job_card_id=job_card_id,
            channel_id=channel_id,
            limit=limit,
        )
        latest_seq = events[-1]["event_seq"] if events else since_seq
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

        async def event_generator():
            try:
                backlog = realtime_hub.list_events(
                    since_seq=since_seq,
                    technician_id=subject_id if role == "Technician" else None,
                    channel_id=channel_id,
                )
                for ev in backlog:
                    yield realtime_hub.format_sse(ev)
                while True:
                    if await request.is_disconnected():
                        break
                    try:
                        ev = await asyncio.wait_for(sub.queue.get(), timeout=15.0)
                        yield realtime_hub.format_sse(ev)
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
        try:
            if since_seq >= 0:
                backlog = realtime_hub.list_events(
                    since_seq=since_seq,
                    technician_id=subject_id if role == "Technician" else None,
                    channel_id=channel_id,
                )
                for ev in backlog:
                    await websocket.send_json(ev)

            async def _sender() -> None:
                while True:
                    ev = await sub.queue.get()
                    await websocket.send_json(ev)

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

    return app


app = create_app()
