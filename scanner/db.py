"""Lightweight Supabase PostgREST client for Mizan's isolated public.mizan_* tables.

Supports two auth modes:
1. Least-privilege RPC mode (recommended): SUPABASE_ANON_KEY + MIZAN_OWNER_TOKEN
   (can only touch public.mizan_* tables via owner-verified SECURITY DEFINER RPCs).
2. Direct table mode (fallback): SUPABASE_SERVICE_KEY.
"""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any

import requests


class SupabaseDB:
    def __init__(
        self,
        url: str,
        api_key: str,
        owner_token: str = "",
        use_rpc_mode: bool = False,
        timeout: int = 15,
    ) -> None:
        if not url or not api_key:
            raise ValueError("SUPABASE_URL and API key are required")
        if use_rpc_mode and not owner_token:
            raise ValueError("MIZAN_OWNER_TOKEN is required when using anon RPC mode")
        self.base_url = f"{url.rstrip('/')}/rest/v1"
        self.owner_token = owner_token
        self.use_rpc_mode = use_rpc_mode
        self.timeout = timeout
        self.session = requests.Session()
        self.session.headers.update(
            {
                "apikey": api_key,
                "Authorization": f"Bearer {api_key}",
                "Content-Type": "application/json",
            }
        )

    def _req(self, method: str, path: str, **kwargs: Any) -> Any:
        try:
            resp = self.session.request(
                method,
                f"{self.base_url}/{path}",
                timeout=self.timeout,
                **kwargs,
            )
        except requests.RequestException as exc:
            raise RuntimeError(f"Supabase request failed ({type(exc).__name__})") from None
        if not resp.ok:
            raise RuntimeError(f"Supabase HTTP {resp.status_code} on {path}")
        if not resp.text:
            return None
        return resp.json()

    # --- mizan_active_setups ---
    def get_active_setup(self, symbol: str) -> dict[str, Any] | None:
        rows = self._req("GET", "mizan_active_setups", params={"symbol": f"eq.{symbol}", "limit": "1"})
        return rows[0] if rows else None

    def upsert_active_setup(self, setup: dict[str, Any]) -> None:
        if self.use_rpc_mode:
            self._req(
                "POST",
                "rpc/mizan_scanner_upsert_setup",
                json={
                    "p_owner_token": self.owner_token,
                    "p_symbol": setup["symbol"],
                    "p_asset_type": setup["asset_type"],
                    "p_breakout_level": setup["breakout_level"],
                    "p_breakout_time": setup["breakout_time"],
                    "p_retest_low": setup.get("retest_low"),
                    "p_retest_candle_time": setup.get("retest_candle_time"),
                    "p_candles_since": setup["candles_since"],
                    "p_retested": setup["retested"],
                    "p_last_seen_time": setup["last_seen_time"],
                },
            )
            return
        payload = {**setup, "updated_at": datetime.now(timezone.utc).isoformat()}
        self._req(
            "POST",
            "mizan_active_setups",
            params={"on_conflict": "symbol"},
            headers={"Prefer": "resolution=merge-duplicates,return=minimal"},
            json=payload,
        )

    def delete_active_setup(self, symbol: str) -> None:
        if self.use_rpc_mode:
            self._req(
                "POST",
                "rpc/mizan_scanner_delete_setup",
                json={"p_owner_token": self.owner_token, "p_symbol": symbol},
            )
            return
        self._req("DELETE", "mizan_active_setups", params={"symbol": f"eq.{symbol}"})

    # --- mizan_signals ---
    def insert_signal(self, signal: dict[str, Any]) -> dict[str, Any]:
        if self.use_rpc_mode:
            row = self._req(
                "POST",
                "rpc/mizan_scanner_insert_signal",
                json={
                    "p_owner_token": self.owner_token,
                    "p_tier": signal["tier"],
                    "p_symbol": signal["symbol"],
                    "p_asset_type": signal["asset_type"],
                    "p_shariah_status": signal["shariah_status"],
                    "p_entry_price": signal["entry_price"],
                    "p_stop_loss": signal.get("stop_loss"),
                    "p_tp_2r": signal.get("tp_2r"),
                    "p_atr14": signal["atr14"],
                    "p_rsi14": signal["rsi14"],
                    "p_ema7": signal["ema7"],
                    "p_ema14": signal["ema14"],
                    "p_ema28": signal["ema28"],
                    "p_volume_ratio": signal["volume_ratio"],
                    "p_reason_summary": signal["reason_summary"],
                    "p_position_qty": signal.get("position_qty"),
                    "p_risk_usd": signal.get("risk_usd"),
                    "p_provider_used": signal["provider_used"],
                },
            )
            return row if isinstance(row, dict) else signal
        rows = self._req(
            "POST",
            "mizan_signals",
            headers={"Prefer": "return=representation"},
            json=signal,
        )
        return rows[0] if isinstance(rows, list) and rows else signal

    # --- mizan_shariah_cache ---
    def get_shariah_cache(self, cache_key: str) -> dict[str, Any] | None:
        if self.use_rpc_mode:
            rows = self._req(
                "POST",
                "rpc/mizan_scanner_get_shariah",
                json={"p_owner_token": self.owner_token, "p_cache_key": cache_key},
            )
            return rows[0] if isinstance(rows, list) and rows else None
        rows = self._req(
            "GET",
            "mizan_shariah_cache",
            params={"cache_key": f"eq.{cache_key}", "limit": "1"},
        )
        return rows[0] if rows else None

    def upsert_shariah_cache(self, cache_key: str, compliant: bool, status: str) -> None:
        if self.use_rpc_mode:
            self._req(
                "POST",
                "rpc/mizan_scanner_upsert_shariah",
                json={
                    "p_owner_token": self.owner_token,
                    "p_cache_key": cache_key,
                    "p_compliant": compliant,
                    "p_status": status,
                },
            )
            return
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

    # --- mizan_overlay_config (synced wishlist) ---
    def get_synced_watchlist(self) -> list[dict[str, Any]] | None:
        rows = self._req(
            "GET",
            "mizan_overlay_config",
            params={"id": "eq.1", "select": "watchlist", "limit": "1"},
        )
        if isinstance(rows, list) and rows:
            wl = rows[0].get("watchlist")
            if isinstance(wl, list) and wl:
                return wl
        return None

    # --- mizan_price_triggers ---
    def list_active_price_triggers(self) -> list[dict[str, Any]]:
        all_rows: list[dict[str, Any]] = []
        page_size = 1000
        offset = 0
        while True:
            rows = self._req(
                "GET",
                "mizan_price_triggers",
                params={
                    "active": "eq.true",
                    "order": "created_at.asc",
                    "limit": str(page_size),
                    "offset": str(offset),
                },
            )
            if not isinstance(rows, list) or not rows:
                break
            all_rows.extend(rows)
            if len(rows) < page_size:
                break
            offset += page_size
        return all_rows

    def list_pending_notification_triggers(self) -> list[dict[str, Any]]:
        rows = self._req(
            "GET",
            "mizan_price_triggers",
            params={"notify_pending": "eq.true", "order": "triggered_at.asc", "limit": "200"},
        )
        return rows if isinstance(rows, list) else []

    def fire_price_trigger(
        self,
        trigger_id: int,
        triggered_price: float,
        expected_generation: int | None = None,
        mark_notify_pending: bool = True,
    ) -> dict[str, Any] | None:
        if self.use_rpc_mode:
            rows = self._req(
                "POST",
                "rpc/mizan_fire_price_trigger",
                json={
                    "p_owner_token": self.owner_token,
                    "p_trigger_id": trigger_id,
                    "p_triggered_price": triggered_price,
                    "p_expected_generation": expected_generation,
                    "p_mark_notify_pending": mark_notify_pending,
                },
            )
            return rows[0] if isinstance(rows, list) and rows else None
        params: dict[str, str] = {"id": f"eq.{trigger_id}", "active": "eq.true"}
        if expected_generation is not None:
            params["arming_generation"] = f"eq.{expected_generation}"
        rows = self._req(
            "PATCH",
            "mizan_price_triggers",
            params=params,
            headers={"Prefer": "return=representation"},
            json={
                "active": False,
                "triggered_at": datetime.now(timezone.utc).isoformat(),
                "triggered_price": triggered_price,
                "notify_pending": mark_notify_pending,
                "delivered_channels": [],
                "updated_at": datetime.now(timezone.utc).isoformat(),
            },
        )
        return rows[0] if isinstance(rows, list) and rows else None

    def mark_trigger_notified(
        self,
        trigger_id: int,
        delivered_channels: list[str],
        clear_pending: bool,
    ) -> None:
        if self.use_rpc_mode:
            self._req(
                "POST",
                "rpc/mizan_mark_trigger_notified",
                json={
                    "p_owner_token": self.owner_token,
                    "p_trigger_id": trigger_id,
                    "p_delivered_channels": delivered_channels,
                    "p_clear_pending": clear_pending,
                },
            )
            return
        self._req(
            "PATCH",
            "mizan_price_triggers",
            params={"id": f"eq.{trigger_id}"},
            headers={"Prefer": "return=minimal"},
            json={
                "delivered_channels": delivered_channels,
                "notify_pending": not clear_pending,
                "updated_at": datetime.now(timezone.utc).isoformat(),
            },
        )
