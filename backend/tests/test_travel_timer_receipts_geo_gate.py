"""End-to-end tests for Departure/Arrival Timer, Receipts List, Site Geo Start-Work Gate & Channel Cards."""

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

# Minimal valid JPEG bytes (SOI + EOI)
MINIMAL_JPEG = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00\xff\xd9"


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_env(tmp_path: Path):
    clock = MutableClock(datetime(2026, 12, 13, 8, 0, 0, tzinfo=timezone.utc))
    photos_dir = tmp_path / "photos"
    photos_dir.mkdir(parents=True, exist_ok=True)
    cfg = AuthConfig(
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
        access_token_ttl_seconds=7200,
        database_path=str(tmp_path / "travel_test.db"),
        photos_dir=str(photos_dir),
    )
    db = PurveyorDatabase(str(tmp_path / "travel_test.db"))
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}

    app.state.service.register_technician("tech-01", "mwangi", "Daniel Mwangi", "pass1234")
    reg = client.post(
        "/admin/devices/register",
        headers=admin_headers,
        json={
            "device_id": "DEV-TECH-01",
            "device_label": "Samsung Tab Active5",
            "assigned_technician": "tech-01",
            "app_version": "1.5.0",
        },
    )
    assert reg.status_code == 200, reg.text
    approve = client.post("/admin/devices/DEV-TECH-01/approve", headers=admin_headers)
    assert approve.status_code == 200, approve.text
    login = client.post(
        "/auth/technician/login",
        json={
            "username": "mwangi",
            "password": "pass1234",
            "device_id": "DEV-TECH-01",
            "device_timestamp": clock.current.isoformat(),
            "location": {
                "lat": -1.2921,
                "lng": 36.8219,
                "accuracy_m": 10.0,
                "is_mock_location": False,
            },
        },
    )
    assert login.status_code == 200, login.text
    tech_token = login.json()["access_token"]
    tech_headers = {
        "Authorization": f"Bearer {tech_token}",
        "X-Device-Id": "DEV-TECH-01",
    }

    # Register an Asset QR with exact Limuru site coordinates and 150m geofence
    qr_reg = client.post(
        "/admin/assets/qr-access",
        headers=admin_headers,
        json={
            "asset_id": "RO-LIMURU-01",
            "site_name": "Highlands Dairy Limuru",
            "site_lat": -1.1060,
            "site_lng": 36.6430,
            "geofence_radius_m": 150.0,
            "allowed_contacts": [
                {
                    "contact_name": "Grace Operator",
                    "phone": "+254700000111",
                    "role": "Operator",
                }
            ],
        },
    )
    assert qr_reg.status_code == 200, qr_reg.text
    qr_token_id = qr_reg.json()["qr_token_id"]

    # Dispatch an asset-linked job card with approved transport range [1500, 3000]
    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-TRV-100",
            "asset_id": "RO-LIMURU-01",
            "client_name": "Highlands Dairy Ltd",
            "site_name": "Highlands Dairy Limuru",
            "site_location": "Limuru",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "assigned_technician": "tech-01",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_min_amount": 1500.0,
                "transport_max_amount": 3000.0,
                "transport_billed_amount": 2500.0,
                "transport_zone_ref": "Limuru Corridor",
            },
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    jc_id = dispatch.json()["job_card"]["id"]
    return client, clock, admin_headers, tech_headers, jc_id, qr_token_id


