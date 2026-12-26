"""ERPNext Integration Settings, Credential Vault & Bidirectional Sync Service."""

from __future__ import annotations

from datetime import datetime
import re
from typing import Any, Optional
from urllib.parse import urlparse
import uuid

import httpx
from pydantic import BaseModel, Field

from frappe.frappe_sync import FrappeAuthError, FrappeSyncAdapter
from .config import AuthConfig
from .database import PurveyorDatabase
from .job_cards import DEFAULT_ERPNEXT_CONSUMABLE_CATALOG
from .security import decrypt_secret, encrypt_secret
from .service import AuthServiceError
from .time_authority import TimeProvider, ensure_utc, utc_now

_EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


def _normalize_erpnext_url(raw: str) -> str:
    cleaned = raw.strip().rstrip("/")
    if not cleaned:
        return ""
    parsed = urlparse(cleaned)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise AuthServiceError(
            400,
            "INVALID_ERPNEXT_URL",
            "ERPNext URL must start with https:// or http:// and include a valid hostname.",
        )
    return cleaned


def _normalize_email(raw: str) -> str:
    cleaned = raw.strip()
    if not cleaned:
        return ""
    if not _EMAIL_RE.match(cleaned):
        raise AuthServiceError(
            400,
            "INVALID_ERPNEXT_EMAIL",
            "Please provide a valid ERPNext API email address.",
        )
    return cleaned


class ErpNextSettingsUpdateRequest(BaseModel):
    base_url: Optional[str] = None
    api_email: Optional[str] = None
    api_password: Optional[str] = None
    clear_password: bool = False
    enabled: Optional[bool] = None
    auto_push_on_events: Optional[bool] = None
    default_company: Optional[str] = None
    default_warehouse: Optional[str] = None
    default_price_list: Optional[str] = None
    sync_items_catalog: Optional[bool] = None
    sync_customers: Optional[bool] = None
    sync_stock_entries: Optional[bool] = None
    sync_sales_invoices: Optional[bool] = None
    sync_material_requests: Optional[bool] = None
    sync_assets_and_boms: Optional[bool] = None


class ErpNextTestConnectionRequest(BaseModel):
    base_url: Optional[str] = None
    api_email: Optional[str] = None
    api_password: Optional[str] = None


class ErpNextRunSyncRequest(BaseModel):
    pull_items: Optional[bool] = None
    pull_customers: Optional[bool] = None
    push_pending: bool = True
    limit: int = Field(default=250, ge=1, le=1000)


