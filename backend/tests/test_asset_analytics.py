"""Tests for Single-Asset Deep-Dive Analytics endpoint."""

from __future__ import annotations

from datetime import datetime, timezone
from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase


ADMIN_HEADERS = {"X-Admin-Key": "test-admin-key"}


def _build_client() -> TestClient:
    cfg = AuthConfig(
        signing_secret="test-jwt-secret-key-for-single-asset-analytics",
        admin_api_key="test-admin-key",
        database_path=":memory:",
    )
    db = PurveyorDatabase(":memory:")
    now = datetime(2026, 7, 10, 10, 0, 0, tzinfo=timezone.utc)
    app = create_app(config=cfg, db=db, time_provider=lambda: now)
    return TestClient(app)


def test_single_asset_analytics_empty_db():
    client = _build_client()
    res = client.get("/api/admin/assets/analytics?days=30", headers=ADMIN_HEADERS)
    assert res.status_code == 200
    body = res.json()
    assert body["has_live_data"] is False
    assert body["available_assets"] == []


def test_single_asset_analytics_aggregates_build_filters_and_job_costs():
    client = _build_client()

    # 1. Commission an RO plant build with 2 tracked filter units & technical data sheet
    build_res = client.post(
        "/api/admin/asset-builds?commission_now=true",
        headers=ADMIN_HEADERS,
        json={
            "asset_id": "RO-LIMURU-01",
            "asset_name": "Commercial RO Plant 1000 LPH",
            "system_type": "RO_Plant",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru Industrial Park",
            "site_lat": -1.1136,
            "site_lng": 36.6421,
            "geofence_radius_m": 200,
            "currency": "KES",
            "components": [
                {
                    "erpnext_item_code": "ITEM-FRP-SAND-1354",
                    "item_name": "FRP 1354 Sand Vessel",
                    "qty": 1,
                    "uom": "Set",
                    "valuation_rate": 42000,
                    "is_filter_consumable": True,
                    "technology_type": "Sand_Multimedia",
                    "rated_volume_capacity_m3": 2400,
                    "head_type": "AUTOMATIC",
                    "auto_schedule_mode": "DAILY",
                    "auto_interval_days": 1,
                    "auto_cycles_per_interval": 1,
                    "operator_check_cadence": "WEEKLY",
                    "backwash_volume_threshold_m3": 120,
                },
                {
                    "erpnext_item_code": "ITEM-RO-4040-MEMB",
                    "item_name": "RO Membrane 4040",
                    "qty": 2,
                    "uom": "Nos",
                    "valuation_rate": 28500,
                    "is_filter_consumable": True,
                    "technology_type": "RO_Membrane",
                    "rated_volume_capacity_m3": 4500,
                    "head_type": "MANUAL",
                },
            ],
            "assembly_cost_lines": [
                {"label": "Commissioning", "category": "Commissioning", "amount": 25000, "notes": ""}
            ],
            "data_sheet": {
                "design_flow_m3h": 1.0,
                "recovery_rate_pct": 68,
                "operating_pressure_bar": 11.5,
                "target_tds_ppm": 45,
                "pump_spec": "CNP CDL4-160",
                "power_spec": "415V 3-Phase",
            },
            "allowed_contacts": [
                {"contact": "+254712345678", "name": "Grace Wanjiku", "role": "Operator"}
            ],
        },
    )
    assert build_res.status_code == 200, build_res.text

    # 2. Dispatch an asset-linked Job Card with KES billing rules
    jc_res = client.post(
        "/api/admin/job-cards/dispatch",
        headers=ADMIN_HEADERS,
        json={
            "job_card_no": "JC-LIM-2026-01",
            "asset_id": "RO-LIMURU-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru Industrial Park",
            "system_type": "RO_Plant",
            "job_type": "Quarterly Membrane & Pre-Treatment Service",
            "assigned_technician": "tech-kamau",
            "assigned_technicians": ["tech-kamau"],
            "estimated_active_hours": 2.0,
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 2000.0,
                "technician_count": 1,
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 3500.0,
                "transport_min_amount": 2500.0,
                "transport_max_amount": 5500.0,
                "transport_billed_amount": 3500.0,
            },
            "work_done_items": [
                {
                    "id": "w-cip",
                    "description": "RO Membrane CIP Flush",
                    "qty": 1,
                    "work_item_rate": 8500.0,
                    "unit_rate": 8500.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "parts_used": [
                {
                    "id": "p-sed",
                    "erpnext_item_code": "ITEM-SED-20J-5M",
                    "item_name": "20in 5u Sediment Cartridge",
                    "qty": 2,
                    "erp_unit_price": 1500.0,
                    "dashboard_unit_price": 2000.0,
                    "unit_price": 2000.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert jc_res.status_code == 200, jc_res.text

    # 3. Query Single-Asset Deep-Dive Analytics
    analytics_res = client.get(
        "/api/admin/assets/RO-LIMURU-01/analytics?days=30",
        headers=ADMIN_HEADERS,
    )
    assert analytics_res.status_code == 200, analytics_res.text
    data = analytics_res.json()

    assert data["has_live_data"] is True
    assert data["currency"] == "KES"
    assert data["selected_asset"]["asset_id"] == "RO-LIMURU-01"
    assert data["selected_asset"]["channel_handle"] == "#asset-RO-LIMURU-01"
    assert data["selected_asset"]["total_value_kes"] == 124000.0
    assert data["selected_asset"]["qr_contacts_count"] == 1
    assert data["selected_asset"]["data_sheet"]["target_tds_ppm"] == 45

    assert data["kpis"]["filter_units_count"] == 2
    assert data["kpis"]["job_cards_count"] == 1
    # Labor (2h * 2000 = 4000) + Transport (3500) + Work Done (8500) + Consumables (2 * 2000 = 4000) = 20000 KES
    assert data["kpis"]["maintenance_spend_kes"] == 20000.0
    assert len(data["recent_job_cards"]) == 1
    assert len(data["filter_units"]) == 2
    assert any(c["key"] == "consumables" and c["amount_kes"] == 4000.0 for c in data["cost_breakdown"])
    assert any(c["key"] == "labor" and c["amount_kes"] == 4000.0 for c in data["cost_breakdown"])
