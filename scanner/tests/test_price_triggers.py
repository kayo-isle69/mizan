"""Unit tests for Mizan multi-asset price triggers (UP / DOWN / TOUCH)."""

from __future__ import annotations

import pytest

from scanner.config import Settings
from scanner.price_triggers import (
    evaluate_price_triggers,
    is_trigger_hit,
)


def _dummy_settings() -> Settings:
    return Settings(
        account_balance_usd=10.0,
        risk_per_trade=0.01,
        retest_window_candles=5,
        shariah_cache_ttl_days=7,
        supabase_url="",
        supabase_service_key="",
        supabase_anon_key="",
        mizan_owner_token="",
        sharlife_api_key="",
        sharlife_stock_api_enabled=False,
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


def test_up_trigger_hits_at_or_above_target() -> None:
    assert is_trigger_hit("UP", target_price=150.0, current_price=149.99, anchor_price=140.0) is False
    assert is_trigger_hit("UP", target_price=150.0, current_price=150.0, anchor_price=140.0) is True
    assert is_trigger_hit("UP", target_price=150.0, current_price=155.25, anchor_price=140.0) is True


def test_down_trigger_hits_at_or_below_target() -> None:
    assert is_trigger_hit("DOWN", target_price=120.0, current_price=120.01, anchor_price=130.0) is False
    assert is_trigger_hit("DOWN", target_price=120.0, current_price=120.0, anchor_price=130.0) is True
    assert is_trigger_hit("DOWN", target_price=120.0, current_price=118.5, anchor_price=130.0) is True


def test_touch_trigger_handles_crossing_from_below_above_and_band() -> None:
    # Created below target -> fires when price crosses up or touches within 0.15%
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=98.0, anchor_price=95.0) is False
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=99.90, anchor_price=95.0) is True
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=102.0, anchor_price=95.0) is True

    # Created above target -> fires when price drops down or touches within 0.15%
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=102.0, anchor_price=108.0) is False
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=100.10, anchor_price=108.0) is True
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=97.0, anchor_price=108.0) is True

    # No anchor -> falls back to 0.15% touch band around target
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=100.12, anchor_price=None) is True
    assert is_trigger_hit("TOUCH", target_price=100.0, current_price=101.0, anchor_price=None) is False


def test_invalid_inputs_fail_closed() -> None:
    assert is_trigger_hit("UP", target_price=100.0, current_price=0.0, anchor_price=90.0) is False
    assert is_trigger_hit("DOWN", target_price=0.0, current_price=10.0, anchor_price=12.0) is False
    assert is_trigger_hit("UP", target_price=100.0, current_price=float("nan"), anchor_price=90.0) is False
    assert is_trigger_hit("UNKNOWN", target_price=100.0, current_price=100.0, anchor_price=90.0) is False


