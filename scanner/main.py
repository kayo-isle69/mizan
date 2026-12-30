"""Mizan 24/7 Halal Spot Trading Scanner CLI entry point."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path
from typing import Any

# Allow running both `python scanner/main.py` and `python -m scanner.main`.
if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from scanner.config import Settings, load_settings, load_watchlist, normalize_synced_watchlist
from scanner.db import SupabaseDB
from scanner.notifier import dispatch_alerts
from scanner.price_triggers import evaluate_price_triggers
from scanner.providers import (
    fetch_crypto_with_failover,
    fetch_stock_with_failover,
    is_within_earnings_window,
)
from scanner.sharlife_gate import check_halal
from scanner.strategy import evaluate_asset, market_filter_ok


def _make_db(settings: Settings, dry_run: bool) -> SupabaseDB | None:
    if settings.supabase_url and settings.supabase_anon_key and settings.mizan_owner_token:
        return SupabaseDB(
            settings.supabase_url,
            settings.supabase_anon_key,
            owner_token=settings.mizan_owner_token,
            use_rpc_mode=True,
        )
    if settings.supabase_url and settings.supabase_service_key:
        return SupabaseDB(settings.supabase_url, settings.supabase_service_key)
    if dry_run:
        print("[WARN] Supabase write credentials not set — running dry-run without DB persistence.")
        return None
    raise RuntimeError(
        "Set SUPABASE_URL + SUPABASE_ANON_KEY + MIZAN_OWNER_TOKEN (or SUPABASE_SERVICE_KEY) for live runs."
    )


def _scan_group(
    group_name: str,
    assets: list[dict[str, Any]],
    market_ok: bool,
    market_detail: str,
    settings: Settings,
    db: SupabaseDB | None,
    dry_run: bool,
) -> int:
    print(f"\n=== Scanning {group_name.upper()} | Regime: {'PASS' if market_ok else 'BLOCKED'} ({market_detail}) ===")
    if not market_ok:
        print(f"[SKIP] {group_name} regime filter is bearish — no new setups or entries allowed.")
        return 0

    signals_emitted = 0
    for asset in assets:
        symbol = asset["symbol"]
        compliant, shariah_status = check_halal(asset, group_name, settings, db=None if dry_run else db)
        if not compliant:
            print(f"[HALAL BLOCK] {symbol}: {shariah_status}")
            if not dry_run and db is not None:
                try:
                    db.delete_active_setup(symbol)
                except Exception:
                    pass
            continue

        if group_name == "stock":
            blocked, earn_detail = is_within_earnings_window(symbol, settings.finnhub_api_key)
            if blocked:
                print(f"[EARNINGS BLOCK] {symbol}: {earn_detail}")
                continue

        try:
            if group_name == "stock":
                ohlcv, provider = fetch_stock_with_failover(
                    symbol, settings.massive_api_key, settings.twelvedata_api_key
                )
            else:
                ohlcv, provider = fetch_crypto_with_failover(asset, interval="4h")
        except Exception as exc:
            print(f"[DATA ERROR] {symbol}: {exc}")
            continue

        existing = db.get_active_setup(symbol) if db is not None else None
        res = evaluate_asset(
            symbol=symbol,
            asset_type=group_name,
            ohlcv=ohlcv,
            existing_setup=existing,
            account_balance_usd=settings.account_balance_usd,
            risk_per_trade=settings.risk_per_trade,
            market_detail=market_detail,
            shariah_status=shariah_status,
            provider_used=provider,
            retest_window=settings.retest_window_candles,
        )

        print(f"[{symbol}] ({provider}, halal={shariah_status}) -> {res.note}")

        if not dry_run and db is not None:
            # Persist signal BEFORE clearing setup so a transient DB error never drops a Tier 2 trigger.
            if res.signal is not None:
                saved = db.insert_signal(res.signal)
                delivery = dispatch_alerts(settings, saved)
                print(f"  -> Signal #{saved.get('id')} Tier {saved['tier']} dispatched: {delivery}")
                signals_emitted += 1

            if res.delete_setup:
                db.delete_active_setup(symbol)
            elif res.next_setup is not None:
                db.upsert_active_setup(res.next_setup)
        elif res.signal is not None:
            print(f"  -> [DRY-RUN] Would emit Tier {res.signal['tier']}: {res.signal['reason_summary']}")
            signals_emitted += 1

    return signals_emitted


def run_test_alert(settings: Settings) -> int:
    sample_signal = {
        "tier": 2,
        "symbol": "XAUTUSDT",
        "asset_type": "gold",
        "shariah_status": "shariah",
        "entry_price": 3590.50,
        "stop_loss": 3558.20,
        "tp_2r": 3655.10,
        "atr14": 22.40,
        "rsi14": 63.2,
        "ema7": 3581.0,
        "ema14": 3569.5,
        "ema28": 3548.0,
        "volume_ratio": 1.72,
        "reason_summary": (
            "4H Tier 2 confirmed: broke 3580.00, low-vol retest low 3566.04, "
            "bullish reclaim close 3590.50 | EMA 7>14>28 | RSI 63.2 | "
            "Risk 1.44x ATR (<=2x) | GOLD 1D close 3590.50 vs EMA28 3520.10 (rising)"
        ),
        "position_qty": round((settings.account_balance_usd * settings.risk_per_trade) / 32.30, 6),
        "risk_usd": round(settings.account_balance_usd * settings.risk_per_trade, 4),
        "provider_used": "bybit",
    }
    delivery = dispatch_alerts(settings, sample_signal, is_test=True)
    print(f"[TEST ALERT] Delivery results: {delivery}")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Mizan Halal Spot Trading Scanner")
    parser.add_argument(
        "mode",
        nargs="?",
        default="all",
        choices=["gold", "crypto", "stocks", "triggers", "all"],
        help="Asset group to scan",
    )
    parser.add_argument("--dry-run", action="store_true", help="Scan live markets without DB writes or alerts")
    parser.add_argument("--test-alert", action="store_true", help="Send a test alert across configured channels")
    args = parser.parse_args(argv)

    settings = load_settings()
    if args.test_alert:
        return run_test_alert(settings)

    watchlist = load_watchlist()
    db = _make_db(settings, dry_run=args.dry_run)
    if db is not None:
        try:
            synced = db.get_synced_watchlist()
            if synced:
                watchlist = normalize_synced_watchlist(synced, watchlist)
                print(
                    f"[WATCHLIST] Using synced Supabase wishlist "
                    f"(gold={len(watchlist['gold'])}, crypto={len(watchlist['crypto'])}, stocks={len(watchlist['stocks'])})"
                )
        except Exception as exc:
            print(f"[WARN] Could not load synced watchlist from Supabase ({exc}); using watchlist.json")

    total_signals = 0
    errors: list[str] = []

    if args.mode in ("gold", "all") and watchlist["gold"]:
        try:
            gold_anchor = next(
                (a for a in watchlist["gold"] if a["symbol"] == "XAUTUSDT"),
                watchlist["gold"][0],
            )
            daily_gold, _ = fetch_crypto_with_failover(gold_anchor, interval="1d")
            ok, detail = market_filter_ok(daily_gold, "XAUT")
            total_signals += _scan_group("gold", watchlist["gold"], ok, detail, settings, db, args.dry_run)
        except Exception as exc:
            print(f"[GROUP ERROR] gold: {exc}")
            errors.append(f"gold: {exc}")

    if args.mode in ("crypto", "all") and watchlist["crypto"]:
        try:
            btc_anchor = next(
                (a for a in watchlist["crypto"] if a["symbol"] == "BTCUSDT"),
                {
                    "symbol": "BTCUSDT",
                    "label": "BTC",
                    "bybit": "BTCUSDT",
                    "binance": "BTCUSDT",
                    "okx": "BTC-USDT",
                },
            )
            daily_btc, _ = fetch_crypto_with_failover(btc_anchor, interval="1d")
            ok, detail = market_filter_ok(daily_btc, "BTC")
            total_signals += _scan_group("crypto", watchlist["crypto"], ok, detail, settings, db, args.dry_run)
        except Exception as exc:
            print(f"[GROUP ERROR] crypto: {exc}")
            errors.append(f"crypto: {exc}")

    if args.mode in ("stocks", "all") and watchlist["stocks"]:
        try:
            daily_spy, _ = fetch_stock_with_failover("SPY", settings.massive_api_key, settings.twelvedata_api_key)
            ok, detail = market_filter_ok(daily_spy, "SPY")
            total_signals += _scan_group("stock", watchlist["stocks"], ok, detail, settings, db, args.dry_run)
        except Exception as exc:
            print(f"[GROUP ERROR] stocks: {exc}")
            errors.append(f"stocks: {exc}")

    # Always evaluate user multi-asset price triggers when DB is configured.
    if db is not None:
        try:
            fired_triggers = evaluate_price_triggers(settings, db, dry_run=args.dry_run)
            if fired_triggers:
                print(f"[PRICE TRIGGERS] Fired {fired_triggers} user price alert(s).")
        except Exception as exc:
            print(f"[GROUP ERROR] triggers: {exc}")
            errors.append(f"triggers: {exc}")

    print(f"\n=== Mizan scan complete ({args.mode}) | Signals emitted: {total_signals} | Group errors: {len(errors)} ===")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
