# Mizan — Product Definition

## Vision
**Mizan** (`com.mizan.overlay`) is a 100% free, open-source, Shariah-compliant spot trading signal monitor and native Android Messenger chat-head overlay. It tracks **Gold (`XAUT`)**, **Spot Crypto (`BTC`, `ETH`, `SOL`)**, and **Large-Cap Stocks (`NVDA`, `MSFT`, `GOOGL`, plus any stock added to `scanner/watchlist.json`)** 24/7 with zero paid TradingView plans or paid servers.

## Core Pillars
1. **Halal-First Fail-Closed Gate:** Every asset must pass Sharlife compliance (or explicit `halal_verified: true` in `watchlist.json` while on Sharlife Free tier for stocks). Any error, unknown, `"grey"`, or non-compliant verdict blocks signals.
2. **Strict Closed-Candle Strategy:** Multi-provider failover (`Bybit → OKX` pure `XAUT` for Gold; `Bybit → Binance → OKX` for Crypto; `Massive → Twelve Data → yfinance` for Stocks; `Finnhub → yfinance` for earnings), separate Daily EMA 28 regime filters (`XAUT` for Gold, `BTC` for Crypto, `SPY` for Stocks), and a strict 2-step breakout → low-volume retest → later-candle bullish reclaim state machine.
3. **4-Channel Notifications:** Telegram, `ntfy.sh`, Gmail SMTP, and optional WhatsApp (skipped when unconfigured).
4. **Messenger Chat-Head Overlay & 100-Trade Manual Journal:** Native Android floating head pinned to Gold (`XAUT`) that lights up on Supabase Realtime `INSERT` events, expands inline to explain **why the asset met every requirement**, and links into the Mizan app to log manual entries/exits, win/loss, PnL (`$` & `R`), and notes toward a 100-trade validation sample (starting `$10` balance, `1%` risk).
