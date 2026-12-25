"""Realtime Event Hub for Dashboard Job Card Dispatch, Checklists, Billing Rules & Chat Sync.

Supports:
1. Live WebSocket subscriptions (`/ws/realtime`) for Dashboard admins & Android technician devices.
2. Live Server-Sent Events (`/api/realtime/stream`) for web dashboard clients.
3. Durable sequence-numbered pull catch-up (`GET /api/realtime/events?since_seq=...`) for offline
   reconnect & Android WorkManager fallback sync.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
from datetime import datetime, timezone
from enum import Enum
import json
import threading
from typing import Any, Optional
import uuid

from .database import PurveyorDatabase
from .time_authority import ensure_utc


class RealtimeEventType(str, Enum):
    JOB_CARD_CREATED = "JOB_CARD_CREATED"
    JOB_CARD_ASSIGNED = "JOB_CARD_ASSIGNED"
    JOB_CARD_DELETED = "JOB_CARD_DELETED"
    CHECKLIST_UPDATED = "CHECKLIST_UPDATED"
    BILLING_RULES_UPDATED = "BILLING_RULES_UPDATED"
    CHANNEL_MESSAGE_CREATED = "CHANNEL_MESSAGE_CREATED"
    SERVICE_REQUEST_CREATED = "SERVICE_REQUEST_CREATED"
    SERVICE_REQUEST_UPDATED = "SERVICE_REQUEST_UPDATED"
    PLANT_HEALTH_UPDATED = "PLANT_HEALTH_UPDATED"


@dataclass
class _RealtimeSubscriber:
    subscriber_id: str
    loop: asyncio.AbstractEventLoop
    queue: asyncio.Queue[dict[str, Any]]
    role: str = "Admin"
    subject_id: Optional[str] = None
    channel_id: Optional[str] = None


class RealtimeEventHub:
    """Thread-safe event publisher + live fanout broker backed by `realtime_events`."""

    def __init__(self, db: PurveyorDatabase, time_provider: Any = None) -> None:
        self.db = db
        self._time_provider = time_provider
        self._lock = threading.RLock()
        self._subscribers: dict[str, _RealtimeSubscriber] = {}

    def _now(self) -> datetime:
        if self._time_provider is not None:
            return ensure_utc(self._time_provider())
        return datetime.now(timezone.utc)

    def subscribe(
        self,
        *,
        role: str = "Admin",
        subject_id: Optional[str] = None,
        channel_id: Optional[str] = None,
    ) -> _RealtimeSubscriber:
        loop = asyncio.get_running_loop()
        sub = _RealtimeSubscriber(
            subscriber_id=f"sub_{uuid.uuid4().hex[:10]}",
            loop=loop,
            queue=asyncio.Queue(maxsize=256),
            role=role,
            subject_id=subject_id,
            channel_id=channel_id,
        )
        with self._lock:
            self._subscribers[sub.subscriber_id] = sub
        return sub

    def unsubscribe(self, subscriber_id: str) -> None:
        with self._lock:
            self._subscribers.pop(subscriber_id, None)

    def subscriber_count(self) -> int:
        with self._lock:
            return len(self._subscribers)

    def publish(
        self,
        *,
        event_type: RealtimeEventType,
        payload: dict[str, Any],
        job_card_id: Optional[str] = None,
        asset_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        target_technicians: Optional[list[str]] = None,
        occurred_at: Optional[datetime] = None,
    ) -> dict[str, Any]:
        now = ensure_utc(occurred_at) if occurred_at is not None else self._now()
        event = self.db.append_realtime_event(
            event_id=f"evt_{uuid.uuid4().hex[:12]}",
            event_type=event_type.value,
            payload=payload,
            created_at=now,
            job_card_id=job_card_id,
            asset_id=asset_id,
            channel_id=channel_id,
            target_technicians=target_technicians,
        )

        with self._lock:
            subs = list(self._subscribers.values())

        targets = set(event.get("target_technicians") or [])
        for sub in subs:
            if sub.channel_id and channel_id and sub.channel_id != channel_id:
                continue
            if sub.role == "Technician" and sub.subject_id and targets and sub.subject_id not in targets:
                continue
            if sub.role in ("Operator", "Client_Signer"):
                # Operators do not receive internal dispatch/billing streams
                continue

            def _deliver(target_sub: _RealtimeSubscriber = sub, ev: dict[str, Any] = event) -> None:
                if target_sub.queue.full():
                    try:
                        target_sub.queue.get_nowait()
                    except asyncio.QueueEmpty:
                        pass
                try:
                    target_sub.queue.put_nowait(ev)
                except asyncio.QueueFull:
                    pass

            try:
                sub.loop.call_soon_threadsafe(_deliver)
            except RuntimeError:
                self.unsubscribe(sub.subscriber_id)

        return event

    def list_events(
        self,
        *,
        since_seq: int = 0,
        technician_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        limit: int = 200,
    ) -> list[dict[str, Any]]:
        return self.db.list_realtime_events(
            since_seq=since_seq,
            technician_id=technician_id,
            job_card_id=job_card_id,
            channel_id=channel_id,
            limit=limit,
        )

    def list_events_with_cursor(
        self,
        *,
        since_seq: int = 0,
        technician_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        limit: int = 200,
    ) -> tuple[list[dict[str, Any]], int]:
        return self.db.list_realtime_events_with_cursor(
            since_seq=since_seq,
            technician_id=technician_id,
            job_card_id=job_card_id,
            channel_id=channel_id,
            limit=limit,
        )

    @staticmethod
    def format_sse(event: dict[str, Any]) -> str:
        return (
            f"id: {event['event_seq']}\n"
            f"event: {event['event_type']}\n"
            f"data: {json.dumps(event)}\n\n"
        )
