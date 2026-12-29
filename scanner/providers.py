"""Multi-provider market data fetcher with closed-candle guarantees and failover."""

from __future__ import annotations

import time
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from typing import Any
from zoneinfo import ZoneInfo

import numpy as np
import requests

USER_AGENT = "mizan-scanner/1.0"
MIN_CANDLES = 35
CLOCK_SKEW_BUFFER_MS = 5_000
NY_TZ = ZoneInfo("America/New_York")

_last_massive_call: float = 0.0


@dataclass(frozen=True)
class OHLCV:
    times: list[datetime]  # UTC ascending, closed candles only
    open: np.ndarray
    high: np.ndarray
    low: np.ndarray
    close: np.ndarray
    volume: np.ndarray

    def __len__(self) -> int:
        return len(self.times)


def _safe_get_json(
    provider: str,
    url: str,
    params: dict[str, Any] | None = None,
    headers: dict[str, str] | None = None,
    timeout: int = 15,
) -> Any:
    """Executes GET without ever leaking URLs or header secrets into exception messages."""
    req_headers = {"User-Agent": USER_AGENT, **(headers or {})}
    try:
        resp = requests.get(url, params=params, headers=req_headers, timeout=timeout)
    except requests.RequestException as exc:
        raise RuntimeError(f"{provider} request failed ({type(exc).__name__})") from None
    if not resp.ok:
        raise RuntimeError(f"{provider} HTTP {resp.status_code}")
    try:
        return resp.json()
    except ValueError:
        raise RuntimeError(f"{provider} returned non-JSON response") from None


def _to_ohlcv(rows: list[tuple[datetime, float, float, float, float, float]]) -> OHLCV:
    dedup: dict[datetime, tuple[datetime, float, float, float, float, float]] = {}
    for row in rows:
        dedup[row[0]] = row
    ordered = [dedup[k] for k in sorted(dedup)]
    return OHLCV(
        times=[r[0] for r in ordered],
        open=np.array([r[1] for r in ordered], dtype=float),
        high=np.array([r[2] for r in ordered], dtype=float),
        low=np.array([r[3] for r in ordered], dtype=float),
        close=np.array([r[4] for r in ordered], dtype=float),
        volume=np.array([r[5] for r in ordered], dtype=float),
    )


def _is_us_daily_bar_closed(bar_date: date, now_utc: datetime | None = None) -> bool:
    now_ny = (now_utc or datetime.now(timezone.utc)).astimezone(NY_TZ)
    if bar_date < now_ny.date():
        return True
    if bar_date > now_ny.date():
        return False
    # US regular market closes at 16:00 ET; require 16:05 ET buffer for final EOD bar.
    return (now_ny.hour, now_ny.minute) >= (16, 5)


def fetch_bybit(symbol: str, interval: str, limit: int = 120) -> OHLCV:
    """interval: '4h' or '1d'."""
    bybit_iv = "240" if interval == "4h" else "D"
    bar_ms = 4 * 3600 * 1000 if interval == "4h" else 24 * 3600 * 1000
    data = _safe_get_json(
        "bybit",
        "https://api.bybit.com/v5/market/kline",
        params={"category": "spot", "symbol": symbol, "interval": bybit_iv, "limit": limit},
    )
    if data.get("retCode") != 0:
        raise RuntimeError(f"bybit retCode={data.get('retCode')}")
    now_ms = int(datetime.now(timezone.utc).timestamp() * 1000)
    rows = []
    for item in data["result"]["list"]:
        open_ms = int(item[0])
        if open_ms + bar_ms + CLOCK_SKEW_BUFFER_MS > now_ms:
            continue  # Drop in-progress or boundary-skew candle
        rows.append(
            (
                datetime.fromtimestamp(open_ms / 1000, tz=timezone.utc),
                float(item[1]),
                float(item[2]),
                float(item[3]),
                float(item[4]),
                float(item[5]),
            )
        )
    return _to_ohlcv(rows)


def fetch_binance(symbol: str, interval: str, limit: int = 120) -> OHLCV:
    """interval: '4h' or '1d'."""
    data = _safe_get_json(
        "binance",
        "https://api.binance.com/api/v3/klines",
        params={"symbol": symbol, "interval": interval, "limit": limit},
    )
    now_ms = int(datetime.now(timezone.utc).timestamp() * 1000)
    rows = []
    for item in data:
        open_ms = int(item[0])
        close_ms = int(item[6])
        if close_ms + CLOCK_SKEW_BUFFER_MS > now_ms:
            continue  # Drop in-progress candle
        rows.append(
            (
                datetime.fromtimestamp(open_ms / 1000, tz=timezone.utc),
                float(item[1]),
                float(item[2]),
                float(item[3]),
                float(item[4]),
                float(item[5]),
            )
        )
    return _to_ohlcv(rows)


