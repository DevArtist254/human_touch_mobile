"""Integration tests for Job Image Sharing (JobAttachment) & Inventory Manager Product Requests + ERPNext Material Request."""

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


def _setup_inventory_env():
    clock = MutableClock(datetime(2026, 12, 10, 9, 0, 0, tzinfo=timezone.utc))
    cfg = AuthConfig(
        database_path=":memory:",
        admin_api_key="inv-admin-key",
        inventory_manager_api_key="inv-mgr-key",
        expose_debug_otp=True,
    )
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "inv-admin-key"}
    inv_mgr_headers = {"X-Inventory-Manager-Key": "inv-mgr-key"}

    app.state.service.register_technician("tech_inv", "tech_inv", "Inventory Field Tech", "secret123")
    assert (
        client.post(
            "/admin/devices/register",
            headers=admin_headers,
            json={
                "device_id": "DEV-INV-01",
                "device_label": "Pixel 9 Ops",
                "assigned_technician": "tech_inv",
                "app_version": "1.6.0",
            },
        ).status_code
        == 200
    )
    assert client.post("/admin/devices/DEV-INV-01/approve", headers=admin_headers).status_code == 200

    login = client.post(
        "/auth/technician/login",
        json={
            "username": "tech_inv",
            "password": "secret123",
            "device_id": "DEV-INV-01",
            "location": {"lat": -1.2921, "lng": 36.8219, "accuracy_m": 10.0},
        },
    )
    assert login.status_code == 200
    tech_headers = {
        "Authorization": f"Bearer {login.json()['access_token']}",
        "X-Device-Id": "DEV-INV-01",
    }

    qr_a = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "ASSET-INV-A",
            "site_name": "Kasarani RO Plant",
            "site_lat": -1.2210,
            "site_lng": 36.8980,
            "geofence_radius_m": 250.0,
            "allowed_contacts": [
                {"contact_name": "Site Operator A", "phone": "+254711000444", "role": "Operator"},
            ],
        },
    )
    assert qr_a.status_code == 200
    qr_token_a = qr_a.json()["qr_token_id"]

    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_a,
            "asset_id": "ASSET-INV-A",
            "contact": "+254711000444",
            "channel": "sms",
        },
    )
    assert chal.status_code == 200, chal.text
    ver = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": chal.json()["debug_otp"],
            "location": {"lat": -1.2210, "lng": 36.8980, "accuracy_m": 12.0},
        },
    )
    assert ver.status_code == 200
    op_headers = {"Authorization": f"Bearer {ver.json()['access_token']}"}

    return client, clock, app, admin_headers, inv_mgr_headers, tech_headers, op_headers


