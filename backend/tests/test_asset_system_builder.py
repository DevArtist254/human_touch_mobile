"""Tests for the Value-Based Asset System Builder (BOM valuation, FilterMediaUnits, QR Geofence, Chat & Operator Checklist)."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import sys
from fastapi.testclient import TestClient
import pytest

BACKEND_DIR = Path(__file__).resolve().parents[1]
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


class MutableClock:
    def __init__(self, initial: datetime) -> None:
        self.current = initial

    def __call__(self) -> datetime:
        return self.current


def _setup_builder_env():
    clock = MutableClock(datetime(2026, 6, 15, 8, 30, tzinfo=timezone.utc))
    cfg = AuthConfig(admin_api_key="test-admin-key", expose_debug_otp=True)
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=clock, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "test-admin-key"}
    return client, clock, db, admin_headers


def _sample_ro_build_payload(asset_id: str = "RO-LIMURU-02") -> dict:
    return {
        "asset_id": asset_id,
        "asset_name": "Commercial RO Bottling Plant 1000 LPH",
        "system_type": "RO_Plant",
        "client_name": "Highlands Dairy Ltd",
        "erpnext_customer_id": "CUST-HIGHLANDS-DAIRY",
        "site_name": "Limuru Bottling Plant",
        "site_location": "Limuru Industrial Park, Gate B",
        "site_lat": -1.1136,
        "site_lng": 36.6421,
        "geofence_radius_m": 200.0,
        "baseline_meter_reading_m3": 12.5,
        "baseline_meter_photo_uri": "https://media.purveyor.co.ke/commission/ro-limuru-02-baseline.jpg",
        "currency": "KES",
        "components": [
            {
                "erpnext_item_code": "ITEM-SKID-SS304-RO",
                "item_name": "SS304 Welded RO Skid Frame + Control Panel",
                "qty": 1,
                "uom": "Set",
                "valuation_rate": 95000.0,
                "line_value": 1.0,  # Intentionally tampered to verify server recomputes authoritatively
                "is_filter_consumable": False,
            },
            {
                "erpnext_item_code": "ITEM-FRP-SAND-1354",
                "item_name": "FRP 1354 Multimedia Silica Sand Vessel",
                "qty": 1,
                "uom": "Set",
                "valuation_rate": 42000.0,
                "is_filter_consumable": True,
                "technology_type": "Sand_Multimedia",
                "rated_volume_capacity_m3": 2400.0,
                "rated_contaminant_load": 180.0,
                "head_type": "AUTOMATIC",
                "auto_schedule_mode": "DAILY",
                "auto_interval_days": 1,
                "auto_cycles_per_interval": 1,
                "operator_check_cadence": "WEEKLY",
                "backwash_volume_threshold_m3": 120.0,
            },
            {
                "erpnext_item_code": "ITEM-FRP-GAC-1354",
                "item_name": "FRP 1354 Activated Carbon Vessel",
                "qty": 1,
                "uom": "Set",
                "valuation_rate": 48500.0,
                "is_filter_consumable": True,
                "technology_type": "Activated_Carbon",
                "rated_volume_capacity_m3": 1800.0,
                "rated_contaminant_load": 95.0,
                "head_type": "AUTOMATIC",
                "auto_schedule_mode": "EVERY_N_DAYS",
                "auto_interval_days": 3,
                "auto_cycles_per_interval": 2,
                "operator_check_cadence": "BI_WEEKLY",
                "backwash_volume_threshold_m3": 150.0,
            },
            {
                "erpnext_item_code": "ITEM-RO-4040-MEMB",
                "item_name": "RO Membrane 4040 Brackish Water",
                "qty": 2,
                "uom": "Nos",
                "valuation_rate": 28500.0,
                "is_filter_consumable": True,
                "technology_type": "RO_Membrane",
                "rated_volume_capacity_m3": 4500.0,
                "rated_contaminant_load": 320.0,
                "head_type": "MANUAL",
                "backwash_volume_threshold_m3": 400.0,
            },
        ],
        "assembly_cost_lines": [
            {"label": "Workshop Skid Fabrication", "category": "Assembly_Labor", "amount": 35000.0},
            {"label": "Site Installation & Commissioning", "category": "Commissioning", "amount": 28000.0},
        ],
        "data_sheet": {
            "design_flow_m3h": 1.0,
            "recovery_rate_pct": 68.0,
            "operating_pressure_bar": 11.5,
            "target_tds_ppm": 45.0,
            "pump_spec": "CNP CDL4-160 2.2kW",
            "power_spec": "415V 3-Phase / 50Hz",
            "custom_specs": {"Membrane Array": "2 x 4040 TFC"},
        },
        "operator_checklist": [
            {
                "check_type": "CHEMICAL_TANK_LEVEL",
                "title": "Antiscalant Chemical Tank Level Check",
                "instructions": "Record tank sight-gauge % remaining",
                "required": True,
                "chemical_name": "RO Antiscalant (Genesys LF)",
                "tank_capacity_liters": 100.0,
                "low_level_alert_pct": 20.0,
                "cadence": "DAILY",
                "unit_label": "%",
            },
            {
                "check_type": "CAMERA_METER_CAPTURE",
                "title": "Daily Permeate Volume Meter Capture (m3)",
                "instructions": "Photo totalizer register",
                "required": True,
                "cadence": "DAILY",
                "unit_label": "m3",
            },
            {
                "check_type": "AUTO_HEAD_VERIFICATION",
                "title": "Verify Auto Sand Head Schedule",
                "instructions": "Confirm DAILY 1x/day backwash timer",
                "required": True,
                "cadence": "WEEKLY",
            },
        ],
        "allowed_contacts": [
            {"contact": "+254712345678", "name": "Grace Wanjiku", "role": "Operator"},
            {"contact": "ops@highlandsdairy.co.ke", "name": "Peter Kamau", "role": "Client_Signer"},
        ],
    }


def test_valuation_rollup_accuracy_and_template_save_load():
    client, _, _, admin_headers = _setup_builder_env()

    payload = _sample_ro_build_payload("RO-VAL-TEST-01")
    resp = client.post("/api/admin/asset-builds", headers=admin_headers, json=payload)
    assert resp.status_code == 200, resp.text
    data = resp.json()

    # Components: 95,000 + 42,000 + 48,500 + (2 * 28,500 = 57,000) = KES 242,500.00
    # Assembly/Commissioning: 35,000 + 28,000 = KES 63,000.00
    # Total Asset Build Value: KES 305,500.00
    val = data["valuation"]
    assert val["currency"] == "KES"
    assert val["components_total_value"] == pytest.approx(242500.0)
    assert val["assembly_and_commissioning_cost"] == pytest.approx(63000.0)
    assert val["total_asset_build_value"] == pytest.approx(305500.0)

    # Tampered client line_value on row 0 was overridden server-side
    skid_row = data["build"]["components"][0]
    assert skid_row["line_value"] == pytest.approx(95000.0)
    membrane_row = data["build"]["components"][3]
    assert membrane_row["line_value"] == pytest.approx(57000.0)

    # Save & load reusable build template
    tpl_resp = client.post(
        "/api/admin/asset-build-templates",
        headers=admin_headers,
        json={
            "template_name": "RO 1000LPH Bottling Standard",
            "system_type": "RO_Plant",
            "description": "Standard Kenyan RO bottling build",
            "components": payload["components"],
            "assembly_cost_lines": payload["assembly_cost_lines"],
            "data_sheet": payload["data_sheet"],
            "operator_checklist": payload["operator_checklist"],
        },
    )
    assert tpl_resp.status_code == 200, tpl_resp.text
    tpl_list = client.get("/api/admin/asset-build-templates", headers=admin_headers, params={"system_type": "RO_Plant"})
    assert tpl_list.status_code == 200
    assert tpl_list.json()["count"] == 1
    saved_tpl = tpl_list.json()["templates"][0]
    assert saved_tpl["template_payload"]["total_asset_build_value"] == pytest.approx(305500.0)


def test_commission_spawns_filter_units_with_automatic_and_manual_backwash_and_erpnext_hooks():
    client, _, db, admin_headers = _setup_builder_env()

    draft_resp = client.post("/api/admin/asset-builds", headers=admin_headers, json=_sample_ro_build_payload("RO-LIMURU-02"))
    assert draft_resp.status_code == 200
    build_id = draft_resp.json()["build"]["build_id"]

    comm_resp = client.post(
        f"/api/admin/asset-builds/{build_id}/commission",
        headers=admin_headers,
        json={
            "create_erpnext_bom": True,
            "create_erpnext_stock_entry": True,
            "create_erpnext_asset": True,
            "source_warehouse": "Main Depot - PURV",
            "commissioned_by": "admin_nairobi",
        },
    )
    assert comm_resp.status_code == 200, comm_resp.text
    res = comm_resp.json()

    assert res["build"]["status"] == "Commissioned"
    assert res["valuation"]["total_asset_build_value"] == pytest.approx(305500.0)

    # ERPNext hooks carry KES currency and authoritative valuation
    assert res["erpnext"]["bom"]["currency"] == "KES"
    assert res["erpnext"]["bom"]["total_cost"] == pytest.approx(305500.0)
    assert res["erpnext"]["stock_entry"]["stock_entry_type"] == "Manufacture"
    assert res["erpnext"]["stock_entry"]["total_outgoing_value"] == pytest.approx(242500.0)
    assert res["erpnext"]["asset"]["gross_purchase_amount"] == pytest.approx(305500.0)
    assert res["erpnext"]["asset"]["currency"] == "KES"

    # Exactly 3 FilterMediaUnits spawned (the structural SS304 skid row is NOT a filter consumable)
    units = db.list_filter_units("RO-LIMURU-02")
    assert len(units) == 3

    sand = next(u for u in units if u["technology_type"] == "Sand_Multimedia")
    assert sand["head_type"] == "AUTOMATIC"
    assert sand["auto_schedule_mode"] == "DAILY"
    assert sand["auto_interval_days"] == 1
    assert sand["auto_cycles_per_interval"] == 1
    assert sand["operator_check_cadence"] == "WEEKLY"
    assert sand["auto_head_check_interval_days"] == 7
    assert sand["auto_head_configured_schedule"] == "DAILY (1x/day)"
    assert sand["rated_capacity_m3"] == pytest.approx(2400.0)
    assert sand["rated_contaminant_load"] == pytest.approx(180.0)

    carbon = next(u for u in units if u["technology_type"] == "Activated_Carbon")
    assert carbon["head_type"] == "AUTOMATIC"
    assert carbon["auto_schedule_mode"] == "EVERY_N_DAYS"
    assert carbon["auto_interval_days"] == 3
    assert carbon["auto_cycles_per_interval"] == 2
    assert carbon["operator_check_cadence"] == "BI_WEEKLY"
    assert carbon["auto_head_check_interval_days"] == 14
    assert carbon["auto_head_configured_schedule"] == "EVERY_3_DAYS (2x/3d)"

    membrane = next(u for u in units if u["technology_type"] == "RO_Membrane")
    assert membrane["head_type"] == "MANUAL"
    assert membrane["auto_head_configured_schedule"] is None
    assert membrane["rated_capacity_m3"] == pytest.approx(4500.0)

    # Commissioning baseline volume reading recorded
    assert res["baseline_reading"] is not None
    assert res["baseline_reading"]["confirmed_volume_m3"] == pytest.approx(12.5)


def test_commission_creates_chat_channel_qr_geofence_and_scoped_operator_checklist_with_chemical_alerts():
    client, clock, _, admin_headers = _setup_builder_env()

    # Commission Asset A directly in one call
    comm_a = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        params={"commission_now": "true"},
        json=_sample_ro_build_payload("RO-LIMURU-A"),
    )
    assert comm_a.status_code == 200, comm_a.text
    res_a = comm_a.json()

    # Also commission a second Asset B to verify cross-asset scope isolation
    comm_b = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        params={"commission_now": "true"},
        json=_sample_ro_build_payload("RO-RUIRU-B"),
    )
    assert comm_b.status_code == 200, comm_b.text

    # 1. Verify #asset-RO-LIMURU-A channel and ASSET_COMMISSIONED_CARD created
    assert res_a["chat_channel"]["channel_id"] == "asset-RO-LIMURU-A"
    assert res_a["chat_channel"]["channel_name"] == "ro-limuru-a"
    assert res_a["commissioned_card"]["message_kind"] == "ASSET_COMMISSIONED_CARD"
    assert res_a["commissioned_card"]["sender_type"] == "ENGINE_PROGRAM"
    assert "KES 305,500.00" in res_a["commissioned_card"]["body_text"]

    qr_token_id = res_a["asset_qr_access"]["qr_token_id"]
    assert res_a["asset_qr_access"]["site_lat"] == pytest.approx(-1.1136)
    assert res_a["asset_qr_access"]["geofence_radius_m"] == pytest.approx(200.0)

    # 2. Authenticate QR-scoped Operator on-site inside the newly bound geofence
    chal = client.post(
        "/auth/qr/challenge",
        json={
            "qr_token_id": qr_token_id,
            "asset_id": "RO-LIMURU-A",
            "contact": "+254712345678",
            "channel": "sms",
        },
    )
    assert chal.status_code == 200, chal.text
    verify = client.post(
        "/auth/qr/verify",
        json={
            "challenge_id": chal.json()["challenge_id"],
            "otp_code": chal.json()["debug_otp"],
            "location": {"lat": -1.1136, "lng": 36.6421, "accuracy_m": 15.0},
        },
    )
    assert verify.status_code == 200, verify.text
    op_headers = {"Authorization": f"Bearer {verify.json()['access_token']}"}

    # 3. Operator reads #asset-RO-LIMURU-A: sees ASSET_COMMISSIONED_CARD with ALL build valuation stripped!
    chat_resp = client.get(
        "/api/ops/chat/messages",
        headers=op_headers,
        params={"channel_id": "asset-RO-LIMURU-A"},
    )
    assert chat_resp.status_code == 200
    card = next(m for m in chat_resp.json()["messages"] if m["message_kind"] == "ASSET_COMMISSIONED_CARD")
    assert "Build Value" not in card["body_text"]
    assert "305,500" not in card["body_text"]
    assert "total_asset_build_value" not in card["structured_payload"]
    assert "components_total_value" not in card["structured_payload"]
    assert "erpnext_bom_id" not in card["structured_payload"]

    # 4. Operator fetches scoped machine checklist (including chemical tank thresholds)
    chk_resp = client.get("/api/ops/assets/RO-LIMURU-A/operator-checklist", headers=op_headers)
    assert chk_resp.status_code == 200, chk_resp.text
    chk_data = chk_resp.json()
    assert chk_data["asset_id"] == "RO-LIMURU-A"
    assert "total_asset_build_value" not in chk_data
    chem_item = next(i for i in chk_data["operator_checklist"] if i["check_type"] == "CHEMICAL_TANK_LEVEL")
    assert chem_item["chemical_name"] == "RO Antiscalant (Genesys LF)"
    assert chem_item["tank_capacity_liters"] == pytest.approx(100.0)
    assert chem_item["low_level_alert_pct"] == pytest.approx(20.0)

    # Cross-asset checklist access strictly blocked!
    cross_resp = client.get("/api/ops/assets/RO-RUIRU-B/operator-checklist", headers=op_headers)
    assert cross_resp.status_code == 403
    assert cross_resp.json()["error_code"] == "ASSET_SCOPE_VIOLATION"

    # 5. Operator submits checklist with Antiscalant at 15% (<= 20% threshold) -> emits alert to #asset-RO-LIMURU-A!
    sub_resp = client.post(
        "/api/ops/assets/RO-LIMURU-A/operator-checklist/submit",
        headers=op_headers,
        json={
            "idempotency_key": "chk-sub-limuru-001",
            "responses": [
                {"item_id": chem_item["item_id"], "checked": True, "tank_level_pct": 15.0},
            ],
            "device_timestamp": clock().isoformat(),
        },
    )
    assert sub_resp.status_code == 200, sub_resp.text
    sub_data = sub_resp.json()
    assert len(sub_data["low_chemical_alerts"]) == 1
    assert sub_data["low_chemical_alerts"][0]["chemical_name"] == "RO Antiscalant (Genesys LF)"

    # Alert card appears in #asset-RO-LIMURU-A
    chat_after = client.get(
        "/api/ops/chat/messages",
        headers=admin_headers,
        params={"channel_id": "asset-RO-LIMURU-A"},
    )
    assert chat_after.status_code == 200
    assert any(
        m["message_kind"] == "FILTER_CHANGE_ALERT" and "Low Chemical Tank Level" in m["body_text"]
        for m in chat_after.json()["messages"]
    )


def test_reusing_static_template_ids_across_multiple_builds_and_duplicate_asset_conflict() -> None:
    """Two distinct assets sharing static template line_id/item_id values must both commission cleanly,
    while re-commissioning an already commissioned asset_id must return 409 BUILD_ALREADY_COMMISSIONED.
    """
    client, _clock, _db, admin_headers = _setup_builder_env()

    def _payload_with_static_template_ids(asset_id: str) -> dict:
        payload = _sample_ro_build_payload(asset_id=asset_id)
        for idx, comp in enumerate(payload["components"], start=1):
            comp["line_id"] = f"tpl-c{idx}"
        for idx, chk in enumerate(payload["operator_checklist"], start=1):
            chk["item_id"] = f"tpl-chk-{idx}"
        return payload

    # 1. Commission first asset with static template IDs (tpl-c1.., tpl-chk-1..)
    first = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        params={"commission_now": "true"},
        json=_payload_with_static_template_ids("RO-TPL-REUSE-01"),
    )
    assert first.status_code == 200, first.text
    first_build = first.json()["build"]
    first_line_ids = {c["line_id"] for c in first_build["components"]}
    first_item_ids = {c["item_id"] for c in first_build["operator_checklist"]}
    assert all(lid.startswith(f"{first_build['build_id']}-") for lid in first_line_ids)
    assert all(iid.startswith(f"{first_build['build_id']}-") for iid in first_item_ids)

    # 2. Commission second distinct asset reusing the exact same static template IDs — must NOT 500!
    second = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        params={"commission_now": "true"},
        json=_payload_with_static_template_ids("RO-TPL-REUSE-02"),
    )
    assert second.status_code == 200, second.text
    second_build = second.json()["build"]
    second_line_ids = {c["line_id"] for c in second_build["components"]}
    second_item_ids = {c["item_id"] for c in second_build["operator_checklist"]}
    assert first_line_ids.isdisjoint(second_line_ids)
    assert first_item_ids.isdisjoint(second_item_ids)

    # 3. Re-commissioning an already commissioned asset_id returns structured 409 conflict
    duplicate = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        params={"commission_now": "true"},
        json=_payload_with_static_template_ids("RO-TPL-REUSE-01"),
    )
    assert duplicate.status_code == 409, duplicate.text
    assert duplicate.json()["error_code"] == "BUILD_ALREADY_COMMISSIONED"

