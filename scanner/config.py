"""Mizan configuration loader (env.temp.txt + OS env vars + watchlist.json)."""

from __future__ import annotations

import json
import os
from dataclasses import dataclass
from pathlib import Path
from typing import Any

ROOT_DIR = Path(__file__).resolve().parent.parent
WATCHLIST_PATH = Path(__file__).resolve().parent / "watchlist.json"
ENV_TEMP_PATH = ROOT_DIR / "env.temp.txt"

# Maps friendly labels in local env.temp.txt to canonical env variable names.
KEY_ALIASES: dict[str, str] = {
    "finnhub.io": "FINNHUB_API_KEY",
    "finnhub": "FINNHUB_API_KEY",
    "telegram token": "TELEGRAM_BOT_TOKEN",
    "telegram id": "TELEGRAM_CHAT_ID",
    "shari3a": "SHARLIFE_API_KEY",
    "sharlife": "SHARLIFE_API_KEY",
    "massive": "MASSIVE_API_KEY",
    "twelve data": "TWELVEDATA_API_KEY",
    "twelvedata": "TWELVEDATA_API_KEY",
}


def _load_env_file(path: Path) -> None:
    if not path.exists():
        return
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        raw_key, raw_val = line.split("=", 1)
        key = raw_key.strip()
        val = raw_val.strip().strip('"').strip("'")
        canonical = KEY_ALIASES.get(key.lower(), key)
        if canonical and val and canonical not in os.environ:
            os.environ[canonical] = val


@dataclass(frozen=True)
class Settings:
    account_balance_usd: float
    risk_per_trade: float
    retest_window_candles: int
    shariah_cache_ttl_days: int
    supabase_url: str
    supabase_service_key: str
    supabase_anon_key: str
    mizan_owner_token: str
    sharlife_api_key: str
    sharlife_stock_api_enabled: bool
    massive_api_key: str
    twelvedata_api_key: str
    finnhub_api_key: str
    telegram_bot_token: str
    telegram_chat_id: str
    ntfy_topic: str
    email_from: str
    email_to: str
    gmail_app_password: str
    whatsapp_phone: str
    whatsapp_api_key: str


def load_settings(env_path: Path | None = None) -> Settings:
    _load_env_file(env_path or ENV_TEMP_PATH)

    def env(name: str, default: str = "") -> str:
        return os.environ.get(name, default).strip()

    # Gmail app passwords often contain spaces when copied from Google Account settings.
    gmail_pw = env("GMAIL_APP_PASSWORD").replace(" ", "")

    balance = float(env("ACCOUNT_BALANCE_USD", "10") or "10")
    risk = float(env("RISK_PER_TRADE", "0.01") or "0.01")
    if balance <= 0:
        raise ValueError(f"ACCOUNT_BALANCE_USD must be > 0 (got {balance})")
    if not (0 < risk <= 1.0):
        raise ValueError(f"RISK_PER_TRADE must be in (0, 1] (got {risk})")

    return Settings(
        account_balance_usd=balance,
        risk_per_trade=risk,
        retest_window_candles=5,
        shariah_cache_ttl_days=7,
        supabase_url=env("SUPABASE_URL").rstrip("/"),
        supabase_service_key=env("SUPABASE_SERVICE_KEY"),
        supabase_anon_key=env("SUPABASE_ANON_KEY"),
        mizan_owner_token=env("MIZAN_OWNER_TOKEN"),
        sharlife_api_key=env("SHARLIFE_API_KEY"),
        sharlife_stock_api_enabled=env("SHARLIFE_STOCK_API_ENABLED", "false").lower() == "true",
        massive_api_key=env("MASSIVE_API_KEY"),
        twelvedata_api_key=env("TWELVEDATA_API_KEY"),
        finnhub_api_key=env("FINNHUB_API_KEY"),
        telegram_bot_token=env("TELEGRAM_BOT_TOKEN"),
        telegram_chat_id=env("TELEGRAM_CHAT_ID"),
        ntfy_topic=env("NTFY_TOPIC"),
        email_from=env("EMAIL_FROM"),
        email_to=env("EMAIL_TO"),
        gmail_app_password=gmail_pw,
        whatsapp_phone=env("WHATSAPP_PHONE"),
        whatsapp_api_key=env("WHATSAPP_API_KEY"),
    )


