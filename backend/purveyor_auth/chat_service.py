"""Asset & Job Card Chat Layer — Operator, Engine Program & Tech/Admin Sync."""

from __future__ import annotations

import copy
from datetime import datetime
from enum import Enum
import re
from typing import Any, Optional
import uuid

from pydantic import BaseModel, Field

from .database import PurveyorDatabase
from .geo import evaluate_geofence
from .models import LocationSample, SubjectType
from .pricing_policy import redact_chat_message_for_technician, scrub_all_pricing_text
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc, evaluate_clock_skew


class ChatSenderType(str, Enum):
    HUMAN_TECH = "HUMAN_TECH"
    HUMAN_OPERATOR = "HUMAN_OPERATOR"
    HUMAN_ADMIN = "HUMAN_ADMIN"
    HUMAN_INVENTORY_MANAGER = "HUMAN_INVENTORY_MANAGER"
    ENGINE_PROGRAM = "ENGINE_PROGRAM"


class ChatMessageKind(str, Enum):
    TEXT = "TEXT"
    PHOTO_NOTE = "PHOTO_NOTE"
    JOB_CARD_EVENT = "JOB_CARD_EVENT"
    VOLUME_CAPTURE_CARD = "VOLUME_CAPTURE_CARD"
    BACKWASH_OR_HEAD_CARD = "BACKWASH_OR_HEAD_CARD"
    FILTER_CHANGE_ALERT = "FILTER_CHANGE_ALERT"
    FOLLOW_UP_CALL_CARD = "FOLLOW_UP_CALL_CARD"
    ANOMALY_ALERT = "ANOMALY_ALERT"
    INVENTORY_REQUEST_CARD = "INVENTORY_REQUEST_CARD"
    ASSET_COMMISSIONED_CARD = "ASSET_COMMISSIONED_CARD"
    TRAVEL_DEPARTED = "TRAVEL_DEPARTED"
    TRAVEL_ARRIVED = "TRAVEL_ARRIVED"
    TRANSPORT_COST_UPDATE = "TRANSPORT_COST_UPDATE"
    PART_ORDER_LOCKED = "PART_ORDER_LOCKED"
    ADDITIONAL_PART_APPROVED = "ADDITIONAL_PART_APPROVED"
    ADDITIONAL_PART_ARRIVED = "ADDITIONAL_PART_ARRIVED"
    WORK_DONE_LOCKED = "WORK_DONE_LOCKED"
    WORK_DONE_ORDER_REQUESTED = "WORK_DONE_ORDER_REQUESTED"
    WORK_DONE_ORDER_APPROVED = "WORK_DONE_ORDER_APPROVED"
    WORK_DONE_PHOTO_COMPLETED = "WORK_DONE_PHOTO_COMPLETED"


class ChatSyncStatus(str, Enum):
    SYNCED = "Synced"
    QUEUED_OFFLINE = "Queued_Offline"
    CLOCK_SKEW_FLAGGED = "Clock_Skew_Flagged"
    GEO_MISMATCH_FLAGGED = "Geo_Mismatch_Flagged"


ALERT_MESSAGE_KINDS = {
    ChatMessageKind.FILTER_CHANGE_ALERT,
    ChatMessageKind.FOLLOW_UP_CALL_CARD,
    ChatMessageKind.ANOMALY_ALERT,
}

