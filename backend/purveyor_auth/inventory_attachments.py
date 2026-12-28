"""Job Image Sharing (JobAttachment) & Inventory Manager Product Request Service + ERPNext Material Request."""

from __future__ import annotations

from datetime import datetime
from enum import Enum
import hashlib
from pathlib import Path
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from frappe.frappe_sync import FrappeSyncAdapter
from .chat_service import AssetChatService, ChatMessageKind, ChatSenderType
from .database import PurveyorDatabase
from .models import SubjectType
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


class PhotoTag(str, Enum):
    BEFORE_WORK = "Before_Work"
    FAULT_EVIDENCE = "Fault_Evidence"
    PART_NEEDED = "Part_Needed"
    WORK_IN_PROGRESS = "Work_In_Progress"
    AFTER_WORK = "After_Work"
    METER_READING = "Meter_Reading"
    RECEIPT = "Receipt"
    GENERAL = "General"


class AttachmentVisibility(str, Enum):
    SHARED_ASSET_THREAD = "Shared_Asset_Thread"
    INTERNAL_OPS_ONLY = "Internal_Ops_Only"


class InventoryRequestUrgency(str, Enum):
    IMMEDIATE_ON_SITE = "Immediate_On_Site"
    NEXT_VISIT = "Next_Visit"
    SCHEDULED_REPLACEMENT = "Scheduled_Replacement"


class InventoryFulfillmentMode(str, Enum):
    TECH_PICKUP = "Tech_Pickup"
    SITE_DISPATCH = "Site_Dispatch"


class InventoryRequestStatus(str, Enum):
    QUEUED_OFFLINE = "Queued_Offline"
    PENDING_INVENTORY_APPROVAL = "Pending_Inventory_Approval"
    APPROVED = "Approved"
    PARTIALLY_APPROVED = "Partially_Approved"
    READY_FOR_PICKUP = "Ready_For_Pickup"
    DISPATCHED = "Dispatched"
    FULFILLED_ON_JOB = "Fulfilled_On_Job"
    REJECTED = "Rejected"


class InventoryDecisionAction(str, Enum):
    APPROVE = "Approve"
    PARTIALLY_APPROVE = "Partially_Approve"
    READY_FOR_PICKUP = "Ready_For_Pickup"
    DISPATCHED = "Dispatched"
    FULFILLED_ON_JOB = "Fulfilled_On_Job"
    REJECT = "Reject"


class CoverageHint(str, Enum):
    BILLABLE = "Billable"
    WARRANTY = "Warranty"
    AMC = "AMC"
    GOODWILL = "Goodwill"


APPROVED_CARRYOVER_STATUSES = frozenset({
    InventoryRequestStatus.APPROVED.value,
    InventoryRequestStatus.PARTIALLY_APPROVED.value,
    InventoryRequestStatus.READY_FOR_PICKUP.value,
    InventoryRequestStatus.DISPATCHED.value,
    InventoryRequestStatus.FULFILLED_ON_JOB.value,
})


class InventoryRequestLineInput(BaseModel):
    line_id: Optional[str] = None
    erpnext_item_code: Optional[str] = None
    item_name: str = Field(..., min_length=1, max_length=200)
    requested_qty: float = Field(..., gt=0)
    uom: str = Field(default="Nos", min_length=1, max_length=32)
    warehouse: Optional[str] = None
    unit_rate_hint: float = Field(default=0.0, ge=0.0)
    is_custom_unlisted_item: bool = False
    coverage_hint: CoverageHint = CoverageHint.BILLABLE


class CreateInventoryPartRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    job_card_id: str = Field(..., min_length=2, max_length=64)
    asset_id: str = Field(..., min_length=2, max_length=64)
    urgency: InventoryRequestUrgency = InventoryRequestUrgency.IMMEDIATE_ON_SITE
    fulfillment_mode: InventoryFulfillmentMode = InventoryFulfillmentMode.TECH_PICKUP
    notes: str = ""
    reference_photo_ids: list[str] = Field(default_factory=list)
    lines: list[InventoryRequestLineInput] = Field(..., min_length=1)
    created_at_device: Optional[datetime] = None