def fetch_okx(inst_id: str, interval: str, limit: int = 120) -> OHLCV:
    """interval: '4h' or '1d'."""
    okx_bar = "4H" if interval == "4h" else "1Dutc"
    data = _safe_get_json(
        "okx",
        "https://www.okx.com/api/v5/market/candles",
        params={"instId": inst_id, "bar": okx_bar, "limit": limit},
    )
    if data.get("code") != "0":
        raise RuntimeError(f"okx code={data.get('code')}")
    rows = []
    for item in data["data"]:
        # Fail-closed: require explicit confirm == "1" for closed candle guarantee.
        if len(item) <= 8 or str(item[8]) != "1":
            continue
        open_ms = int(item[0])
        rows.append(
            (
                datetime.fromtimestamp(open_ms / 1000, tz=timezone.utc),
                float(item[1]),
                float(item[2]),
                float(item[3]),
                float(item[4]),
                float(item[5]),
            )
        )
    return _to_ohlcv(rows)


def fetch_crypto_with_failover(
    asset: dict[str, Any],
    interval: str = "4h",
) -> tuple[OHLCV, str]:
    """Failover chain: Gold uses pure XAUT (Bybit -> OKX); Crypto uses Bybit -> Binance -> OKX."""
    attempts: list[tuple[str, Any]] = []
    if asset.get("bybit"):
        attempts.append(("bybit", lambda: fetch_bybit(asset["bybit"], interval)))
    if asset.get("binance"):
        attempts.append(("binance", lambda: fetch_binance(asset["binance"], interval)))
    if asset.get("okx"):
        attempts.append(("okx", lambda: fetch_okx(asset["okx"], interval)))

    errors: list[str] = []
    for name, fn in attempts:
        try:
            ohlcv = fn()
            if len(ohlcv) >= MIN_CANDLES:
                return ohlcv, name
            errors.append(f"{name}: only {len(ohlcv)} closed candles")
        except Exception as exc:
            errors.append(f"{name}: {exc}")
    raise RuntimeError(f"All crypto/gold providers failed for {asset['symbol']}: {'; '.join(errors)}")


def fetch_massive_daily(ticker: str, api_key: str) -> OHLCV:
    global _last_massive_call
    if not api_key:
        raise RuntimeError("MASSIVE_API_KEY not configured")
    elapsed = time.monotonic() - _last_massive_call
    if _last_massive_call > 0 and elapsed < 13.0:
        time.sleep(13.0 - elapsed)

    end_date = datetime.now(NY_TZ).date()
    start_date = end_date - timedelta(days=180)
    data = _safe_get_json(
        "massive",
        f"https://api.massive.com/v2/aggs/ticker/{ticker}/range/1/day/{start_date}/{end_date}",
        params={"adjusted": "true", "sort": "asc", "limit": 200},
        headers={"Authorization": f"Bearer {api_key}"},
    )
    _last_massive_call = time.monotonic()
    results = data.get("results") or []
    rows = []
    for item in results:
        dt = datetime.fromtimestamp(int(item["t"]) / 1000, tz=timezone.utc)
        bar_day = dt.astimezone(NY_TZ).date()
        if not _is_us_daily_bar_closed(bar_day):
            continue
        rows.append(
            (
                datetime(bar_day.year, bar_day.month, bar_day.day, tzinfo=timezone.utc),
                float(item["o"]),
                float(item["h"]),
                float(item["l"]),
                float(item["c"]),
                float(item["v"]),
            )
        )
    return _to_ohlcv(rows)


def fetch_twelvedata_daily(ticker: str, api_key: str) -> OHLCV:
    if not api_key:
        raise RuntimeError("TWELVEDATA_API_KEY not configured")
    data = _safe_get_json(
        "twelvedata",
        "https://api.twelvedata.com/time_series",
        params={"symbol": ticker, "interval": "1day", "outputsize": 120},
        headers={"Authorization": f"apikey {api_key}"},
    )
    if data.get("status") == "error" or "values" not in data:
        raise RuntimeError(f"twelvedata error: {data.get('message', 'unknown')}")
    rows = []
    for item in data["values"]:
        bar_day = date.fromisoformat(item["datetime"][:10])
        if not _is_us_daily_bar_closed(bar_day):
            continue
        rows.append(
            (
                datetime(bar_day.year, bar_day.month, bar_day.day, tzinfo=timezone.utc),
                float(item["open"]),
                float(item["high"]),
                float(item["low"]),
                float(item["close"]),
                float(item["volume"]),
            )
        )
    return _to_ohlcv(rows)


