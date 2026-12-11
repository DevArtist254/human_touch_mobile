"""Tests for GET /api/admin/overview/analytics aggregating Asset System Builder & Job Card KES data."""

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


def _build_client(tmp_path):
    now = datetime(2026, 6, 15, 10, 0, tzinfo=timezone.utc)
    cfg = AuthConfig(
        database_path=str(tmp_path / "overview_test.db"),
        admin_api_key="test-admin-key",
    )
    db = PurveyorDatabase(cfg.database_path)
    app = create_app(config=cfg, db=db, time_provider=lambda: now)
    return TestClient(app), {"X-Admin-Key": "test-admin-key"}


def test_overview_analytics_aggregates_asset_builder_valuations_and_job_card_kes_billing(tmp_path):
    client, admin_headers = _build_client(tmp_path)

    # 1. Create & commission an RO_Plant build (Total = 200,000 + 35,000 = KES 235,000)
    build_resp = client.post(
        "/api/admin/asset-builds",
        headers=admin_headers,
        json={
            "asset_id": "RO-OVERVIEW-01",
            "asset_name": "Limuru RO 2000L/h",
            "system_type": "RO_Plant",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru Road",
            "site_lat": -1.106,
            "site_lng": 36.643,
            "geofence_radius_m": 250.0,
            "baseline_meter_reading_m3": 12.5,
            "currency": "KES",
            "components": [
                {
                    "erpnext_item_code": "RO-MEM-8040",
                    "item_name": "BW30-400 Membrane",
                    "qty": 2,
                    "uom": "Nos",
                    "valuation_rate": 50000.0,
                    "is_filter_consumable": True,
                    "technology_type": "RO_Membrane",
                    "head_type": "MANUAL",
                    "rated_volume_m3": 12000.0,
                    "rated_service_days": 365,
                },
                {
                    "erpnext_item_code": "PUMP-HP-01",
                    "item_name": "High Pressure Pump",
                    "qty": 1,
                    "uom": "Nos",
                    "valuation_rate": 100000.0,
                    "is_filter_consumable": False,
                },
            ],
            "assembly_cost_lines": [
                {"cost_type": "Fabrication", "label": "Skid welding", "amount": 35000.0}
            ],
        },
    )
    assert build_resp.status_code == 200, build_resp.text
    body = build_resp.json()
    build_id = body["build"]["build_id"] if "build" in body else body["build_id"]
    comm_resp = client.post(
        f"/api/admin/asset-builds/{build_id}/commission",
        headers=admin_headers,
        json={"commissioned_by": "admin"},
    )
    assert comm_resp.status_code == 200, comm_resp.text

    # 2. Dispatch an asset-linked Job Card (KES billing with upward consumable adj + transport + work done)
    jc_asset = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-OV-101",
            "asset_id": "RO-OVERVIEW-01",
            "client_name": "Highlands Dairy Ltd",
            "erpnext_customer_id": "CUST-HIGHLANDS",
            "site_name": "Limuru Bottling Plant",
            "site_location": "Limuru Road",
            "system_type": "RO_Plant",
            "assigned_technician": "tech-001",
            "assigned_technicians": ["tech-001"],
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "technician_count": 1,
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 4500.0,
                "transport_min_amount": 2500.0,
                "transport_max_amount": 5500.0,
                "transport_billed_amount": 4500.0,
            },
            "work_done_items": [
                {
                    "id": "w1",
                    "description": "CIP Clean",
                    "qty": 1,
                    "work_item_rate": 12000.0,
                    "unit_rate": 12000.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                },
                {
                    "id": "w2",
                    "description": "Warranty Seal Check",
                    "qty": 1,
                    "work_item_rate": 6000.0,
                    "unit_rate": 6000.0,
                    "is_billable": True,
                    "coverage_reason": "Warranty",
                },
            ],
            "parts_used": [
                {
                    "erpnext_item_code": "RO-MEM-8040",
                    "item_name": "BW30-400 RO Membrane",
                    "qty": 1,
                    "uom": "Nos",
                    "erp_unit_price": 42000.0,
                    "dashboard_unit_price": 47000.0,
                    "unit_rate": 47000.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert jc_asset.status_code == 200, jc_asset.text

    # 3. Dispatch a standalone (asset-less) Milk_ATM job card (#job-JC-OV-102)
    jc_standalone = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-OV-102",
            "asset_id": None,
            "client_name": "Rift Valley Creameries",
            "erpnext_customer_id": "CUST-RIFT",
            "site_name": "Nakuru Depot",
            "site_location": "Nakuru",
            "system_type": "Milk_ATM",
            "assigned_technician": "tech-002",
            "assigned_technicians": ["tech-002"],
            "billing_config": {
                "currency": "KES",
                "transport_mode": "ZONE_FLAT",
                "zone_flat_rate": 3000.0,
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 3000.0,
            },
            "work_done_items": [
                {
                    "id": "w3",
                    "description": "Site Survey & Sizing",
                    "qty": 1,
                    "work_item_rate": 8500.0,
                    "unit_rate": 8500.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
            "parts_used": [],
        },
    )
    assert jc_standalone.status_code == 200, jc_standalone.text

    # 4. Query overview analytics (All scopes)
    resp = client.get("/api/admin/overview/analytics?days=30", headers=admin_headers)
    assert resp.status_code == 200, resp.text
    data = resp.json()

    assert data["currency"] == "KES"
    assert data["has_live_data"] is True
    kpis = data["kpis"]
    assert kpis["asset_portfolio_value_kes"] == 235000.0
    assert kpis["commissioned_portfolio_value_kes"] == 235000.0
    assert kpis["commissioned_builds_count"] == 1
    # Job 1 = 4500 + 12000 + 47000 = 63500; Job 2 = 3000 + 8500 = 11500 -> Total = 75000
    assert kpis["job_card_revenue_kes"] == 75000.0
    assert kpis["job_cards_count"] == 2
    assert kpis["asset_channel_jobs_count"] == 1
    assert kpis["standalone_job_channel_jobs_count"] == 1
    assert kpis["consumables_erp_base_kes"] == 42000.0
    assert kpis["consumables_upward_adjustment_kes"] == 5000.0
    assert kpis["covered_warranty_amc_kes"] == 6000.0
    assert kpis["exceptions_and_prompts_count"] >= 1

    # Recent jobs and active channels include both #asset-RO-OVERVIEW-01 and #job-JC-OV-102
    handles = {j["channel_handle"] for j in data["recent_job_cards"]}
    assert "#asset-RO-OVERVIEW-01" in handles
    assert "#job-JC-OV-102" in handles
    ch_handles = {c["channel_handle"] for c in data["active_channels"]}
    assert "#asset-RO-OVERVIEW-01" in ch_handles
    assert "#job-JC-OV-102" in ch_handles
    assert kpis["active_channels_count"] >= 2
    assert kpis["asset_channels_count"] >= 1
    assert kpis["standalone_job_channels_count"] >= 1
    assert len(data["top_asset_builds"]) == 1
    assert data["top_asset_builds"][0]["asset_id"] == "RO-OVERVIEW-01"
    assert data["top_asset_builds"][0]["channel_handle"] == "#asset-RO-OVERVIEW-01"

    # 5. Filter strictly by channel_scope=JOB_CARD (standalone jobs & channels only)
    scoped = client.get(
        "/api/admin/overview/analytics?days=30&channel_scope=JOB_CARD",
        headers=admin_headers,
    )
    assert scoped.status_code == 200
    scoped_data = scoped.json()
    assert scoped_data["kpis"]["job_cards_count"] == 1
    assert scoped_data["kpis"]["job_card_revenue_kes"] == 11500.0
    assert scoped_data["recent_job_cards"][0]["channel_handle"] == "#job-JC-OV-102"
    assert len(scoped_data["active_channels"]) == 1
    assert scoped_data["active_channels"][0]["channel_handle"] == "#job-JC-OV-102"