def test_evaluate_price_triggers_batches_quotes_and_fires_once() -> None:
    triggers = [
        {"id": 1, "symbol": "NVDA", "label": "NVDA", "asset_type": "stock", "direction": "UP", "target_price": 150.0, "anchor_price": 140.0, "note": "Breakout", "active": True},
        {"id": 2, "symbol": "NVDA", "label": "NVDA", "asset_type": "stock", "direction": "DOWN", "target_price": 130.0, "anchor_price": 140.0, "note": "Dip", "active": True},
        {"id": 3, "symbol": "SI=F", "label": "SILVER", "asset_type": "material", "direction": "TOUCH", "target_price": 32.0, "anchor_price": 30.0, "note": "Silver target", "active": True},
        {"id": 4, "symbol": "BTCUSDT", "label": "BTC", "asset_type": "crypto", "direction": "UP", "target_price": 100000.0, "anchor_price": 90000.0, "note": "Old", "active": False},
    ]

    fetch_calls: list[tuple[str, str]] = []

    def fake_quote(symbol: str, asset_type: str, finnhub_key: str) -> float | None:
        fetch_calls.append((symbol, asset_type))
        return {"NVDA": 151.25, "SI=F": 32.10, "BTCUSDT": 105000.0}.get(symbol)

    class FakeDB:
        def __init__(self) -> None:
            self.fired: list[tuple[int, float, int | None]] = []
            self.notified: list[tuple[int, list[str], bool]] = []

        def list_active_price_triggers(self):
            return [t for t in triggers if t["active"]]

        def list_pending_notification_triggers(self):
            return [t for t in triggers if t.get("notify_pending")]

        def fire_price_trigger(
            self,
            trigger_id: int,
            triggered_price: float,
            expected_generation: int | None = None,
            mark_notify_pending: bool = True,
        ):
            self.fired.append((trigger_id, triggered_price, expected_generation))
            for t in triggers:
                gen = t.get("arming_generation", 1)
                if t["id"] == trigger_id and t["active"] and (expected_generation is None or gen == expected_generation):
                    t["active"] = False
                    t["notify_pending"] = mark_notify_pending
                    t["triggered_price"] = triggered_price
                    return {**t}
            return None

        def mark_trigger_notified(self, trigger_id: int, delivered_channels: list[str], clear_pending: bool):
            self.notified.append((trigger_id, delivered_channels, clear_pending))
            for t in triggers:
                if t["id"] == trigger_id:
                    t["delivered_channels"] = delivered_channels
                    t["notify_pending"] = not clear_pending

    dispatched: list[int] = []

    def fake_dispatch(settings: Settings, trigger: dict, current_price: float, skip_channels=None) -> dict[str, str]:
        dispatched.append(trigger["id"])
        return {"telegram": "sent"}

    db = FakeDB()
    fired_count = evaluate_price_triggers(
        settings=_dummy_settings(),
        db=db,
        dry_run=False,
        quote_fetcher=fake_quote,
        alert_dispatcher=fake_dispatch,
    )

    assert fired_count == 2
    assert dispatched == [1, 3]
    assert db.fired == [(1, 151.25, None), (3, 32.10, None)]
    assert all(clear is True for _, _, clear in db.notified)
    # NVDA quote should only be fetched once even though 2 triggers share NVDA.
    assert fetch_calls.count(("NVDA", "stock")) == 1


def test_failed_channel_retains_pending_and_retries_without_resending_sent() -> None:
    triggers = [
        {
            "id": 10,
            "symbol": "NVDA",
            "label": "NVDA",
            "asset_type": "stock",
            "direction": "UP",
            "target_price": 150.0,
            "anchor_price": 140.0,
            "arming_generation": 2,
            "active": True,
            "notify_pending": False,
            "delivered_channels": [],
        }
    ]

    class FakeDB:
        def list_active_price_triggers(self):
            return [t for t in triggers if t["active"]]

        def list_pending_notification_triggers(self):
            return [t for t in triggers if t.get("notify_pending")]

        def fire_price_trigger(self, trigger_id, triggered_price, expected_generation=None, mark_notify_pending=True):
            t = triggers[0]
            if t["active"] and expected_generation == t["arming_generation"]:
                t["active"] = False
                t["notify_pending"] = mark_notify_pending
                t["triggered_price"] = triggered_price
                return {**t}
            return None

        def mark_trigger_notified(self, trigger_id, delivered_channels, clear_pending):
            triggers[0]["delivered_channels"] = delivered_channels
            triggers[0]["notify_pending"] = not clear_pending

    db = FakeDB()
    calls: list[set[str]] = []

    def flaky_dispatch(settings, trigger, price, skip_channels=None):
        skip = set(skip_channels or ())
        calls.append(skip)
        if len(calls) == 1:
            return {"telegram": "sent", "ntfy": "error: HTTP 503"}
        assert "telegram" in skip
        return {"telegram": "already_sent", "ntfy": "sent"}

    # First run: telegram succeeds, ntfy fails -> remains notify_pending=True, count=0
    c1 = evaluate_price_triggers(_dummy_settings(), db, quote_fetcher=lambda s, a, k: 155.0, alert_dispatcher=flaky_dispatch)
    assert c1 == 0
    assert triggers[0]["notify_pending"] is True
    assert triggers[0]["delivered_channels"] == ["telegram"]

    # Second run: retries only ntfy (skips telegram) and clears notify_pending
    c2 = evaluate_price_triggers(_dummy_settings(), db, quote_fetcher=lambda s, a, k: 155.0, alert_dispatcher=flaky_dispatch)
    assert c2 == 1
    assert triggers[0]["notify_pending"] is False
    assert set(triggers[0]["delivered_channels"]) == {"telegram", "ntfy"}
