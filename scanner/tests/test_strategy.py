"""Unit tests for Mizan strategy, strict 2-step retest state machine, and fail-closed Sharlife gate."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone

import numpy as np
import pytest

from scanner.config import Settings
from scanner.providers import OHLCV
from scanner.sharlife_gate import check_halal
from scanner.strategy import evaluate_asset, market_filter_ok, wilder_atr, wilder_rsi


def _make_uptrend_ohlcv(n: int = 50, start_price: float = 100.0, step: float = 0.25) -> OHLCV:
    base = datetime(2026, 1, 1, tzinfo=timezone.utc)
    times = [base + timedelta(hours=4 * i) for i in range(n)]
    closes = np.array([start_price + step * i for i in range(n)], dtype=float)
    opens = closes - 0.1
    highs = closes + 0.3
    lows = closes - 0.3
    vols = np.full(n, 1000.0, dtype=float)
    return OHLCV(times=times, open=opens, high=highs, low=lows, close=closes, volume=vols)


def _append_bar(ohlcv: OHLCV, o: float, h: float, l: float, c: float, v: float) -> OHLCV:
    next_t = ohlcv.times[-1] + timedelta(hours=4)
    return OHLCV(
        times=[*ohlcv.times, next_t],
        open=np.append(ohlcv.open, o),
        high=np.append(ohlcv.high, h),
        low=np.append(ohlcv.low, l),
        close=np.append(ohlcv.close, c),
        volume=np.append(ohlcv.volume, v),
    )


def _dummy_settings(sharlife_key: str = "test_key", stock_api: bool = False) -> Settings:
    return Settings(
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        retest_window_candles=5,
        shariah_cache_ttl_days=7,
        supabase_url="",
        supabase_service_key="",
        supabase_anon_key="",
        mizan_owner_token="",
        sharlife_api_key=sharlife_key,
        sharlife_stock_api_enabled=stock_api,
        massive_api_key="",
        twelvedata_api_key="",
        finnhub_api_key="",
        telegram_bot_token="",
        telegram_chat_id="",
        ntfy_topic="",
        email_from="",
        email_to="",
        gmail_app_password="",
        whatsapp_phone="",
        whatsapp_api_key="",
    )


def test_market_filter_uptrend_vs_downtrend() -> None:
    up = _make_uptrend_ohlcv(45, 100.0, 0.5)
    ok_up, _ = market_filter_ok(up, "XAUT")
    assert ok_up is True

    down = _make_uptrend_ohlcv(45, 150.0, -0.5)
    ok_down, _ = market_filter_ok(down, "BTC")
    assert ok_down is False


def _make_realistic_consolidation(n: int = 50) -> OHLCV:
    """Gentle uptrend with alternating pullbacks so EMA 7>14>28 and RSI stays ~55-68."""
    base = datetime(2026, 1, 1, tzinfo=timezone.utc)
    times = [base + timedelta(hours=4 * i) for i in range(n)]
    wave = [0.6, -0.45, 0.55, -0.40, 0.50, -0.35]
    closes = [100.0]
    for i in range(1, n):
        closes.append(closes[-1] + wave[i % len(wave)])
    closes_arr = np.array(closes, dtype=float)
    opens = closes_arr - 0.1
    highs = closes_arr + 0.45
    lows = closes_arr - 0.45
    vols = np.full(n, 1000.0, dtype=float)
    return OHLCV(times=times, open=opens, high=highs, low=lows, close=closes_arr, volume=vols)


def test_strict_two_step_tier1_retest_then_tier2_and_sizing() -> None:
    base = _make_realistic_consolidation(50)
    high20 = float(np.max(base.high[-20:]))
    # Bar 51: Tier 1 breakout above 20-bar high on 1.8x volume.
    df1 = _append_bar(base, o=high20 - 0.1, h=high20 + 0.7, l=high20 - 0.2, c=high20 + 0.45, v=1800.0)
    res1 = evaluate_asset(
        symbol="XAUTUSDT",
        asset_type="gold",
        ohlcv=df1,
        existing_setup=None,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="XAUT 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res1.signal is not None, res1.note
    assert res1.signal["tier"] == 1
    assert res1.next_setup is not None
    assert res1.next_setup["retested"] is False

    # Bar 52: Pullback touches breakout level on LOW volume (700 < 1000) AND closes green above breakout.
    # Strict 2-step rule MUST NOT emit Tier 2 on this same candle!
    brk = res1.next_setup["breakout_level"]
    df2 = _append_bar(df1, o=brk + 0.05, h=brk + 0.4, l=brk - 0.15, c=brk + 0.25, v=700.0)
    res2 = evaluate_asset(
        symbol="XAUTUSDT",
        asset_type="gold",
        ohlcv=df2,
        existing_setup=res1.next_setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="XAUT 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res2.signal is None
    assert res2.next_setup is not None
    assert res2.next_setup["retested"] is True
    assert res2.next_setup["retest_low"] == pytest.approx(brk - 0.15)

    # Bar 53: Later candle closes green above breakout level -> MUST emit Tier 2!
    df3 = _append_bar(df2, o=brk + 0.15, h=brk + 0.6, l=brk + 0.1, c=brk + 0.45, v=1100.0)
    res3 = evaluate_asset(
        symbol="XAUTUSDT",
        asset_type="gold",
        ohlcv=df3,
        existing_setup=res2.next_setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="XAUT 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res3.signal is not None, res3.note
    assert res3.signal["tier"] == 2
    assert res3.delete_setup is True
    assert res3.signal["risk_usd"] == pytest.approx(0.10)  # 1% of $10 balance
    entry = res3.signal["entry_price"]
    stop = res3.signal["stop_loss"]
    tp_2r = res3.signal["tp_2r"]
    assert tp_2r == pytest.approx(entry + 2.0 * (entry - stop), rel=1e-4)
    assert res3.signal["position_qty"] == pytest.approx(0.10 / (entry - stop), rel=1e-3)
    assert "Tier 2 confirmed" in res3.signal["reason_summary"]


def test_setup_expires_after_five_candles() -> None:
    base = _make_realistic_consolidation(50)
    last_c = float(base.close[-1])
    setup = {
        "symbol": "ETHUSDT",
        "asset_type": "crypto",
        "breakout_level": last_c + 1.0,
        "breakout_time": base.times[-5].isoformat(),
        "retest_low": last_c - 0.2,
        "retest_candle_time": base.times[-2].isoformat(),
        "candles_since": 4,
        "retested": True,
        "last_seen_time": base.times[-1].isoformat(),
    }
    # 5th candle does not close above breakout -> setup must expire and delete.
    df_exp = _append_bar(base, o=last_c, h=last_c + 0.3, l=last_c - 0.1, c=last_c + 0.1, v=900.0)
    res = evaluate_asset(
        symbol="ETHUSDT",
        asset_type="crypto",
        ohlcv=df_exp,
        existing_setup=setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="BTC 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res.signal is None
    assert res.delete_setup is True
    assert "expired" in res.note


def test_early_invalidation_below_ema28() -> None:
    df = _make_uptrend_ohlcv(45, 100.0, 0.2)
    setup = {
        "symbol": "BTCUSDT",
        "asset_type": "crypto",
        "breakout_level": 108.0,
        "breakout_time": df.times[-1].isoformat(),
        "retest_low": None,
        "retest_candle_time": None,
        "candles_since": 0,
        "retested": False,
        "last_seen_time": df.times[-1].isoformat(),
    }
    # Crash close well below EMA 28.
    df_crash = _append_bar(df, o=106.0, h=106.5, l=95.0, c=96.0, v=2000.0)
    res = evaluate_asset(
        symbol="BTCUSDT",
        asset_type="crypto",
        ohlcv=df_crash,
        existing_setup=setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="BTC 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res.signal is None
    assert res.delete_setup is True
    assert "invalidated" in res.note


def test_chase_filter_rejects_overextended_entry() -> None:
    base = _make_realistic_consolidation(50)
    last_c = float(base.close[-1])
    setup = {
        "symbol": "NVDA",
        "asset_type": "stock",
        "breakout_level": last_c + 0.1,
        "breakout_time": base.times[-3].isoformat(),
        "retest_low": last_c - 2.0,  # Deep retest low makes (Entry - Stop) > 2 * ATR
        "retest_candle_time": base.times[-1].isoformat(),
        "candles_since": 2,
        "retested": True,
        "last_seen_time": base.times[-1].isoformat(),
    }
    df_chase = _append_bar(base, o=last_c + 0.1, h=last_c + 0.5, l=last_c + 0.05, c=last_c + 0.4, v=1200.0)
    res = evaluate_asset(
        symbol="NVDA",
        asset_type="stock",
        ohlcv=df_chase,
        existing_setup=setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="SPY 1D bullish",
        shariah_status="halal_allowlist_verified",
        provider_used="massive",
    )
    assert res.signal is None
    assert "chase filter" in res.note


def test_sharlife_gate_fail_closed_for_grey_and_unverified_stocks(monkeypatch: pytest.MonkeyPatch) -> None:
    settings = _dummy_settings()

    # Unverified stock MUST be blocked.
    ok_aapl, reason_aapl = check_halal({"symbol": "AAPL", "halal_verified": False}, "stock", settings)
    assert ok_aapl is False
    assert "blocked" in reason_aapl

    # Verified stock passes on Free tier.
    ok_nvda, _ = check_halal({"symbol": "NVDA", "halal_verified": True}, "stock", settings)
    assert ok_nvda is True

    # "grey" crypto (like PAXG) MUST be blocked.
    monkeypatch.setattr(
        "scanner.sharlife_gate._fetch_sharlife_json",
        lambda url, params, key: {"success": True, "data": {"shariah_status": "grey"}},
    )
    ok_paxg, status_paxg = check_halal({"symbol": "PAXGUSDT", "sharlife_ticker": "PAXG"}, "gold", settings)
    assert ok_paxg is False
    assert status_paxg == "grey"

    # Network error MUST fail closed.
    def _boom(*args, **kwargs):
        raise RuntimeError("timeout")

    monkeypatch.setattr("scanner.sharlife_gate._fetch_sharlife_json", _boom)
    ok_err, reason_err = check_halal({"symbol": "BTCUSDT", "sharlife_ticker": "BTC"}, "crypto", settings)
    assert ok_err is False
    assert "blocked_sharlife_error" in reason_err


def test_wilder_indicators_valid_bounds() -> None:
    df = _make_uptrend_ohlcv(40, 100.0, 0.3)
    rsi = wilder_rsi(df.close, 14)
    atr = wilder_atr(df.high, df.low, df.close, 14)
    assert 0.0 <= rsi[-1] <= 100.0
    assert atr[-1] > 0.0


def test_stale_failover_candle_and_nan_guards() -> None:
    base = _make_realistic_consolidation(50)
    future_ts = (base.times[-1] + timedelta(hours=4)).isoformat()
    setup = {
        "symbol": "XAUTUSDT",
        "asset_type": "gold",
        "breakout_level": 100.0,
        "breakout_time": base.times[-2].isoformat(),
        "retest_low": None,
        "retest_candle_time": None,
        "candles_since": 1,
        "retested": False,
        "last_seen_time": future_ts,
    }
    res_stale = evaluate_asset(
        symbol="XAUTUSDT",
        asset_type="gold",
        ohlcv=base,
        existing_setup=setup,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="XAUT 1D bullish",
        shariah_status="shariah",
        provider_used="okx",
    )
    assert res_stale.signal is None
    assert res_stale.next_setup is None
    assert "stale" in res_stale.note

    # NaN close must safely skip without emitting corrupt signal
    nan_df = _append_bar(base, o=100.0, h=101.0, l=99.0, c=float("nan"), v=1000.0)
    res_nan = evaluate_asset(
        symbol="XAUTUSDT",
        asset_type="gold",
        ohlcv=nan_df,
        existing_setup=None,
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        market_detail="XAUT 1D bullish",
        shariah_status="shariah",
        provider_used="bybit",
    )
    assert res_nan.signal is None
    assert "non-finite" in res_nan.note
