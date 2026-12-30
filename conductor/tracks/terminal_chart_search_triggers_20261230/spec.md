# Track Specification: Chart-First Trading Terminal, Universal Search & Multi-Asset Price Triggers

## 1. Overview
Redesign the Mizan Android app (`com.mizan.overlay`) from a setup-style screen into a **Chart-First Trading Terminal** styled with Binance-inspired dark terminal design tokens (`DESIGN.md`), adding:
1. **Chart-First Home Tab:** Live candlestick chart (`EMA 7/14/28`, 20-bar breakout resistance, active price-trigger lines) and a live **0–100% Mizan Strategy Match Meter** with itemized pass/fail rules and indicator readouts.
2. **Universal Asset Search:** Search across **Materials** (Gold, Silver, Platinum, Palladium, Copper, Crude Oil, Natural Gas), **Stocks**, and **Crypto** with instant chart + strategy % preview and one-tap Pin / Chat Head / Price Alert actions.
3. **Multi-Asset Price Triggers:** Create single or batch `UP (≥)`, `DOWN (≤)`, and `TOUCH (cross)` price alerts across multiple assets at once, with **dual monitoring** (fast on-device Android foreground watcher + Supabase persistence & Python scanner multi-channel notifications).
4. **Clean 4-Tab Navigation:** `Chart` (Home), `Alerts` (Price Triggers), `Journal` (100-Trade Manual Journal), and `Settings` (Permissions, Device Keys, Floating Chat-Head controls).

## 2. Visual System (`DESIGN.md`)
- Adapted from `awesome-design-md` (`binance` dark terminal):
  - Canvas `#0B0E11`, Cards `#1E2329`, Elevated/Hairlines `#2B3139`
  - Primary CTA/Highlight `#FCD535` (ink `#181A20`), Trading Up/Pass `#0ECB81`, Trading Down/Fail `#F6465D`, Text `#EAECEF`, Muted `#707A8A` / `#929AA5`
  - Tabular monospace for all prices, indicators, and percentages; flat elevation with 1dp hairlines and 6–12dp radii.

## 3. Functional Requirements
- **FR1 — Live Market Candles & Native Chart (`CandlestickChartView`):**
  - On-device candle fetching (`Bybit → Binance → OKX` for Crypto/Gold XAUT; `Yahoo Finance v8` for Stocks & Materials like Silver `SI=F`, Gold `GC=F`, Platinum `PL=F`, Copper `HG=F`, Oil `CL=F`).
  - Native Kotlin `Canvas` chart showing candlesticks, `EMA 7` (`#FCD535`), `EMA 14` (`#2DBDB6`), `EMA 28` (`#9B8AFB`), dashed 20-bar high resistance, active price-trigger lines, price axis, `4H`/`1D` toggle (where supported), and touch crosshair.
- **FR2 — Live Strategy Requirements Match % (`StrategyEvaluator.kt`):**
  - Mirrors `scanner/strategy.py` rules on-device and scores 6 checks into `0–100%`:
    1. Daily Regime (`1D Close > EMA28` & `EMA28` rising — `XAUT`/`BTC`/`SPY` or asset's own 1D trend for materials)
    2. EMA Stack (`EMA 7 > EMA 14 > EMA 28`)
    3. Price Above EMAs (`Close > EMA 7, 14, 28`)
    4. RSI Momentum Zone (`50 ≤ RSI14 ≤ 70` stocks; `50 ≤ RSI14 ≤ 75` crypto/gold/materials)
    5. 20-Bar High Breakout (`Close > 20-bar High`)
    6. Breakout Volume (`Vol ≥ 1.5× 20-bar Avg`)
  - Shows overall `%`, progress bar, status pill, individual ✓/✗ rule rows with exact values, and active Supabase retest setup status when present.
- **FR3 — Universal Asset Search (`AssetSearchRepository.kt`):**
  - Search bar docked at top of Chart tab with `All`, `Materials`, `Stocks`, `Crypto` filter chips.
  - Curated Materials + top Crypto catalog combined with live `Yahoo Finance` search API for any stock/ETF/commodity and automatic `<TICKER>USDT` resolution for crypto.
  - Tapping a result opens its live chart + strategy % immediately, with one-tap `Pin`, `Chat Head`, and `+ Alert` actions.
- **FR4 — Multi-Asset Price Triggers (Android + Supabase + Scanner):**
  - Supabase table `public.mizan_price_triggers` + RLS (`anon` SELECT) + owner-token-verified `SECURITY DEFINER` RPCs (`mizan_create_price_trigger`, `mizan_delete_price_trigger`, `mizan_fire_price_trigger`, `mizan_rearm_price_trigger`).
  - Support `material` asset type in `mizan_overlay_config` and `mizan_price_triggers`.
  - Batch trigger builder in Alerts tab + single-trigger quick sheet from Chart tab (`UP`, `DOWN`, `TOUCH`).
  - Dual monitoring: Android foreground watcher (`OverlayService`) checks active triggers every ~20s and fires high-priority phone notifications + vibration; Python `scanner/price_triggers.py` evaluates active Supabase triggers during scheduled runs and dispatches Telegram/ntfy/Email alerts.
  - Crossing logic prevents duplicate spam by marking fired triggers inactive until explicitly re-armed.
- **FR5 — Existing Capabilities Preserved:**
  - Floating Chat Head, Supabase Realtime `mizan_signals` glow, 100-Trade Manual Journal, and fail-closed Sharlife gate remain intact.

## 4. Acceptance Criteria
1. Opening Mizan launches directly onto the dark-terminal Chart tab with live candlesticks, `EMA 7/14/28`, and live strategy match `%` breakdown.
2. Searching materials (`gold`, `silver`), stocks (`nvda`, `aapl`), and crypto (`btc`, `sol`) returns categorized results and immediately plots the chosen asset's chart & strategy %.
3. Users can create single or multiple price triggers across assets (`UP`, `DOWN`, `TOUCH`), see trigger lines on the chart, persist them to Supabase + device cache, and receive notifications once crossed without duplicates.
4. Python `pytest` suite passes, Android Kotlin code & unit tests build cleanly, and CodeRabbit review passes with zero critical/high issues.

## 5. Out of Scope
- Broker order execution / automated trading.
- Paid market data feeds or heavy third-party charting libraries.