def test_photo_attachment_upload_idempotency_and_internal_ops_redaction() -> None:
    client, clock, _app, admin_headers, _inv_mgr_headers, tech_headers, op_headers = _setup_inventory_env()

    # 1. Technician uploads a Shared Fault_Evidence photo for JC-INV-01
    shared_bytes = b"\xff\xd8\xff\xe0FAKE-JPEG-FAULT-EVIDENCE-BYTES"
    resp1 = client.post(
        "/api/ops/chat/attachments",
        headers=tech_headers,
        data={
            "idempotency_key": "att-idem-fault-001",
            "asset_id": "ASSET-INV-A",
            "job_card_id": "JC-INV-01",
            "photo_tag": "Fault_Evidence",
            "caption": "Cracked pressure gauge housing",
            "visibility": "Shared_Asset_Thread",
            "captured_at_device": clock().isoformat(),
            "monotonic_elapsed_ms": "12345",
        },
        files={"file": ("fault_gauge.jpg", shared_bytes, "image/jpeg")},
    )
    assert resp1.status_code == 200, resp1.text
    d1 = resp1.json()
    assert d1["duplicate"] is False
    assert d1["attachment"]["photo_tag"] == "Fault_Evidence"
    assert d1["attachment"]["file_size_bytes"] == len(shared_bytes)
    assert d1["attachment"]["sha256_hash"] is not None
    assert d1["attachment"]["chat_message_id"] == d1["chat_message"]["message_id"]

    # Idempotent replay returns exact same attachment without duplicating chat messages
    resp1_dup = client.post(
        "/api/ops/chat/attachments",
        headers=tech_headers,
        data={
            "idempotency_key": "att-idem-fault-001",
            "asset_id": "ASSET-INV-A",
            "job_card_id": "JC-INV-01",
            "photo_tag": "Fault_Evidence",
            "caption": "Cracked pressure gauge housing",
            "visibility": "Shared_Asset_Thread",
            "captured_at_device": clock().isoformat(),
        },
        files={"file": ("fault_gauge.jpg", shared_bytes, "image/jpeg")},
    )
    assert resp1_dup.status_code == 200
    assert resp1_dup.json()["duplicate"] is True
    assert resp1_dup.json()["attachment"]["attachment_id"] == d1["attachment"]["attachment_id"]

    # 2. Technician uploads an Internal_Ops_Only Receipt photo for the same Job Card
    clock.advance(minutes=2)
    receipt_bytes = b"\xff\xd8\xff\xe0FAKE-JPEG-RECEIPT-INTERNAL"
    resp2 = client.post(
        "/api/ops/chat/attachments",
        headers=tech_headers,
        data={
            "idempotency_key": "att-idem-receipt-002",
            "asset_id": "ASSET-INV-A",
            "job_card_id": "JC-INV-01",
            "photo_tag": "Receipt",
            "caption": "Hardware shop receipt KES 3,500",
            "visibility": "Internal_Ops_Only",
            "captured_at_device": clock().isoformat(),
        },
        files={"file": ("receipt.jpg", receipt_bytes, "image/jpeg")},
    )
    assert resp2.status_code == 200, resp2.text
    assert resp2.json()["attachment"]["visibility"] == "Internal_Ops_Only"

    # Technician sees both photos in Job Card gallery and in chat messages
    tech_gallery = client.get("/api/ops/job-cards/JC-INV-01/attachments", headers=tech_headers)
    assert tech_gallery.status_code == 200
    assert tech_gallery.json()["count"] == 2

    tech_msgs = client.get("/api/ops/chat/messages?channel_id=asset-ASSET-INV-A&job_card_id=JC-INV-01", headers=tech_headers)
    assert tech_msgs.status_code == 200
    assert tech_msgs.json()["count"] == 2

    # Operator ONLY sees Shared_Asset_Thread photo in gallery AND chat messages (Receipt is completely hidden!)
    op_gallery = client.get("/api/ops/job-cards/JC-INV-01/attachments", headers=op_headers)
    assert op_gallery.status_code == 200
    assert op_gallery.json()["count"] == 1
    assert op_gallery.json()["attachments"][0]["photo_tag"] == "Fault_Evidence"

    op_msgs = client.get("/api/ops/chat/messages?channel_id=asset-ASSET-INV-A&job_card_id=JC-INV-01", headers=op_headers)
    assert op_msgs.status_code == 200
    assert op_msgs.json()["count"] == 1
    assert op_msgs.json()["messages"][0]["structured_payload"]["photo_tag"] == "Fault_Evidence"

    # Operator attempting to upload to another asset is blocked (403)
    cross_asset = client.post(
        "/api/ops/chat/attachments",
        headers=op_headers,
        data={
            "idempotency_key": "att-op-cross-003",
            "asset_id": "ASSET-OTHER-99",
            "photo_tag": "Meter_Reading",
        },
    )
    assert cross_asset.status_code == 403

    # Operator uploading to their own scoped asset succeeds and is forced to Shared_Asset_Thread
    op_upload = client.post(
        "/api/ops/chat/attachments",
        headers=op_headers,
        data={
            "idempotency_key": "att-op-own-004",
            "asset_id": "ASSET-INV-A",
            "photo_tag": "Meter_Reading",
            "caption": "Morning meter check",
            "visibility": "Internal_Ops_Only",  # must be coerced to Shared_Asset_Thread
        },
        files={"file": ("meter.jpg", b"\xff\xd8\xff\xe0METERBYTES", "image/jpeg")},
    )
    assert op_upload.status_code == 200
    assert op_upload.json()["attachment"]["visibility"] == "Shared_Asset_Thread"


