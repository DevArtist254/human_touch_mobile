"""Phase 2 tests: 1000 LPH RO Plant Health, Shift Readings, PM-01..18 & Major Service API."""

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
from purveyor_auth.models import AllowedContact, RegisterAssetQrRequest, SubjectType


ADMIN_HEADERS = {"X-Admin-Key": "purveyor-admin-key"}
SITE_LAT = -1.3028
SITE_LNG = 36.8843


def _build_client() -> tuple[TestClient, PurveyorDatabase]:
    fixed_now = lambda: datetime(2026, 12, 22, 9, 0, 0, tzinfo=timezone.utc)
    db = PurveyorDatabase(":memory:")
    cfg = AuthConfig(expose_debug_otp=True, qr_otp_resend_cooldown_seconds=0)
    app = create_app(config=cfg, time_provider=fixed_now, db=db)
    return TestClient(app), db


def test_default_snapshot_matches_1000_lph_workbook_and_condition_pm_rule() -> None:
    client, _ = _build_client()
    resp = client.get("/api/admin/plant-health/RO-1000-001", headers=ADMIN_HEADERS)
    assert resp.status_code == 200
    snap = resp.json()

    assert snap["asset_id"] == "RO-1000-001"
    assert snap["plant_production_lph"] == 985.0
    assert snap["plant_production_pct"] == 98.5
    assert snap["consumables_tracked_count"] == 8
    assert snap["urgent_attention_count"] == 2
    assert snap["reorder_required_count"] == 2
    assert snap["pm_overdue_count"] == 2
    assert snap["pm_review_required_count"] == 3
    assert len(snap["pm_tasks"]) == 18
    assert len(snap["shift_readings"]) == 14
    assert len(snap["service_history"]) == 5

    # Condition-based tasks (PM-10, PM-16, PM-17, PM-18) must NEVER be OVERDUE solely by calendar date
    for code in ("PM-10", "PM-16", "PM-17", "PM-18"):
        task = next(t for t in snap["pm_tasks"] if t["code"] == code)
        assert task["status"] != "OVERDUE"
        assert task["next_due_date_iso"] is None


def test_shift_reading_formulas_idempotency_and_pm_auto_stamping() -> None:
    client, _ = _build_client()

    payload = {
        "date_iso": "2026-12-22",
        "shift_code": "AM",
        "filter_inlet_bar": 2.5,
        "filter_outlet_bar": 2.2,
        "ro_inlet_bar": 10.2,
        "ro_reject_bar": 9.7,
        "product_lph": 1000.0,
        "reject_lph": 750.0,
        "feed_conductivity_us_cm": 650.0,
        "product_conductivity_us_cm": 13.0,
        "temp_c": 25.0,
        "chemical_pct": 65.0,
        "hardness_mg_l": 2.0,
        "chlorine_mg_l": None,
        "leaks_detected": False,
        "operator_name": "Operator A",
    }

    r1 = client.post(
        "/api/assets/RO-1000-001/plant-health/shift-readings",
        json=payload,
        headers={**ADMIN_HEADERS, "X-Idempotency-Key": "shift-idem-001"},
    )
    assert r1.status_code == 200
    body1 = r1.json()
    assert body1["idempotent_replay"] is False
    reading = body1["reading"]
    assert reading["filter_delta_p_bar"] == 0.3
    assert reading["ro_delta_p_bar"] == 0.5
    assert reading["recovery_pct"] == 57.1
    assert reading["rejection_pct"] == 98.0
    assert reading["validation_warnings"] == []

    # Idempotent replay should not duplicate the row
    r2 = client.post(
        "/api/assets/RO-1000-001/plant-health/shift-readings",
        json=payload,
        headers={**ADMIN_HEADERS, "X-Idempotency-Key": "shift-idem-001"},
    )
    assert r2.status_code == 200
    body2 = r2.json()
    assert body2["idempotent_replay"] is True
    assert body2["reading"]["reading_id"] == reading["reading_id"]