class InventoryLineDecisionInput(BaseModel):
    line_id: str = Field(..., min_length=2)
    approved_qty: Optional[float] = Field(default=None, ge=0.0)
    warehouse: Optional[str] = None
    substituted_item_code: Optional[str] = None
    substitution_note: Optional[str] = None


class InventoryDecisionRequest(BaseModel):
    action: InventoryDecisionAction
    review_notes: str = ""
    warehouse: Optional[str] = None
    line_decisions: list[InventoryLineDecisionInput] = Field(default_factory=list)
    create_erpnext_material_request: bool = True
    decision_idempotency_key: Optional[str] = None


class JobAttachmentAndInventoryService:
    """Manages job photo attachments, inventory part requests, approvals, and ERPNext Material Requests."""

    _EXT_TO_MEDIA_TYPE = {
        "jpg": "image/jpeg",
        "png": "image/png",
        "webp": "image/webp",
        "mp4": "video/mp4",
        "webm": "video/webm",
    }

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        chat_service: AssetChatService,
        frappe_sync: Optional[FrappeSyncAdapter] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.chat = chat_service
        self.frappe_sync = frappe_sync or FrappeSyncAdapter()
        self._memory_blobs: dict[str, tuple[bytes, str]] = {}
        cfg = auth_service.config
        photos_dir = getattr(cfg, "photos_dir", "") or ""
        db_path = getattr(cfg, "database_path", ":memory:")
        if photos_dir:
            self._storage_dir: Optional[Path] = (Path(photos_dir).resolve() / "attachments")
        elif not db_path or db_path == ":memory:":
            self._storage_dir = None
        else:
            self._storage_dir = Path(db_path).resolve().parent / "photos" / "attachments"
        self._legacy_storage_dir: Optional[Path] = (
            None
            if not db_path or db_path == ":memory:"
            else Path(db_path).resolve().parent / "attachments_store"
        )

    def _store_attachment_bytes(self, attachment_id: str, safe_ext: str, file_bytes: bytes) -> None:
        if not file_bytes:
            return
        media_type = self._EXT_TO_MEDIA_TYPE.get(safe_ext, "application/octet-stream")
        if self._storage_dir is None:
            self._memory_blobs[attachment_id] = (file_bytes, media_type)
            return
        self._storage_dir.mkdir(parents=True, exist_ok=True)
        target = (self._storage_dir / f"{attachment_id}.{safe_ext}").resolve()
        if target.parent != self._storage_dir.resolve():
            raise AuthServiceError(400, "INVALID_ATTACHMENT_ID", "Invalid attachment storage path")
        target.write_bytes(file_bytes)

    def _load_attachment_bytes(self, attachment_id: str) -> Optional[tuple[bytes, str, str]]:
        if attachment_id in self._memory_blobs:
            data, media_type = self._memory_blobs[attachment_id]
            ext = next((k for k, v in self._EXT_TO_MEDIA_TYPE.items() if v == media_type), "jpg")
            return data, media_type, f"{attachment_id}.{ext}"
        for search_dir in (self._storage_dir, self._legacy_storage_dir):
            if search_dir is not None and search_dir.exists():
                resolved_dir = search_dir.resolve()
                for ext, media_type in self._EXT_TO_MEDIA_TYPE.items():
                    candidate = (resolved_dir / f"{attachment_id}.{ext}").resolve()
                    if candidate.parent == resolved_dir and candidate.is_file():
                        return candidate.read_bytes(), media_type, candidate.name
        return None

    # --- Role & Scope Helpers ---

    @staticmethod
    def _is_external_role(role: str) -> bool:
        return role in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}

    @staticmethod
    def _detect_allowed_image_ext(file_bytes: bytes) -> Optional[str]:
        if file_bytes.startswith(b"\xff\xd8\xff"):
            return "jpg"
        if file_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
            return "png"
        if len(file_bytes) >= 12 and file_bytes[:4] == b"RIFF" and file_bytes[8:12] == b"WEBP":
            return "webp"
        if len(file_bytes) >= 12 and file_bytes[4:8] == b"ftyp":
            return "mp4"
        if len(file_bytes) >= 4 and file_bytes[:4] == b"\x1a\x45\xdf\xa3":
            return "webm"
        return None

    def _enforce_asset_scope_for_actor(
        self,
        asset_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
    ) -> None:
        if self._is_external_role(actor_role):
            if not scoped_asset_id or scoped_asset_id != asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped {actor_role} session is restricted to {scoped_asset_id} and cannot access {asset_id}",
                )

    # --- A. Job Image Sharing / Photo Attachments ---

    def upload_chat_attachment(
        self,
        *,
        idempotency_key: str,
        asset_id: str,
        actor_id: str,
        actor_role: str,
        actor_name: str,
        scoped_asset_id: Optional[str],
        photo_tag: PhotoTag = PhotoTag.GENERAL,
        caption: str = "",
        visibility: AttachmentVisibility = AttachmentVisibility.SHARED_ASSET_THREAD,
        job_card_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        local_file_uri: Optional[str] = None,
        compressed_file_uri: Optional[str] = None,
        captured_at_device: Optional[datetime] = None,
        monotonic_elapsed_ms: int = 0,
        file_bytes: bytes = b"",
        filename: str = "photo.jpg",
    ) -> dict[str, Any]:
        self._enforce_asset_scope_for_actor(asset_id, actor_role, scoped_asset_id)

        # Operators / Client_Signers cannot create Internal_Ops_Only records
        effective_visibility = visibility
        if self._is_external_role(actor_role):
            effective_visibility = AttachmentVisibility.SHARED_ASSET_THREAD

        server_now = ensure_utc(self.auth.now())
        captured_at = ensure_utc(captured_at_device) if captured_at_device else server_now

        max_bytes = self.auth.config.max_upload_bytes
        if len(file_bytes) > max_bytes:
            raise AuthServiceError(
                413,
                "ATTACHMENT_TOO_LARGE",
                f"Attachment exceeds maximum allowed size of {max_bytes} bytes",
            )

        if file_bytes:
            safe_ext = self._detect_allowed_image_ext(file_bytes)
            if safe_ext is None:
                raise AuthServiceError(
                    400,
                    "INVALID_ATTACHMENT_TYPE",
                    "Only JPEG, PNG, WebP images and MP4/WebM video clips are permitted",
                )
        else:
            lowered_name = (filename or "").lower()
            safe_ext = "mp4" if lowered_name.endswith(".mp4") else ("webm" if lowered_name.endswith(".webm") else "jpg")

        sha256_hash = hashlib.sha256(file_bytes).hexdigest() if file_bytes else None
        file_size_bytes = len(file_bytes)
        attachment_id = f"att-{uuid.uuid4().hex[:12]}"
        content_path = f"/api/ops/chat/attachments/{attachment_id}/content"
        public_base = (getattr(self.auth.config, "public_base_url", "") or "").strip().rstrip("/")
        remote_url = f"{public_base}{content_path}" if public_base else content_path
        thumbnail_url = remote_url

        stored_attachment, is_duplicate = self.db.create_job_attachment_idempotent(
            {
                "attachment_id": attachment_id,
                "idempotency_key": idempotency_key,
                "asset_id": asset_id,
                "job_card_id": job_card_id,
                "chat_message_id": None,
                "uploaded_by_id": actor_id,
                "uploaded_by_role": actor_role,
                "photo_tag": photo_tag.value,
                "caption": caption,
                "local_file_uri": local_file_uri,
                "compressed_file_uri": compressed_file_uri or local_file_uri,
                "remote_url": remote_url,
                "thumbnail_url": thumbnail_url,
                "file_size_bytes": file_size_bytes,
                "sha256_hash": sha256_hash,
                "visibility": effective_visibility.value,
                "captured_at_device": captured_at,
                "monotonic_elapsed_ms": monotonic_elapsed_ms,
                "server_received_at": server_now,
                "upload_status": "Synced",
            }
        )

        if file_bytes and not is_duplicate:
            self._store_attachment_bytes(stored_attachment["attachment_id"], safe_ext, file_bytes)

        # Map actor role to chat sender identity
        if actor_role == "Admin":
            sender_type, badge = ChatSenderType.HUMAN_ADMIN, "Admin"
        elif actor_role == SubjectType.INVENTORY_MANAGER.value:
            sender_type, badge = ChatSenderType.HUMAN_INVENTORY_MANAGER, "Inventory"
        elif actor_role == SubjectType.TECHNICIAN.value:
            sender_type, badge = ChatSenderType.HUMAN_TECH, "Tech"
        else:
            sender_type, badge = ChatSenderType.HUMAN_OPERATOR, "Operator"

        tag_label = photo_tag.value.replace("_", " ")
        is_video = safe_ext in {"mp4", "webm"}
        media_type = self._EXT_TO_MEDIA_TYPE.get(safe_ext, "image/jpeg")
        default_body = f"Attached {tag_label} video clip" if is_video else f"Attached {tag_label} photo"
        body_text = caption.strip() if caption.strip() else default_body
        chat_msg, _ = self.chat.emit_structured_chat_card(
            asset_id=asset_id,
            job_card_id=job_card_id,
            parent_message_id=parent_message_id,
            message_kind=ChatMessageKind.PHOTO_NOTE,
            sender_type=sender_type,
            sender_id=actor_id,
            sender_name=actor_name,
            sender_role_badge=badge,
            body_text=body_text,
            attachment_url=stored_attachment["remote_url"],
            attachment_local_uri=stored_attachment["local_file_uri"],
            structured_payload={
                "attachment_id": stored_attachment["attachment_id"],
                "photo_tag": stored_attachment["photo_tag"],
                "media_type": media_type,
                "visibility": stored_attachment["visibility"],
                "thumbnail_url": stored_attachment["thumbnail_url"],
                "remote_url": stored_attachment["remote_url"],
                "file_size_bytes": stored_attachment["file_size_bytes"],
                "sha256_hash": stored_attachment["sha256_hash"],
                "caption": stored_attachment["caption"],
            },
            occurred_at=captured_at,
            monotonic_elapsed_ms=monotonic_elapsed_ms,
            idempotency_key=f"att-msg-{idempotency_key}",
        )
        if not stored_attachment.get("chat_message_id"):
            self.db.attach_chat_message_to_attachment(
                stored_attachment["attachment_id"],
                chat_msg["message_id"],
            )
            stored_attachment = self.db.get_job_attachment(stored_attachment["attachment_id"]) or stored_attachment

        return {
            "attachment": stored_attachment,
            "chat_message": chat_msg,
            "duplicate": is_duplicate,
            "server_time_utc": server_now.isoformat(),
        }

    def list_attachments(
        self,
        *,
        actor_role: str,
        scoped_asset_id: Optional[str],
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        photo_tag: Optional[str] = None,
    ) -> dict[str, Any]:
        is_external = self._is_external_role(actor_role)
        target_asset_id = asset_id
        if is_external:
            if not scoped_asset_id:
                raise AuthServiceError(403, "ASSET_SCOPE_VIOLATION", "Missing scoped_asset_id")
            if target_asset_id and target_asset_id != scoped_asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped {actor_role} session cannot view attachments for {target_asset_id}",
                )
            target_asset_id = scoped_asset_id

        attachments = self.db.list_job_attachments(
            asset_id=target_asset_id,
            job_card_id=job_card_id,
            photo_tag=photo_tag,
            include_internal=(not is_external),
        )
        return {
            "attachments": attachments,
            "count": len(attachments),
            "include_internal": not is_external,
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def get_attachment_content(
        self,
        *,
        attachment_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
    ) -> tuple[bytes, str, str]:
        attachment = self.db.get_job_attachment(attachment_id)
        if not attachment:
            raise AuthServiceError(404, "ATTACHMENT_NOT_FOUND", f"Attachment {attachment_id} not found")
        self._enforce_asset_scope_for_actor(attachment["asset_id"], actor_role, scoped_asset_id)
        if self._is_external_role(actor_role) and attachment.get("visibility") == AttachmentVisibility.INTERNAL_OPS_ONLY.value:
            raise AuthServiceError(
                403,
                "ATTACHMENT_FORBIDDEN",
                "External sessions cannot access Internal_Ops_Only attachments",
            )
        loaded = self._load_attachment_bytes(attachment_id)
        if loaded is None:
            raise AuthServiceError(
                404,
                "ATTACHMENT_CONTENT_NOT_FOUND",
                f"No stored binary content found for attachment {attachment_id}",
            )
        return loaded

    # --- B. Product / Parts Requests to Inventory Manager ---

    def create_inventory_request(
        self,
        req: CreateInventoryPartRequest,
        *,
        actor_id: str,
        actor_role: str,
        actor_name: str,
    ) -> dict[str, Any]:
        if actor_role not in {SubjectType.TECHNICIAN.value, "Admin", SubjectType.INVENTORY_MANAGER.value}:
            raise AuthServiceError(
                403,
                "INVENTORY_REQUEST_FORBIDDEN",
                f"Role '{actor_role}' cannot create inventory part requests",
            )

        server_now = ensure_utc(self.auth.now())
        created_at = ensure_utc(req.created_at_device) if req.created_at_device else server_now
        request_id = f"invreq-{uuid.uuid4().hex[:10]}"

        line_records: list[dict[str, Any]] = []
        for idx, line in enumerate(req.lines):
            line_records.append(
                {
                    "line_id": line.line_id or f"line-{uuid.uuid4().hex[:8]}-{idx + 1}",
                    "erpnext_item_code": line.erpnext_item_code,
                    "item_name": line.item_name,
                    "requested_qty": line.requested_qty,
                    "approved_qty": None,
                    "uom": line.uom,
                    "warehouse": line.warehouse or "Main Depot - PURV",
                    "unit_rate_hint": line.unit_rate_hint,
                    "is_custom_unlisted_item": line.is_custom_unlisted_item or not bool(line.erpnext_item_code),
                    "coverage_hint": line.coverage_hint.value,
                    "substituted_item_code": None,
                    "substitution_note": "",
                }
            )

        stored_req, is_duplicate = self.db.create_inventory_request_idempotent(
            {
                "request_id": request_id,
                "idempotency_key": req.idempotency_key,
                "job_card_id": req.job_card_id,
                "asset_id": req.asset_id,
                "chat_message_id": None,
                "requested_by_tech_id": actor_id,
                "requested_by_name": actor_name,
                "urgency": req.urgency.value,
                "fulfillment_mode": req.fulfillment_mode.value,
                "notes": req.notes,
                "reference_photo_ids": req.reference_photo_ids,
                "status": InventoryRequestStatus.PENDING_INVENTORY_APPROVAL.value,
                "created_at_device": created_at,
                "server_received_at": server_now,
            },
            line_records,
        )

        # Post actionable INVENTORY_REQUEST_CARD into Job Card chat thread (idempotent by idempotency_key)
        lines_summary = ", ".join(
            f"{l['item_name']} ×{l['requested_qty']:g} {l['uom']}" for l in stored_req["lines"]
        )
        sender_type = (
            ChatSenderType.HUMAN_ADMIN
            if actor_role == "Admin"
            else (
                ChatSenderType.HUMAN_INVENTORY_MANAGER
                if actor_role == SubjectType.INVENTORY_MANAGER.value
                else ChatSenderType.HUMAN_TECH
            )
        )
        sender_badge = (
            "Admin"
            if actor_role == "Admin"
            else ("Inventory" if actor_role == SubjectType.INVENTORY_MANAGER.value else "Tech")
        )
        chat_msg, _ = self.chat.emit_structured_chat_card(
            asset_id=stored_req["asset_id"],
            job_card_id=stored_req["job_card_id"],
            message_kind=ChatMessageKind.INVENTORY_REQUEST_CARD,
            sender_type=sender_type,
            sender_id=actor_id,
            sender_name=actor_name,
            sender_role_badge=sender_badge,
            body_text=f"Parts Requested ({stored_req['urgency'].replace('_', ' ')}): {lines_summary}",
            structured_payload=self._build_inventory_card_payload(stored_req),
            occurred_at=created_at,
            idempotency_key=f"invreq-card-{stored_req['idempotency_key']}",
            increment_alert_badge=(stored_req["urgency"] == InventoryRequestUrgency.IMMEDIATE_ON_SITE.value),
        )
        if not stored_req.get("chat_message_id"):
            self.db.attach_chat_message_to_inventory_request(
                stored_req["request_id"],
                chat_msg["message_id"],
            )
            stored_req = self.db.get_inventory_request(stored_req["request_id"]) or stored_req

        notification: Optional[dict[str, Any]] = None
        if not is_duplicate:
            notification = self.db.create_inventory_manager_notification(
                {
                    "notification_id": f"invnot-{uuid.uuid4().hex[:10]}",
                    "request_id": stored_req["request_id"],
                    "asset_id": stored_req["asset_id"],
                    "job_card_id": stored_req["job_card_id"],
                    "recipient_role": SubjectType.INVENTORY_MANAGER.value,
                    "title": f"Parts Request {stored_req['request_id']} ({stored_req['urgency'].replace('_', ' ')})",
                    "summary": f"{actor_name} requested {lines_summary} for Job {stored_req['job_card_id']}",
                    "status": "UNREAD",
                    "created_at": server_now,
                }
            )

        return {
            "request": stored_req,
            "chat_message": chat_msg,
            "notification": notification,
            "duplicate": is_duplicate,
            "server_time_utc": server_now.isoformat(),
        }

    def list_inventory_requests(
        self,
        *,
        actor_role: str,
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        status: Optional[str] = None,
    ) -> dict[str, Any]:
        if self._is_external_role(actor_role):
            raise AuthServiceError(
                403,
                "INVENTORY_REQUEST_FORBIDDEN",
                f"Role '{actor_role}' cannot view internal inventory requests",
            )
        items = self.db.list_inventory_requests(
            asset_id=asset_id,
            job_card_id=job_card_id,
            status=status,
        )
        return {
            "requests": items,
            "count": len(items),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def decide_inventory_request(
        self,
        request_id: str,
        decision: InventoryDecisionRequest,
        *,
        reviewer_id: str,
        reviewer_role: str,
        reviewer_name: str,
    ) -> dict[str, Any]:
        if reviewer_role not in {SubjectType.INVENTORY_MANAGER.value, "Admin"}:
            raise AuthServiceError(
                403,
                "INVENTORY_APPROVAL_FORBIDDEN",
                f"Only Inventory_Manager or Admin can approve/reject inventory requests (got '{reviewer_role}')",
            )

        existing = self.db.get_inventory_request(request_id)
        if not existing:
            raise AuthServiceError(404, "INVENTORY_REQUEST_NOT_FOUND", f"Inventory request {request_id} not found")

        server_now = ensure_utc(self.auth.now())
        decision_map = {ld.line_id: ld for ld in decision.line_decisions}
        line_updates: list[dict[str, Any]] = []

        for line in existing["lines"]:
            ld = decision_map.get(line["line_id"])
            approved_qty: Optional[float] = line["approved_qty"]
            warehouse = (ld.warehouse if ld and ld.warehouse else None) or decision.warehouse or line.get("warehouse") or "Main Depot - PURV"
            substituted_code = ld.substituted_item_code if ld and ld.substituted_item_code else line.get("substituted_item_code")
            substitution_note = (
                ld.substitution_note
                if ld and ld.substitution_note is not None
                else line.get("substitution_note", "")
            )

            if decision.action == InventoryDecisionAction.REJECT:
                approved_qty = 0.0
            elif ld and ld.approved_qty is not None:
                approved_qty = ld.approved_qty
            elif decision.action == InventoryDecisionAction.APPROVE and approved_qty is None:
                approved_qty = float(line["requested_qty"])
            elif decision.action in {
                InventoryDecisionAction.READY_FOR_PICKUP,
                InventoryDecisionAction.DISPATCHED,
                InventoryDecisionAction.FULFILLED_ON_JOB,
            } and approved_qty is None:
                approved_qty = float(line["requested_qty"])

            line_updates.append(
                {
                    "line_id": line["line_id"],
                    "approved_qty": approved_qty,
                    "warehouse": warehouse,
                    "substituted_item_code": substituted_code,
                    "substitution_note": substitution_note,
                }
            )

        status_map = {
            InventoryDecisionAction.APPROVE: InventoryRequestStatus.APPROVED.value,
            InventoryDecisionAction.PARTIALLY_APPROVE: InventoryRequestStatus.PARTIALLY_APPROVED.value,
            InventoryDecisionAction.READY_FOR_PICKUP: InventoryRequestStatus.READY_FOR_PICKUP.value,
            InventoryDecisionAction.DISPATCHED: InventoryRequestStatus.DISPATCHED.value,
            InventoryDecisionAction.FULFILLED_ON_JOB: InventoryRequestStatus.FULFILLED_ON_JOB.value,
            InventoryDecisionAction.REJECT: InventoryRequestStatus.REJECTED.value,
        }
        new_status = status_map[decision.action]

        # First persist line updates & review status
        updated = self.db.update_inventory_request_decision(
            request_id=request_id,
            status=new_status,
            reviewed_by=reviewer_id,
            reviewed_at=server_now,
            review_notes=decision.review_notes,
            line_updates=line_updates,
        )
        assert updated is not None

        # Create/retrieve idempotent ERPNext Material Request on approval or fulfillment
        erpnext_mr: Optional[dict[str, Any]] = self.db.get_erpnext_material_request_for_request(request_id)
        erpnext_mr_duplicate = erpnext_mr is not None

        if (
            decision.create_erpnext_material_request
            and new_status in APPROVED_CARRYOVER_STATUSES
        ):
            mr_items = []
            default_warehouse = decision.warehouse or "Main Depot - PURV"
            for line in updated["lines"]:
                eff_qty = float(line["approved_qty"] or 0.0)
                eff_code = line.get("substituted_item_code") or line.get("erpnext_item_code")
                if eff_qty > 0 and eff_code:
                    mr_items.append(
                        {
                            "item_code": eff_code,
                            "item_name": line["item_name"],
                            "qty": eff_qty,
                            "uom": line["uom"],
                            "warehouse": line.get("warehouse") or default_warehouse,
                            "description": line.get("substitution_note") or f"Job Card {updated['job_card_id']} ({updated['asset_id']})",
                        }
                    )

            if mr_items and erpnext_mr is None:
                mr_type = (
                    "Material Transfer"
                    if updated["fulfillment_mode"] == InventoryFulfillmentMode.SITE_DISPATCH.value
                    else "Material Issue"
                )
                mr_id = f"MR-PURV-{uuid.uuid4().hex[:8].upper()}"
                mr_payload = {
                    "doctype": "Material Request",
                    "material_request_type": mr_type,
                    "custom_purveyor_request_id": updated["request_id"],
                    "custom_purveyor_job_card_id": updated["job_card_id"],
                    "custom_purveyor_asset_id": updated["asset_id"],
                    "set_warehouse": default_warehouse,
                    "items": mr_items,
                }
                erpnext_mr, erpnext_mr_duplicate = self.db.create_erpnext_material_request_idempotent(
                    {
                        "material_request_id": mr_id,
                        "request_id": updated["request_id"],
                        "job_card_id": updated["job_card_id"],
                        "asset_id": updated["asset_id"],
                        "material_request_type": mr_type,
                        "set_warehouse": default_warehouse,
                        "docstatus": 1,
                        "payload": mr_payload,
                        "server_created_at": server_now,
                    }
                )
                if not erpnext_mr_duplicate and self.frappe_sync.auto_push_enabled:
                    push_res = self.frappe_sync.push_doctype_detailed("Material Request", mr_payload)
                    if push_res.get("ok"):
                        self.db.mark_erpnext_material_request_synced(
                            erpnext_mr["material_request_id"],
                            erpnext_doc_name=push_res.get("erpnext_name"),
                        )
                        erpnext_mr = self.db.get_erpnext_material_request_for_request(request_id) or erpnext_mr
                updated = self.db.update_inventory_request_decision(
                    request_id=request_id,
                    status=new_status,
                    reviewed_by=reviewer_id,
                    reviewed_at=server_now,
                    review_notes=decision.review_notes,
                    line_updates=[],
                    erpnext_material_request_id=erpnext_mr["material_request_id"],
                )
                assert updated is not None

        # Post updated INVENTORY_REQUEST_CARD into the Job Card chat thread
        sender_type = (
            ChatSenderType.HUMAN_ADMIN
            if reviewer_role == "Admin"
            else ChatSenderType.HUMAN_INVENTORY_MANAGER
        )
        sender_badge = "Admin" if reviewer_role == "Admin" else "Inventory"
        mr_suffix = (
            f" • ERPNext {updated['erpnext_material_request_id']}"
            if updated.get("erpnext_material_request_id")
            else ""
        )
        note_suffix = f" — {decision.review_notes}" if decision.review_notes else ""
        body_text = (
            f"Inventory Update [{new_status.replace('_', ' ')}] for {updated['request_id']}"
            f"{mr_suffix}{note_suffix}"
        )
        decision_idem = (
            decision.decision_idempotency_key
            or f"invdec-{request_id}-{new_status}-{uuid.uuid4().hex[:8]}"
        )
        chat_msg, _ = self.chat.emit_structured_chat_card(
            asset_id=updated["asset_id"],
            job_card_id=updated["job_card_id"],
            parent_message_id=updated.get("chat_message_id"),
            message_kind=ChatMessageKind.INVENTORY_REQUEST_CARD,
            sender_type=sender_type,
            sender_id=reviewer_id,
            sender_name=reviewer_name,
            sender_role_badge=sender_badge,
            body_text=body_text,
            structured_payload=self._build_inventory_card_payload(updated),
            occurred_at=server_now,
            idempotency_key=decision_idem,
            increment_alert_badge=False,
        )

        return {
            "request": updated,
            "erpnext_material_request": erpnext_mr,
            "erpnext_material_request_duplicate": erpnext_mr_duplicate,
            "chat_message": chat_msg,
            "server_time_utc": server_now.isoformat(),
        }

    # --- C. One-Tap Carry-Over to Job Card Parts Used ---

    def get_approved_parts_for_job_card(
        self,
        job_card_id: str,
        *,
        actor_role: str,
    ) -> dict[str, Any]:
        if self._is_external_role(actor_role):
            raise AuthServiceError(
                403,
                "INVENTORY_REQUEST_FORBIDDEN",
                f"Role '{actor_role}' cannot access approved billing parts",
            )
        requests = self.db.list_inventory_requests(job_card_id=job_card_id)
        approved_parts: list[dict[str, Any]] = []
        for req in requests:
            if req["status"] not in APPROVED_CARRYOVER_STATUSES:
                continue
            for line in req["lines"]:
                eff_qty = float(line["approved_qty"] or 0.0)
                if eff_qty <= 0.0:
                    continue
                eff_code = line.get("substituted_item_code") or line.get("erpnext_item_code") or f"CUSTOM-{line['line_id']}"
                approved_parts.append(
                    {
                        "source_request_id": req["request_id"],
                        "source_line_id": line["line_id"],
                        "request_status": req["status"],
                        "erpnext_material_request_id": req.get("erpnext_material_request_id"),
                        "item_code": eff_code,
                        "item_name": line["item_name"],
                        "qty": eff_qty,
                        "uom": line["uom"],
                        "warehouse": line.get("warehouse") or "Main Depot - PURV",
                        "unit_rate": float(line.get("unit_rate_hint", 0.0)),
                        "coverage_status": line.get("coverage_hint", "Billable"),
                        "substitution_note": line.get("substitution_note", ""),
                    }
                )
        return {
            "job_card_id": job_card_id,
            "approved_parts": approved_parts,
            "count": len(approved_parts),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    @staticmethod
    def _build_inventory_card_payload(req: dict[str, Any]) -> dict[str, Any]:
        return {
            "request_id": req["request_id"],
            "job_card_id": req["job_card_id"],
            "asset_id": req["asset_id"],
            "status": req["status"],
            "urgency": req["urgency"],
            "fulfillment_mode": req["fulfillment_mode"],
            "notes": req.get("notes", ""),
            "review_notes": req.get("review_notes", ""),
            "reviewed_by_inventory_manager_id": req.get("reviewed_by_inventory_manager_id"),
            "erpnext_material_request_id": req.get("erpnext_material_request_id"),
            "reference_photo_ids": req.get("reference_photo_ids", []),
            "lines": [
                {
                    "line_id": l["line_id"],
                    "erpnext_item_code": l.get("erpnext_item_code"),
                    "substituted_item_code": l.get("substituted_item_code"),
                    "item_name": l["item_name"],
                    "requested_qty": l["requested_qty"],
                    "approved_qty": l.get("approved_qty"),
                    "uom": l["uom"],
                    "warehouse": l.get("warehouse"),
                    "unit_rate_hint": l.get("unit_rate_hint", 0.0),
                    "coverage_hint": l.get("coverage_hint", "Billable"),
                    "substitution_note": l.get("substitution_note", ""),
                }
                for l in req.get("lines", [])
            ],
        }