def test_inventory_request_idempotency_manager_partial_approval_and_erpnext_material_request() -> None:
    client, clock, _app, admin_headers, inv_mgr_headers, tech_headers, op_headers = _setup_inventory_env()

    # Upload a reference photo of the damaged part
    part_photo = client.post(
        "/api/ops/chat/attachments",
        headers=tech_headers,
        data={
            "idempotency_key": "att-part-ref-001",
            "asset_id": "ASSET-INV-A",
            "job_card_id": "JC-INV-02",
            "photo_tag": "Part_Needed",
            "caption": "Damaged 4040 membrane and brass elbow",
        },
        files={"file": ("part_needed.jpg", b"\xff\xd8\xff\xe0PARTIMAGE", "image/jpeg")},
    )
    assert part_photo.status_code == 200
    ref_photo_id = part_photo.json()["attachment"]["attachment_id"]

    # Operator cannot create inventory requests
    op_req = client.post(
        "/api/ops/inventory-requests",
        headers=op_headers,
        json={
            "idempotency_key": "inv-op-forbidden",
            "job_card_id": "JC-INV-02",
            "asset_id": "ASSET-INV-A",
            "lines": [{"item_name": "RO Membrane", "requested_qty": 1}],
        },
    )
    assert op_req.status_code == 403

    # Technician submits InventoryPartRequest (1 ERPNext catalog item + 1 custom unlisted item)
    req_payload = {
        "idempotency_key": "inv-req-idem-001",
        "job_card_id": "JC-INV-02",
        "asset_id": "ASSET-INV-A",
        "urgency": "Immediate_On_Site",
        "fulfillment_mode": "Site_Dispatch",
        "notes": "Urgent membrane replacement while plant is bypassed",
        "reference_photo_ids": [ref_photo_id],
        "lines": [
            {
                "line_id": "line-memb-1",
                "erpnext_item_code": "MEMB-RO-4040",
                "item_name": "RO Membrane 4040",
                "requested_qty": 2,
                "uom": "Nos",
                "unit_rate_hint": 28500.0,
                "coverage_hint": "Billable",
            },
            {
                "line_id": "line-elbow-2",
                "erpnext_item_code": None,
                "item_name": "3/4 inch Brass Elbow Fitting",
                "requested_qty": 3,
                "uom": "Nos",
                "unit_rate_hint": 650.0,
                "is_custom_unlisted_item": True,
                "coverage_hint": "AMC",
            },
        ],
        "created_at_device": clock().isoformat(),
    }
    create_resp = client.post("/api/ops/inventory-requests", headers=tech_headers, json=req_payload)
    assert create_resp.status_code == 200, create_resp.text
    created = create_resp.json()
    assert created["duplicate"] is False
    req_id = created["request"]["request_id"]
    assert created["request"]["status"] == "Pending_Inventory_Approval"
    assert created["chat_message"]["message_kind"] == "INVENTORY_REQUEST_CARD"
    assert created["notification"]["recipient_role"] == "Inventory_Manager"

    # Offline retry / idempotent replay returns same request with NO duplicate notifications or chat cards
    replay_resp = client.post("/api/ops/inventory-requests", headers=tech_headers, json=req_payload)
    assert replay_resp.status_code == 200
    assert replay_resp.json()["duplicate"] is True
    assert replay_resp.json()["request"]["request_id"] == req_id
    notifs = client.get("/api/ops/inventory-manager/notifications", headers=inv_mgr_headers)
    assert notifs.status_code == 200
    assert notifs.json()["count"] == 1

    # Technician cannot approve their own request
    tech_approve = client.post(
        f"/api/ops/inventory-requests/{req_id}/decision",
        headers=tech_headers,
        json={"action": "Approve"},
    )
    assert tech_approve.status_code == 403

    # Inventory Manager Partially Approves: qty 1 of MEMB-RO-4040 + substitutes unlisted brass elbow with FIT-BRASS-34 qty 2
    clock.advance(minutes=5)
    decision_resp = client.post(
        f"/api/ops/inventory-requests/{req_id}/decision",
        headers=inv_mgr_headers,
        json={
            "action": "Partially_Approve",
            "review_notes": "1 membrane in stock today; substituting brass elbow with stock code FIT-BRASS-34",
            "warehouse": "Nairobi Central Store - PURV",
            "create_erpnext_material_request": True,
            "line_decisions": [
                {"line_id": "line-memb-1", "approved_qty": 1},
                {
                    "line_id": "line-elbow-2",
                    "approved_qty": 2,
                    "substituted_item_code": "FIT-BRASS-34",
                    "substitution_note": "Heavy-duty 3/4 brass elbow (same thread)",
                },
            ],
        },
    )
    assert decision_resp.status_code == 200, decision_resp.text
    dec = decision_resp.json()
    assert dec["request"]["status"] == "Partially_Approved"
    assert dec["erpnext_material_request"] is not None
    assert dec["erpnext_material_request_duplicate"] is False
    mr_id = dec["erpnext_material_request"]["material_request_id"]
    assert mr_id.startswith("MR-PURV-")
    assert dec["erpnext_material_request"]["material_request_type"] == "Material Transfer"
    assert len(dec["erpnext_material_request"]["payload"]["items"]) == 2
    assert dec["chat_message"]["sender_type"] == "HUMAN_INVENTORY_MANAGER"
    assert dec["chat_message"]["message_kind"] == "INVENTORY_REQUEST_CARD"

    # Subsequent transition to Dispatched updates chat card WITHOUT creating a duplicate ERPNext Material Request
    clock.advance(minutes=4)
    dispatch_resp = client.post(
        f"/api/ops/inventory-requests/{req_id}/decision",
        headers=inv_mgr_headers,
        json={
            "action": "Dispatched",
            "review_notes": "Rider Brian departed with parts — ETA 25 mins",
            "create_erpnext_material_request": True,
        },
    )
    assert dispatch_resp.status_code == 200
    disp = dispatch_resp.json()
    assert disp["request"]["status"] == "Dispatched"
    assert disp["erpnext_material_request"]["material_request_id"] == mr_id
    assert disp["erpnext_material_request_duplicate"] is True

    # Carry-over to Job Card Parts Used returns exact approved quantities and substituted item code
    carryover = client.get("/api/ops/job-cards/JC-INV-02/approved-parts", headers=tech_headers)
    assert carryover.status_code == 200
    parts = carryover.json()["approved_parts"]
    assert len(parts) == 2
    by_code = {p["item_code"]: p for p in parts}
    assert by_code["MEMB-RO-4040"]["qty"] == 1.0
    assert by_code["MEMB-RO-4040"]["coverage_status"] == "Billable"
    assert by_code["FIT-BRASS-34"]["qty"] == 2.0
    assert by_code["FIT-BRASS-34"]["coverage_status"] == "AMC"

    # Operator viewing the Job Card chat thread has ERPNext MR ID & unit_rate_hint stripped!
    op_thread = client.get("/api/ops/chat/messages?channel_id=asset-ASSET-INV-A&job_card_id=JC-INV-02", headers=op_headers)
    assert op_thread.status_code == 200
    inv_cards = [m for m in op_thread.json()["messages"] if m["message_kind"] == "INVENTORY_REQUEST_CARD"]
    assert len(inv_cards) >= 2
    for card in inv_cards:
        payload = card["structured_payload"]
        assert "erpnext_material_request_id" not in payload
        for line in payload.get("lines", []):
            assert "unit_rate_hint" not in line


