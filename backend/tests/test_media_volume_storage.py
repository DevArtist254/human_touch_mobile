"""Tests for Docker-volume-backed Photo & Technical Data Sheet Storage via FastAPI backend."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import sys

from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


MINIMAL_JPEG = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00\xff\xd9"
MINIMAL_PNG = (
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
    b"\x08\x02\x00\x00\x00\x90wS\xde\x00\x00\x00\x0cIDATx\x9cc```\x00\x00"
    b"\x00\x04\x00\x01\xf6\x178U\x00\x00\x00\x00IEND\xaeB`\x82"
)
MINIMAL_PDF = b"%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n"


def _make_volume_env(tmp_path: Path):
    photos_vol = tmp_path / "vol_photos"
    datasheets_vol = tmp_path / "vol_datasheets"
    db_file = tmp_path / "purveyor_ops.db"
    now = datetime(2026, 6, 20, 10, 0, tzinfo=timezone.utc)
    cfg = AuthConfig(
        admin_api_key="test-admin-key",
        expose_debug_otp=True,
        database_path=str(db_file),
        photos_dir=str(photos_vol),
        datasheets_dir=str(datasheets_vol),
        public_base_url="https://backend.devartist.art",
    )
    db = PurveyorDatabase(str(db_file))
    app = create_app(config=cfg, time_provider=lambda: now, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}
    return client, db, photos_vol, datasheets_vol, admin_headers, now


def test_photos_and_attachments_persist_in_photos_volume_and_serve_through_backend(
    tmp_path: Path,
) -> None:
    client, _db, photos_vol, _datasheets_vol, admin_headers, _now = _make_volume_env(tmp_path)

    # 1. Upload standalone baseline meter photo into photos volume
    photo_resp = client.post(
        "/api/ops/photos",
        headers=admin_headers,
        data={"asset_id": "RO-VOL-01", "category": "baseline_meter"},
        files={"file": ("meter_baseline.jpg", MINIMAL_JPEG, "image/jpeg")},
    )
    assert photo_resp.status_code == 200, photo_resp.text
    photo_body = photo_resp.json()
    photo = photo_body["photo"]
    assert photo_body["content_path"] == f"/api/ops/photos/{photo['photo_id']}/content"
    assert photo_body["content_url"] == f"https://backend.devartist.art/api/ops/photos/{photo['photo_id']}/content"
    stored_file = photos_vol / photo["storage_rel_path"]
    assert stored_file.is_file()
    assert stored_file.read_bytes() == MINIMAL_JPEG

    # Read photo back through backend
    dl_photo = client.get(photo_body["content_path"], headers=admin_headers)
    assert dl_photo.status_code == 200
    assert dl_photo.headers["content-type"].startswith("image/jpeg")
    assert dl_photo.content == MINIMAL_JPEG

    # 2. Upload chat photo attachment into photos volume (attachments subfolder) and verify real backend URL
    att_resp = client.post(
        "/api/ops/chat/attachments",
        headers=admin_headers,
        data={
            "idempotency_key": "att-vol-001",
            "asset_id": "RO-VOL-01",
            "photo_tag": "Before_Work",
            "caption": "Pre-service filter vessel",
        },
        files={"file": ("before.png", MINIMAL_PNG, "image/png")},
    )
    assert att_resp.status_code == 200, att_resp.text
    att = att_resp.json()["attachment"]
    assert "media.purveyor.ops" not in att["remote_url"]
    assert att["remote_url"] == f"https://backend.devartist.art/api/ops/chat/attachments/{att['attachment_id']}/content"
    att_disk = photos_vol / "attachments" / f"{att['attachment_id']}.png"
    assert att_disk.is_file()
    assert att_disk.read_bytes() == MINIMAL_PNG

    dl_att = client.get(f"/api/ops/chat/attachments/{att['attachment_id']}/content", headers=admin_headers)
    assert dl_att.status_code == 200
    assert dl_att.content == MINIMAL_PNG

    # 3. Reject disguised non-image file bytes
    bad_resp = client.post(
        "/api/ops/photos",
        headers=admin_headers,
        data={"asset_id": "RO-VOL-01", "category": "general"},
        files={"file": ("fake.jpg", b"not-a-real-jpeg", "image/jpeg")},
    )
    assert bad_resp.status_code == 400
    assert bad_resp.json()["error_code"] == "INVALID_PHOTO_TYPE"


def test_datasheets_persist_in_datasheets_volume_and_enforce_asset_scope(
    tmp_path: Path,
) -> None:
    client, db, _photos_vol, datasheets_vol, admin_headers, now = _make_volume_env(tmp_path)

    # Seed QR access for two assets so we can test QR-scoped operator access
    db.create_asset_qr_access(
        qr_token_id="QR-RO-A",
        asset_id="RO-A",
        site_name="Plant A",
        site_lat=-1.11,
        site_lng=36.64,
        geofence_radius_m=200.0,
        allowed_contacts=[{
            "contact": "+254711000111",
            "phone": "+254711000111",
            "email": "",
            "name": "Op A",
            "contact_name": "Op A",
            "role": "Operator",
        }],
        is_active=True,
        expires_at=None,
        created_at=now,
    )

    # 1. Admin uploads PDF datasheet for RO-A and PNG datasheet for RO-B
    ds_a = client.post(
        "/api/ops/assets/RO-A/datasheets",
        headers=admin_headers,
        data={"title": "RO-A Commissioning Spec Sheet"},
        files={"file": ("ro_a_spec.pdf", MINIMAL_PDF, "application/pdf")},
    )
    assert ds_a.status_code == 200, ds_a.text
    ds_a_body = ds_a.json()
    ds_a_rec = ds_a_body["datasheet"]
    assert ds_a_body["content_url"] == f"https://backend.devartist.art/api/ops/datasheets/{ds_a_rec['datasheet_id']}/content"
    assert (datasheets_vol / ds_a_rec["storage_rel_path"]).read_bytes() == MINIMAL_PDF

    ds_b = client.post(
        "/api/ops/assets/RO-B/datasheets",
        headers=admin_headers,
        data={"title": "RO-B Piping Diagram"},
        files={"file": ("ro_b_diagram.png", MINIMAL_PNG, "image/png")},
    )
    assert ds_b.status_code == 200, ds_b.text
    ds_b_rec = ds_b.json()["datasheet"]

    # 2. Authenticate QR-scoped operator on RO-A
    chal = client.post(
        "/auth/qr/challenge",
        json={"qr_token_id": "QR-RO-A", "asset_id": "RO-A", "contact": "+254711000111", "channel": "sms"},
    )
    assert chal.status_code == 200, chal.text
    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": chal.json()["debug_otp"],
            "location": {"lat": -1.11, "lng": 36.64, "accuracy_m": 12.0},
        },
    )
    assert verify.status_code == 200, verify.text
    op_headers = {"Authorization": f"Bearer {verify.json()['access_token']}"}

    # Operator on RO-A can list & read RO-A's datasheet directly from the backend volume
    list_a = client.get("/api/ops/assets/RO-A/datasheets", headers=op_headers)
    assert list_a.status_code == 200
    assert list_a.json()["count"] == 1
    assert list_a.json()["datasheets"][0]["datasheet_id"] == ds_a_rec["datasheet_id"]

    dl_a = client.get(f"/api/ops/datasheets/{ds_a_rec['datasheet_id']}/content", headers=op_headers)
    assert dl_a.status_code == 200
    assert dl_a.headers["content-type"].startswith("application/pdf")
    assert dl_a.content == MINIMAL_PDF

    # Operator checklist payload also exposes RO-A's datasheets
    chk_a = client.get("/api/ops/assets/RO-A/operator-checklist", headers=op_headers)
    assert chk_a.status_code == 200
    assert len(chk_a.json()["datasheets"]) == 1
    assert chk_a.json()["data_sheet"]["spec_sheet_url"] == ds_a_body["content_url"]

    # Operator on RO-A is strictly blocked from RO-B's datasheet and from uploading datasheets
    dl_b = client.get(f"/api/ops/datasheets/{ds_b_rec['datasheet_id']}/content", headers=op_headers)
    assert dl_b.status_code == 403
    assert dl_b.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    op_upload = client.post(
        "/api/ops/assets/RO-A/datasheets",
        headers=op_headers,
        data={"title": "Unauthorized"},
        files={"file": ("x.pdf", MINIMAL_PDF, "application/pdf")},
    )
    assert op_upload.status_code == 403
    assert op_upload.json()["error_code"] == "DATASHEET_UPLOAD_FORBIDDEN"
