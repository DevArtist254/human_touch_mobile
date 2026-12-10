"""Optional Frappe/ERPNext REST sync adapter for Purveyor DocTypes."""

from __future__ import annotations

import logging
from typing import Any, Optional
import httpx

logger = logging.getLogger(__name__)


class FrappeSyncAdapter:
    """Pushes verified Purveyor operational and audit records to Frappe/ERPNext."""

    def __init__(
        self,
        base_url: Optional[str] = None,
        api_key: Optional[str] = None,
        api_secret: Optional[str] = None,
        timeout_seconds: float = 10.0,
    ) -> None:
        self.base_url = base_url.rstrip("/") if base_url else None
        self.api_key = api_key
        self.api_secret = api_secret
        self.timeout_seconds = timeout_seconds

    @property
    def enabled(self) -> bool:
        return bool(self.base_url and self.api_key and self.api_secret)

    def _headers(self) -> dict[str, str]:
        return {
            "Authorization": f"token {self.api_key}:{self.api_secret}",
            "Content-Type": "application/json",
            "Accept": "application/json",
        }

    def push_doctype(self, doctype: str, payload: dict[str, Any]) -> bool:
        """Create a document in Frappe if integration credentials are configured."""
        if not self.enabled:
            return False
        url = f"{self.base_url}/api/resource/{doctype}"
        try:
            with httpx.Client(timeout=self.timeout_seconds) as client:
                response = client.post(url, json=payload, headers=self._headers())
                response.raise_for_status()
            return True
        except Exception as exc:  # pragma: no cover - external network path
            logger.warning("Frappe sync failed for %s: %s", doctype, exc)
            return False