def test_inventory_manager_reject_creates_no_material_request_and_no_carryover_parts() -> None:
    client, clock, _app, _admin_headers, inv_mgr_headers, tech_headers, _op_headers = _setup_inventory_env()

    create_resp = client.post(
        "/api/ops/inventory-requests",
        headers=tech_headers,
        json={
            "idempotency_key": "inv-req-reject-001",
            "job_card_id": "JC-INV-03",
            "asset_id": "ASSET-INV-A",
            "lines": [
                {
                    "line_id": "line-pump-1",
                    "erpnext_item_code": "PUMP-HP-150",
                    "item_name": "High Pressure Booster Pump",
                    "requested_qty": 1,
                    "uom": "Nos",
                }
            ],
            "created_at_device": clock().isoformat(),
        },
    )
    assert create_resp.status_code == 200
    req_id = create_resp.json()["request"]["request_id"]

    rej = client.post(
        f"/api/ops/inventory-requests/{req_id}/decision",
        headers=inv_mgr_headers,
        json={
            "action": "Reject",
            "review_notes": "Use refurbishment seal kit instead of full pump swap",
        },
    )
    assert rej.status_code == 200
    assert rej.json()["request"]["status"] == "Rejected"
    assert rej.json()["erpnext_material_request"] is None

    carryover = client.get("/api/ops/job-cards/JC-INV-03/approved-parts", headers=tech_headers)
    assert carryover.status_code == 200
    assert carryover.json()["count"] == 0


