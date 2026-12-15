"""Tests for Technician & Site Handover Delivery Note PDF (strictly zero pricing per Purveyor policy)."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path

from fastapi.testclient import TestClient

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.delivery_note_pdf import (
    DeliveryNoteItemPayload,
    JobCardDeliveryNotePdfRequest,
    render_job_card_delivery_note_pdf,
)


def _make_client(tmp_path: Path) -> tuple[TestClient, dict[str, str], object]:
    cfg = AuthConfig(admin_api_key="test-admin-key")
    db = PurveyorDatabase(str(tmp_path / "delivery_note_test.db"))
    app = create_app(
        config=cfg,
        time_provider=lambda: datetime(2026, 12, 15, 9, 30, 0, tzinfo=timezone.utc),
        db=db,
    )
    return TestClient(app), {"X-Admin-Key": "test-admin-key"}, app


def test_delivery_note_pdf_embeds_items_and_strictly_redacts_all_pricing(tmp_path: Path) -> None:
    client, headers, _ = _make_client(tmp_path)

    resp = client.post(
        "/api/admin/job-cards/delivery-note/pdf",
        headers=headers,
        json={
            "delivery_note_number": "DN-JC-2026-099",
            "job_card_no": "JC-2026-099",
            "customer_name": "Highlands Dairy Ltd",
            "asset_name": "Industrial RO Plant 2000 LPH",
            "site_location": "Limuru Bottling Plant",
            "dispatched_by": "Nairobi Main Store",
            "delivered_by": "Kevin Wasonga",
            "vehicle_reg": "KDK 412P",
            "recipient_name": "Plant Engineer",
            "items": [
                {
                    "item_code": "PART-PP-5M",
                    "item_name": "5-Micron PP Sediment Cartridge (20\")",
                    "uom": "Nos",
                    "qty": 4,
                    "serial_or_batch": "LOT-2026-A1",
                    "condition_note": "New / Sealed",
                },
                {
                    "item_code": "PART-MEM-4040",
                    "item_name": "RO Membrane 4040 High-Rejection",
                    "uom": "Nos",
                    "qty": 2,
                    "serial_or_batch": "SN-4040-8821",
                    "condition_note": "Factory Sealed",
                },
            ],
            "work_scope_items": [
                {
                    "description": "Replace sediment cartridges and install new RO membranes",
                    "qty": 1,
                    "uom": "Job",
                }
            ],
            "notes": "Hand over directly to Plant Room B storekeeper.",
        },
    )

    assert resp.status_code == 200, resp.text
    assert resp.headers["content-type"].startswith("application/pdf")
    assert resp.headers["x-delivery-note-number"] == "DN-JC-2026-099"
    assert resp.headers["x-delivery-note-items-count"] == "2"
    assert resp.headers["x-pricing-redacted"] == "true"
    assert "DN-JC-2026-099" in resp.headers["content-disposition"]
    assert "Highlands-Dairy-Ltd" in resp.headers["content-disposition"]

    pdf_bytes = resp.content
    assert pdf_bytes.startswith(b"%PDF-1.4\n")
    assert b"%%EOF" in pdf_bytes
    assert b"DELIVERY NOTE" in pdf_bytes
    assert b"NO PRICING DISPLAYED" in pdf_bytes
    assert b"Highlands Dairy Ltd" in pdf_bytes
    assert b"Industrial RO Plant 2000 LPH" in pdf_bytes
    assert b"Kevin Wasonga" in pdf_bytes
    assert b"KDK 412P" in pdf_bytes
    assert b"PART-PP-5M" in pdf_bytes
    assert b"RO Membrane 4040 High-Rejection" in pdf_bytes
    assert b"SN-4040-8821" in pdf_bytes
    assert b"Total Units Dispatched: 6" in pdf_bytes
    assert b"DISPATCHED & DELIVERED BY" in pdf_bytes
    assert b"RECEIVED IN GOOD ORDER BY" in pdf_bytes

    # Policy check: zero pricing / currency terminology anywhere in the PDF
    for forbidden in (b"KES", b"UNIT RATE", b"AMOUNT (KES)", b"TOTAL QUOTE", b"VAT"):
        assert forbidden not in pdf_bytes, f"Forbidden pricing token {forbidden!r} leaked into Delivery Note PDF"


def test_delivery_note_pdf_from_saved_job_card_strips_all_internal_prices(tmp_path: Path) -> None:
    client, headers, app = _make_client(tmp_path)
    app.state.service.register_technician("tech-dn-01", "kevin.dn", "Kevin Wasonga", "StrongPassword!123")

    # Dispatch a Job Card heavily loaded with internal Purveyor KES rates & prices
    dispatch = client.post(
        "/api/admin/job-cards/dispatch",
        headers=headers,
        json={
            "job_card_no": "JC-DN-2026-777",
            "client_name": "Kasarani Aqua Bottlers",
            "erpnext_customer_id": "CUST-KASARANI",
            "site_name": "Kasarani Plant 2",
            "site_location": "Nairobi, Kenya",
            "system_type": "RO Plant",
            "job_type": "Membrane & Cartridge Replacement",
            "assigned_technician": "tech-dn-01",
            "assigned_technicians": ["tech-dn-01"],
            "billing_config": {
                "currency": "KES",
                "hourly_labor_rate": 4750.0,
                "transport_billed_amount": 3250.0,
            },
            "parts_used": [
                {
                    "erpnext_item_code": "PART-MEM-8040",
                    "item_name": "BWRO Membrane 8040 Industrial",
                    "uom": "Nos",
                    "qty": 3,
                    "erp_unit_price": 42000.0,
                    "dashboard_unit_price": 49500.0,
                    "is_billable": True,
                    "coverage_reason": "Billable",
                }
            ],
        },
    )
    assert dispatch.status_code == 200, dispatch.text
    job_card_id = dispatch.json()["job_card"]["id"]

    # Also stage a priced baseline work done item
    wd_stage = client.post(
        f"/api/ops/job-cards/{job_card_id}/work-done/baseline",
        headers=headers,
        json={
            "idempotency_key": "dn-wd-base-1",
            "title": "High-Pressure Vessel CIP & Membrane Loading",
            "qty": 1.0,
            "uom": "Job",
            "unit_rate": 18500.0,
            "coverage_type": "Billable",
        },
    )
    assert wd_stage.status_code == 200, wd_stage.text

    # Non-admin request must be rejected
    unauth = client.get(f"/api/admin/job-cards/{job_card_id}/delivery-note/pdf")
    assert unauth.status_code in (401, 403)

    # Admin GET generates zero-pricing Delivery Note PDF
    dn_resp = client.get(
        f"/api/admin/job-cards/{job_card_id}/delivery-note/pdf?inline=true",
        headers=headers,
    )
    assert dn_resp.status_code == 200, dn_resp.text
    assert dn_resp.headers["content-disposition"].startswith("inline;")
    assert dn_resp.headers["x-pricing-redacted"] == "true"

    pdf_bytes = dn_resp.content
    assert pdf_bytes.startswith(b"%PDF-1.4\n")
    assert b"Kasarani Aqua Bottlers" in pdf_bytes
    assert b"JC-DN-2026-777" in pdf_bytes
    assert b"Kevin Wasonga" in pdf_bytes
    assert b"BWRO Membrane 8040 Industrial" in pdf_bytes
    assert b"High-Pressure Vessel CIP & Membrane Loading" in pdf_bytes

    # STRICT ZERO PRICING ASSERTION: none of the internal KES amounts may appear
    for secret_price in (
        b"4,750",
        b"4750",
        b"3,250",
        b"3250",
        b"42,000",
        b"42000",
        b"49,500",
        b"49500",
        b"18,500",
        b"18500",
        b"KES",
    ):
        assert secret_price not in pdf_bytes, f"Internal price {secret_price!r} leaked onto Delivery Note PDF!"


def test_delivery_note_pdf_multipage_and_validation(tmp_path: Path) -> None:
    client, headers, _ = _make_client(tmp_path)

    # Missing customer name -> 422
    bad = client.post(
        "/api/admin/job-cards/delivery-note/pdf",
        headers=headers,
        json={"customer_name": "", "asset_name": "RO Plant"},
    )
    assert bad.status_code == 422

    # Unknown job card -> 404
    missing = client.get("/api/admin/job-cards/jc_does_not_exist/delivery-note/pdf", headers=headers)
    assert missing.status_code == 404

    # 30 items trigger clean multi-page pagination
    req = JobCardDeliveryNotePdfRequest(
        customer_name="Multi-Site Beverage Corp",
        asset_name="RO Line 4",
        items=[
            DeliveryNoteItemPayload(
                item_code=f"PART-{i:03d}",
                item_name=f"Water Treatment Component #{i} with Extended Specification Details",
                uom="Nos",
                qty=2,
                condition_note="New / Sealed",
            )
            for i in range(1, 31)
        ],
    )
    pdf_bytes, summary = render_job_card_delivery_note_pdf(req)
    assert summary["item_count"] == 30
    assert summary["total_quantity"] == 60.0
    assert summary["pricing_redacted"] is True
    assert b"Page 2 of" in pdf_bytes
    assert b"KES" not in pdf_bytes