def test_start_work_gate_blocks_until_arrived_and_geo_matched(tmp_path: Path) -> None:
    client, clock, admin_headers, tech_headers, jc_id, _ = _setup_env(tmp_path)

    # 1. Start work BEFORE departure -> MUST be blocked (409)
    blocked_before_dep = client.post(
        f"/api/ops/job-cards/{jc_id}/start-work",
        headers=tech_headers,
        json={"monotonic_elapsed_ms": 1000},
    )
    assert blocked_before_dep.status_code == 409
    assert blocked_before_dep.json()["error_code"] == "START_WORK_GATE_BLOCKED"

    # 2. Depart for Site -> starts departure timer & emits TRAVEL_DEPARTED card
    dep = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/depart",
        headers=tech_headers,
        json={
            "idempotency_key": "dep-key-1",
            "departed_at_device": clock.current.isoformat(),
            "departed_monotonic_ms": 100_000,
            "departed_lat": -1.2864,
            "departed_lng": 36.8172,
            "note": "Heading out via Waiyaki Way",
        },
    )
    assert dep.status_code == 200, dep.text
    dep_data = dep.json()
    assert dep_data["job_status"] == "En_Route"
    assert dep_data["travel_session"]["work_start_unlocked"] is False
    assert dep_data["chat_message"]["message_kind"] == "TRAVEL_DEPARTED"

    # Replaying same departure idempotency_key does NOT duplicate message
    dep_replay = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/depart",
        headers=tech_headers,
        json={
            "idempotency_key": "dep-key-1",
            "departed_at_device": clock.current.isoformat(),
            "departed_monotonic_ms": 100_000,
            "departed_lat": -1.2864,
            "departed_lng": 36.8172,
        },
    )
    assert dep_replay.status_code == 200
    assert dep_replay.json()["deduplicated"] is True

    # 3. Start work while En Route (not arrived) -> STILL blocked
    blocked_en_route = client.post(f"/api/ops/job-cards/{jc_id}/start-work", headers=tech_headers, json={})
    assert blocked_en_route.status_code == 409

    # 4. Attempt arrival 900m away from site -> OUT_OF_RANGE, keeps work_start_unlocked = False
    clock.current += timedelta(minutes=30)
    far_arrive = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "arr-far-1",
            "arrived_at_device": clock.current.isoformat(),
            "arrived_monotonic_ms": 100_000 + 30 * 60_000,
            "lat": -1.1140,
            "lng": 36.6430,
            "accuracy_m": 12.0,
            "is_mock_location": False,
        },
    )
    assert far_arrive.status_code == 200, far_arrive.text
    assert far_arrive.json()["travel_session"]["geo_sync_status"] == "OUT_OF_RANGE"
    assert far_arrive.json()["travel_session"]["work_start_unlocked"] is False
    assert far_arrive.json()["travel_session"]["distance_to_site_m"] > 500.0
    assert far_arrive.json()["chat_message"] is None

    # 5. Attempt arrival with mock location spoof at exact pin -> MOCK_FLAGGED, still locked
    mock_arrive = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "arr-mock-1",
            "arrived_at_device": clock.current.isoformat(),
            "arrived_monotonic_ms": 100_000 + 31 * 60_000,
            "lat": -1.1060,
            "lng": 36.6430,
            "accuracy_m": 5.0,
            "is_mock_location": True,
        },
    )
    assert mock_arrive.status_code == 200
    assert mock_arrive.json()["travel_session"]["geo_sync_status"] == "MOCK_FLAGGED"
    assert mock_arrive.json()["travel_session"]["work_start_unlocked"] is False

    # Still blocked from starting work
    assert client.post(f"/api/ops/job-cards/{jc_id}/start-work", headers=tech_headers, json={}).status_code == 409

    # 6. Arrive inside site geofence (within 40m of pin, real GPS) -> MATCHED & unlocks work!
    clock.current += timedelta(minutes=15)
    matched_arrive = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/arrive",
        headers=tech_headers,
        json={
            "idempotency_key": "arr-ok-1",
            "arrived_at_device": clock.current.isoformat(),
            "arrived_monotonic_ms": 100_000 + 45 * 60_000,
            "lat": -1.1062,
            "lng": 36.6431,
            "accuracy_m": 8.0,
            "is_mock_location": False,
        },
    )
    assert matched_arrive.status_code == 200, matched_arrive.text
    arr_data = matched_arrive.json()
    assert arr_data["travel_session"]["geo_sync_status"] == "MATCHED"
    assert arr_data["travel_session"]["work_start_unlocked"] is True
    assert arr_data["travel_session"]["travel_duration_ms"] == 45 * 60_000
    assert arr_data["job_status"] == "Arrived"
    assert arr_data["chat_message"]["message_kind"] == "TRAVEL_ARRIVED"

    # 7. Now Start Work succeeds -> transitions to In_Progress!
    start_ok = client.post(f"/api/ops/job-cards/{jc_id}/start-work", headers=tech_headers, json={})
    assert start_ok.status_code == 200, start_ok.text
    assert start_ok.json()["job_card"]["status"] == "In_Progress"

    # Verify channel contains exactly 1 TRAVEL_DEPARTED and 1 TRAVEL_ARRIVED card
    msgs = client.get(
        "/api/ops/chat/messages",
        headers=tech_headers,
        params={"channel_id": "asset-RO-LIMURU-01"},
    ).json()["messages"]
    dep_cards = [m for m in msgs if m["message_kind"] == "TRAVEL_DEPARTED"]
    arr_cards = [m for m in msgs if m["message_kind"] == "TRAVEL_ARRIVED"]
    assert len(dep_cards) == 1
    assert len(arr_cards) == 1


