"""Tests for Admin Job Card Approval, ERPNext KES Billing Rates, Stock Invoices & Security Audit."""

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


def test_admin_job_card_approval_erp_rates_invoices_and_audit() -> None:
    now = datetime(2026, 12, 11, 10, 0, 0, tzinfo=timezone.utc)
    cfg = AuthConfig(database_path=":memory:", admin_api_key="gov-admin-key")
    db = PurveyorDatabase(":memory:")
    app = create_app(config=cfg, time_provider=lambda: now, db=db)
    client = TestClient(app)
    admin_headers = {"X-Admin-Key": "gov-admin-key"}

    # 1. Admin fetches KES billing rates
    rates_resp = client.get("/erp/billing-rates", headers=admin_headers)
    assert rates_resp.status_code == 200
    rates = rates_resp.json()
    assert rates["currency"] == "KES"
    assert rates["hourly_labor_rate"] == 3500.0
    assert len(rates["labor_tiers"]) >= 3
    assert len(rates["transport_zones"]) >= 3

    # 2. Admin dispatches a Job Card with KES parts & labor, then approves it via X-Admin-Key
    dispatch_resp = client.post(
        "/api/admin/job-cards/dispatch",
        headers=admin_headers,
        json={
            "job_card_no": "JC-GOV-001",
            "asset_id": "ASSET-ICETIC-RO1000",
            "client_name": "ICETIC TALA",
            "erpnext_customer_id": "CUST-ICETIC-01",
            "site_name": "ICETIC Tala Plant",
            "site_location": "Machakos",
            "system_type": "RO Plant",
            "job_type": "Quarterly Preventive Service",
            "assigned_technician": "tech-01",
            "estimated_active_hours": 3.0,
            "billing_config": {
                "hourly_labor_rate": 3500.0,
                "technician_count": 1,
                "technician_multiplier": 1.0,
                "transport_mode": "ZONE_FLAT",
                "transport_zone_ref": "Machakos / Tala / Athi",
                "transport_min_amount": 3500.0,
                "transport_max_amount": 9500.0,
                "transport_billed_amount": 5500.0,
                "zone_flat_rate": 5500.0,
            },
            "parts_used": [
                {
                    "erpnext_item_code": "FLT-SED-20J-5U",
                    "item_name": "20-inch Jumbo Sediment 5u",
                    "qty": 2.0,
                    "uom": "Nos",
                    "unit_rate": 2800.0,
                    "erp_unit_price": 2800.0,
                    "dashboard_unit_price": 2800.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert dispatch_resp.status_code == 200, dispatch_resp.text
    jc_id = dispatch_resp.json()["job_card"]["id"]

    # 3. Admin approves the Job Card -> generates Draft Sales Invoice + Material Issue Stock Entry
    approve_resp = client.post(
        f"/job-cards/{jc_id}/approve",
        headers=admin_headers,
        json={"source_warehouse": "Main Depot - PURV"},
    )
    assert approve_resp.status_code == 200, approve_resp.text
    approved = approve_resp.json()
    assert approved["job_card"]["status"] == "Completed"
    assert approved["job_card"]["erpnext_sales_invoice_id"] == approved["sales_invoice"]["sales_invoice_id"]
    assert approved["job_card"]["erpnext_stock_entry_id"] == approved["stock_entry"]["stock_entry_id"]
    assert approved["sales_invoice"] is not None
    assert approved["stock_entry"] is not None
    assert approved["sales_invoice"]["grand_total"] > 0

    # 4. Admin lists live ERPNext stock entries & sales invoices
    inv_resp = client.get("/erp/stock-invoices", headers=admin_headers)
    assert inv_resp.status_code == 200
    inv_data = inv_resp.json()
    assert inv_data["currency"] == "KES"
    assert inv_data["totals"]["sales_invoices_count"] == 1
    assert inv_data["totals"]["stock_entries_count"] == 1
    assert inv_data["totals"]["total_billed_kes"] == approved["sales_invoice"]["grand_total"]

    # 5. Admin reads Time & Geo security audit logs
    audit_resp = client.get("/audit/time-geo-logs", headers=admin_headers)
    assert audit_resp.status_code == 200
    audit_data = audit_resp.json()
    assert "logs" in audit_data
    assert "summary" in audit_data