def test_major_service_completion_resets_cartridge_health_and_pm16() -> None:
    client, _ = _build_client()

    # Complete cartridge replacement with verified after-metric 0.2 bar
    resp = client.post(
        "/api/admin/plant-health/RO-1000-001/service-history",
        json={
            "service_type": "CARTRIDGE_REPLACEMENT",
            "status": "COMPLETED",
            "trigger_reason": "High differential pressure (0.85 bar)",
            "before_metric": "0.85 bar",
            "after_metric": "0.20 bar",
            "after_metric_numeric": 0.20,
            "parts_materials": "5 x 5-micron cartridges",
            "technician_name": "Technician A",
            "verification_notes": "Verified clean differential after flush",
            "idempotency_key": "svc-idem-001",
        },
        headers=ADMIN_HEADERS,
    )
    assert resp.status_code == 200
    snap = resp.json()["snapshot"]
    cartridge = next(c for c in snap["consumables"] if c["category"] == "CARTRIDGE_FILTERS")
    assert cartridge["status"] == "HEALTHY"
    assert cartridge["health_pct"] >= 90

    pm16 = next(t for t in snap["pm_tasks"] if t["code"] == "PM-16")
    assert pm16["condition_review_required"] is False
    assert pm16["status"] == "MONITOR"


def test_operator_qr_session_enforces_strict_asset_scope() -> None:
    client, _ = _build_client()
    app = client.app
    auth_service = app.state.auth_service

    qr = auth_service.register_asset_qr_access(
        RegisterAssetQrRequest(
            asset_id="RO-1000-001",
            site_name="Mukuru Kiosk",
            site_lat=SITE_LAT,
            site_lng=SITE_LNG,
            geofence_radius_m=200.0,
            allowed_contacts=[
                AllowedContact(name="Jane Operator", contact="+254700112233", role=SubjectType.OPERATOR)
            ],
        )
    )
    ch = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr["qr_token_id"],
            "contact": "+254700112233",
            "lat": SITE_LAT,
            "lng": SITE_LNG,
            "channel": "sms",
        },
    )
    assert ch.status_code == 200
    ch_body = ch.json()
    ver = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": ch_body["challenge_id"],
            "otp_code": ch_body["debug_otp"],
            "lat": SITE_LAT,
            "lng": SITE_LNG,
        },
    )
    assert ver.status_code == 200
    token = ver.json()["access_token"]
    op_headers = {"Authorization": f"Bearer {token}"}

    # Allowed on scoped asset
    ok_resp = client.get("/api/assets/RO-1000-001/plant-health", headers=op_headers)
    assert ok_resp.status_code == 200

    # Forbidden on another asset
    denied_resp = client.get("/api/assets/RO-1000-OTHER/plant-health", headers=op_headers)
    assert denied_resp.status_code == 403


def test_admin_fleet_assets_overview_and_consumable_refill() -> None:
    client, _ = _build_client()
    # Refill regeneration salt to 100 kg
    refill = client.post(
        "/api/admin/plant-health/RO-1000-001/consumables/update",
        json={"category": "REGENERATION_SALT", "numeric_value": 100.0},
        headers=ADMIN_HEADERS,
    )
    assert refill.status_code == 200
    salt = next(c for c in refill.json()["snapshot"]["consumables"] if c["category"] == "REGENERATION_SALT")
    assert salt["status"] == "HEALTHY"
    assert salt["requires_reorder"] is False

    fleet = client.get("/api/admin/plant-health/assets", headers=ADMIN_HEADERS)
    assert fleet.status_code == 200
    body = fleet.json()
    assert body["count"] >= 1
    assert any(a["asset_id"] == "RO-1000-001" for a in body["assets"])