def test_attachment_magic_bytes_size_cap_and_prod_config_validation() -> None:
    client, clock, _app, _admin_headers, _inv_mgr_headers, tech_headers, _op_headers = _setup_inventory_env()

    # 1. Disguised non-image payload must be rejected with 400 INVALID_ATTACHMENT_TYPE
    bad_type = client.post(
        "/api/ops/chat/attachments",
        headers=tech_headers,
        data={
            "idempotency_key": "att-bad-magic-001",
            "asset_id": "ASSET-INV-A",
            "photo_tag": "General",
            "captured_at_device": clock().isoformat(),
        },
        files={"file": ("evil.jpg", b"<html><script>alert(1)</script></html>", "image/jpeg")},
    )
    assert bad_type.status_code == 400
    assert bad_type.json()["error_code"] == "INVALID_ATTACHMENT_TYPE"

    # 2. Oversized upload exceeding max_upload_bytes must be rejected with 413 ATTACHMENT_TOO_LARGE
    small_cfg = AuthConfig(
        database_path=":memory:",
        admin_api_key="inv-admin-key",
        inventory_manager_api_key="inv-mgr-key",
        max_upload_bytes=64,
        expose_debug_otp=True,
    )
    small_app = create_app(config=small_cfg, time_provider=clock)
    small_client = TestClient(small_app)
    oversized = small_client.post(
        "/api/ops/chat/attachments",
        headers={"X-Admin-Key": "inv-admin-key"},
        data={
            "idempotency_key": "att-too-large-001",
            "asset_id": "ASSET-INV-A",
            "photo_tag": "General",
        },
        files={"file": ("big.jpg", b"\xff\xd8\xff\xe0" + b"A" * 128, "image/jpeg")},
    )
    assert oversized.status_code == 413
    assert oversized.json()["error_code"] == "ATTACHMENT_TOO_LARGE"

    # 3. Production environment must reject default dev secrets and debug OTP exposure
    import pytest as _pytest

    with _pytest.raises(RuntimeError):
        AuthConfig(environment="production").validate_for_runtime()


def test_attachment_content_serving_and_realtime_broadcast() -> None:
    client, clock, _app, admin_headers, _inv_mgr_headers, _tech_headers, op_headers = _setup_inventory_env()
    png_bytes = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR-purveyor-photo"

    # Admin uploads a shared photo and an internal receipt photo
    shared_up = client.post(
        "/api/ops/chat/attachments",
        headers=admin_headers,
        data={
            "idempotency_key": "att-serve-shared-001",
            "asset_id": "ASSET-INV-A",
            "photo_tag": "Before_Work",
            "caption": "RO skid before service",
            "visibility": "Shared_Asset_Thread",
            "captured_at_device": clock().isoformat(),
        },
        files={"file": ("before.png", png_bytes, "image/png")},
    )
    assert shared_up.status_code == 200
    shared_id = shared_up.json()["attachment"]["attachment_id"]

    internal_up = client.post(
        "/api/ops/chat/attachments",
        headers=admin_headers,
        data={
            "idempotency_key": "att-serve-internal-001",
            "asset_id": "ASSET-INV-A",
            "photo_tag": "Receipt",
            "caption": "Fuel receipt KES 3,500",
            "visibility": "Internal_Ops_Only",
            "captured_at_device": clock().isoformat(),
        },
        files={"file": ("receipt.png", png_bytes, "image/png")},
    )
    assert internal_up.status_code == 200
    internal_id = internal_up.json()["attachment"]["attachment_id"]

    # Admin can fetch both binary contents
    admin_shared = client.get(f"/api/ops/chat/attachments/{shared_id}/content", headers=admin_headers)
    assert admin_shared.status_code == 200
    assert admin_shared.headers["content-type"] == "image/png"
    assert admin_shared.content == png_bytes

    admin_internal = client.get(f"/api/ops/chat/attachments/{internal_id}/content", headers=admin_headers)
    assert admin_internal.status_code == 200
    assert admin_internal.content == png_bytes

    # Operator can fetch shared photo on their scoped asset, but NOT Internal_Ops_Only
    op_shared = client.get(f"/api/ops/chat/attachments/{shared_id}/content", headers=op_headers)
    assert op_shared.status_code == 200
    op_internal = client.get(f"/api/ops/chat/attachments/{internal_id}/content", headers=op_headers)
    assert op_internal.status_code == 403
    assert op_internal.json()["error_code"] == "ATTACHMENT_FORBIDDEN"

    # PHOTO_NOTE uploads must broadcast CHANNEL_MESSAGE_CREATED to realtime hub
    events_resp = client.get(
        "/api/realtime/events",
        params={"channel_id": "asset-ASSET-INV-A"},
        headers=admin_headers,
    )
    assert events_resp.status_code == 200
    event_types = [ev["event_type"] for ev in events_resp.json()["events"]]
    assert "CHANNEL_MESSAGE_CREATED" in event_types


