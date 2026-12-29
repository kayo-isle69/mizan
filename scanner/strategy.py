"""Mizan spot trading strategy: indicators, market regime filters, strict 2-step retest state machine."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

import numpy as np

from scanner.providers import OHLCV


def ema(values: np.ndarray, span: int) -> np.ndarray:
    """Standard recursive EMA (equivalent to pandas ewm(span=span, adjust=False).mean())."""
    arr = np.asarray(values, dtype=float)
    if len(arr) == 0:
        return arr.copy()
    out = np.empty_like(arr)
    alpha = 2.0 / (span + 1.0)
    out[0] = arr[0]
    for i in range(1, len(arr)):
        out[i] = alpha * arr[i] + (1.0 - alpha) * out[i - 1]
    return out


def wilder_rsi(closes: np.ndarray, period: int = 14) -> np.ndarray:
    arr = np.asarray(closes, dtype=float)
    out = np.full(len(arr), np.nan, dtype=float)
    if len(arr) <= period:
        return out
    deltas = np.diff(arr)
    gains = np.where(deltas > 0, deltas, 0.0)
    losses = np.where(deltas < 0, -deltas, 0.0)

    avg_gain = float(np.mean(gains[:period]))
    avg_loss = float(np.mean(losses[:period]))

    def _calc(g: float, l: float) -> float:
        if l == 0.0:
            return 100.0 if g > 0.0 else 50.0
        rs = g / l
        return 100.0 - (100.0 / (1.0 + rs))

    out[period] = _calc(avg_gain, avg_loss)
    for i in range(period + 1, len(arr)):
        avg_gain = (avg_gain * (period - 1) + gains[i - 1]) / period
        avg_loss = (avg_loss * (period - 1) + losses[i - 1]) / period
        out[i] = _calc(avg_gain, avg_loss)
    return out


def wilder_atr(highs: np.ndarray, lows: np.ndarray, closes: np.ndarray, period: int = 14) -> np.ndarray:
    h = np.asarray(highs, dtype=float)
    l = np.asarray(lows, dtype=float)
    c = np.asarray(closes, dtype=float)
    n = len(c)
    out = np.full(n, np.nan, dtype=float)
    if n <= period:
        return out
    tr = np.empty(n, dtype=float)
    tr[0] = h[0] - l[0]
    for i in range(1, n):
        tr[i] = max(h[i] - l[i], abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1]))
    atr_val = float(np.mean(tr[1 : period + 1]))
    out[period] = atr_val
    for i in range(period + 1, n):
        atr_val = (atr_val * (period - 1) + tr[i]) / period
        out[i] = atr_val
    return out


def market_filter_ok(daily_ohlcv: OHLCV, label: str) -> tuple[bool, str]:
    """Checks close > Daily EMA 28 AND Daily EMA 28 sloping up."""
    if len(daily_ohlcv) < 35:
        return False, f"{label} daily data insufficient ({len(daily_ohlcv)} bars)"
    e28 = ema(daily_ohlcv.close, 28)
    close_now = float(daily_ohlcv.close[-1])
    e28_now = float(e28[-1])
    e28_prev = float(e28[-2])
    if not all(np.isfinite([close_now, e28_now, e28_prev])):
        return False, f"{label} daily data contains non-finite values"
    ok = close_now > e28_now and e28_now > e28_prev
    slope = "rising" if e28_now > e28_prev else "falling"
    return ok, f"{label} 1D close {close_now:.2f} vs EMA28 {e28_now:.2f} ({slope})"


@dataclass(frozen=True)
class EvaluationResult:
    signal: dict[str, Any] | None
    next_setup: dict[str, Any] | None
    delete_setup: bool
    note: str


def _parse_dt(ts: str | None) -> datetime | None:
    if not ts:
        return None
    dt = datetime.fromisoformat(ts.replace("Z", "+00:00"))
    return dt if dt.tzinfo is not None else dt.replace(tzinfo=timezone.utc)


def _fmt_price(price: float) -> str:
    return f"{price:.2f}" if price >= 10 else f"{price:.4f}"


def evaluate_asset(
    symbol: str,
    asset_type: str,
    ohlcv: OHLCV,
    existing_setup: dict[str, Any] | None,
    account_balance_usd: float,
    risk_per_trade: float,
    market_detail: str,
    shariah_status: str,
    provider_used: str,
    retest_window: int = 5,
) -> EvaluationResult:
    """Evaluates the latest closed candle against Mizan's strict 2-step breakout/retest rules."""
    if len(ohlcv) < 35:
        return EvaluationResult(None, None, False, f"insufficient candles ({len(ohlcv)})")

    e7 = ema(ohlcv.close, 7)
    e14 = ema(ohlcv.close, 14)
    e28 = ema(ohlcv.close, 28)
    rsi = wilder_rsi(ohlcv.close, 14)
    atr = wilder_atr(ohlcv.high, ohlcv.low, ohlcv.close, 14)

    high20 = float(np.max(ohlcv.high[-21:-1]))
    vol20 = float(np.mean(ohlcv.volume[-21:-1]))

    candle_dt = ohlcv.times[-1]
    candle_time = candle_dt.isoformat()
    o_now = float(ohlcv.open[-1])
    l_now = float(ohlcv.low[-1])
    c_now = float(ohlcv.close[-1])
    v_now = float(ohlcv.volume[-1])

    e7_now, e14_now, e28_now = float(e7[-1]), float(e14[-1]), float(e28[-1])
    rsi_now, atr_now = float(rsi[-1]), float(atr[-1])

    if not all(np.isfinite([o_now, l_now, c_now, v_now, e7_now, e14_now, e28_now, rsi_now, atr_now, high20, vol20])) or atr_now <= 0:
        return EvaluationResult(None, None, False, "non-finite indicator or zero ATR; skipped")

    vol_ratio = (v_now / vol20) if vol20 > 0 else 0.0
    rsi_max = 70.0 if asset_type == "stock" else 75.0
    emas_aligned = e7_now > e14_now > e28_now
    price_above_emas = c_now > e7_now and c_now > e14_now and c_now > e28_now
    rsi_ok = 50.0 <= rsi_now <= rsi_max
    tf_label = "1D" if asset_type == "stock" else "4H"

    # --- Existing setup in 5-candle retest window ---
    if existing_setup is not None:
        last_seen_dt = _parse_dt(existing_setup.get("last_seen_time"))
        if last_seen_dt is not None and candle_dt <= last_seen_dt:
            return EvaluationResult(None, None, False, "candle already evaluated or stale failover bar")

        breakout_dt = _parse_dt(existing_setup.get("breakout_time"))
        elapsed_from_bars = (
            sum(1 for t in ohlcv.times if t > breakout_dt)
            if breakout_dt is not None
            else int(existing_setup["candles_since"]) + 1
        )
        candles_since = max(int(existing_setup["candles_since"]) + 1, elapsed_from_bars)
        breakout_level = float(existing_setup["breakout_level"])
        retested = bool(existing_setup.get("retested", False))
        retest_low = (
            float(existing_setup["retest_low"])
            if existing_setup.get("retest_low") is not None
            else None
        )
        retest_candle_dt = _parse_dt(existing_setup.get("retest_candle_time"))

        # Expire immediately if missed runs pushed us strictly past the 5-candle window.
        if candles_since > retest_window:
            return EvaluationResult(None, None, True, f"setup expired ({candles_since} bars elapsed)")

        # Early invalidation: broken structure below EMA 28.
        if c_now < e28_now:
            return EvaluationResult(
                None,
                None,
                True,
                f"setup invalidated: close {_fmt_price(c_now)} < EMA28 {_fmt_price(e28_now)}",
            )

        # Step A: Low-volume pullback touch into breakout level or EMA 7-14 zone (must have > 0 vol).
        pullback_zone = max(breakout_level, e7_now)
        touched_pullback_low_vol = l_now <= pullback_zone and 0.0 < v_now < vol20
        newly_retested_this_candle = False
        if touched_pullback_low_vol:
            retest_low = l_now if retest_low is None else min(retest_low, l_now)
            if not retested:
                retested = True
                retest_candle_dt = candle_dt
                newly_retested_this_candle = True

        # Step B: Strict 2-step confirmation must occur on a LATER candle than the retest touch.
        bullish_reclaim = c_now > o_now and c_now > breakout_level
        if (
            retested
            and not newly_retested_this_candle
            and retest_candle_dt is not None
            and candle_dt > retest_candle_dt
            and retest_low is not None
            and bullish_reclaim
            and emas_aligned
            and price_above_emas
            and rsi_ok
        ):
            entry = c_now
            stop = retest_low - (0.35 * atr_now)
            risk = entry - stop
            if risk <= 0:
                return EvaluationResult(None, None, True, "invalid risk <= 0; cleared setup")
            if risk > 2.0 * atr_now:
                if candles_since >= retest_window:
                    return EvaluationResult(None, None, True, "expired after chase filter rejection")
                updated = {
                    **existing_setup,
                    "retest_low": retest_low,
                    "retest_candle_time": retest_candle_dt.isoformat(),
                    "candles_since": candles_since,
                    "retested": retested,
                    "last_seen_time": candle_time,
                }
                return EvaluationResult(
                    None,
                    updated,
                    False,
                    f"chase filter skipped: risk {risk:.4f} > 2xATR ({2 * atr_now:.4f})",
                )

            tp_2r = entry + (2.0 * risk)
            risk_usd = round(account_balance_usd * risk_per_trade, 4)
            position_qty = risk_usd / risk
            reason = (
                f"{tf_label} Tier 2 confirmed: broke {_fmt_price(breakout_level)}, "
                f"low-vol retest low {_fmt_price(retest_low)}, bullish reclaim close {_fmt_price(entry)} "
                f"(vol {vol_ratio:.2f}x avg) | EMA 7>14>28 | RSI {rsi_now:.1f} | "
                f"Risk {risk / atr_now:.2f}x ATR (<=2x) | {market_detail}"
            )
            signal = {
                "tier": 2,
                "symbol": symbol,
                "asset_type": asset_type,
                "shariah_status": shariah_status,
                "entry_price": round(entry, 6),
                "stop_loss": round(stop, 6),
                "tp_2r": round(tp_2r, 6),
                "atr14": round(atr_now, 6),
                "rsi14": round(rsi_now, 2),
                "ema7": round(e7_now, 6),
                "ema14": round(e14_now, 6),
                "ema28": round(e28_now, 6),
                "volume_ratio": round(vol_ratio, 3),
                "reason_summary": reason,
                "position_qty": round(position_qty, 6),
                "risk_usd": risk_usd,
                "provider_used": provider_used,
                "acknowledged": False,
            }
            return EvaluationResult(signal, None, True, "Tier 2 confirmed entry")

        if candles_since >= retest_window:
            return EvaluationResult(None, None, True, f"setup expired after {candles_since} candles")

        updated_setup = {
            "symbol": symbol,
            "asset_type": asset_type,
            "breakout_level": breakout_level,
            "breakout_time": existing_setup["breakout_time"],
            "retest_low": retest_low,
            "retest_candle_time": retest_candle_dt.isoformat() if retest_candle_dt else None,
            "candles_since": candles_since,
            "retested": retested,
            "last_seen_time": candle_time,
        }
        status_note = (
            f"retest recorded at low {_fmt_price(retest_low)} (candle {candles_since}/{retest_window}); awaiting bullish reclaim"
            if newly_retested_this_candle
            else f"watching setup ({candles_since}/{retest_window}, retested={retested})"
        )
        return EvaluationResult(None, updated_setup, False, status_note)

    # --- No active setup: check Tier 1 breakout ---
    if emas_aligned and price_above_emas and rsi_ok and c_now > high20 and vol_ratio >= 1.5:
        est_stop = l_now - (0.35 * atr_now)
        est_risk = max(c_now - est_stop, 1e-9)
        est_tp_2r = c_now + (2.0 * est_risk)
        risk_usd = round(account_balance_usd * risk_per_trade, 4)
        est_qty = risk_usd / est_risk

        reason = (
            f"{tf_label} Tier 1 breakout: closed {_fmt_price(c_now)} above 20-bar high "
            f"{_fmt_price(high20)} on {vol_ratio:.2f}x avg volume | EMA 7>14>28 | "
            f"RSI {rsi_now:.1f} | {market_detail} | Awaiting low-vol pullback & reclaim (5 bars)"
        )
        new_setup = {
            "symbol": symbol,
            "asset_type": asset_type,
            "breakout_level": round(high20, 6),
            "breakout_time": candle_time,
            "retest_low": None,
            "retest_candle_time": None,
            "candles_since": 0,
            "retested": False,
            "last_seen_time": candle_time,
        }
        signal = {
            "tier": 1,
            "symbol": symbol,
            "asset_type": asset_type,
            "shariah_status": shariah_status,
            "entry_price": round(c_now, 6),
            "stop_loss": round(est_stop, 6),
            "tp_2r": round(est_tp_2r, 6),
            "atr14": round(atr_now, 6),
            "rsi14": round(rsi_now, 2),
            "ema7": round(e7_now, 6),
            "ema14": round(e14_now, 6),
            "ema28": round(e28_now, 6),
            "volume_ratio": round(vol_ratio, 3),
            "reason_summary": reason,
            "position_qty": round(est_qty, 6),
            "risk_usd": risk_usd,
            "provider_used": provider_used,
            "acknowledged": False,
        }
        return EvaluationResult(signal, new_setup, False, "Tier 1 breakout detected")

    return EvaluationResult(
        None,
        None,
        False,
        f"no setup (close={_fmt_price(c_now)}, high20={_fmt_price(high20)}, vol={vol_ratio:.2f}x, rsi={rsi_now:.1f}, ema_ok={emas_aligned})",
    )
