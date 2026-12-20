"""End-to-End Sync Hardening Tests.

Verifies:
1. `GET /api/realtime/events` batched cursor pagination never starves or stalls when
   more than `limit` events belong to other technicians.
2. `DELETE /api/admin/job-cards/{job_card_id}` broadcasts `JOB_CARD_DELETED` to assigned
   technicians and dashboards (and survives legacy SQLite CHECK constraint migration).
3. `PartOrderService` and `TravelExpenseService` mutations broadcast `BILLING_RULES_UPDATED`
   realtime events with Technician internal-pricing redaction intact (Transport exempt).
"""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import sqlite3
import sys

from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.models import RegisterDeviceRequest
from purveyor_auth.realtime import RealtimeEventType

SITE_LAT = -1.1060
SITE_LNG = 36.6430


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_sync_env(tmp_path: Path):
    clock = MutableClock(datetime(2026, 12, 15, 9, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(
        signing_secret="sync-hardening-secret-256bit",
        database_path=str(tmp_path / "sync_hardening.db"),
        admin_api_key="sync-admin-key",
        inventory_manager_api_key="sync-inv-key",
        expose_debug_otp=True,
    )
    app = create_app(config=cfg, time_provider=clock)
    service = app.state.service
    client = TestClient(app)

    service.register_technician("tech-sync-a", "alice.s", "Alice Sync", "TechPass!26")
    service.register_device(
        RegisterDeviceRequest(
            device_id="DEV-SYNC-A",
            device_label="Pixel Sync A",
            assigned_technician="tech-sync-a",
            auto_approve=True,
        )
    )
    login = client.post(
        "/auth/technician/login",
        json={
            "username": "alice.s",
            "password": "TechPass!26",
            "device_id": "DEV-SYNC-A",
            "location": {
                "lat": SITE_LAT,
                "lng": SITE_LNG,
                "accuracy_m": 8.0,
            },
        },
    )
    assert login.status_code == 200, login.text
    tech_headers = {
        "Authorization": f"Bearer {login.json()['access_token']}",
        "X-Device-Id": "DEV-SYNC-A",
    }
    admin_headers = {"X-Admin-Key": "sync-admin-key"}
    return {
        "app": app,
        "client": client,
        "clock": clock,
        "admin_headers": admin_headers,
        "tech_headers": tech_headers,
    }


def test_realtime_events_pagination_does_not_starve_or_stall_cursor(tmp_path: Path) -> None:
    env = _setup_sync_env(tmp_path)
    hub = env["app"].state.realtime_hub
    client = env["client"]
    tech_headers = env["tech_headers"]

    # Publish 230 events targeting another technician (exceeding limit=50)
    for i in range(230):
        hub.publish(
            event_type=RealtimeEventType.JOB_CARD_ASSIGNED,
            job_card_id=f"jc-other-{i}",
            target_technicians=["tech-other"],
            payload={"index": i},
        )
    # Publish 2 events targeting our technician
    ev1 = hub.publish(
        event_type=RealtimeEventType.JOB_CARD_ASSIGNED,
        job_card_id="jc-target-1",
        target_technicians=["tech-sync-a"],
        payload={"target": 1},
    )
    ev2 = hub.publish(
        event_type=RealtimeEventType.JOB_CARD_ASSIGNED,
        job_card_id="jc-target-2",
        target_technicians=["tech-sync-a"],
        payload={"target": 2},
    )

    resp = client.get("/api/realtime/events?since_seq=0&limit=50", headers=tech_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    seqs = [e["event_seq"] for e in body["events"]]
    assert seqs == [ev1["event_seq"], ev2["event_seq"]]
    assert body["latest_seq"] == ev2["event_seq"]

    # Now publish 40 more events for another technician and confirm cursor STILL advances
    last_other_seq = ev2["event_seq"]
    for i in range(40):
        other_ev = hub.publish(
            event_type=RealtimeEventType.JOB_CARD_ASSIGNED,
            job_card_id=f"jc-other-after-{i}",
            target_technicians=["tech-other"],
            payload={"after": i},
        )
        last_other_seq = other_ev["event_seq"]

    resp2 = client.get(f"/api/realtime/events?since_seq={body['latest_seq']}&limit=50", headers=tech_headers)
    assert resp2.status_code == 200, resp2.text
    body2 = resp2.json()
    assert body2["events"] == []
    assert body2["latest_seq"] == last_other_seq


def test_delete_job_card_broadcasts_job_card_deleted_and_legacy_db_migrates(tmp_path: Path) -> None:
    # Verify legacy SQLite table without JOB_CARD_DELETED in CHECK constraint upgrades cleanly
    legacy_db_path = tmp_path / "legacy_realtime.db"
    conn = sqlite3.connect(str(legacy_db_path))
    conn.execute(
        """
        CREATE TABLE realtime_events (
            event_seq                INTEGER PRIMARY KEY AUTOINCREMENT,
            event_id                 TEXT NOT NULL UNIQUE,
            event_type               TEXT NOT NULL CHECK (
                event_type IN (
                    'JOB_CARD_CREATED',
                    'JOB_CARD_ASSIGNED',
                    'CHECKLIST_UPDATED',
                    'BILLING_RULES_UPDATED',
                    'CHANNEL_MESSAGE_CREATED'
                )
            ),
            job_card_id              TEXT NULL,
            asset_id                 TEXT NULL,
            channel_id               TEXT NULL,
            target_technicians_json  TEXT NOT NULL DEFAULT '[]',
            payload_json             TEXT NOT NULL DEFAULT '{}',
            created_at               TEXT NOT NULL
        )
        """
    )
    conn.commit()
    conn.close()

    migrated_db = PurveyorDatabase(str(legacy_db_path))
    ev = migrated_db.append_realtime_event(
        event_id="evt_legacy_del",
        event_type="JOB_CARD_DELETED",
        payload={"deleted": True, "job_card_id": "jc-old-1"},
        created_at=datetime(2026, 12, 15, 9, 0, 0, tzinfo=timezone.utc),
        job_card_id="jc-old-1",
    )
    assert ev["event_type"] == "JOB_CARD_DELETED"
    migrated_db.close()

    # Now verify end-to-end API delete broadcasts JOB_CARD_DELETED
    env = _setup_sync_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]

    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-SYNC-DEL-01",
            "client_name": "Sync Test Client",
            "site_name": "Limuru Site",
            "site_location": "Limuru",
            "system_type": "RO Plant",
            "assigned_technician": "tech-sync-a",
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    job_id = dispatch.json()["job_card"]["id"]

    del_resp = client.delete(f"/api/admin/job-cards/{job_id}", headers=admin_headers)
    assert del_resp.status_code == 200, del_resp.text
    del_body = del_resp.json()
    assert del_body["channel_scope"] == "JOB_CARD"
    assert del_body["channel_deleted"] is True
    assert del_body["channel_update_message"] is None

    # Standalone #job-<no> channel must be completely deleted (not listed anymore)
    channels_resp = client.get("/api/ops/chat/channels", headers=tech_headers)
    assert channels_resp.status_code == 200, channels_resp.text
    assert all(ch.get("channel_id") != "job-JC-SYNC-DEL-01" for ch in channels_resp.json()["channels"])

    events_resp = client.get("/api/realtime/events?since_seq=0&limit=50", headers=tech_headers)
    assert events_resp.status_code == 200, events_resp.text
    deleted_events = [e for e in events_resp.json()["events"] if e["event_type"] == "JOB_CARD_DELETED"]
    assert len(deleted_events) == 1
    assert deleted_events[0]["job_card_id"] == job_id
    assert deleted_events[0]["payload"]["deleted"] is True
    assert deleted_events[0]["payload"]["channel_deleted"] is True
    assert deleted_events[0]["payload"]["channel_scope"] == "JOB_CARD"


def test_part_order_and_travel_broadcasts_respect_technician_pricing_policy(tmp_path: Path) -> None:
    env = _setup_sync_env(tmp_path)
    client = env["client"]
    admin_headers = env["admin_headers"]
    tech_headers = env["tech_headers"]

    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-SYNC-RT-02",
            "client_name": "Rift Valley Water",
            "site_name": "Naivasha Plant",
            "site_location": "Naivasha",
            "system_type": "RO Plant",
            "assigned_technician": "tech-sync-a",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 4200.0,
                "transport_min_amount": 500.0,
                "transport_max_amount": 2500.0,
                "transport_billed_amount": 1500.0,
            },
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    job_id = dispatch.json()["job_card"]["id"]

    # Stage a baseline part with internal ERP & dashboard pricing
    stage = client.post(
        f"/api/ops/job-cards/{job_id}/part-orders/baseline",
        headers=admin_headers,
        json={
            "idempotency_key": "sync-part-base-1",
            "erpnext_item_code": "MEMB-4040",
            "item_name": "RO Membrane 4040",
            "qty": 2.0,
            "uom": "Nos",
            "erp_unit_price": 12000.0,
            "dashboard_unit_price": 15500.0,
            "is_billable": True,
            "coverage_type": "Billable",
        },
    )
    assert stage.status_code == 200, stage.text

    # Depart & add a transport receipt (exempt from technician redaction)
    depart = client.post(
        f"/api/ops/job-cards/{job_id}/travel/depart",
        headers=tech_headers,
        json={
            "idempotency_key": "sync-dep-1",
            "lat": -1.2864,
            "lng": 36.8172,
            "accuracy_m": 10.0,
            "note": "Departed workshop",
        },
    )
    assert depart.status_code == 200, depart.text

    receipt = client.post(
        f"/api/ops/job-cards/{job_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "sync-rcpt-1",
            "category": "Fuel",
            "amount": 950.0,
            "note": "Fuel top-up",
        },
    )
    assert receipt.status_code == 200, receipt.text

    admin_events = client.get("/api/realtime/events?since_seq=0&limit=100", headers=admin_headers).json()["events"]
    tech_events = client.get("/api/realtime/events?since_seq=0&limit=100", headers=tech_headers).json()["events"]

    admin_part_ev = [e for e in admin_events if e["payload"].get("part_order_action") == "BASELINE_STAGED"]
    tech_part_ev = [e for e in tech_events if e["payload"].get("part_order_action") == "BASELINE_STAGED"]
    assert len(admin_part_ev) == 1
    assert len(tech_part_ev) == 1

    # Admin sees full part pricing; Technician gets zero internal pricing
    admin_item = admin_part_ev[0]["payload"]["part_order_summary"]["part_order_items"][0]
    tech_item = tech_part_ev[0]["payload"]["part_order_summary"]["part_order_items"][0]
    assert admin_item["dashboard_unit_price"] == 15500.0
    assert admin_item["erp_unit_price"] == 12000.0
    for forbidden in ("erp_unit_price", "dashboard_unit_price", "line_subtotal"):
        assert forbidden not in tech_item
    assert "grand_total" not in tech_part_ev[0]["payload"]["part_order_summary"]

    # Technician STILL receives travel_session realtime broadcast with transport receipt amount intact
    tech_travel_ev = [e for e in tech_events if e["payload"].get("travel_action") == "RECEIPT_ADDED"]
    assert len(tech_travel_ev) == 1
    travel_session = tech_travel_ev[0]["payload"]["travel_session"]
    assert travel_session["total_receipts_amount"] == 950.0
