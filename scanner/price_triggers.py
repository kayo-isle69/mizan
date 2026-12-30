"""Multi-asset price trigger evaluation (UP / DOWN / TOUCH) for Gold, Materials, Stocks & Crypto."""

from __future__ import annotations

import math
import urllib.parse
from typing import Any, Callable

from scanner.config import Settings
from scanner.notifier import dispatch_price_trigger_alerts
from scanner.providers import _safe_get_json

TOUCH_BAND_RATIO = 0.0015  # 0.15% proximity band for TOUCH alerts


def _is_pos_finite(value: Any) -> bool:
    try:
        v = float(value)
    except (TypeError, ValueError):
        return False
    return math.isfinite(v) and v > 0.0


def is_trigger_hit(
    direction: str,
    target_price: float,
    current_price: float,
    anchor_price: float | None = None,
    touch_band_ratio: float = TOUCH_BAND_RATIO,
) -> bool:
    """Determines whether current_price satisfies an UP, DOWN, or TOUCH trigger."""
    if not (_is_pos_finite(target_price) and _is_pos_finite(current_price)):
        return False
    d = (direction or "").upper().strip()
    target = float(target_price)
    cur = float(current_price)

    if d == "UP":
        return cur >= target
    if d == "DOWN":
        return cur <= target
    if d == "TOUCH":
        if abs(cur - target) / target <= touch_band_ratio:
            return True
        if _is_pos_finite(anchor_price):
            anchor = float(anchor_price)  # type: ignore[arg-type]
            if anchor < target and cur >= target:
                return True
            if anchor > target and cur <= target:
                return True
        return False
    return False


def _to_okx_inst(symbol: str) -> str:
    return f"{symbol[:-4]}-USDT" if symbol.endswith("USDT") and len(symbol) > 4 else symbol


def fetch_spot_quote(symbol: str, asset_type: str, finnhub_api_key: str = "") -> float | None:
    """Fetches a live spot quote for crypto, gold, materials, or stocks with failover."""
    sym = symbol.upper().strip()
    atype = (asset_type or "").lower().strip()

    if atype in ("gold", "crypto") and sym.endswith("USDT"):
        for provider, url, params, extract in [
            (
                "bybit",
                "https://api.bybit.com/v5/market/tickers",
                {"category": "spot", "symbol": sym},
                lambda j: j["result"]["list"][0]["lastPrice"],
            ),
            (
                "binance",
                "https://api.binance.com/api/v3/ticker/price",
                {"symbol": sym},
                lambda j: j["price"],
            ),
            (
                "okx",
                "https://www.okx.com/api/v5/market/ticker",
                {"instId": _to_okx_inst(sym)},
                lambda j: j["data"][0]["last"],
            ),
        ]:
            if atype == "gold" and provider == "binance":
                continue  # XAUT is Bybit -> OKX only
            try:
                payload = _safe_get_json(provider, url, params=params, timeout=10)
                val = float(extract(payload))
                if _is_pos_finite(val):
                    return val
            except Exception:
                continue

    # Stocks, materials (e.g. SI=F, GC=F, CL=F), and Yahoo-formatted symbols
    try:
        enc = urllib.parse.quote(sym, safe="")
        payload = _safe_get_json(
            "yahoo",
            f"https://query1.finance.yahoo.com/v8/finance/chart/{enc}",
            params={"range": "5d", "interval": "15m"},
            headers={"User-Agent": "Mozilla/5.0"},
            timeout=10,
        )
        result = (payload.get("chart", {}).get("result") or [None])[0] or {}
        meta = result.get("meta") or {}
        price = meta.get("regularMarketPrice")
        if _is_pos_finite(price):
            return float(price)
        closes = ((result.get("indicators", {}).get("quote") or [{}])[0]).get("close") or []
        for c in reversed(closes):
            if _is_pos_finite(c):
                return float(c)
    except Exception:
        pass

    if finnhub_api_key and atype == "stock":
        try:
            payload = _safe_get_json(
                "finnhub",
                "https://finnhub.io/api/v1/quote",
                params={"symbol": sym},
                headers={"X-Finnhub-Token": finnhub_api_key},
                timeout=10,
            )
            price = payload.get("c")
            if _is_pos_finite(price):
                return float(price)
        except Exception:
            pass

    return None