def load_watchlist(path: Path | None = None) -> dict[str, list[dict[str, Any]]]:
    target = path or WATCHLIST_PATH
    data = json.loads(target.read_text(encoding="utf-8"))
    return {
        "gold": list(data.get("gold", [])),
        "crypto": list(data.get("crypto", [])),
        "stocks": list(data.get("stocks", [])),
    }


def normalize_synced_watchlist(
    raw_items: list[dict[str, Any]] | None,
    base_watchlist: dict[str, list[dict[str, Any]]],
) -> dict[str, list[dict[str, Any]]]:
    """Convert synced app wishlist items into scanner groups while preserving fail-closed Shariah metadata."""
    if not isinstance(raw_items, list) or not raw_items:
        return base_watchlist

    base_by_sym: dict[str, dict[str, Any]] = {}
    for grp in ("gold", "crypto", "stocks"):
        for entry in base_watchlist.get(grp, []):
            sym = str(entry.get("symbol", "")).strip().upper()
            if sym:
                base_by_sym[sym] = dict(entry)

    out: dict[str, list[dict[str, Any]]] = {"gold": [], "crypto": [], "stocks": []}
    seen: set[tuple[str, str]] = set()

    base_gold_syms = {
        str(entry.get("symbol", "")).strip().upper()
        for entry in base_watchlist.get("gold", [])
        if entry.get("symbol")
    }

    for raw in raw_items:
        if not isinstance(raw, dict):
            continue
        sym = str(raw.get("symbol", "")).strip().upper()
        if not sym:
            continue
        lbl = str(raw.get("label") or sym).strip().upper()
        atype = str(raw.get("asset_type") or "stock").strip().lower()

        is_gold_spot = sym in base_gold_syms or sym.startswith("XAUT")
        if is_gold_spot:
            if ("gold", sym) in seen:
                continue
            seen.add(("gold", sym))
            if sym in base_by_sym:
                entry = dict(base_by_sym[sym])
                entry["label"] = lbl
            else:
                base = sym[:-4] if sym.endswith("USDT") and len(sym) > 4 else sym
                entry = {
                    "symbol": sym,
                    "label": lbl,
                    "sharlife_ticker": base,
                    "bybit": sym,
                    "okx": f"{base}-USDT",
                }
            out["gold"].append(entry)
        elif atype in ("crypto", "gold"):
            if ("crypto", sym) in seen:
                continue
            seen.add(("crypto", sym))
            if sym in base_by_sym:
                entry = dict(base_by_sym[sym])
                entry["label"] = lbl
            else:
                base = sym[:-4] if sym.endswith("USDT") and len(sym) > 4 else sym.split("-")[0]
                entry = {
                    "symbol": sym,
                    "label": lbl,
                    "sharlife_ticker": base,
                    "bybit": sym,
                    "binance": sym,
                    "okx": f"{base}-USDT",
                }
            out["crypto"].append(entry)
        elif atype == "stock":
            if ("stocks", sym) in seen:
                continue
            seen.add(("stocks", sym))
            base_entry = base_by_sym.get(sym)
            # Fail-closed: only inherit halal_verified from local verified allowlist.
            entry = {"symbol": sym, "label": lbl}
            if base_entry and base_entry.get("halal_verified") is True:
                entry["halal_verified"] = True
            out["stocks"].append(entry)
        # Materials futures (e.g. SI=F, CL=F) are tracked live on-device & via price triggers, not spot strategy scan.

    if not (out["gold"] or out["crypto"] or out["stocks"]):
        return base_watchlist
    return out
