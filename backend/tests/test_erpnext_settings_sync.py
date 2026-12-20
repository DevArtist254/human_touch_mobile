"""Tests for ERPNext Settings (URL + API Email + Encrypted API Password) & Bidirectional Sync."""

from __future__ import annotations

from datetime import datetime, timezone
import json
from typing import Any

from fastapi.testclient import TestClient
import httpx
import pytest

from purveyor_auth.app import create_app
from purveyor_auth.config import AuthConfig
from purveyor_auth.database import PurveyorDatabase
from purveyor_auth.security import decrypt_secret, encrypt_secret


ADMIN_HEADERS = {"X-Admin-Key": "purveyor-admin-key"}


def _build_mock_erpnext_transport(
    *,
    expected_email: str = "api@purveyor.co.ke",
    expected_password: str = "SuperSecretApiPass!2026",
    pushed_records: list[tuple[str, dict[str, Any]]] | None = None,
) -> httpx.MockTransport:
    pushed = pushed_records if pushed_records is not None else []

    def handler(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path == "/api/method/login" and request.method == "POST":
            body = json.loads(request.content.decode("utf-8"))
            if body.get("usr") == expected_email and body.get("pwd") == expected_password:
                return httpx.Response(
                    200,
                    json={"message": "Logged In", "full_name": "Purveyor API Bot"},
                    headers={"Set-Cookie": "sid=mock-erpnext-session-123; Path=/; HttpOnly"},
                )
            return httpx.Response(
                401,
                json={"message": "Invalid login credentials"},
            )

        sid = request.headers.get("cookie", "")
        if "sid=mock-erpnext-session-123" not in sid:
            return httpx.Response(403, json={"message": "Not permitted"})

        if path == "/api/method/frappe.auth.get_logged_user":
            return httpx.Response(200, json={"message": expected_email})

        if path.startswith("/api/resource/User/"):
            return httpx.Response(
                200,
                json={
                    "data": {
                        "name": expected_email,
                        "full_name": "Purveyor API Bot",
                        "roles": [{"role": "System Manager"}, {"role": "Stock Manager"}, {"role": "Accounts Manager"}],
                    }
                },
            )

        if path == "/api/method/frappe.utils.change_log.get_versions":
            return httpx.Response(
                200,
                json={"message": {"erpnext": {"version": "15.42.0"}, "frappe": {"version": "15.50.1"}}},
            )

        if path == "/api/resource/Item" and request.method == "GET":
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "name": "PART-MEM-4040",
                            "item_code": "PART-MEM-4040",
                            "item_name": "RO Membrane 4040 (ERPNext Live)",
                            "item_group": "Water Treatment Spares",
                            "stock_uom": "Nos",
                            "standard_rate": 29000.0,
                            "valuation_rate": 21000.0,
                            "is_stock_item": 1,
                            "disabled": 0,
                        },
                        {
                            "name": "CHEM-SALT-25KG",
                            "item_code": "CHEM-SALT-25KG",
                            "item_name": "Regeneration Salt Pellets 25kg",
                            "item_group": "Chemicals",
                            "stock_uom": "Bag",
                            "standard_rate": 4200.0,
                            "valuation_rate": 3100.0,
                            "is_stock_item": 1,
                            "disabled": 0,
                        },
                    ]
                },
            )

        if path == "/api/resource/Item%20Price" and request.method == "GET":
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "item_code": "PART-MEM-4040",
                            "price_list": "Standard Selling",
                            "price_list_rate": 31500.0,
                            "currency": "KES",
                        }
                    ]
                },
            )

        if path == "/api/resource/Customer" and request.method == "GET":
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "name": "CUST-NAIVAS-01",
                            "customer_name": "Naivas Foodmarket Ltd",
                            "customer_group": "Commercial",
                            "territory": "Nairobi",
                            "mobile_no": "+254700112233",
                            "email_id": "ops@naivas.co.ke",
                            "disabled": 0,
                        }
                    ]
                },
            )

        if path.startswith("/api/resource/") and request.method == "POST":
            doctype = path.removeprefix("/api/resource/").replace("%20", " ")
            payload = json.loads(request.content.decode("utf-8"))
            pushed.append((doctype, payload))
            return httpx.Response(
                200,
                json={"data": {"name": f"ERP-{doctype[:2].upper()}-{len(pushed):04d}"}},
            )

        return httpx.Response(404, json={"message": f"Unhandled mock path: {path}"})

    return httpx.MockTransport(handler)