class ErpNextSyncService:
    """Manages encrypted ERPNext URL/Email/Password credentials and bidirectional sync."""

    def __init__(
        self,
        db: PurveyorDatabase,
        config: AuthConfig,
        time_provider: TimeProvider = utc_now,
        transport: Optional[httpx.BaseTransport] = None,
    ) -> None:
        self.db = db
        self.config = config
        self.time_provider = time_provider
        self.adapter = FrappeSyncAdapter(
            config_provider=self._load_runtime_adapter_config,
            transport=transport,
        )

    def _now_iso(self) -> str:
        return ensure_utc(self.time_provider()).isoformat()

    def _default_settings_row(self) -> dict[str, Any]:
        return {
            "id": 1,
            "base_url": "",
            "api_email": "",
            "api_password_encrypted": "",
            "enabled": False,
            "auto_push_on_events": True,
            "default_company": "",
            "default_warehouse": "Main Depot - PURV",
            "default_price_list": "Standard Selling",
            "sync_items_catalog": True,
            "sync_customers": True,
            "sync_stock_entries": True,
            "sync_sales_invoices": True,
            "sync_material_requests": True,
            "sync_assets_and_boms": True,
            "last_test_at": None,
            "last_test_status": "NEVER_TESTED",
            "last_test_message": "",
            "last_verified_user": None,
            "last_sync_at": None,
            "last_sync_status": "NEVER_SYNCED",
            "last_sync_summary": {},
            "updated_at": self._now_iso(),
            "updated_by": "system",
        }

    def _get_raw_settings(self) -> dict[str, Any]:
        return self.db.get_erpnext_settings() or self._default_settings_row()

    def _decrypt_stored_password(self, raw_settings: dict[str, Any]) -> str:
        encrypted = str(raw_settings.get("api_password_encrypted") or "").strip()
        if not encrypted:
            return ""
        try:
            return decrypt_secret(encrypted, self.config.signing_secret)
        except Exception:
            return ""

    def _load_runtime_adapter_config(self) -> dict[str, Any]:
        raw = self._get_raw_settings()
        return {
            "base_url": raw.get("base_url") or "",
            "api_email": raw.get("api_email") or "",
            "api_password": self._decrypt_stored_password(raw),
            "enabled": bool(raw.get("enabled")),
            "auto_push_on_events": bool(raw.get("auto_push_on_events", True)),
        }

    def _pending_counts(self) -> dict[str, int]:
        unsynced_se = sum(
            1 for se in self.db.list_erpnext_stock_entries(limit=500) if not se.get("synced_to_erpnext")
        )
        unsynced_si = sum(
            1 for si in self.db.list_erpnext_sales_invoices(limit=500) if not si.get("synced_to_erpnext")
        )
        unsynced_mr = sum(
            1 for mr in self.db.list_erpnext_material_requests(limit=500) if not mr.get("synced_to_erpnext")
        )
        return {
            "unsynced_stock_entries": unsynced_se,
            "unsynced_sales_invoices": unsynced_si,
            "unsynced_material_requests": unsynced_mr,
            "total_pending_outbound": unsynced_se + unsynced_si + unsynced_mr,
        }

    def _sanitize_settings(self, raw: dict[str, Any]) -> dict[str, Any]:
        has_password = bool(str(raw.get("api_password_encrypted") or "").strip())
        is_configured = bool(raw.get("base_url") and raw.get("api_email") and has_password)
        return {
            "base_url": raw.get("base_url") or "",
            "api_email": raw.get("api_email") or "",
            "has_password": has_password,
            "password_masked": "••••••••••••" if has_password else "",
            "is_configured": is_configured,
            "enabled": bool(raw.get("enabled")),
            "auto_push_on_events": bool(raw.get("auto_push_on_events", True)),
            "default_company": raw.get("default_company") or "",
            "default_warehouse": raw.get("default_warehouse") or "Main Depot - PURV",
            "default_price_list": raw.get("default_price_list") or "Standard Selling",
            "sync_items_catalog": bool(raw.get("sync_items_catalog", True)),
            "sync_customers": bool(raw.get("sync_customers", True)),
            "sync_stock_entries": bool(raw.get("sync_stock_entries", True)),
            "sync_sales_invoices": bool(raw.get("sync_sales_invoices", True)),
            "sync_material_requests": bool(raw.get("sync_material_requests", True)),
            "sync_assets_and_boms": bool(raw.get("sync_assets_and_boms", True)),
            "last_test_at": raw.get("last_test_at"),
            "last_test_status": raw.get("last_test_status") or "NEVER_TESTED",
            "last_test_message": raw.get("last_test_message") or "",
            "last_verified_user": raw.get("last_verified_user"),
            "last_sync_at": raw.get("last_sync_at"),
            "last_sync_status": raw.get("last_sync_status") or "NEVER_SYNCED",
            "last_sync_summary": raw.get("last_sync_summary") or {},
            "updated_at": raw.get("updated_at"),
            "updated_by": raw.get("updated_by") or "system",
        }

    def get_settings_overview(self, logs_limit: int = 15) -> dict[str, Any]:
        raw = self._get_raw_settings()
        return {
            "settings": self._sanitize_settings(raw),
            "stats": {
                "synced_items_count": self.db.count_erpnext_synced_items(),
                "synced_customers_count": self.db.count_erpnext_synced_customers(),
                **self._pending_counts(),
            },
            "logs": self.db.list_erpnext_sync_logs(limit=logs_limit),
            "server_time_utc": self._now_iso(),
        }

    def update_settings(
        self,
        req: ErpNextSettingsUpdateRequest,
        *,
        updated_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        current = self._get_raw_settings()

        base_url = (
            _normalize_erpnext_url(req.base_url)
            if req.base_url is not None
            else str(current.get("base_url") or "")
        )
        api_email = (
            _normalize_email(req.api_email)
            if req.api_email is not None
            else str(current.get("api_email") or "")
        )

        encrypted_pwd = str(current.get("api_password_encrypted") or "")
        credentials_changed = (
            base_url != str(current.get("base_url") or "")
            or api_email != str(current.get("api_email") or "")
        )

        if req.clear_password:
            encrypted_pwd = ""
            credentials_changed = True
        elif req.api_password is not None and req.api_password != "":
            encrypted_pwd = encrypt_secret(req.api_password, self.config.signing_secret)
            credentials_changed = True

        enabled = bool(req.enabled) if req.enabled is not None else bool(current.get("enabled"))
        if enabled and (not base_url or not api_email or not encrypted_pwd):
            raise AuthServiceError(
                400,
                "ERPNEXT_CREDENTIALS_INCOMPLETE",
                "ERPNext URL, API Email, and API Password are required before enabling sync.",
            )

        updated_record = {
            **current,
            "base_url": base_url,
            "api_email": api_email,
            "api_password_encrypted": encrypted_pwd,
            "enabled": enabled,
            "auto_push_on_events": (
                bool(req.auto_push_on_events)
                if req.auto_push_on_events is not None
                else bool(current.get("auto_push_on_events", True))
            ),
            "default_company": (
                req.default_company.strip()
                if req.default_company is not None
                else str(current.get("default_company") or "")
            ),
            "default_warehouse": (
                (req.default_warehouse.strip() or "Main Depot - PURV")
                if req.default_warehouse is not None
                else str(current.get("default_warehouse") or "Main Depot - PURV")
            ),
            "default_price_list": (
                (req.default_price_list.strip() or "Standard Selling")
                if req.default_price_list is not None
                else str(current.get("default_price_list") or "Standard Selling")
            ),
            "sync_items_catalog": (
                bool(req.sync_items_catalog)
                if req.sync_items_catalog is not None
                else bool(current.get("sync_items_catalog", True))
            ),
            "sync_customers": (
                bool(req.sync_customers)
                if req.sync_customers is not None
                else bool(current.get("sync_customers", True))
            ),
            "sync_stock_entries": (
                bool(req.sync_stock_entries)
                if req.sync_stock_entries is not None
                else bool(current.get("sync_stock_entries", True))
            ),
            "sync_sales_invoices": (
                bool(req.sync_sales_invoices)
                if req.sync_sales_invoices is not None
                else bool(current.get("sync_sales_invoices", True))
            ),
            "sync_material_requests": (
                bool(req.sync_material_requests)
                if req.sync_material_requests is not None
                else bool(current.get("sync_material_requests", True))
            ),
            "sync_assets_and_boms": (
                bool(req.sync_assets_and_boms)
                if req.sync_assets_and_boms is not None
                else bool(current.get("sync_assets_and_boms", True))
            ),
            "updated_at": self._now_iso(),
            "updated_by": updated_by,
        }
        if credentials_changed:
            updated_record["last_test_status"] = "UNVERIFIED"
            updated_record["last_test_message"] = "Credentials updated — run Test Connection to verify."

        self.db.upsert_erpnext_settings(updated_record)
        return self.get_settings_overview()

    def test_connection(
        self,
        req: Optional[ErpNextTestConnectionRequest] = None,
        *,
        triggered_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        started_iso = self._now_iso()
        current = self._get_raw_settings()
        req = req or ErpNextTestConnectionRequest()

        base_url = (
            _normalize_erpnext_url(req.base_url)
            if req.base_url is not None and req.base_url.strip()
            else str(current.get("base_url") or "")
        )
        api_email = (
            _normalize_email(req.api_email)
            if req.api_email is not None and req.api_email.strip()
            else str(current.get("api_email") or "")
        )
        api_password = (
            req.api_password
            if req.api_password is not None and req.api_password != ""
            else self._decrypt_stored_password(current)
        )

        result = self.adapter.test_connection(
            base_url=base_url,
            api_email=api_email,
            api_password=api_password,
        )
        finished_iso = self._now_iso()

        status_label = "CONNECTED" if result["ok"] else "FAILED"
        if current.get("base_url") or base_url:
            updated_record = {
                **current,
                "last_test_at": finished_iso,
                "last_test_status": status_label,
                "last_test_message": str(result.get("message") or ""),
                "last_verified_user": result.get("logged_user") or current.get("last_verified_user"),
                "updated_at": current.get("updated_at") or finished_iso,
            }
            self.db.upsert_erpnext_settings(updated_record)

        self.db.insert_erpnext_sync_log(
            {
                "log_id": f"erplog-{uuid.uuid4().hex[:12]}",
                "action": "TEST_CONNECTION",
                "direction": "TEST",
                "status": "SUCCESS" if result["ok"] else "FAILED",
                "pulled_items": 0,
                "pulled_customers": 0,
                "pushed_documents": 0,
                "failed_documents": 0 if result["ok"] else 1,
                "message": str(result.get("message") or ""),
                "details": {
                    "base_url": base_url,
                    "api_email": api_email,
                    "logged_user": result.get("logged_user"),
                    "full_name": result.get("full_name"),
                    "roles_count": result.get("roles_count"),
                    "versions": result.get("versions") or {},
                    "latency_ms": result.get("latency_ms"),
                    "status_code": result.get("status_code"),
                },
                "triggered_by": triggered_by,
                "started_at": started_iso,
                "finished_at": finished_iso,
            }
        )

        overview = self.get_settings_overview()
        return {
            "test_result": result,
            **overview,
        }

    def run_sync(
        self,
        req: Optional[ErpNextRunSyncRequest] = None,
        *,
        triggered_by: str = "dashboard_admin",
    ) -> dict[str, Any]:
        req = req or ErpNextRunSyncRequest()
        current = self._get_raw_settings()
        base_url = str(current.get("base_url") or "").strip().rstrip("/")
        api_email = str(current.get("api_email") or "").strip()
        api_password = self._decrypt_stored_password(current)

        if not base_url or not api_email or not api_password:
            raise AuthServiceError(
                400,
                "ERPNEXT_NOT_CONFIGURED",
                "Configure and save ERPNext URL, API Email, and API Password before syncing.",
            )

        pull_items = req.pull_items if req.pull_items is not None else bool(current.get("sync_items_catalog", True))
        pull_customers = (
            req.pull_customers if req.pull_customers is not None else bool(current.get("sync_customers", True))
        )
        push_pending = bool(req.push_pending)

        started_dt = ensure_utc(self.time_provider())
        started_iso = started_dt.isoformat()
        runtime_cfg = {
            "base_url": base_url,
            "api_email": api_email,
            "api_password": api_password,
            "api_key": "",
            "api_secret": "",
            "enabled": True,
            "auto_push_on_events": True,
        }

        pulled_items_count = 0
        pulled_customers_count = 0
        pushed_stock_entries = 0
        pushed_sales_invoices = 0
        pushed_material_requests = 0
        failed_docs = 0
        errors: list[str] = []
        warnings: list[str] = []

        try:
            with self.adapter._build_client() as client:
                self.adapter.authenticate_client(client, runtime_cfg)

                # 1. Pull ERPNext Items + Selling Item Prices
                if pull_items:
                    try:
                        raw_items = self.adapter.fetch_doctype_list_with_client(
                            client,
                            runtime_cfg,
                            "Item",
                            fields=[
                                "name",
                                "item_code",
                                "item_name",
                                "item_group",
                                "stock_uom",
                                "standard_rate",
                                "valuation_rate",
                                "is_stock_item",
                                "disabled",
                                "description",
                            ],
                            filters=[["Item", "disabled", "=", 0]],
                            limit_page_length=req.limit,
                        )

                        price_map: dict[str, float] = {}
                        price_list = str(current.get("default_price_list") or "Standard Selling").strip()
                        try:
                            price_filters: list[Any] = [["Item Price", "selling", "=", 1]]
                            if price_list:
                                price_filters.append(["Item Price", "price_list", "=", price_list])
                            raw_prices = self.adapter.fetch_doctype_list_with_client(
                                client,
                                runtime_cfg,
                                "Item Price",
                                fields=["item_code", "price_list_rate", "currency", "price_list"],
                                filters=price_filters,
                                limit_page_length=min(req.limit * 2, 1000),
                            )
                            for row in raw_prices:
                                code = str(row.get("item_code") or "").strip()
                                rate = float(row.get("price_list_rate") or 0.0)
                                if code and rate > 0:
                                    price_map[code] = rate
                        except Exception as exc:
                            warnings.append(f"Item Price pull skipped ({exc})")

                        normalized_items: list[dict[str, Any]] = []
                        for row in raw_items:
                            code = str(row.get("item_code") or row.get("name") or "").strip()
                            if not code:
                                continue
                            std_rate = price_map.get(code) or float(row.get("standard_rate") or 0.0)
                            normalized_items.append(
                                {
                                    "item_code": code,
                                    "item_name": str(row.get("item_name") or code),
                                    "item_group": str(row.get("item_group") or ""),
                                    "uom": str(row.get("stock_uom") or "Nos"),
                                    "standard_rate": round(std_rate, 2),
                                    "valuation_rate": round(float(row.get("valuation_rate") or 0.0), 2),
                                    "is_stock_item": bool(row.get("is_stock_item", 1)),
                                    "disabled": bool(row.get("disabled", 0)),
                                    "description": str(row.get("description") or ""),
                                    "raw": row,
                                }
                            )
                        pulled_items_count = self.db.upsert_erpnext_synced_items(
                            normalized_items,
                            synced_at=started_dt,
                        )
                    except Exception as exc:
                        errors.append(f"Item sync failed: {exc}")

                # 2. Pull ERPNext Customers
                if pull_customers:
                    try:
                        raw_customers = self.adapter.fetch_doctype_list_with_client(
                            client,
                            runtime_cfg,
                            "Customer",
                            fields=[
                                "name",
                                "customer_name",
                                "customer_group",
                                "territory",
                                "mobile_no",
                                "email_id",
                                "disabled",
                            ],
                            filters=[["Customer", "disabled", "=", 0]],
                            limit_page_length=req.limit,
                        )
                        normalized_customers = [
                            {
                                "customer_id": str(row.get("name") or "").strip(),
                                "customer_name": str(row.get("customer_name") or row.get("name") or "").strip(),
                                "customer_group": str(row.get("customer_group") or ""),
                                "territory": str(row.get("territory") or ""),
                                "mobile_no": str(row.get("mobile_no") or ""),
                                "email_id": str(row.get("email_id") or ""),
                                "disabled": bool(row.get("disabled", 0)),
                                "raw": row,
                            }
                            for row in raw_customers
                            if str(row.get("name") or "").strip()
                        ]
                        pulled_customers_count = self.db.upsert_erpnext_synced_customers(
                            normalized_customers,
                            synced_at=started_dt,
                        )
                    except Exception as exc:
                        errors.append(f"Customer sync failed: {exc}")

                # 3. Push Unsynced Outbound Purveyor Documents
                default_company = str(current.get("default_company") or "").strip()
                default_warehouse = str(current.get("default_warehouse") or "").strip()
                placeholder_warehouses = {"", "main depot - purv"}

                def _resolve_warehouse(existing: Any) -> str:
                    raw_wh = str(existing or "").strip()
                    if default_warehouse and raw_wh.lower() in placeholder_warehouses:
                        return default_warehouse
                    return raw_wh or default_warehouse

                if push_pending and bool(current.get("sync_stock_entries", True)):
                    for se in self.db.list_erpnext_stock_entries(limit=req.limit):
                        if se.get("synced_to_erpnext"):
                            continue
                        payload = dict(se.get("payload") or {})
                        if default_company and not payload.get("company"):
                            payload["company"] = default_company
                        resolved_from_wh = _resolve_warehouse(payload.get("from_warehouse"))
                        if resolved_from_wh:
                            payload["from_warehouse"] = resolved_from_wh
                        if isinstance(payload.get("items"), list):
                            patched_items: list[dict[str, Any]] = []
                            for row in payload["items"]:
                                if isinstance(row, dict):
                                    item_row = dict(row)
                                    resolved_row_wh = _resolve_warehouse(item_row.get("s_warehouse"))
                                    if resolved_row_wh:
                                        item_row["s_warehouse"] = resolved_row_wh
                                    patched_items.append(item_row)
                                else:
                                    patched_items.append(row)
                            payload["items"] = patched_items
                        res = self.adapter.push_doctype_with_client(client, runtime_cfg, "Stock Entry", payload)
                        if res["ok"]:
                            self.db.mark_erpnext_stock_entry_synced(
                                se["stock_entry_id"],
                                erpnext_doc_name=res.get("erpnext_name"),
                            )
                            pushed_stock_entries += 1
                        else:
                            failed_docs += 1
                            errors.append(f"Stock Entry {se['stock_entry_id']}: {res.get('error')}")

                if push_pending and bool(current.get("sync_sales_invoices", True)):
                    for si in self.db.list_erpnext_sales_invoices(limit=req.limit):
                        if si.get("synced_to_erpnext"):
                            continue
                        payload = dict(si.get("payload") or {})
                        if default_company and not payload.get("company"):
                            payload["company"] = default_company
                        res = self.adapter.push_doctype_with_client(client, runtime_cfg, "Sales Invoice", payload)
                        if res["ok"]:
                            self.db.mark_erpnext_sales_invoice_synced(
                                si["sales_invoice_id"],
                                erpnext_doc_name=res.get("erpnext_name"),
                            )
                            pushed_sales_invoices += 1
                        else:
                            failed_docs += 1
                            errors.append(f"Sales Invoice {si['sales_invoice_id']}: {res.get('error')}")

                if push_pending and bool(current.get("sync_material_requests", True)):
                    for mr in self.db.list_erpnext_material_requests(limit=req.limit):
                        if mr.get("synced_to_erpnext"):
                            continue
                        payload = dict(mr.get("payload") or {})
                        if default_company and not payload.get("company"):
                            payload["company"] = default_company
                        resolved_set_wh = _resolve_warehouse(payload.get("set_warehouse"))
                        if resolved_set_wh:
                            payload["set_warehouse"] = resolved_set_wh
                        if isinstance(payload.get("items"), list):
                            patched_mr_items: list[dict[str, Any]] = []
                            for row in payload["items"]:
                                if isinstance(row, dict):
                                    item_row = dict(row)
                                    resolved_row_wh = _resolve_warehouse(item_row.get("warehouse"))
                                    if resolved_row_wh:
                                        item_row["warehouse"] = resolved_row_wh
                                    patched_mr_items.append(item_row)
                                else:
                                    patched_mr_items.append(row)
                            payload["items"] = patched_mr_items
                        res = self.adapter.push_doctype_with_client(client, runtime_cfg, "Material Request", payload)
                        if res["ok"]:
                            self.db.mark_erpnext_material_request_synced(
                                mr["material_request_id"],
                                erpnext_doc_name=res.get("erpnext_name"),
                            )
                            pushed_material_requests += 1
                        else:
                            failed_docs += 1
                            errors.append(f"Material Request {mr['material_request_id']}: {res.get('error')}")

        except (FrappeAuthError, httpx.RequestError) as exc:
            errors.append(str(exc))
        except Exception as exc:
            errors.append(f"Unexpected ERPNext sync error: {exc}")

        total_pushed = pushed_stock_entries + pushed_sales_invoices + pushed_material_requests
        finished_iso = self._now_iso()

        if errors and (pulled_items_count > 0 or pulled_customers_count > 0 or total_pushed > 0):
            sync_status = "PARTIAL"
        elif errors:
            sync_status = "FAILED"
        else:
            sync_status = "SUCCESS"

        summary = {
            "status": sync_status,
            "pulled_items": pulled_items_count,
            "pulled_customers": pulled_customers_count,
            "pushed_stock_entries": pushed_stock_entries,
            "pushed_sales_invoices": pushed_sales_invoices,
            "pushed_material_requests": pushed_material_requests,
            "pushed_documents": total_pushed,
            "failed_documents": failed_docs,
            "warnings": warnings,
            "errors": errors,
        }
        summary_msg = (
            f"Pulled {pulled_items_count} items & {pulled_customers_count} customers; "
            f"pushed {total_pushed} docs"
            + (f" ({len(errors)} error(s))" if errors else "")
        )

        self.db.upsert_erpnext_settings(
            {
                **current,
                "last_sync_at": finished_iso,
                "last_sync_status": sync_status,
                "last_sync_summary": summary,
                "updated_at": current.get("updated_at") or finished_iso,
            }
        )
        self.db.insert_erpnext_sync_log(
            {
                "log_id": f"erplog-{uuid.uuid4().hex[:12]}",
                "action": "MANUAL_SYNC",
                "direction": "BIDIRECTIONAL",
                "status": sync_status,
                "pulled_items": pulled_items_count,
                "pulled_customers": pulled_customers_count,
                "pushed_documents": total_pushed,
                "failed_documents": failed_docs,
                "message": summary_msg,
                "details": summary,
                "triggered_by": triggered_by,
                "started_at": started_iso,
                "finished_at": finished_iso,
            }
        )

        overview = self.get_settings_overview()
        return {
            "sync_result": summary,
            "message": summary_msg,
            **overview,
        }

    def get_effective_consumables_catalog(self) -> list[dict[str, Any]]:
        """Returns synced ERPNext items merged with Purveyor default consumables."""
        synced = self.db.list_erpnext_synced_items(limit=500)
        if not synced:
            return [
                {**item, "source": "default"}
                for item in DEFAULT_ERPNEXT_CONSUMABLE_CATALOG
            ]

        merged: list[dict[str, Any]] = []
        seen_codes: set[str] = set()
        for row in synced:
            code = str(row["item_code"])
            seen_codes.add(code.upper())
            merged.append(
                {
                    "erpnext_item_code": code,
                    "item_name": row["item_name"],
                    "uom": row["uom"] or "Nos",
                    "erp_unit_price": float(row["standard_rate"] or row["valuation_rate"] or 0.0),
                    "item_group": row.get("item_group") or "",
                    "source": "erpnext",
                }
            )
        for fallback in DEFAULT_ERPNEXT_CONSUMABLE_CATALOG:
            if fallback["erpnext_item_code"].upper() not in seen_codes:
                merged.append({**fallback, "source": "default"})
        return merged
