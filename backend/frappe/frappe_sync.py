"""Frappe/ERPNext REST sync adapter supporting Email + API Password sessions and API tokens."""

from __future__ import annotations

import json
import logging
import time
from typing import Any, Callable, Optional
from urllib.parse import quote

import httpx

logger = logging.getLogger(__name__)


class FrappeAuthError(RuntimeError):
    """Raised when authenticating with an ERPNext/Frappe site fails."""

    def __init__(self, message: str, status_code: Optional[int] = None) -> None:
        super().__init__(message)
        self.status_code = status_code


class FrappeSyncAdapter:
    """Connects Purveyor to an ERPNext/Frappe instance via Email + API Password or Token auth."""

    def __init__(
        self,
        base_url: Optional[str] = None,
        api_key: Optional[str] = None,
        api_secret: Optional[str] = None,
        api_email: Optional[str] = None,
        api_password: Optional[str] = None,
        timeout_seconds: float = 15.0,
        config_provider: Optional[Callable[[], Optional[dict[str, Any]]]] = None,
        transport: Optional[httpx.BaseTransport] = None,
    ) -> None:
        self.base_url = base_url.rstrip("/") if base_url else None
        self.api_key = api_key
        self.api_secret = api_secret
        self.api_email = api_email
        self.api_password = api_password
        self.timeout_seconds = timeout_seconds
        self._config_provider = config_provider
        self._transport = transport

    def _resolve_config(
        self,
        *,
        base_url: Optional[str] = None,
        api_email: Optional[str] = None,
        api_password: Optional[str] = None,
        api_key: Optional[str] = None,
        api_secret: Optional[str] = None,
    ) -> dict[str, Any]:
        dynamic = self._config_provider() if self._config_provider else None
        dynamic = dynamic or {}

        resolved_url = (
            base_url
            if base_url is not None
            else (dynamic.get("base_url") or self.base_url or "")
        )
        resolved_url = str(resolved_url).strip().rstrip("/")
        resolved_email = (
            api_email
            if api_email is not None
            else (dynamic.get("api_email") or self.api_email or "")
        )
        resolved_email = str(resolved_email).strip()
        resolved_password = (
            api_password
            if api_password is not None
            else (dynamic.get("api_password") or self.api_password or "")
        )
        resolved_key = (
            api_key
            if api_key is not None
            else (dynamic.get("api_key") or self.api_key or "")
        )
        resolved_secret = (
            api_secret
            if api_secret is not None
            else (dynamic.get("api_secret") or self.api_secret or "")
        )
        enabled_flag = dynamic.get("enabled")
        auto_push_flag = dynamic.get("auto_push_on_events")

        return {
            "base_url": resolved_url,
            "api_email": resolved_email,
            "api_password": str(resolved_password),
            "api_key": str(resolved_key).strip(),
            "api_secret": str(resolved_secret).strip(),
            "enabled": True if enabled_flag is None else bool(enabled_flag),
            "auto_push_on_events": True if auto_push_flag is None else bool(auto_push_flag),
        }

    @property
    def enabled(self) -> bool:
        cfg = self._resolve_config()
        if not cfg["enabled"] or not cfg["base_url"]:
            return False
        has_session_creds = bool(cfg["api_email"] and cfg["api_password"])
        has_token_creds = bool(cfg["api_key"] and cfg["api_secret"])
        return has_session_creds or has_token_creds

    @property
    def auto_push_enabled(self) -> bool:
        cfg = self._resolve_config()
        return self.enabled and bool(cfg["auto_push_on_events"])

    def _build_client(self) -> httpx.Client:
        kwargs: dict[str, Any] = {
            "timeout": self.timeout_seconds,
            "follow_redirects": True,
        }
        if self._transport is not None:
            kwargs["transport"] = self._transport
        return httpx.Client(**kwargs)

    @staticmethod
    def _base_headers(cfg: dict[str, Any], csrf_token: Optional[str] = None) -> dict[str, str]:
        headers: dict[str, str] = {
            "Accept": "application/json",
            "Content-Type": "application/json",
            "User-Agent": "PurveyorOps-ERPNextSync/1.0",
        }
        if cfg.get("api_key") and cfg.get("api_secret") and not (cfg.get("api_email") and cfg.get("api_password")):
            headers["Authorization"] = f"token {cfg['api_key']}:{cfg['api_secret']}"
        if csrf_token:
            headers["X-Frappe-CSRF-Token"] = csrf_token
        return headers

    @staticmethod
    def _extract_error_message(response: httpx.Response) -> str:
        try:
            body = response.json()
            if isinstance(body, dict):
                for key in ("message", "exception", "exc_type", "_server_messages"):
                    raw = body.get(key)
                    if isinstance(raw, str) and raw.strip():
                        if key == "_server_messages":
                            try:
                                parsed_list = json.loads(raw)
                                if isinstance(parsed_list, list) and parsed_list:
                                    first = json.loads(parsed_list[0]) if isinstance(parsed_list[0], str) else parsed_list[0]
                                    if isinstance(first, dict) and first.get("message"):
                                        return str(first["message"])
                            except Exception:
                                pass
                        return raw.strip()[:280]
        except Exception:
            pass
        text = (response.text or "").strip()
        if text:
            return text[:280]
        return f"HTTP {response.status_code}"

    def authenticate_client(self, client: httpx.Client, cfg: dict[str, Any]) -> dict[str, Any]:
        """Authenticates an httpx.Client using Email + API Password session login or API token."""
        base_url = cfg["base_url"]
        if not base_url:
            raise FrappeAuthError("ERPNext URL is not configured")

        if cfg["api_email"] and cfg["api_password"]:
            login_url = f"{base_url}/api/method/login"
            response = client.post(
                login_url,
                json={"usr": cfg["api_email"], "pwd": cfg["api_password"]},
                headers={
                    "Accept": "application/json",
                    "Content-Type": "application/json",
                    "User-Agent": "PurveyorOps-ERPNextSync/1.0",
                },
            )
            if response.status_code >= 400:
                detail = self._extract_error_message(response)
                raise FrappeAuthError(
                    f"ERPNext login failed ({response.status_code}): {detail}",
                    status_code=response.status_code,
                )
            payload: dict[str, Any] = {}
            try:
                parsed = response.json()
                if isinstance(parsed, dict):
                    payload = parsed
            except Exception:
                payload = {}
            return {
                "auth_mode": "email_password",
                "full_name": payload.get("full_name") or "",
                "message": payload.get("message") or "Logged In",
                "csrf_token": None,
            }

        if cfg["api_key"] and cfg["api_secret"]:
            return {
                "auth_mode": "api_token",
                "full_name": "",
                "message": "Token auth configured",
                "csrf_token": None,
            }

        raise FrappeAuthError("ERPNext API Email and API Password are required")

    def _maybe_fetch_csrf_token(self, client: httpx.Client, cfg: dict[str, Any]) -> Optional[str]:
        try:
            resp = client.get(
                f"{cfg['base_url']}/api/method/frappe.sessions.get_csrf_token",
                headers=self._base_headers(cfg),
            )
            if resp.status_code == 200:
                body = resp.json()
                token = body.get("message") if isinstance(body, dict) else None
                if isinstance(token, str) and token.strip():
                    return token.strip()
        except Exception:
            pass
        return None

    def test_connection(
        self,
        *,
        base_url: Optional[str] = None,
        api_email: Optional[str] = None,
        api_password: Optional[str] = None,
    ) -> dict[str, Any]:
        """Tests authentication against ERPNext and verifies logged-in user & API access."""
        cfg = self._resolve_config(
            base_url=base_url,
            api_email=api_email,
            api_password=api_password,
        )
        started = time.perf_counter()
        if not cfg["base_url"]:
            return {
                "ok": False,
                "status_code": None,
                "logged_user": None,
                "full_name": None,
                "roles_count": None,
                "versions": {},
                "latency_ms": 0,
                "message": "ERPNext URL is required",
                "error": "MISSING_BASE_URL",
            }
        if not (cfg["api_email"] and cfg["api_password"]) and not (cfg["api_key"] and cfg["api_secret"]):
            return {
                "ok": False,
                "status_code": None,
                "logged_user": None,
                "full_name": None,
                "roles_count": None,
                "versions": {},
                "latency_ms": 0,
                "message": "ERPNext API Email and API Password are required",
                "error": "MISSING_CREDENTIALS",
            }

        try:
            with self._build_client() as client:
                auth_info = self.authenticate_client(client, cfg)
                headers = self._base_headers(cfg)

                who_resp = client.get(
                    f"{cfg['base_url']}/api/method/frappe.auth.get_logged_user",
                    headers=headers,
                )
                if who_resp.status_code >= 400:
                    detail = self._extract_error_message(who_resp)
                    latency_ms = int((time.perf_counter() - started) * 1000)
                    return {
                        "ok": False,
                        "status_code": who_resp.status_code,
                        "logged_user": None,
                        "full_name": auth_info.get("full_name") or None,
                        "roles_count": None,
                        "versions": {},
                        "latency_ms": latency_ms,
                        "message": f"Authenticated but failed to verify user: {detail}",
                        "error": detail,
                    }

                who_body = who_resp.json()
                logged_user = str(who_body.get("message") or cfg["api_email"] or "").strip()
                if not logged_user or logged_user.lower() == "guest":
                    latency_ms = int((time.perf_counter() - started) * 1000)
                    return {
                        "ok": False,
                        "status_code": 401,
                        "logged_user": logged_user or "Guest",
                        "full_name": None,
                        "roles_count": None,
                        "versions": {},
                        "latency_ms": latency_ms,
                        "message": "ERPNext returned Guest session — check API Email and API Password",
                        "error": "GUEST_SESSION",
                    }

                roles_count: Optional[int] = None
                full_name = str(auth_info.get("full_name") or "").strip() or None
                try:
                    user_resp = client.get(
                        f"{cfg['base_url']}/api/resource/User/{quote(logged_user, safe='')}",
                        headers=headers,
                    )
                    if user_resp.status_code == 200:
                        user_data = user_resp.json().get("data") or {}
                        if isinstance(user_data, dict):
                            if not full_name and user_data.get("full_name"):
                                full_name = str(user_data["full_name"]).strip()
                            roles = user_data.get("roles")
                            if isinstance(roles, list):
                                roles_count = len(roles)
                except Exception:
                    pass

                versions: dict[str, str] = {}
                try:
                    ver_resp = client.get(
                        f"{cfg['base_url']}/api/method/frappe.utils.change_log.get_versions",
                        headers=headers,
                    )
                    if ver_resp.status_code == 200:
                        raw_versions = ver_resp.json().get("message") or {}
                        if isinstance(raw_versions, dict):
                            for app_name in ("erpnext", "frappe"):
                                app_meta = raw_versions.get(app_name)
                                if isinstance(app_meta, dict) and app_meta.get("version"):
                                    versions[app_name] = str(app_meta["version"])
                except Exception:
                    pass

                latency_ms = int((time.perf_counter() - started) * 1000)
                return {
                    "ok": True,
                    "status_code": 200,
                    "logged_user": logged_user,
                    "full_name": full_name,
                    "roles_count": roles_count,
                    "versions": versions,
                    "latency_ms": latency_ms,
                    "message": f"Connected to ERPNext as {logged_user}",
                    "error": None,
                }
        except FrappeAuthError as exc:
            latency_ms = int((time.perf_counter() - started) * 1000)
            return {
                "ok": False,
                "status_code": exc.status_code,
                "logged_user": None,
                "full_name": None,
                "roles_count": None,
                "versions": {},
                "latency_ms": latency_ms,
                "message": str(exc),
                "error": str(exc),
            }
        except httpx.RequestError as exc:
            latency_ms = int((time.perf_counter() - started) * 1000)
            return {
                "ok": False,
                "status_code": None,
                "logged_user": None,
                "full_name": None,
                "roles_count": None,
                "versions": {},
                "latency_ms": latency_ms,
                "message": f"Could not reach ERPNext URL ({cfg['base_url']}): {exc}",
                "error": str(exc),
            }
        except Exception as exc:
            latency_ms = int((time.perf_counter() - started) * 1000)
            return {
                "ok": False,
                "status_code": None,
                "logged_user": None,
                "full_name": None,
                "roles_count": None,
                "versions": {},
                "latency_ms": latency_ms,
                "message": f"Unexpected ERPNext connection error: {exc}",
                "error": str(exc),
            }

    def fetch_doctype_list_with_client(
        self,
        client: httpx.Client,
        cfg: dict[str, Any],
        doctype: str,
        *,
        fields: list[str],
        filters: Optional[list[Any]] = None,
        limit_page_length: int = 200,
        order_by: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        """Lists records from an ERPNext DocType using an already-authenticated httpx.Client."""
        params: dict[str, Any] = {
            "fields": json.dumps(fields),
            "limit_page_length": str(max(1, min(int(limit_page_length), 1000))),
        }
        if filters:
            params["filters"] = json.dumps(filters)
        if order_by:
            params["order_by"] = order_by

        url = f"{cfg['base_url']}/api/resource/{quote(doctype, safe='')}"
        response = client.get(url, params=params, headers=self._base_headers(cfg))
        if response.status_code >= 400:
            detail = self._extract_error_message(response)
            raise RuntimeError(f"GET {doctype} failed ({response.status_code}): {detail}")
        body = response.json()
        rows = body.get("data") if isinstance(body, dict) else None
        if not isinstance(rows, list):
            return []
        return [r for r in rows if isinstance(r, dict)]

    def push_doctype_with_client(
        self,
        client: httpx.Client,
        cfg: dict[str, Any],
        doctype: str,
        payload: dict[str, Any],
        *,
        csrf_token: Optional[str] = None,
    ) -> dict[str, Any]:
        """Pushes a document to ERPNext using an already-authenticated httpx.Client."""
        url = f"{cfg['base_url']}/api/resource/{quote(doctype, safe='')}"
        response = client.post(
            url,
            json=payload,
            headers=self._base_headers(cfg, csrf_token=csrf_token),
        )
        if response.status_code in {401, 403} and csrf_token is None and cfg.get("api_email"):
            token = self._maybe_fetch_csrf_token(client, cfg)
            if token:
                response = client.post(
                    url,
                    json=payload,
                    headers=self._base_headers(cfg, csrf_token=token),
                )

        if response.status_code >= 400:
            detail = self._extract_error_message(response)
            return {
                "ok": False,
                "doctype": doctype,
                "erpnext_name": None,
                "status_code": response.status_code,
                "error": detail,
            }

        erpnext_name: Optional[str] = None
        try:
            body = response.json()
            data = body.get("data") if isinstance(body, dict) else None
            if isinstance(data, dict) and data.get("name"):
                erpnext_name = str(data["name"])
        except Exception:
            pass

        return {
            "ok": True,
            "doctype": doctype,
            "erpnext_name": erpnext_name,
            "status_code": response.status_code,
            "error": None,
        }

    def push_doctype_detailed(self, doctype: str, payload: dict[str, Any]) -> dict[str, Any]:
        """Authenticates and creates a document in ERPNext, returning rich status metadata."""
        cfg = self._resolve_config()
        if not self.enabled:
            return {
                "ok": False,
                "doctype": doctype,
                "erpnext_name": None,
                "status_code": None,
                "error": "ERPNext integration is disabled or not configured",
            }
        try:
            with self._build_client() as client:
                self.authenticate_client(client, cfg)
                return self.push_doctype_with_client(client, cfg, doctype, payload)
        except Exception as exc:  # pragma: no cover - external network path
            logger.warning("Frappe sync failed for %s: %s", doctype, exc)
            return {
                "ok": False,
                "doctype": doctype,
                "erpnext_name": None,
                "status_code": None,
                "error": str(exc),
            }

    def push_doctype(self, doctype: str, payload: dict[str, Any]) -> bool:
        """Create a document in Frappe if integration credentials and auto-push are active."""
        if not self.auto_push_enabled:
            return False
        result = self.push_doctype_detailed(doctype, payload)
        return bool(result.get("ok"))
