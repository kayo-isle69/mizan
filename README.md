# Mizan — Halal Spot Trading Signal Eye & Android Chat-Head Overlay

A 100% free, open-source, Shariah-compliant spot trading scanner and native Android Messenger chat-head overlay (`com.mizan.overlay`) tracking **Gold (`XAUT`)**, **Spot Crypto (`BTC`, `ETH`, `SOL`)**, and **Large-Cap Stocks (`NVDA`, `MSFT`, `GOOGL`, or any stock you add)**.

## How It Works
- **Fail-Closed Halal Gate:** Every Gold/Crypto asset is verified live against the **Sharlife API** (cached 7 days in Supabase) and must return `shariah_status == "shariah"` (`"grey"`, `"non_shariah"`, or errors are strictly blocked). Stocks use `"halal_verified": true` in `scanner/watchlist.json` on the Sharlife Free tier (or live Sharlife Stock API if `SHARLIFE_STOCK_API_ENABLED=true`).
- **Closed-Candle Multi-Provider Failover:**
  - Gold (`XAUT`): `Bybit → OKX` (pure `XAUT` only; never falls back to `PAXG`).
  - Crypto: `Bybit → Binance → OKX`.
  - Stocks: `Massive → Twelve Data → Yahoo Finance`, plus `Finnhub` 5-trading-day earnings blackout.
- **Strategy Rules:** Daily EMA 28 regime filters (`XAUT` for Gold, `BTC` for Crypto, `SPY` for Stocks), `EMA 7 > 14 > 28`, RSI bounds, `≥ 1.5×` breakout volume, strict 2-step low-volume pullback retest + later-candle bullish reclaim within 5 candles, early invalidation below `EMA 28`, `2× ATR` chase filter, fixed `2R` target, and `1%` risk sizing.
- **Messenger Chat-Head Overlay & 100-Trade Manual Journal:** Native Kotlin Android app that glows on Supabase Realtime `INSERT`s, expands inline like a chat head to show **why the asset met the requirements**, and logs your manual buy/close prices, win/loss, PnL (`$` & `R`), and notes.

## Adding or Removing Stocks
Edit [`scanner/watchlist.json`](scanner/watchlist.json) and push to `main`:
```json
{ "symbol": "AMD", "label": "AMD", "halal_verified": true }
```
Only stocks with `"halal_verified": true` pass the fail-closed gate while `SHARLIFE_STOCK_API_ENABLED=false`.

## Local Usage
```bash
pip install -r scanner/requirements.txt
python3 -m pytest scanner/tests/test_strategy.py -v
python3 scanner/main.py all --dry-run
python3 scanner/main.py --test-alert
```