def fetch_yahoo_daily(ticker: str) -> OHLCV:
    # shortcut: uses Yahoo public v8 chart endpoint directly to avoid pandas/lxml build bloat; upgrade to yfinance if Yahoo adds crumb auth.
    payload = _safe_get_json(
        "yahoo",
        f"https://query1.finance.yahoo.com/v8/finance/chart/{ticker}",
        params={"range": "6mo", "interval": "1d"},
        headers={"User-Agent": "Mozilla/5.0"},
    )
    result = (payload.get("chart", {}).get("result") or [None])[0]
    if not result:
        raise RuntimeError(f"yahoo returned empty chart for {ticker}")
    timestamps = result.get("timestamp") or []
    quote = (result.get("indicators", {}).get("quote") or [{}])[0]
    opens = quote.get("open") or []
    highs = quote.get("high") or []
    lows = quote.get("low") or []
    closes = quote.get("close") or []
    vols = quote.get("volume") or []

    rows = []
    for ts, o, h, l, c, v in zip(timestamps, opens, highs, lows, closes, vols):
        if None in (o, h, l, c, v):
            continue
        bar_day = datetime.fromtimestamp(int(ts), tz=timezone.utc).astimezone(NY_TZ).date()
        if not _is_us_daily_bar_closed(bar_day):
            continue
        rows.append(
            (
                datetime(bar_day.year, bar_day.month, bar_day.day, tzinfo=timezone.utc),
                float(o),
                float(h),
                float(l),
                float(c),
                float(v),
            )
        )
    return _to_ohlcv(rows)


def fetch_stock_with_failover(
    ticker: str,
    massive_key: str,
    twelvedata_key: str,
) -> tuple[OHLCV, str]:
    """Failover chain: Massive -> Twelve Data -> Yahoo Finance."""
    attempts = [
        ("massive", lambda: fetch_massive_daily(ticker, massive_key)),
        ("twelvedata", lambda: fetch_twelvedata_daily(ticker, twelvedata_key)),
        ("yahoo", lambda: fetch_yahoo_daily(ticker)),
    ]
    errors: list[str] = []
    for name, fn in attempts:
        try:
            ohlcv = fn()
            if len(ohlcv) >= MIN_CANDLES:
                return ohlcv, name
            errors.append(f"{name}: only {len(ohlcv)} closed bars")
        except Exception as exc:
            errors.append(f"{name}: {exc}")
    raise RuntimeError(f"All stock providers failed for {ticker}: {'; '.join(errors)}")


def _trading_days_between(start: date, end: date) -> int:
    if end < start:
        return -1
    days = 0
    cur = start
    while cur < end:
        cur += timedelta(days=1)
        if cur.weekday() < 5:
            days += 1
    return days


def is_within_earnings_window(
    ticker: str,
    finnhub_key: str,
    trading_days_buffer: int = 5,
) -> tuple[bool, str]:
    """Returns (blocked, detail). Blocks new stock signals within N trading days of earnings."""
    today_ny = datetime.now(NY_TZ).date()
    from_d = (today_ny - timedelta(days=1)).isoformat()
    to_d = (today_ny + timedelta(days=14)).isoformat()

    if finnhub_key:
        try:
            data = _safe_get_json(
                "finnhub",
                "https://finnhub.io/api/v1/calendar/earnings",
                params={"symbol": ticker, "from": from_d, "to": to_d},
                headers={"X-Finnhub-Token": finnhub_key},
                timeout=12,
            )
            events = data.get("earningsCalendar") or []
            for ev in events:
                if (ev.get("symbol") or "").upper() != ticker.upper():
                    continue
                ev_date_str = ev.get("date")
                if not ev_date_str:
                    continue
                ev_date = date.fromisoformat(ev_date_str[:10])
                td = _trading_days_between(today_ny, ev_date)
                if 0 <= td <= trading_days_buffer:
                    return True, f"earnings on {ev_date} ({td} trading days away)"
            return False, "no earnings within 5 trading days (finnhub)"
        except Exception as exc:
            print(f"[WARN] Earnings check unavailable for {ticker}: {exc}")
            return False, f"earnings check warning: {exc}"

    print(f"[WARN] Earnings check skipped for {ticker}: FINNHUB_API_KEY not set")
    return False, "earnings check skipped (no FINNHUB_API_KEY)"
