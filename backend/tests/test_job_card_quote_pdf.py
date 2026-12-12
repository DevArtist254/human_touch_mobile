"""Tests for Client Job Card Quote PDF generation (defaults, components, pagination, job-card linkage)."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path

from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.quote_pdf import (
    DEFAULT_QUOTE_LABOR_RATE_KES,
    DEFAULT_QUOTE_TRANSPORT_KES,
    JobCardQuotePdfRequest,
    QuoteReplacementComponentPayload,
    render_job_card_quote_pdf,
)


def _make_client(tmp_path: Path) -> tuple[TestClient, dict[str, str]]:
    cfg = AuthConfig(admin_api_key="test-admin-key")
    db = PurveyorDatabase(str(tmp_path / "quote_test.db"))
    app = create_app(
        config=cfg,
        time_provider=lambda: datetime(2026, 12, 12, 10, 0, 0, tzinfo=timezone.utc),
        db=db,
    )
    return TestClient(app), {"X-Admin-Key": "test-admin-key"}


def test_quote_pdf_uses_defaults_and_embeds_customer_and_asset_name(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    resp = client.post(
        "/api/admin/job-cards/quote/pdf",
        headers=headers,
        json={
            "customer_name": "Highlands Dairy Ltd",
            "asset_name": "Industrial RO Plant 2000 LPH",
            "site_location": "Limuru Bottling Plant",
            "replacement_components": [
                {
                    "item_code": "PART-PP-5M",
                    "item_name": "5-Micron PP Sediment Cartridge (20\")",
                    "uom": "Nos",
                    "qty": 2,
                    "unit_price_kes": 1800.0,
                },
                {
                    "item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "uom": "Nos",
                    "qty": 1,
                    "unit_price_kes": 28500.0,
                },
            ],
        },
    )

    assert resp.status_code == 200, resp.text
    assert resp.headers["content-type"].startswith("application/pdf")
    # Default labor (3500 * 1hr) + default transport (3000) + components (3600 + 28500 = 32100) = 38600.00
    expected_total = DEFAULT_QUOTE_LABOR_RATE_KES + DEFAULT_QUOTE_TRANSPORT_KES + 32100.0
    assert resp.headers["x-quote-total-kes"] == f"{expected_total:.2f}"
    assert "Highlands-Dairy-Ltd" in resp.headers["content-disposition"]
    assert "Industrial-RO-Plant-2000-LPH" in resp.headers["content-disposition"]

    pdf_bytes = resp.content
    assert pdf_bytes.startswith(b"%PDF-1.4\n")
    assert b"%%EOF" in pdf_bytes
    assert b"Highlands Dairy Ltd" in pdf_bytes
    assert b"Industrial RO Plant 2000 LPH" in pdf_bytes
    assert b"KES 3,500.00" in pdf_bytes
    assert b"KES 3,000.00" in pdf_bytes
    assert b"RO Membrane 4040 High-Rejection" in pdf_bytes
    assert b"KES 38,600.00" in pdf_bytes


def test_quote_pdf_inline_and_vat_calculation(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    resp = client.post(
        "/api/admin/job-cards/quote/pdf?inline=true",
        headers=headers,
        json={
            "customer_name": "AAR Hospital Kiambu",
            "asset_name": "Dialysis RO Unit 01",
            "on_site_labor_rate_kes": 4000.0,
            "estimated_labor_hours": 2.0,
            "billed_transport_kes": 2500.0,
            "replacement_components": [
                {
                    "item_code": "PART-UV-55W",
                    "item_name": "UV-C Sterilizer Lamp 55W",
                    "qty": 1,
                    "unit_price_kes": 6500.0,
                }
            ],
            "vat_rate_pct": 16.0,
        },
    )

    assert resp.status_code == 200
    assert resp.headers["content-disposition"].startswith("inline;")
    # Subtotal = 8000 + 2500 + 6500 = 17000; VAT 16% = 2720; Grand total = 19720.00
    assert resp.headers["x-quote-total-kes"] == "19720.00"
    assert b"VAT \\(16%\\)" in resp.content
    assert b"KES 19,720.00" in resp.content


def test_quote_pdf_from_saved_job_card_get_endpoint(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    # Dispatch a Job Card first
    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=headers,
        json={
            "job_card_no": "JC-2026-9001",
            "client_name": "Maziwa Fresh Dairy Hub",
            "site_name": "Ruiru Processing Plant",
            "site_location": "Ruiru",
            "system_type": "Milk ATM",
            "job_type": "Component Replacement",
            "assigned_technician": "tech-01",
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 3500.0,
                "transport_min_amount": 2000.0,
                "transport_max_amount": 5000.0,
                "transport_billed_amount": 3500.0,
                "transport_zone_ref": "Ruiru / Thika Rd",
            },
            "parts_used": [
                {
                    "erpnext_item_code": "PART-SEAL-MILK",
                    "item_name": "Food-Grade Milk ATM Dispense Valve Seal",
                    "uom": "Nos",
                    "qty": 3,
                    "erp_unit_price": 2400.0,
                    "dashboard_unit_price": 2600.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    jc_id = dispatch.json()["job_card"]["id"]

    pdf_resp = client.get(f"/api/admin/job-cards/{jc_id}/quote/pdf", headers=headers)
    assert pdf_resp.status_code == 200, pdf_resp.text
    assert pdf_resp.headers["content-type"].startswith("application/pdf")
    # Labor (3500 * 1hr default) + Transport (3500) + Parts (3 * 2600 = 7800) = 14800.00
    assert pdf_resp.headers["x-quote-total-kes"] == "14800.00"
    assert b"Maziwa Fresh Dairy Hub" in pdf_resp.content
    assert b"JC-2026-9001" in pdf_resp.content
    assert b"Food-Grade Milk ATM Dispense Valve Seal" in pdf_resp.content


def test_quote_pdf_pagination_and_validation(tmp_path: Path) -> None:
    client, headers = _make_client(tmp_path)

    # Missing customer name should fail cleanly with 422
    bad = client.post(
        "/api/admin/job-cards/quote/pdf",
        headers=headers,
        json={"customer_name": "", "asset_name": "RO-1"},
    )
    assert bad.status_code == 422

    # Unauthenticated request rejected
    unauth = client.post(
        "/api/admin/job-cards/quote/pdf",
        json={"customer_name": "Test Client", "asset_name": "RO-1"},
    )
    assert unauth.status_code in (401, 403)

    # Multi-page rendering with 28 replacement components produces >= 2 pages
    many_parts = [
        QuoteReplacementComponentPayload(
            item_code=f"PART-{i:03d}",
            item_name=f"Replacement Filter Cartridge Stage {i}",
            qty=1,
            unit_price_kes=1500.0,
        )
        for i in range(1, 29)
    ]
    req = JobCardQuotePdfRequest(
        customer_name="Kijani Foods Industrial Park",
        asset_name="UF-500 Ultrafiltration Skid",
        replacement_components=many_parts,
    )
    pdf_bytes, summary = render_job_card_quote_pdf(req)
    assert summary["components_total"] == 28 * 1500.0
    assert b"/Count 2" in pdf_bytes or b"/Count 3" in pdf_bytes
    assert b"Page 1 of" in pdf_bytes
    assert b"Page 2 of" in pdf_bytes
