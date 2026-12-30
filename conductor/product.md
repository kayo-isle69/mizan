# Mizan — Product Definition

## Vision
**Mizan** (`com.mizan.overlay`) is a 100% free, open-source, Shariah-compliant spot trading signal monitor and native Android Messenger chat-head overlay. It tracks **Gold (`XAUT`)**, **Spot Crypto (`BTC`, `ETH`, `SOL`)**, and **Large-Cap Stocks (`NVDA`, `MSFT`, `GOOGL`, plus any stock added to `scanner/watchlist.json`)** 24/7 with zero paid TradingView plans or paid servers.

## Core Pillars
1. **Halal-First Fail-Closed Gate:** Every asset must pass Sharlife compliance (or explicit `halal_verified: true` in `watchlist.json` while on Sharlife Free tier for stocks). Any error, unknown, `"grey"`, or non-compliant verdict blocks signals.
2. **Strict Closed-Candle Strategy:** Multi-provider failover (`Bybit → OKX` pure `XAUT` for Gold; `Bybit → Binance → OKX` for Crypto; `Massive → Twelve Data → yfinance` for Stocks; `Finnhub → yfinance` for earnings), separate Daily EMA 28 regime filters (`XAUT` for Gold, `BTC` for Crypto, `SPY` for Stocks), and a strict 2-step breakout → low-volume retest → later-candle bullish reclaim state machine.
3. **4-Channel Notifications:** Telegram, `ntfy.sh`, Gmail SMTP, and optional WhatsApp (skipped when unconfigured).
4. **Chart-First Trading Terminal, Universal Search & Price Triggers:** Native Android app styled in Binance dark terminal tokens (`DESIGN.md`) launching directly onto an interactive candlestick + `EMA 7/14/28` chart with a live **0–100% Mizan Strategy Match meter**, universal search across **Materials** (Gold, Silver, Platinum, Copper, Oil, etc.), **Stocks**, and **Crypto**, multi-asset **`UP / DOWN / TOUCH` price triggers** (monitored both live on-device and in cloud scanner runs), floating chat-head overlay, and 100-trade manual execution journal.