def test_generate_ro_preventive_maintenance_xlsx_and_pdf_reports() -> None:
    import io
    import zipfile

    client, _ = _build_client()

    # 1. Excel (.xlsx) report
    xlsx_resp = client.get(
        "/api/admin/plant-health/RO-1000-001/report?format=xlsx",
        headers=ADMIN_HEADERS,
    )
    assert xlsx_resp.status_code == 200
    assert "spreadsheetml.sheet" in xlsx_resp.headers["content-type"]
    assert "RO_1000LPH_Preventive_Maintenance_RO-1000-001" in xlsx_resp.headers["content-disposition"]

    with zipfile.ZipFile(io.BytesIO(xlsx_resp.content)) as zf:
        names = set(zf.namelist())
        assert {
            "[Content_Types].xml",
            "xl/workbook.xml",
            "xl/styles.xml",
            "xl/worksheets/sheet1.xml",
            "xl/worksheets/sheet2.xml",
            "xl/worksheets/sheet3.xml",
        }.issubset(names)

        sheet1 = zf.read("xl/worksheets/sheet1.xml").decode("utf-8")
        sheet2 = zf.read("xl/worksheets/sheet2.xml").decode("utf-8")
        sheet3 = zf.read("xl/worksheets/sheet3.xml").decode("utf-8")

        assert "1000 LPH RO | Preventive maintenance" in sheet1
        assert "PM-01" in sheet1 and "PM-18" in sheet1
        assert "COUNTIF(K6:K" in sheet1

        assert "1000 LPH RO | Shift readings" in sheet2
        assert "C5-D5" in sheet2
        assert "G5/(G5+H5)" in sheet2
        assert "1-(J5/I5)" in sheet2

        assert "1000 LPH RO | Major service history" in sheet3
        assert "Cartridge replacement" in sheet3
        assert "Assessment pending" in sheet3

    # 2. PDF (.pdf) report
    pdf_resp = client.get(
        "/api/admin/plant-health/RO-1000-001/report?format=pdf",
        headers=ADMIN_HEADERS,
    )
    assert pdf_resp.status_code == 200
    assert pdf_resp.headers["content-type"] == "application/pdf"
    assert pdf_resp.content.startswith(b"%PDF-1.4")
    assert b"1000 LPH RO | Preventive maintenance" in pdf_resp.content
    assert b"1000 LPH RO | Shift readings" in pdf_resp.content
    assert b"1000 LPH RO | Major service history" in pdf_resp.content