# Any field matching these internal commercial / ERPNext keys is strictly stripped
# before returning chat payloads to QR-scoped Operator / Client_Signer sessions.
REDACTED_BILLING_KEYS = frozenset({
    "billable_total",
    "grand_total",
    "hourly_labor_rate",
    "unit_rate",
    "line_total",
    "time_on_site_total",
    "transport_total",
    "work_done_billable_total",
    "work_done_covered_total",
    "parts_billable_total",
    "parts_covered_total",
    "cost_breakdown",
    "billing_status",
    "erpnext_sales_invoice",
    "erpnext_sales_invoice_id",
    "erpnext_stock_entry",
    "erpnext_stock_entry_id",
    "erpnext_material_request_id",
    "material_request_id",
    "erpnext_invoice_total",
    "internal_rate",
    "internal_cost",
    "unit_rate_hint",
    "margin",
    "rate_per_km",
    "zone_flat_rate",
    "actual_receipt_cost",
    "components_total_value",
    "assembly_and_commissioning_cost",
    "total_asset_build_value",
    "valuation_rate",
    "erpnext_bom_id",
    "erpnext_asset_id",
    "transport_min_amount",
    "transport_max_amount",
    "transport_billed_amount",
    "transport_range_status",
    "total_receipts_amount",
    "receipts",
    "additional_parts_billable_total",
    "additional_parts_covered_total",
    "delivery_billable_amount",
    "delivery_rate",
    "delivery_base_fee",
    "erp_unit_price",
    "dashboard_unit_price",
    "upward_adjustment_amount",
    "consumables_erp_base_total",
    "consumables_upward_adjustment_total",
    "line_subtotal",
    "approved_unit_rate",
    "work_item_rate",
    "suggested_rate_kes",
    "suggested_rate",
    "applied_transport_rate",
    "transport_rate",
    "transport_fee",
    "transport_cost",
    "delivery_fee",
    "delivery_charge",
    "basic_rate",
    "total_billed_kes",
    "sales_invoice",
    "currency",
    "amount",
    "price",
    "fee",
    "cost",
})


class PostChatMessageRequest(BaseModel):
    idempotency_key: str = Field(..., min_length=4, max_length=128)
    channel_id: Optional[str] = None
    asset_id: Optional[str] = None
    job_card_id: Optional[str] = None
    parent_message_id: Optional[str] = None
    message_kind: ChatMessageKind = ChatMessageKind.TEXT
    body_text: str = ""
    attachment_url: Optional[str] = None
    attachment_local_uri: Optional[str] = None
    structured_payload: dict[str, Any] = Field(default_factory=dict)
    device_timestamp: Optional[datetime] = None
    monotonic_elapsed_ms: int = 0
    is_offline_queued: bool = False
    location: Optional[LocationSample] = None


class FollowUpCallReminderRequest(BaseModel):
    asset_id: str = Field(..., min_length=2)
    job_card_id: Optional[str] = None
    contact_name: str = Field(default="Site Operator")
    contact_phone: Optional[str] = None
    reason: str = Field(..., min_length=3)
    due_at_utc: Optional[datetime] = None
    assigned_to: str = Field(default="Purveyor Support Desk")
    idempotency_key: Optional[str] = None


def _channel_id_for_asset(asset_id: str) -> str:
    return f"asset-{asset_id}"


def _channel_id_for_job_card(job_card_no: str) -> str:
    return f"job-{job_card_no}"


def _slugify_channel_name(raw: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "-", raw.strip().lower()).strip("-")
    return slug or "asset-channel"


def _strip_billing_fields(obj: Any) -> Any:
    """Recursively strips ALL commercial, valuation, invoice, delivery, and transport pricing fields
    for QR-scoped Operator & Client_Signer sessions (zero-pricing policy)."""
    if isinstance(obj, dict):
        cleaned: dict[str, Any] = {}
        for k, v in obj.items():
            key_lower = str(k).lower()
            if key_lower in REDACTED_BILLING_KEYS or any(
                token in key_lower
                for token in (
                    "billable",
                    "invoice",
                    "stock_entry",
                    "material_request",
                    "labor_rate",
                    "unit_rate",
                    "unit_price",
                    "grand_total",
                    "cost_breakdown",
                    "pricing",
                    "valuation",
                    "delivery_rate",
                    "delivery_fee",
                    "transport_rate",
                    "transport_fee",
                    "transport_min",
                    "transport_max",
                    "transport_billed",
                    "transport_total",
                    "receipts_amount",
                    "suggested_rate",
                )
            ):
                continue
            cleaned[k] = _strip_billing_fields(v)
        return cleaned
    if isinstance(obj, list):
        return [_strip_billing_fields(item) for item in obj]
    return obj


