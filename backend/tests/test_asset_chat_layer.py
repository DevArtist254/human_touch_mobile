"""Integration tests for the Asset & Job Card Chat Layer (Operator, Engine & Tech/Admin Sync)."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path
import sys
from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


class MutableClock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs: float) -> datetime:
        self.current = self.current + timedelta(**kwargs)
        return self.current


def _setup_chat_env():
    clock = MutableClock(datetime(2026, 12, 9, 8, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(database_path=":memory:", admin_api_key="chat-admin-key", expose_debug_otp=True)
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "chat-admin-key"}

    app.state.service.register_technician("tech_chat", "tech_chat", "Chat Tech", "secret123")
    assert (
        client.post(
            "/admin/devices/register",
            headers=admin_headers,
            json={
                "device_id": "DEV-CHAT-01",
                "device_label": "Pixel 9 Chat",
                "assigned_technician": "tech_chat",
                "app_version": "1.5.0",
            },
        ).status_code
        == 200
    )
    assert client.post("/admin/devices/DEV-CHAT-01/approve", headers=admin_headers).status_code == 200

    login = client.post(
        "/auth/technician/login",
        json={
            "username": "tech_chat",
            "password": "secret123",
            "device_id": "DEV-CHAT-01",
            "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
        },
    )
    assert login.status_code == 200
    tech_tokens = login.json()
    tech_headers = {
        "Authorization": f"Bearer {tech_tokens['access_token']}",
        "X-Device-Id": "DEV-CHAT-01",
    }

    # Register QR access for ASSET-CHAT-A and ASSET-CHAT-B
    qr_a = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "ASSET-CHAT-A",
            "site_name": "Karen Milk ATM",
            "site_lat": -1.2921,
            "site_lng": 36.8219,
            "geofence_radius_m": 250.0,
            "allowed_contacts": [
                {"contact_name": "Operator A", "phone": "+254711000222", "role": "Operator"},
                {"contact_name": "Client A", "email": "client-chat@example.com", "role": "Client_Signer"},
            ],
        },
    )
    assert qr_a.status_code == 200, qr_a.text
    qr_token_a = qr_a.json()["qr_token_id"]

    qr_b = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "ASSET-CHAT-B",
            "site_name": "Tala RO Plant",
            "site_lat": -1.2700,
            "site_lng": 37.3200,
            "geofence_radius_m": 250.0,
            "allowed_contacts": [
                {"contact_name": "Operator B", "phone": "+254711000333", "role": "Operator"},
            ],
        },
    )
    assert qr_b.status_code == 200, qr_b.text

    def issue_scoped_headers(contact: str, channel: str) -> dict[str, str]:
        chal = client.post(
            "/auth/qr/challenge",
            json={"qr_token_id": qr_token_a, "asset_id": "ASSET-CHAT-A", "contact": contact, "channel": channel},
        )
        assert chal.status_code == 200, chal.text
        ver = client.post(
            "/auth/qr/verify",
            json={
                "challenge_id": chal.json()["challenge_id"],
                "otp_code": chal.json()["debug_otp"],
                "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 12.0},
            },
        )
        assert ver.status_code == 200, ver.text
        return {"Authorization": f"Bearer {ver.json()['access_token']}"}

    op_headers = issue_scoped_headers("+254711000222", "sms")
    client_headers = issue_scoped_headers("client-chat@example.com", "email")
    return client, clock, admin_headers, tech_headers, op_headers, client_headers


def test_engine_program_emits_volume_backwash_prompt_job_card_and_follow_up_cards():
    client, clock, admin_headers, tech_headers, op_headers, _ = _setup_chat_env()

    # 1. Create a filter media unit on ASSET-CHAT-A (Automatic head with mismatched schedule -> triggers prompt)
    unit_resp = client.post(
        "/admin/assets/ASSET-CHAT-A/filter-units",
        headers=admin_headers,
        json={
            "unit_id": "FU-CHAT-SAND-1",
            "unit_name": "Karen Sand Filter 1",
            "media_type": "Quartz Sand",
            "technology_type": "Sand_Multimedia",
            "head_type": "AUTOMATIC",
            "auto_head_recommended_schedule": "WEEKLY",
            "auto_head_configured_schedule": "BI_WEEKLY",
            "rated_capacity_m3": 100.0,
            "backwash_volume_threshold_m3": 30.0,
            "nominal_flow_rate_m3h": 2.0,
        },
    )
    assert unit_resp.status_code == 200, unit_resp.text

    # 2. Submit a camera volume capture (m3) -> emits VOLUME_CAPTURE_CARD + FILTER_CHANGE_ALERT (head mismatch)
    vol_resp = client.post(
        "/assets/ASSET-CHAT-A/volume-captures",
        headers=op_headers,
        json={
            "idempotency_key": "idem-chat-vol-1",
            "filter_unit_id": "FU-CHAT-SAND-1",
            "meter_type": "Mechanical_Register_m3",
            "meter_serial_or_label": "MTR-KAREN-01",
            "photo_uri": "content://purveyor/karen-meter-1.jpg",
            "confirmed_volume_m3": 92.0,
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": 15_000,
        },
    )
    assert vol_resp.status_code == 200, vol_resp.text

    # 3. Log a backwash / maintenance cycle -> emits BACKWASH_OR_HEAD_CARD
    clock.advance(minutes=5)
    bw_resp = client.post(
        "/assets/ASSET-CHAT-A/filter-units/FU-CHAT-SAND-1/backwash",
        headers=op_headers,
        json={
            "cycle_type": "BACKWASH",
            "pre_flow_m3h": 1.3,
            "post_flow_m3h": 1.9,
            "pre_delta_p_bar": 1.4,
            "post_delta_p_bar": 0.45,
            "observed_auto_schedule": "BI_WEEKLY",
            "notes": "Routine morning backwash",
        },
    )
    assert bw_resp.status_code == 200, bw_resp.text

    # 4. Submit a Completed Job Card -> emits JOB_CARD_EVENT into #asset-ASSET-CHAT-A (with job_card_id thread)
    clock.advance(minutes=5)
    jc_resp = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-chat-jc-1",
            "job_card_no": "JC-CHAT-001",
            "asset_id": "ASSET-CHAT-A",
            "client_name": "Karen Dairy Co.",
            "erpnext_customer_id": "CUST-KAREN",
            "site_name": "Karen Milk ATM",
            "site_location": "Karen, Nairobi",
            "system_type": "Milk ATM",
            "job_type": "Quarterly Preventive Service",
            "status": "Completed",
            "timer_sessions": [{"active_ms": 7_200_000, "break_ms": 0}],
            "work_done_items": [
                {
                    "id": "wd-chat-1",
                    "description": "Valve calibration & sanitization",
                    "category": "Service",
                    "service_item_code": "SRV-CAL",
                    "qty": 1.0,
                    "unit_rate": 150.0,
                    "is_billable": True,
                }
            ],
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-01",
                    "item_name": "Silicone O-Ring",
                    "qty": 2.0,
                    "unit_rate": 25.0,
                    "is_billable": True,
                }
            ],
            "billing_config": {
                "technician_count": 1,
                "hourly_labor_rate": 100.0,
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 40.0,
            },
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 45_000,
        },
    )
    assert jc_resp.status_code == 200, jc_resp.text
    job_card_id = jc_resp.json()["job_card"]["id"]

    # 5. Emit a Follow-Up Call Reminder -> emits FOLLOW_UP_CALL_CARD
    call_resp = client.post(
        "/api/ops/chat/follow-up-call",
        headers=admin_headers,
        json={
            "asset_id": "ASSET-CHAT-A",
            "job_card_id": job_card_id,
            "contact_name": "Operator A",
            "contact_phone": "+254711000222",
            "reason": "Confirm head valve timer switched from Bi-Weekly to Weekly",
        },
    )
    assert call_resp.status_code == 200, call_resp.text

    # Inspect channel messages as Admin -> all Engine cards + billing details visible
    msgs_admin = client.get(
        "/api/ops/chat/messages",
        headers=admin_headers,
        params={"channel_id": "asset-ASSET-CHAT-A"},
    )
    assert msgs_admin.status_code == 200, msgs_admin.text
    items = msgs_admin.json()["messages"]
    kinds = {m["message_kind"] for m in items}
    assert "VOLUME_CAPTURE_CARD" in kinds
    assert "BACKWASH_OR_HEAD_CARD" in kinds
    assert "FILTER_CHANGE_ALERT" in kinds
    assert "JOB_CARD_EVENT" in kinds
    assert "FOLLOW_UP_CALL_CARD" in kinds
    assert all(m["sender_type"] == "ENGINE_PROGRAM" and m["sender_role_badge"] == "Engine" for m in items)

    jc_card_admin = next(m for m in items if m["message_kind"] == "JOB_CARD_EVENT")
    assert jc_card_admin["job_card_id"] == job_card_id
    assert jc_card_admin["structured_payload"]["billable_total"] > 0
    assert "erpnext_sales_invoice_id" in jc_card_admin["structured_payload"]

    # Filter specifically by job_card_id thread -> returns Job Card event + threaded Follow-Up Call
    thread_resp = client.get(
        "/api/ops/chat/messages",
        headers=tech_headers,
        params={"channel_id": "asset-ASSET-CHAT-A", "job_card_id": job_card_id},
    )
    assert thread_resp.status_code == 200
    thread_kinds = {m["message_kind"] for m in thread_resp.json()["messages"]}
    assert thread_kinds == {"JOB_CARD_EVENT", "FOLLOW_UP_CALL_CARD"}


def test_operator_and_client_scoping_blocks_cross_asset_and_redacts_internal_billing():
    client, clock, admin_headers, tech_headers, op_headers, client_headers = _setup_chat_env()

    # Post a Job Card with billing info on ASSET-CHAT-A and an internal message on ASSET-CHAT-B
    jc_a = client.post(
        "/job-cards",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-scope-jc-a",
            "job_card_no": "JC-SCOPE-A",
            "asset_id": "ASSET-CHAT-A",
            "client_name": "Karen Dairy Co.",
            "erpnext_customer_id": "CUST-KAREN",
            "site_location": "Karen",
            "job_type": "Complains/Faults",
            "status": "Completed",
            "timer_sessions": [{"active_ms": 3_600_000, "break_ms": 0}],
            "billing_config": {"hourly_labor_rate": 150.0, "zone_flat_rate": 60.0},
            "device_timestamp": clock().isoformat(),
            "monotonic_elapsed_ms": 10_000,
        },
    )
    assert jc_a.status_code == 200, jc_a.text

    post_b = client.post(
        "/api/ops/chat/messages",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-tech-msg-b",
            "asset_id": "ASSET-CHAT-B",
            "body_text": "Confidential Tala RO site note",
        },
    )
    assert post_b.status_code == 200, post_b.text

    # 1. Operator channel list strictly shows ONLY ASSET-CHAT-A (never ASSET-CHAT-B)
    op_channels = client.get("/api/ops/chat/channels", headers=op_headers)
    assert op_channels.status_code == 200
    assert [c["asset_id"] for c in op_channels.json()["channels"]] == ["ASSET-CHAT-A"]

    # Technician sees both channels
    tech_channels = client.get("/api/ops/chat/channels", headers=tech_headers)
    assert tech_channels.status_code == 200
    assert {"ASSET-CHAT-A", "ASSET-CHAT-B"}.issubset({c["asset_id"] for c in tech_channels.json()["channels"]})

    # 2. Operator & Client_Signer are rejected with 403 ASSET_SCOPE_VIOLATION on ASSET-CHAT-B (read & post)
    cross_read = client.get(
        "/api/ops/chat/messages",
        headers=op_headers,
        params={"channel_id": "asset-ASSET-CHAT-B"},
    )
    assert cross_read.status_code == 403
    assert cross_read.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    cross_post = client.post(
        "/api/ops/chat/messages",
        headers=client_headers,
        json={
            "idempotency_key": "idem-cross-post-b",
            "channel_id": "asset-ASSET-CHAT-B",
            "body_text": "Unauthorized cross-asset post",
        },
    )
    assert cross_post.status_code == 403
    assert cross_post.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    # 3. Operator & Client_Signer read ASSET-CHAT-A: all billing/ERPNext fields are strictly stripped!
    for ext_headers in (op_headers, client_headers):
        msgs = client.get(
            "/api/ops/chat/messages",
            headers=ext_headers,
            params={"channel_id": "asset-ASSET-CHAT-A"},
        )
        assert msgs.status_code == 200
        jc_card = next(m for m in msgs.json()["messages"] if m["message_kind"] == "JOB_CARD_EVENT")
        payload = jc_card["structured_payload"]
        assert "billable_total" not in payload
        assert "cost_breakdown" not in payload
        assert "erpnext_sales_invoice_id" not in payload
        assert "erpnext_stock_entry_id" not in payload
        assert "Total:" not in jc_card["body_text"]
        assert "KES 210.00" not in jc_card["body_text"]
        assert "$210.00" not in jc_card["body_text"]


def test_offline_chat_messages_sync_idempotently_and_flag_clock_skew():
    client, clock, _, tech_headers, op_headers, _ = _setup_chat_env()

    # Operator composed a photo note while offline 2 hours earlier (06:00Z), syncing now at 08:00Z
    offline_captured_at = clock() - timedelta(hours=2)

    req_body = {
        "idempotency_key": "idem-offline-photo-001",
        "channel_id": "asset-ASSET-CHAT-A",
        "message_kind": "PHOTO_NOTE",
        "body_text": "Slight pressure drop noted at inlet gauge",
        "attachment_local_uri": "content://purveyor/local/gauge-01.jpg",
        "device_timestamp": offline_captured_at.isoformat(),
        "monotonic_elapsed_ms": 88_000,
        "is_offline_queued": True,
        "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 15.0},
    }

    first = client.post("/api/ops/chat/messages", headers=op_headers, json=req_body)
    assert first.status_code == 200, first.text
    assert first.json()["duplicate"] is False
    msg1 = first.json()["message"]
    assert msg1["sync_status"] == "Synced"
    assert msg1["sender_type"] == "HUMAN_OPERATOR"
    assert msg1["sender_role_badge"] == "Operator"
    assert msg1["occurred_at_device"].startswith("2026-12-09T06:00:00")
    assert msg1["server_received_at"].startswith("2026-12-09T08:00:00")

    # Retry the exact same offline message (WorkManager retry) -> idempotent deduplication!
    retry = client.post("/api/ops/chat/messages", headers=op_headers, json=req_body)
    assert retry.status_code == 200, retry.text
    assert retry.json()["duplicate"] is True
    assert retry.json()["message"]["message_id"] == msg1["message_id"]

    # Tampered future device clock (30 mins ahead) -> Clock_Skew_Flagged
    tampered = client.post(
        "/api/ops/chat/messages",
        headers=tech_headers,
        json={
            "idempotency_key": "idem-skewed-msg-002",
            "asset_id": "ASSET-CHAT-A",
            "body_text": "Future timestamped message",
            "device_timestamp": (clock() + timedelta(minutes=30)).isoformat(),
            "monotonic_elapsed_ms": 95_000,
        },
    )
    assert tampered.status_code == 200, tampered.text
    assert tampered.json()["message"]["sync_status"] == "Clock_Skew_Flagged"

    # Confirm only 2 messages exist in the channel (retry did NOT create a 3rd duplicate)
    all_msgs = client.get(
        "/api/ops/chat/messages",
        headers=tech_headers,
        params={"channel_id": "asset-ASSET-CHAT-A"},
    )
    assert all_msgs.status_code == 200
    assert all_msgs.json()["count"] == 2