def test_ro_shift_alerts_and_operator_checklist_sync_to_chat_and_plant_health() -> None:
    client, app = _build_client()
    asset_id = "RO-ALERTS-01"

    # 1. Commission an RO asset with PM-aligned operator checklist items
    comm_resp = client.post(
        "/api/admin/asset-builder/commission",
        json={
            "asset_id": asset_id,
            "asset_name": "1000 LPH RO Plant — Alert Test",
            "system_type": "RO_Plant",
            "site_name": "Mukuru Kwa Njenga",
            "site_lat": -1.3028,
            "site_lng": 36.8843,
            "geofence_radius_m": 250.0,
            "components": [
                {
                    "erpnext_item_code": "RO-MEM-4040",
                    "item_name": "4040 RO Membrane",
                    "qty": 2,
                    "uom": "Nos",
                    "valuation_rate": 25000.0,
                }
            ],
            "operator_checklist": [
                {
                    "item_id": "chk-chem-1",
                    "check_type": "CHEMICAL_TANK_LEVEL",
                    "title": "Antiscalant Chemical Tank Level Check (PM-05)",
                    "chemical_name": "RO Antiscalant",
                    "tank_capacity_liters": 50.0,
                    "low_level_alert_pct": 25.0,
                    "cadence": "DAILY",
                    "unit_label": "%",
                },
                {
                    "item_id": "chk-hard-1",
                    "check_type": "VISUAL_PRESSURE",
                    "title": "Softener Outlet Hardness Test (PM-07)",
                    "cadence": "DAILY",
                    "target_min": 0.0,
                    "target_max": 5.0,
                    "unit_label": "mg/L",
                },
                {
                    "item_id": "chk-dp-1",
                    "check_type": "VISUAL_PRESSURE",
                    "title": "Cartridge Filter Pressure Drop ΔP (PM-09)",
                    "cadence": "DAILY",
                    "target_min": 0.1,
                    "target_max": 0.8,
                    "unit_label": "bar",
                },
            ],
        },
        headers=ADMIN_HEADERS,
    )
    assert comm_resp.status_code == 200

    # 2. Submit operator checklist with low antiscalant (18%), high hardness (7.5 mg/L), and high cartridge ΔP (0.9 bar)
    chk_list = client.get(f"/api/ops/assets/{asset_id}/operator-checklist", headers=ADMIN_HEADERS).json()["operator_checklist"]
    by_title = {item["title"]: item["item_id"] for item in chk_list}
    submit_resp = client.post(
        f"/api/ops/assets/{asset_id}/operator-checklist/submit",
        json={
            "idempotency_key": "chk-ro-sync-1",
            "responses": [
                {"item_id": by_title["Antiscalant Chemical Tank Level Check (PM-05)"], "checked": True, "tank_level_pct": 18.0},
                {"item_id": by_title["Softener Outlet Hardness Test (PM-07)"], "checked": True, "numeric_value": 7.5},
                {"item_id": by_title["Cartridge Filter Pressure Drop ΔP (PM-09)"], "checked": True, "numeric_value": 0.90},
            ],
        },
        headers=ADMIN_HEADERS,
    )
    assert submit_resp.status_code == 200
    submit_body = submit_resp.json()
    assert submit_body["ro_plant_health_synced"] is True
    assert {"PM-05", "PM-07", "PM-09", "PM-16"}.issubset(set(submit_body["ro_pm_codes_updated"]))
    assert len(submit_body["ro_alerts_emitted"]) >= 2

    # 3. Verify Plant Health snapshot reflects checklist updates
    snap = client.get(f"/api/admin/plant-health/{asset_id}", headers=ADMIN_HEADERS).json()
    assert snap["stock_state"]["antiscalant_liters"] == 9.0
    assert snap["stock_state"]["hardness_mg_l"] == 7.5
    assert snap["stock_state"]["cartridge_delta_p_bar"] == 0.9

    # 4. Log a shift with chlorine breakthrough + leak and verify ANOMALY_ALERT cards land in #asset-<asset_id> chat
    shift_resp = client.post(
        f"/api/admin/plant-health/{asset_id}/shift-readings",
        json={
            "idempotency_key": "shift-chlorine-alert-1",
            "shift_code": "AM",
            "filter_inlet_bar": 2.6,
            "filter_outlet_bar": 2.3,
            "ro_inlet_bar": 10.2,
            "ro_reject_bar": 9.7,
            "product_lph": 980.0,
            "reject_lph": 750.0,
            "feed_conductivity_us_cm": 650.0,
            "product_conductivity_us_cm": 14.0,
            "temp_c": 25.0,
            "chemical_pct": 18.0,
            "hardness_mg_l": 7.5,
            "chlorine_mg_l": 0.20,
            "leaks_detected": True,
            "operator_name": "Operator A",
        },
        headers=ADMIN_HEADERS,
    )
    assert shift_resp.status_code == 200
    assert len(shift_resp.json()["alerts_emitted"]) >= 2

    # Verify engine alert cards exist in the asset's chat channel
    chat_msgs = app.state.db.list_chat_messages(f"asset-{asset_id}")
    alert_kinds = {m["message_kind"] for m in chat_msgs}
    assert "ANOMALY_ALERT" in alert_kinds
    assert "FILTER_CHANGE_ALERT" in alert_kinds
    assert any("chlorine" in m["body_text"].lower() for m in chat_msgs)

    # 5. Complete a PM task and verify a Major Service -> both emit timeline cards into #asset-<asset_id>
    pm_resp = client.post(
        f"/api/admin/plant-health/{asset_id}/pm-tasks/PM-11/complete",
        json={"observation": "Dosing pump primed; stroke verified", "completed_date_iso": "2026-12-23"},
        headers=ADMIN_HEADERS,
    )
    assert pm_resp.status_code == 200

    svc_resp = client.post(
        f"/api/admin/plant-health/{asset_id}/major-services",
        json={
            "idempotency_key": "svc-chat-card-1",
            "service_type": "CARTRIDGE_REPLACEMENT",
            "status": "COMPLETED",
            "trigger_reason": "High cartridge ΔP",
            "before_metric": "0.90 bar",
            "after_metric": "0.20 bar",
            "after_metric_numeric": 0.20,
            "parts_materials": "5x 5-micron cartridges",
            "technician_name": "Technician A",
            "verification_notes": "Differential restored",
        },
        headers=ADMIN_HEADERS,
    )
    assert svc_resp.status_code == 200

    updated_msgs = app.state.db.list_chat_messages(f"asset-{asset_id}")
    assert any("[RO PM COMPLETED]" in m["body_text"] and "PM-11" in m["body_text"] for m in updated_msgs)
    assert any("[RO SERVICE VERIFIED]" in m["body_text"] and "0.90 bar" in m["body_text"] for m in updated_msgs)



