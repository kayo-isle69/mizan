"""Fail-closed Shariah compliance gate backed by Sharlife API + 7-day Supabase cache."""

from __future__ import annotations

import time
from datetime import datetime, timedelta, timezone
from typing import Any

import requests

from scanner.config import Settings
from scanner.db import SupabaseDB

SHARLIFE_CRYPTO_URL = "https://api.sharlife.my/crypto/v1/status"
SHARLIFE_STOCK_URL = "https://api.sharlife.my/stock/v1/status"
_last_sharlife_call: float = 0.0


def _pace_sharlife() -> None:
    global _last_sharlife_call
    elapsed = time.monotonic() - _last_sharlife_call
    if _last_sharlife_call > 0 and elapsed < 1.5:
        time.sleep(1.5 - elapsed)


def _fetch_sharlife_json(url: str, params: dict[str, str], api_key: str) -> dict[str, Any]:
    global _last_sharlife_call
    headers = {"x-api-key": api_key, "User-Agent": "mizan-scanner/1.0"}
    for attempt in range(2):
        _pace_sharlife()
        try:
            resp = requests.get(url, params=params, headers=headers, timeout=15)
        except requests.RequestException as exc:
            raise RuntimeError(f"sharlife request failed ({type(exc).__name__})") from None
        _last_sharlife_call = time.monotonic()
        if resp.status_code == 429 and attempt == 0:
            time.sleep(3.0)
            continue
        if not resp.ok:
            raise RuntimeError(f"sharlife HTTP {resp.status_code}")
        return resp.json()
    raise RuntimeError("sharlife rate-limited after retry")


def _check_cache(
    db: SupabaseDB | None,
    cache_key: str,
    ttl_days: int,
) -> tuple[bool, str] | None:
    if db is None:
        return None
    try:
        row = db.get_shariah_cache(cache_key)
        if not row:
            return None
        checked_at = datetime.fromisoformat(str(row["checked_at"]).replace("Z", "+00:00"))
        if checked_at.tzinfo is None:
            checked_at = checked_at.replace(tzinfo=timezone.utc)
        if datetime.now(timezone.utc) - checked_at < timedelta(days=ttl_days):
            return bool(row["compliant"]), f"{row['status']} (cached)"
    except Exception:
        return None
    return None


def _write_cache_safe(db: SupabaseDB | None, cache_key: str, compliant: bool, status: str) -> None:
    if db is None:
        return
    try:
        db.upsert_shariah_cache(cache_key, compliant, status)
    except Exception as exc:
        print(f"[WARN] Could not cache Shariah verdict for {cache_key}: {exc}")


def check_halal(
    asset: dict[str, Any],
    asset_type: str,
    settings: Settings,
    db: SupabaseDB | None = None,
) -> tuple[bool, str]:
    """Fail-closed Shariah verification. Returns (compliant, status_label)."""
    symbol = asset["symbol"].upper()

    if asset_type == "stock":
        if not settings.sharlife_stock_api_enabled:
            if asset.get("halal_verified") is True:
                return True, "halal_allowlist_verified"
            return False, "blocked_unverified_stock"

        cache_key = f"stock:{symbol}"
        cached = _check_cache(db, cache_key, settings.shariah_cache_ttl_days)
        if cached is not None:
            return cached
        if not settings.sharlife_api_key:
            return False, "blocked_missing_sharlife_key"
        try:
            payload = _fetch_sharlife_json(
                SHARLIFE_STOCK_URL,
                {"ticker": symbol},
                settings.sharlife_api_key,
            )
            data = payload.get("data") or {}
            status = str(data.get("shariah_status") or data.get("status") or "unknown").lower()
            compliant = payload.get("success") is True and status in {"passed", "shariah", "compliant"}
            _write_cache_safe(db, cache_key, compliant, status)
            return compliant, status
        except Exception as exc:
            return False, f"blocked_sharlife_error:{exc}"

    # Gold & Crypto: live Sharlife Crypto API (strictly requires shariah_status == "shariah").
    ticker = str(asset.get("sharlife_ticker") or "").upper()
    if not ticker:
        return False, "blocked_missing_sharlife_ticker"

    cache_key = f"crypto:{ticker}"
    cached = _check_cache(db, cache_key, settings.shariah_cache_ttl_days)
    if cached is not None:
        return cached
    if not settings.sharlife_api_key:
        return False, "blocked_missing_sharlife_key"

    try:
        payload = _fetch_sharlife_json(
            SHARLIFE_CRYPTO_URL,
            {"ticker": ticker},
            settings.sharlife_api_key,
        )
        data = payload.get("data") or {}
        status = str(data.get("shariah_status") or "unknown").lower()
        compliant = payload.get("success") is True and status == "shariah"
        _write_cache_safe(db, cache_key, compliant, status)
        return compliant, status
    except Exception as exc:
        return False, f"blocked_sharlife_error:{exc}"