class AssetChatService:
    """Slack-style Asset & Job Card Chat service enforcing role scoping & engine card emitters."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
        realtime_hub: Optional[Any] = None,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self.realtime_hub = realtime_hub

    def ensure_channel_for_asset(
        self,
        asset_id: str,
        channel_name: Optional[str] = None,
        site_name: Optional[str] = None,
        system_type: Optional[str] = None,
    ) -> dict[str, Any]:
        existing = self.db.get_chat_channel_by_asset(asset_id)
        if existing and not (channel_name or site_name or system_type):
            return existing

        qr = self.db.get_asset_qr_by_asset_id(asset_id)
        jcs = self.db.list_job_cards(asset_id=asset_id)
        latest_jc = jcs[0] if jcs else None

        resolved_site = (
            site_name
            or (existing["site_name"] if existing else "")
            or (latest_jc.get("site_name") if latest_jc else "")
            or (qr.get("site_name") if qr else "")
            or asset_id
        )
        resolved_system = (
            system_type
            or (existing["system_type"] if existing else "")
            or (latest_jc.get("system_type") if latest_jc else "")
            or "RO Plant"
        )
        resolved_name = (
            channel_name
            or (existing["channel_name"] if existing else "")
            or _slugify_channel_name(asset_id)
        )
        now = ensure_utc(self.auth.now())
        return self.db.upsert_chat_channel(
            {
                "channel_id": _channel_id_for_asset(asset_id),
                "channel_scope": "ASSET",
                "asset_id": asset_id,
                "job_card_id": None,
                "job_card_no": None,
                "channel_name": resolved_name,
                "site_name": resolved_site,
                "system_type": resolved_system,
                "assigned_members": existing.get("assigned_members", []) if existing else [],
                "last_message_at": existing["last_message_at"] if existing else None,
                "unread_alert_count": existing["unread_alert_count"] if existing else 0,
                "created_at": existing["created_at"] if existing else now,
                "updated_at": now,
            }
        )

    def ensure_channel_for_job_card(
        self,
        *,
        job_card_id: str,
        job_card_no: str,
        assigned_members: Optional[list[str]] = None,
        site_name: Optional[str] = None,
        system_type: Optional[str] = None,
    ) -> dict[str, Any]:
        """Creates or updates a standalone `#job-<job_card_no>` channel (`channel_scope='JOB_CARD'`)
        when a Job Card is created without an `asset_id`."""
        channel_id = _channel_id_for_job_card(job_card_no)
        existing = self.db.get_chat_channel(channel_id) or self.db.get_chat_channel_by_job_card(job_card_id)
        now = ensure_utc(self.auth.now())
        merged_members: list[str] = []
        for m in (existing.get("assigned_members", []) if existing else []):
            if m and m not in merged_members:
                merged_members.append(m)
        for m in (assigned_members or []):
            if m and m not in merged_members:
                merged_members.append(m)
        if "admin" not in merged_members:
            merged_members.append("admin")

        return self.db.upsert_chat_channel(
            {
                "channel_id": existing["channel_id"] if existing else channel_id,
                "channel_scope": "JOB_CARD",
                "asset_id": None,
                "job_card_id": job_card_id,
                "job_card_no": job_card_no,
                "channel_name": f"job-{_slugify_channel_name(job_card_no)}",
                "site_name": site_name or (existing["site_name"] if existing else ""),
                "system_type": system_type or (existing["system_type"] if existing else "Field Service"),
                "assigned_members": merged_members,
                "last_message_at": existing["last_message_at"] if existing else None,
                "unread_alert_count": existing["unread_alert_count"] if existing else 0,
                "created_at": existing["created_at"] if existing else now,
                "updated_at": now,
            }
        )

    def _is_scoped_external_role(self, session: Optional[dict[str, Any]], is_admin: bool) -> bool:
        if is_admin or not session:
            return False
        return session.get("role") in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}

    def _is_technician_role(self, session: Optional[dict[str, Any]], is_admin: bool) -> bool:
        if is_admin or not session:
            return False
        return session.get("role") == SubjectType.TECHNICIAN.value

    def _enforce_asset_access(
        self,
        asset_id: Optional[str],
        session: Optional[dict[str, Any]],
        is_admin: bool,
    ) -> None:
        if is_admin:
            return
        if not session:
            raise AuthServiceError(401, "UNAUTHORIZED", "Authentication required")
        if self._is_scoped_external_role(session, is_admin=False):
            scoped = session.get("scoped_asset_id")
            if not asset_id or not scoped or scoped != asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped session is restricted to asset {scoped} and cannot access {asset_id or 'standalone job channel'}",
                )

    def _broadcast_channel_message(
        self,
        stored: dict[str, Any],
        channel: dict[str, Any],
    ) -> None:
        if self.realtime_hub is None:
            return
        from .realtime import RealtimeEventType

        target_techs = [
            m for m in (channel.get("assigned_members") or []) if m and m != "admin"
        ]
        self.realtime_hub.publish(
            event_type=RealtimeEventType.CHANNEL_MESSAGE_CREATED,
            job_card_id=stored.get("job_card_id") or channel.get("job_card_id"),
            asset_id=stored.get("asset_id") or channel.get("asset_id"),
            channel_id=channel["channel_id"],
            target_technicians=target_techs,
            payload={
                "channel": channel,
                "message": stored,
            },
        )

    def _redact_message_for_viewer(
        self,
        msg: dict[str, Any],
        is_scoped_external: bool,
        is_technician: bool = False,
    ) -> dict[str, Any]:
        if is_scoped_external:
            redacted = copy.deepcopy(msg)
            raw_payload = msg.get("structured_payload") or {}
            clean_payload = _strip_billing_fields(raw_payload)
            redacted["structured_payload"] = clean_payload
            kind = str(redacted.get("message_kind") or "")
            sender_type = str(redacted.get("sender_type") or "")

            if kind == ChatMessageKind.TRANSPORT_COST_UPDATE.value:
                # Zero-pricing policy: never expose receipt photos, KES totals, or approved KES ranges
                redacted["attachment_url"] = None
                redacted["attachment_local_uri"] = None
                receipt_count = int(clean_payload.get("receipt_count") or 0) if isinstance(clean_payload, dict) else 0
                redacted["body_text"] = (
                    f"Transport receipts updated ({receipt_count} item(s) recorded)."
                    if receipt_count > 0
                    else "Transport receipts updated."
                )
            elif kind != ChatMessageKind.TEXT.value or sender_type == ChatSenderType.ENGINE_PROGRAM.value:
                redacted["body_text"] = scrub_all_pricing_text(str(redacted.get("body_text", "")))
            return redacted
        if is_technician:
            return redact_chat_message_for_technician(msg)
        return msg

    def list_channels(
        self,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        now_iso = ensure_utc(self.auth.now()).isoformat()
        if self._is_scoped_external_role(session, is_admin):
            scoped_asset = session["scoped_asset_id"]  # type: ignore[index]
            ch = self.ensure_channel_for_asset(scoped_asset)
            return {
                "channels": [ch],
                "viewer_role": session["role"],  # type: ignore[index]
                "scoped_asset_id": scoped_asset,
                "server_time_utc": now_iso,
            }

        # Admin / Technician sees all channels across known assets
        for known_asset in self.db.list_known_asset_ids():
            self.ensure_channel_for_asset(known_asset)

        channels = self.db.list_chat_channels()
        return {
            "channels": channels,
            "viewer_role": "Admin" if is_admin else (session.get("role") if session else "Technician"),
            "scoped_asset_id": None,
            "server_time_utc": now_iso,
        }

    def list_messages(
        self,
        channel_id: str,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
        job_card_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        before: Optional[str] = None,
        limit: int = 100,
    ) -> dict[str, Any]:
        channel = self.db.get_chat_channel(channel_id)
        if not channel:
            # Support channel_id formatted as "asset-<asset_id>" even before first message
            if channel_id.startswith("asset-"):
                candidate_asset = channel_id.removeprefix("asset-")
                self._enforce_asset_access(candidate_asset, session, is_admin)
                channel = self.ensure_channel_for_asset(candidate_asset)
            else:
                raise AuthServiceError(404, "CHAT_CHANNEL_NOT_FOUND", f"Chat channel {channel_id} not found")

        self._enforce_asset_access(channel["asset_id"], session, is_admin)
        is_external = self._is_scoped_external_role(session, is_admin)
        is_tech = self._is_technician_role(session, is_admin)

        raw_messages = self.db.list_chat_messages(
            channel_id=channel["channel_id"],
            job_card_id=job_card_id,
            parent_message_id=parent_message_id,
            before=before,
            limit=limit,
        )
        if is_external:
            raw_messages = [
                m
                for m in raw_messages
                if str(m.get("structured_payload", {}).get("visibility", "Shared_Asset_Thread"))
                != "Internal_Ops_Only"
            ]
        messages = [
            self._redact_message_for_viewer(m, is_external, is_technician=is_tech)
            for m in raw_messages
        ]
        return {
            "channel": channel,
            "job_card_id": job_card_id,
            "messages": messages,
            "count": len(messages),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def post_message(
        self,
        req: PostChatMessageRequest,
        session: Optional[dict[str, Any]] = None,
        is_admin: bool = False,
    ) -> dict[str, Any]:
        # Resolve target channel (either #asset-<asset_id> or standalone #job-<job_card_no>)
        channel: Optional[dict[str, Any]] = None
        target_asset_id = req.asset_id
        if req.channel_id:
            channel = self.db.get_chat_channel(req.channel_id)
            if channel:
                target_asset_id = channel.get("asset_id")
            elif req.channel_id.startswith("asset-"):
                target_asset_id = req.channel_id.removeprefix("asset-")
        if not channel and not target_asset_id and session and session.get("scoped_asset_id"):
            target_asset_id = session["scoped_asset_id"]

        if channel is not None and channel.get("channel_scope") == "JOB_CARD":
            self._enforce_asset_access(None, session, is_admin)
        else:
            if not target_asset_id:
                raise AuthServiceError(400, "MISSING_ASSET_OR_CHANNEL", "Either channel_id or asset_id is required")
            self._enforce_asset_access(target_asset_id, session, is_admin)
            channel = self.ensure_channel_for_asset(target_asset_id)

        # Resolve sender identity
        if is_admin:
            sender_type = ChatSenderType.HUMAN_ADMIN
            sender_id = "admin"
            sender_name = "Purveyor Admin"
            sender_badge = "Admin"
        else:
            assert session is not None
            role = session["role"]
            if role == SubjectType.TECHNICIAN.value:
                sender_type = ChatSenderType.HUMAN_TECH
                sender_id = session["subject_id"]
                sender_name = f"Technician ({session['subject_id']})"
                sender_badge = "Tech"
            elif role == SubjectType.INVENTORY_MANAGER.value:
                sender_type = ChatSenderType.HUMAN_INVENTORY_MANAGER
                sender_id = session["subject_id"]
                sender_name = f"Inventory Manager ({session['subject_id']})"
                sender_badge = "Inventory"
            else:
                sender_type = ChatSenderType.HUMAN_OPERATOR
                sender_id = session["subject_id"]
                sender_name = f"{role} ({session['subject_id']})"
                sender_badge = "Operator"

        server_now = ensure_utc(self.auth.now())
        occurred_at = ensure_utc(req.device_timestamp) if req.device_timestamp else server_now

        # Determine sync status via server time authority & optional geofence check
        sync_status = ChatSyncStatus.SYNCED
        skew_check = evaluate_clock_skew(
            server_received_at=server_now,
            device_timestamp=occurred_at,
            threshold_seconds=self.auth.config.clock_skew_threshold_seconds,
            is_offline_queued=req.is_offline_queued,
        )
        if skew_check.clock_skew_flagged:
            sync_status = ChatSyncStatus.CLOCK_SKEW_FLAGGED
        if req.location is not None and target_asset_id:
            qr = self.db.get_asset_qr_by_asset_id(target_asset_id)
            if qr:
                geo_eval = evaluate_geofence(
                    lat=req.location.lat,
                    lng=req.location.lng,
                    accuracy_m=req.location.accuracy_m,
                    is_mock_location=req.location.is_mock_location,
                    site_lat=qr["site_lat"],
                    site_lng=qr["site_lng"],
                    geofence_radius_m=qr["geofence_radius_m"],
                    max_accuracy_m=self.auth.config.max_gps_accuracy_m,
                )
                if not geo_eval.within_geofence or geo_eval.is_mock_location:
                    sync_status = ChatSyncStatus.GEO_MISMATCH_FLAGGED

        msg_kind = req.message_kind
        if msg_kind == ChatMessageKind.TEXT and (req.attachment_url or req.attachment_local_uri):
            msg_kind = ChatMessageKind.PHOTO_NOTE

        payload = dict(req.structured_payload)
        if skew_check.clock_skew_flagged and skew_check.clock_skew_seconds is not None:
            payload["clock_skew_seconds"] = round(skew_check.clock_skew_seconds, 2)

        record = {
            "message_id": f"msg-{uuid.uuid4().hex[:12]}",
            "idempotency_key": req.idempotency_key,
            "channel_id": channel["channel_id"],
            "asset_id": target_asset_id,
            "job_card_id": req.job_card_id or channel.get("job_card_id"),
            "parent_message_id": req.parent_message_id,
            "sender_type": sender_type.value,
            "sender_id": sender_id,
            "sender_name": sender_name,
            "sender_role_badge": sender_badge,
            "message_kind": msg_kind.value,
            "body_text": req.body_text,
            "attachment_url": req.attachment_url,
            "attachment_local_uri": req.attachment_local_uri,
            "structured_payload": payload,
            "occurred_at_device": occurred_at,
            "monotonic_elapsed_ms": req.monotonic_elapsed_ms,
            "server_received_at": server_now,
            "sync_status": sync_status.value,
        }
        stored, is_duplicate = self.db.create_chat_message_idempotent(
            record,
            increment_alert_badge=(msg_kind in ALERT_MESSAGE_KINDS),
        )
        updated_channel = self.db.get_chat_channel(channel["channel_id"]) or channel
        if not is_duplicate:
            self._broadcast_channel_message(stored, updated_channel)
        is_external = self._is_scoped_external_role(session, is_admin)
        is_tech = self._is_technician_role(session, is_admin)
        return {
            "message": self._redact_message_for_viewer(stored, is_external, is_technician=is_tech),
            "channel": updated_channel,
            "duplicate": is_duplicate,
            "server_time_utc": server_now.isoformat(),
        }

    def emit_engine_chat_card(
        self,
        *,
        asset_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        job_card_no: Optional[str] = None,
        assigned_members: Optional[list[str]] = None,
        message_kind: ChatMessageKind,
        body_text: str,
        structured_payload: dict[str, Any],
        job_card_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        attachment_url: Optional[str] = None,
        occurred_at: Optional[datetime] = None,
        idempotency_key: Optional[str] = None,
        site_name: Optional[str] = None,
        system_type: Optional[str] = None,
    ) -> dict[str, Any]:
        """Internal hook called by Purveyor engines to post automated structured cards into
        `#asset-<asset_id>` or standalone `#job-<job_card_no>`."""
        if asset_id:
            channel = self.ensure_channel_for_asset(
                asset_id=asset_id,
                site_name=site_name,
                system_type=system_type,
            )
        elif channel_id and self.db.get_chat_channel(channel_id):
            channel = self.db.get_chat_channel(channel_id)  # type: ignore[assignment]
        elif job_card_id and job_card_no:
            channel = self.ensure_channel_for_job_card(
                job_card_id=job_card_id,
                job_card_no=job_card_no,
                assigned_members=assigned_members,
                site_name=site_name,
                system_type=system_type,
            )
        else:
            raise AuthServiceError(400, "MISSING_CHANNEL_TARGET", "Engine chat card requires asset_id or job_card target")

        server_now = ensure_utc(self.auth.now())
        occ = ensure_utc(occurred_at) if occurred_at else server_now
        idem_scope = asset_id or job_card_no or channel["channel_id"]
        idem = idempotency_key or f"eng-{idem_scope}-{message_kind.value}-{uuid.uuid4().hex[:10]}"

        record = {
            "message_id": f"msg-{uuid.uuid4().hex[:12]}",
            "idempotency_key": idem,
            "channel_id": channel["channel_id"],
            "asset_id": asset_id,
            "job_card_id": job_card_id,
            "parent_message_id": parent_message_id,
            "sender_type": ChatSenderType.ENGINE_PROGRAM.value,
            "sender_id": "purveyor_engine",
            "sender_name": "Purveyor Engine",
            "sender_role_badge": "Engine",
            "message_kind": message_kind.value,
            "body_text": body_text,
            "attachment_url": attachment_url,
            "attachment_local_uri": None,
            "structured_payload": structured_payload,
            "occurred_at_device": occ,
            "monotonic_elapsed_ms": 0,
            "server_received_at": server_now,
            "sync_status": ChatSyncStatus.SYNCED.value,
        }
        stored, is_duplicate = self.db.create_chat_message_idempotent(
            record,
            increment_alert_badge=(message_kind in ALERT_MESSAGE_KINDS),
        )
        if not is_duplicate:
            refreshed_channel = self.db.get_chat_channel(channel["channel_id"]) or channel
            self._broadcast_channel_message(stored, refreshed_channel)
        return stored

    def emit_follow_up_call_reminder(self, req: FollowUpCallReminderRequest) -> dict[str, Any]:
        """Emits a structured Follow-Up Call Reminder card into the asset channel."""
        due_iso = ensure_utc(req.due_at_utc).isoformat() if req.due_at_utc else ensure_utc(self.auth.now()).isoformat()
        body = (
            f"Follow-Up Call Reminder: Call {req.contact_name}"
            + (f" ({req.contact_phone})" if req.contact_phone else "")
            + f" — {req.reason}"
        )
        payload = {
            "card_title": f"Follow-Up Call Reminder: Call {req.contact_name}",
            "contact_name": req.contact_name,
            "contact_phone": req.contact_phone,
            "reason": req.reason,
            "due_at_utc": due_iso,
            "assigned_to": req.assigned_to,
            "quick_action": "LOG_FOLLOW_UP_CALL",
            "quick_action_label": "Log Call / Open Calendar",
        }
        msg = self.emit_engine_chat_card(
            asset_id=req.asset_id,
            job_card_id=req.job_card_id,
            message_kind=ChatMessageKind.FOLLOW_UP_CALL_CARD,
            body_text=body,
            structured_payload=payload,
            idempotency_key=req.idempotency_key,
        )
        return {
            "message": msg,
            "channel": self.db.get_chat_channel_by_asset(req.asset_id),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def emit_structured_chat_card(
        self,
        *,
        asset_id: str,
        message_kind: ChatMessageKind,
        sender_type: ChatSenderType,
        sender_id: str,
        sender_name: str,
        sender_role_badge: str,
        body_text: str,
        structured_payload: dict[str, Any],
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        attachment_url: Optional[str] = None,
        attachment_local_uri: Optional[str] = None,
        occurred_at: Optional[datetime] = None,
        monotonic_elapsed_ms: int = 0,
        idempotency_key: Optional[str] = None,
        increment_alert_badge: bool = False,
    ) -> tuple[dict[str, Any], bool]:
        """Posts a structured chat card or photo note with an explicit sender role."""
        channel: Optional[dict[str, Any]] = None
        if channel_id:
            channel = self.db.get_chat_channel(channel_id)
        if channel is None and job_card_id:
            jc = self.db.get_job_card_by_id(job_card_id)
            if jc and (jc.get("channel_scope") == "JOB_CARD" or not (jc.get("asset_id") or "").strip()):
                members = list(jc.get("assigned_technicians") or [])
                if jc.get("assigned_technician") and jc["assigned_technician"] not in members:
                    members.insert(0, jc["assigned_technician"])
                channel = self.ensure_channel_for_job_card(
                    job_card_id=jc["id"],
                    job_card_no=jc.get("job_card_no") or jc["id"],
                    site_name=jc.get("site_name") or jc.get("site_location") or "",
                    system_type=jc.get("system_type") or "Field Service",
                    assigned_members=members,
                )
        if channel is None:
            channel = self.ensure_channel_for_asset(asset_id=asset_id)
        server_now = ensure_utc(self.auth.now())
        occ = ensure_utc(occurred_at) if occurred_at else server_now
        idem = idempotency_key or f"card-{asset_id}-{message_kind.value}-{uuid.uuid4().hex[:10]}"
        record = {
            "message_id": f"msg-{uuid.uuid4().hex[:12]}",
            "idempotency_key": idem,
            "channel_id": channel["channel_id"],
            "asset_id": channel.get("asset_id"),
            "job_card_id": job_card_id,
            "parent_message_id": parent_message_id,
            "sender_type": sender_type.value,
            "sender_id": sender_id,
            "sender_name": sender_name,
            "sender_role_badge": sender_role_badge,
            "message_kind": message_kind.value,
            "body_text": body_text,
            "attachment_url": attachment_url,
            "attachment_local_uri": attachment_local_uri,
            "structured_payload": structured_payload,
            "occurred_at_device": occ,
            "monotonic_elapsed_ms": monotonic_elapsed_ms,
            "server_received_at": server_now,
            "sync_status": ChatSyncStatus.SYNCED.value,
        }
        stored, is_duplicate = self.db.create_chat_message_idempotent(
            record,
            increment_alert_badge=increment_alert_badge,
        )
        if not is_duplicate:
            refreshed_channel = self.db.get_chat_channel(channel["channel_id"]) or channel
            self._broadcast_channel_message(stored, refreshed_channel)
        return stored, is_duplicate