def test_secret_encryption_roundtrip_and_tamper_detection() -> None:
    secret = "unit-test-signing-secret-32-chars-minimum"
    cipher = encrypt_secret("MyApiPass#2026", secret)
    assert cipher.startswith("v1$")
    assert "MyApiPass#2026" not in cipher
    assert decrypt_secret(cipher, secret) == "MyApiPass#2026"

    tampered = cipher[:-2] + ("AA" if not cipher.endswith("AA") else "BB")
    with pytest.raises(ValueError):
        decrypt_secret(tampered, secret)


def test_erpnext_settings_save_test_and_bidirectional_sync() -> None:
    pushed: list[tuple[str, dict[str, Any]]] = []
    db = PurveyorDatabase(":memory:")
    cfg = AuthConfig(database_path=":memory:")
    now = datetime(2026, 12, 20, 18, 30, 0, tzinfo=timezone.utc)
    app = create_app(
        config=cfg,
        time_provider=lambda: now,
        db=db,
        erpnext_transport=_build_mock_erpnext_transport(pushed_records=pushed),
    )
    client = TestClient(app)

    # 1. Default state is unconfigured
    res = client.get("/api/admin/settings/erpnext", headers=ADMIN_HEADERS)
    assert res.status_code == 200
    body = res.json()
    assert body["settings"]["is_configured"] is False
    assert body["settings"]["has_password"] is False

    # 2. Invalid URL & enabling without credentials fail validation
    bad_url = client.put(
        "/api/admin/settings/erpnext",
        headers=ADMIN_HEADERS,
        json={"base_url": "erp.purveyor.co.ke", "api_email": "api@purveyor.co.ke"},
    )
    assert bad_url.status_code == 400

    # 3. Save valid URL + API Email + API Password
    save_res = client.put(
        "/api/admin/settings/erpnext",
        headers=ADMIN_HEADERS,
        json={
            "base_url": "https://erp.purveyor.co.ke/",
            "api_email": "api@purveyor.co.ke",
            "api_password": "SuperSecretApiPass!2026",
            "enabled": True,
            "default_company": "Purveyor Water Systems Ltd",
            "default_warehouse": "Main Depot - PURV",
            "default_price_list": "Standard Selling",
        },
    )
    assert save_res.status_code == 200
    saved = save_res.json()["settings"]
    assert saved["base_url"] == "https://erp.purveyor.co.ke"
    assert saved["api_email"] == "api@purveyor.co.ke"
    assert saved["has_password"] is True
    assert saved["is_configured"] is True
    assert "api_password" not in saved
    assert "api_password_encrypted" not in saved

    # Verify stored password in SQLite is encrypted, not plaintext
    raw_row = db.get_erpnext_settings()
    assert raw_row is not None
    assert raw_row["api_password_encrypted"].startswith("v1$")
    assert "SuperSecretApiPass!2026" not in raw_row["api_password_encrypted"]

    # Partial update without password preserves existing encrypted password
    patch_res = client.put(
        "/api/admin/settings/erpnext",
        headers=ADMIN_HEADERS,
        json={"default_warehouse": "Nairobi Central - PURV"},
    )
    assert patch_res.status_code == 200
    assert patch_res.json()["settings"]["has_password"] is True
    assert patch_res.json()["settings"]["default_warehouse"] == "Nairobi Central - PURV"

    # 4. Test Connection with wrong password returns ok=False
    bad_test = client.post(
        "/api/admin/settings/erpnext/test",
        headers=ADMIN_HEADERS,
        json={"api_password": "WrongPassword"},
    )
    assert bad_test.status_code == 200
    assert bad_test.json()["test_result"]["ok"] is False

    # 5. Test Connection using saved encrypted credentials succeeds
    good_test = client.post("/api/admin/settings/erpnext/test", headers=ADMIN_HEADERS, json={})
    assert good_test.status_code == 200
    tr = good_test.json()["test_result"]
    assert tr["ok"] is True
    assert tr["logged_user"] == "api@purveyor.co.ke"
    assert tr["full_name"] == "Purveyor API Bot"
    assert tr["roles_count"] == 3
    assert tr["versions"]["erpnext"] == "15.42.0"

    # Seed an unsynced Stock Entry & Sales Invoice in SQLite to verify outbound push
    db.upsert_job_card(
        {
            "id": "JC-ERP-TEST-1",
            "job_card_no": "JC-20261220-001",
            "idempotency_key": "idem-jc-erp-1",
            "client_name": "Naivas Foodmarket Ltd",
            "erpnext_customer_id": "CUST-NAIVAS-01",
            "site_name": "Naivas Westlands",
            "asset_id": "RO-NAIVAS-01",
            "asset_name": "RO Plant 5000L",
            "system_type": "RO_Plant",
            "service_type": "Preventive_Maintenance",
            "assigned_technician": "tech-1",
            "status": "Submitted",
            "pre_checklist": [],
            "timer": {},
            "readings_before": {},
            "readings_after": {},
            "parts_used": [],
            "post_checklist": [],
            "billing_summary": {},
            "billing_config": {},
            "assigned_technicians": ["tech-1"],
            "signatures": {},
            "server_received_at": now,
            "updated_at": now,
        }
    )
    db.save_erpnext_stock_entry(
        stock_entry_id="MAT-STE-TEST-1",
        job_card_id="JC-ERP-TEST-1",
        stock_entry_type="Material Issue",
        warehouse="Nairobi Central - PURV",
        payload={"doctype": "Stock Entry", "stock_entry_type": "Material Issue", "items": []},
        synced_to_erpnext=False,
        created_at=now,
    )
    db.save_erpnext_sales_invoice(
        sales_invoice_id="SINV-TEST-1",
        job_card_id="JC-ERP-TEST-1",
        customer_id="CUST-NAIVAS-01",
        docstatus=0,
        grand_total=31500.0,
        payload={"doctype": "Sales Invoice", "customer": "CUST-NAIVAS-01", "items": []},
        synced_to_erpnext=False,
        created_at=now,
    )

    # 6. Run Bidirectional Sync
    sync_res = client.post("/api/admin/settings/erpnext/sync", headers=ADMIN_HEADERS, json={})
    assert sync_res.status_code == 200
    sync_body = sync_res.json()
    sr = sync_body["sync_result"]
    assert sr["status"] == "SUCCESS"
    assert sr["pulled_items"] == 2
    assert sr["pulled_customers"] == 1
    assert sr["pushed_stock_entries"] == 1
    assert sr["pushed_sales_invoices"] == 1
    assert sr["pushed_documents"] == 2
    assert sr["failed_documents"] == 0

    # Verify default company injected on outbound push & records marked synced
    assert len(pushed) == 2
    assert pushed[0][0] == "Stock Entry"
    assert pushed[0][1]["company"] == "Purveyor Water Systems Ltd"
    assert pushed[1][0] == "Sales Invoice"
    assert pushed[1][1]["company"] == "Purveyor Water Systems Ltd"

    se_after = db.get_erpnext_stock_entry_for_job("JC-ERP-TEST-1")
    si_after = db.get_erpnext_sales_invoice_for_job("JC-ERP-TEST-1")
    assert se_after is not None and se_after["synced_to_erpnext"] is True
    assert si_after is not None and si_after["synced_to_erpnext"] is True

    # 7. Verify synced items flow into /api/admin/erpnext/consumables with Item Price override (31500.0)
    cons_res = client.get("/api/admin/erpnext/consumables", headers=ADMIN_HEADERS)
    assert cons_res.status_code == 200
    items_by_code = {i["erpnext_item_code"]: i for i in cons_res.json()["items"]}
    assert items_by_code["PART-MEM-4040"]["erp_unit_price"] == 31500.0
    assert items_by_code["PART-MEM-4040"]["source"] == "erpnext"
    assert "CHEM-SALT-25KG" in items_by_code

    # 8. Verify synced items & customers endpoints
    synced_items_res = client.get("/api/admin/settings/erpnext/items", headers=ADMIN_HEADERS)
    assert synced_items_res.status_code == 200
    assert synced_items_res.json()["count"] == 2

    synced_cust_res = client.get("/api/admin/settings/erpnext/customers", headers=ADMIN_HEADERS)
    assert synced_cust_res.status_code == 200
    assert synced_cust_res.json()["count"] == 1
    assert synced_cust_res.json()["customers"][0]["customer_name"] == "Naivas Foodmarket Ltd"