def test_receipts_list_summing_range_flags_photo_volume_and_role_redaction(tmp_path: Path) -> None:
    client, clock, admin_headers, tech_headers, jc_id, qr_token_id = _setup_env(tmp_path)

    # Receipt 1 (multipart with JPEG photo): KES 1,000 Fuel -> BELOW_MIN (min=1500, max=3000)
    r1 = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        data={
            "idempotency_key": "rcpt-fuel-1",
            "amount": "1000",
            "currency": "KES",
            "category_label": "Fuel",
            "note": "Total Energies Limuru Rd",
            "captured_at_device": clock.current.isoformat(),
        },
        files={"file": ("fuel_receipt.jpg", MINIMAL_JPEG, "image/jpeg")},
    )
    assert r1.status_code == 200, r1.text
    r1_data = r1.json()
    assert r1_data["travel_session"]["total_receipts_amount"] == 1000.0
    assert r1_data["travel_session"]["transport_range_status"] == "BELOW_MIN"
    assert r1_data["receipt"]["remote_photo_url"].endswith("/photo")
    assert r1_data["chat_message"]["message_kind"] == "TRANSPORT_COST_UPDATE"

    # Receipt photo is served back cleanly from Docker volume storage
    photo_resp = client.get(r1_data["receipt"]["remote_photo_url"], headers=tech_headers)
    assert photo_resp.status_code == 200
    assert photo_resp.content == MINIMAL_JPEG

    # Replay same idempotency_key -> deduplicated, total stays 1000.0
    r1_dup = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "rcpt-fuel-1",
            "amount": 1000.0,
            "category_label": "Fuel",
        },
    )
    assert r1_dup.status_code == 200
    assert r1_dup.json()["deduplicated"] is True
    assert r1_dup.json()["travel_session"]["total_receipts_amount"] == 1000.0

    # Receipt 2: KES 800 Toll -> total 1800 -> WITHIN_RANGE [1500, 3000]
    r2 = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "rcpt-toll-2",
            "amount": 800.0,
            "category_label": "Toll",
            "note": "Expressway toll",
        },
    )
    assert r2.status_code == 200
    assert r2.json()["travel_session"]["total_receipts_amount"] == 1800.0
    assert r2.json()["travel_session"]["transport_range_status"] == "WITHIN_RANGE"

    # Receipt 3: KES 1,500 Parking/Fare -> total 3300 -> ABOVE_MAX_FLAGGED (> 3000)
    r3 = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/receipts",
        headers=tech_headers,
        json={
            "idempotency_key": "rcpt-fare-3",
            "amount": 1500.0,
            "category_label": "Fare",
            "note": "Matatu + Boda last mile",
        },
    )
    assert r3.status_code == 200
    assert r3.json()["travel_session"]["total_receipts_amount"] == 3300.0
    assert r3.json()["travel_session"]["transport_range_status"] == "ABOVE_MAX_FLAGGED"
    assert len(r3.json()["travel_session"]["receipts"]) == 3

    # Verify QR-scoped Operator does NOT see internal transport amounts/margins in chat
    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-LIMURU-01",
            "contact": "+254700000111",
            "channel": "sms",
        },
    )
    assert chal.status_code == 200, chal.text
    ver = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": chal.json()["debug_otp"],
            "location": {
                "lat": -1.1060,
                "lng": 36.6430,
                "accuracy_m": 10.0,
                "is_mock_location": False,
            },
        },
    )
    assert ver.status_code == 200, ver.text
    op_headers = {"Authorization": f"Bearer {ver.json()['access_token']}"}

    op_msgs = client.get(
        "/api/ops/chat/messages",
        headers=op_headers,
        params={"channel_id": "asset-RO-LIMURU-01"},
    ).json()["messages"]
    cost_cards_op = [m for m in op_msgs if m["message_kind"] == "TRANSPORT_COST_UPDATE"]
    assert len(cost_cards_op) == 3
    for card in cost_cards_op:
        payload = card["structured_payload"]
        assert "total_receipts_amount" not in payload
        assert "transport_min_amount" not in payload
        assert "transport_max_amount" not in payload
        assert "receipts" not in payload
        assert payload["receipt_count"] >= 1

    # Delete receipt 3 -> total drops back to 1800 -> WITHIN_RANGE
    del_resp = client.delete(
        f"/api/ops/job-cards/{jc_id}/travel/receipts/{r3.json()['receipt']['receipt_id']}",
        headers=tech_headers,
    )
    assert del_resp.status_code == 200
    assert del_resp.json()["travel_session"]["total_receipts_amount"] == 1800.0
    assert del_resp.json()["travel_session"]["transport_range_status"] == "WITHIN_RANGE"


def test_supervisor_geo_override_unlocks_start_work_gate(tmp_path: Path) -> None:
    client, clock, admin_headers, tech_headers, jc_id, _ = _setup_env(tmp_path)

    client.post(
        f"/api/ops/job-cards/{jc_id}/travel/depart",
        headers=tech_headers,
        json={"idempotency_key": "dep-ov-1", "departed_monotonic_ms": 10_000},
    )
    # Apply supervisor override for basement plant room with no GPS lock
    ov = client.post(
        f"/api/ops/job-cards/{jc_id}/travel/geo-override",
        headers=admin_headers,
        json={
            "idempotency_key": "ov-key-1",
            "reason": "Basement RO plant room blocks GPS satellite fix; confirmed on-site via call.",
            "approved_by": "Ops Supervisor Alice",
        },
    )
    assert ov.status_code == 200, ov.text
    assert ov.json()["travel_session"]["geo_sync_status"] == "ADMIN_OVERRIDE"
    assert ov.json()["travel_session"]["work_start_unlocked"] is True

    start_ok = client.post(f"/api/ops/job-cards/{jc_id}/start-work", headers=tech_headers, json={})
    assert start_ok.status_code == 200
    assert start_ok.json()["job_card"]["status"] == "In_Progress"
