"""Unit tests for synced Supabase wishlist normalization & fail-closed Shariah preservation."""

from __future__ import annotations

from scanner.config import Settings, normalize_synced_watchlist
from scanner.sharlife_gate import check_halal


BASE_WATCHLIST = {
    "gold": [
        {
            "symbol": "XAUTUSDT",
            "label": "GOLD",
            "sharlife_ticker": "XAUT",
            "bybit": "XAUTUSDT",
            "okx": "XAUT-USDT",
        }
    ],
    "crypto": [
        {
            "symbol": "BTCUSDT",
            "label": "BTC",
            "sharlife_ticker": "BTC",
            "bybit": "BTCUSDT",
            "binance": "BTCUSDT",
            "okx": "BTC-USDT",
        }
    ],
    "stocks": [
        {"symbol": "NVDA", "label": "NVDA", "halal_verified": True},
    ],
}


def _dummy_settings(stock_api: bool = False) -> Settings:
    return Settings(
        account_balance_usd=100.0,
        risk_per_trade=0.01,
        retest_window_candles=5,
        shariah_cache_ttl_days=7,
        supabase_url="",
        supabase_service_key="",
        supabase_anon_key="",
        mizan_owner_token="",
        sharlife_api_key="",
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


def test_empty_or_none_synced_watchlist_falls_back_to_base():
    assert normalize_synced_watchlist(None, BASE_WATCHLIST) == BASE_WATCHLIST
    assert normalize_synced_watchlist([], BASE_WATCHLIST) == BASE_WATCHLIST
    # Only materials (not scanned by 4H/1D spot strategy) -> still falls back cleanly
    only_materials = [{"symbol": "SI=F", "label": "SILVER", "asset_type": "material"}]
    assert normalize_synced_watchlist(only_materials, BASE_WATCHLIST) == BASE_WATCHLIST


def test_custom_synced_watchlist_replaces_defaults_and_derives_provider_fields():
    synced = [
        {"symbol": "linkusdt", "label": "LINK", "asset_type": "crypto", "name": "Chainlink"},
        {"symbol": "SUIUSDT", "label": "SUI", "asset_type": "crypto", "name": "Sui"},
        {"symbol": "NVDA", "label": "NVDA", "asset_type": "stock", "name": "NVIDIA"},
        {"symbol": "TSLA", "label": "TSLA", "asset_type": "stock", "name": "Tesla"},
        {"symbol": "SI=F", "label": "SILVER", "asset_type": "material", "name": "Silver"},
        # Duplicate should be ignored
        {"symbol": "LINKUSDT", "label": "LINK", "asset_type": "crypto"},
        # Malformed entry should be ignored safely
        {"label": "NO_SYMBOL", "asset_type": "crypto"},
    ]

    result = normalize_synced_watchlist(synced, BASE_WATCHLIST)
    assert result["gold"] == []
    assert [c["symbol"] for c in result["crypto"]] == ["LINKUSDT", "SUIUSDT"]
    assert result["crypto"][0]["sharlife_ticker"] == "LINK"
    assert result["crypto"][0]["bybit"] == "LINKUSDT"
    assert result["crypto"][0]["binance"] == "LINKUSDT"
    assert result["crypto"][0]["okx"] == "LINK-USDT"

    # Allowlisted stock inherits halal_verified=True; unknown synced stock does NOT bypass gate.
    stocks_by_sym = {s["symbol"]: s for s in result["stocks"]}
    assert stocks_by_sym["NVDA"].get("halal_verified") is True
    assert stocks_by_sym["TSLA"].get("halal_verified") is not True

    settings = _dummy_settings(stock_api=False)
    ok_nvda, _ = check_halal(stocks_by_sym["NVDA"], "stock", settings)
    ok_tsla, status_tsla = check_halal(stocks_by_sym["TSLA"], "stock", settings)
    assert ok_nvda is True
    assert ok_tsla is False
    assert status_tsla == "blocked_unverified_stock"


def test_synced_gold_preserves_base_metadata():
    synced = [{"symbol": "XAUTUSDT", "label": "GOLD", "asset_type": "gold"}]
    result = normalize_synced_watchlist(synced, BASE_WATCHLIST)
    assert len(result["gold"]) == 1
    assert result["gold"][0]["sharlife_ticker"] == "XAUT"
    assert result["gold"][0]["okx"] == "XAUT-USDT"
    assert result["crypto"] == []
    assert result["stocks"] == []


def test_crypto_mislabeled_as_gold_routes_to_crypto_and_stays_fail_closed():
    synced = [
        {"symbol": "XAUTUSDT", "label": "GOLD", "asset_type": "gold"},
        {"symbol": "BTCUSDT", "label": "BTC", "asset_type": "gold"},
    ]
    result = normalize_synced_watchlist(synced, BASE_WATCHLIST)
    assert [g["symbol"] for g in result["gold"]] == ["XAUTUSDT"]
    assert [c["symbol"] for c in result["crypto"]] == ["BTCUSDT"]
    # Without Sharlife key, crypto check fails closed
    ok, status = check_halal(result["crypto"][0], "crypto", _dummy_settings())
    assert ok is False
    assert status == "blocked_missing_sharlife_key"
