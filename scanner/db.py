"""Lightweight Supabase PostgREST client for Mizan's isolated public.mizan_* tables."""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any

import requests


class SupabaseDB:
    def __init__(self, url: str, service_key: str, timeout: int = 15) -> None:
        if not url or not service_key:
            raise ValueError("SUPABASE_URL and SUPABASE_SERVICE_KEY are required")
        self.base_url = f"{url.rstrip('/')}/rest/v1"
        self.timeout = timeout
        self.session = requests.Session()
        self.session.headers.update(
            {
                "apikey": service_key,
                "Authorization": f"Bearer {service_key}",
                "Content-Type": "application/json",
            }
        )

    def _req(self, method: str, table: str, **kwargs: Any) -> Any:
        resp = self.session.request(
            method,
            f"{self.base_url}/{table}",
            timeout=self.timeout,
            **kwargs,
        )
        resp.raise_for_status()
        if not resp.text:
            return None
        return resp.json()

    # --- mizan_active_setups ---
    def get_active_setup(self, symbol: str) -> dict[str, Any] | None:
        rows = self._req("GET", "mizan_active_setups", params={"symbol": f"eq.{symbol}", "limit": "1"})
        return rows[0] if rows else None

    def upsert_active_setup(self, setup: dict[str, Any]) -> None:
        payload = {**setup, "updated_at": datetime.now(timezone.utc).isoformat()}
        self._req(
            "POST",
            "mizan_active_setups",
            params={"on_conflict": "symbol"},
            headers={"Prefer": "resolution=merge-duplicates,return=minimal"},
            json=payload,
        )

    def delete_active_setup(self, symbol: str) -> None:
        self._req("DELETE", "mizan_active_setups", params={"symbol": f"eq.{symbol}"})

    # --- mizan_signals ---
    def insert_signal(self, signal: dict[str, Any]) -> dict[str, Any]:
        rows = self._req(
            "POST",
            "mizan_signals",
            headers={"Prefer": "return=representation"},
            json=signal,
        )
        return rows[0] if isinstance(rows, list) and rows else signal

    # --- mizan_shariah_cache ---
    def get_shariah_cache(self, cache_key: str) -> dict[str, Any] | None:
        rows = self._req(
            "GET",
            "mizan_shariah_cache",
            params={"cache_key": f"eq.{cache_key}", "limit": "1"},
        )
        return rows[0] if rows else None

    def upsert_shariah_cache(self, cache_key: str, compliant: bool, status: str) -> None:
        payload = {
            "cache_key": cache_key,
            "compliant": compliant,
            "status": status,
            "checked_at": datetime.now(timezone.utc).isoformat(),
        }
        self._req(
            "POST",
            "mizan_shariah_cache",
            params={"on_conflict": "cache_key"},
            headers={"Prefer": "resolution=merge-duplicates,return=minimal"},
            json=payload,
        )