def _deliver_and_record(
    settings: Settings,
    db: Any,
    row: dict[str, Any],
    price: float,
    alert_dispatcher: Callable[..., dict[str, str]],
) -> bool:
    """Delivers trigger alerts only to unsent channels and updates durable pending state."""
    prior = set(row.get("delivered_channels") or [])
    try:
        delivery = alert_dispatcher(settings, row, price, skip_channels=prior)
    except TypeError:
        delivery = alert_dispatcher(settings, row, price)

    succeeded = set(prior)
    has_error = False
    for ch, status in delivery.items():
        if status in ("sent", "already_sent"):
            succeeded.add(ch)
        elif str(status).startswith("error"):
            has_error = True

    clear_pending = not has_error
    if hasattr(db, "mark_trigger_notified"):
        try:
            db.mark_trigger_notified(int(row["id"]), sorted(succeeded), clear_pending)
        except Exception as exc:
            print(f"  -> [TRIGGER WARN] Could not update notify state for #{row['id']}: {exc}")

    print(
        f"  -> [PRICE TRIGGER] #{row['id']} {row['symbol']} {row['direction']} "
        f"${row['target_price']} @ ${price}: {delivery} (pending={not clear_pending})"
    )
    return clear_pending


def evaluate_price_triggers(
    settings: Settings,
    db: Any,
    dry_run: bool = False,
    quote_fetcher: Callable[[str, str, str], float | None] = fetch_spot_quote,
    alert_dispatcher: Callable[..., dict[str, str]] = dispatch_price_trigger_alerts,
) -> int:
    """Checks pending retries and active Supabase price triggers, dispatching alerts cleanly."""
    if db is None:
        return 0

    completed_count = 0

    # 1. Retry any previously claimed triggers whose notification channels transiently failed.
    if not dry_run and hasattr(db, "list_pending_notification_triggers"):
        for pending in db.list_pending_notification_triggers():
            trig_price = pending.get("triggered_price") or pending.get("target_price")
            if _deliver_and_record(settings, db, pending, float(trig_price), alert_dispatcher):
                completed_count += 1

    # 2. Evaluate currently active triggers.
    active_triggers = db.list_active_price_triggers()
    if not active_triggers:
        return completed_count

    quote_cache: dict[tuple[str, str], float | None] = {}

    for trig in active_triggers:
        if not trig.get("active", True):
            continue
        sym = str(trig["symbol"]).upper()
        atype = str(trig.get("asset_type") or "stock").lower()
        key = (sym, atype)
        if key not in quote_cache:
            quote_cache[key] = quote_fetcher(sym, atype, settings.finnhub_api_key)
        current = quote_cache[key]
        if current is None:
            print(f"[TRIGGER WARN] No live quote for {sym} ({atype})")
            continue

        hit = is_trigger_hit(
            direction=str(trig["direction"]),
            target_price=float(trig["target_price"]),
            current_price=current,
            anchor_price=trig.get("anchor_price"),
        )
        if not hit:
            continue

        if dry_run:
            print(
                f"  -> [DRY-RUN TRIGGER] #{trig['id']} {sym} {trig['direction']} "
                f"${trig['target_price']} hit at ${current}"
            )
            completed_count += 1
            continue

        # Atomic DB claim scoped to active=true + evaluated arming_generation, recording notify_pending=true.
        expected_gen = trig.get("arming_generation")
        fired_row = db.fire_price_trigger(
            int(trig["id"]),
            current,
            expected_generation=int(expected_gen) if expected_gen is not None else None,
            mark_notify_pending=True,
        )
        if not fired_row:
            continue
        if _deliver_and_record(settings, db, fired_row, current, alert_dispatcher):
            completed_count += 1

    return completed_count
