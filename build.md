# Halal Spot Trading Scanner & Android Overlay — Master Blueprint (`build.md`)

> **SECURITY & CREDENTIALS REMINDER**
> All local API keys and environment variables are stored in **`env.temp.txt`** at the project root.
> - **NEVER** commit `env.temp.txt` to GitHub (this is a **public open-source** repository).
> - Add `env.temp.txt`, `.env`, and `android/local.properties` to `.gitignore` on step 1.
> - For 24/7 cloud execution and APK builds, mirror every key from `env.temp.txt` into **GitHub → Settings → Secrets and variables → Actions**.

---

## 1. Project Overview & Goals

A 100% free, open-source, Shariah-compliant spot trading monitor and Android floating overlay built to track **Gold (`XAUT`), Spot Crypto (`BTC`, `ETH`, `SOL`), and Large-Cap Stocks (`NVDA`, `MSFT`, `GOOGL`, etc.)** 24/7 without paid TradingView plans or paid servers.

### Core Pillars
1. **Halal-First Gate (Fail-Closed):** Every asset must pass the **Sharlife API** before any signal or notification is allowed. If Sharlife returns non-compliant, unknown, or errors out, the asset is blocked.
2. **Multi-Provider Failover:** Zero single point of failure—if one free market data API rate-limits or goes down, the next provider automatically takes over.
3. **Supabase Backend & Realtime:** Stores active 5-candle pullback windows, every historical signal (for 100-trade tracking), 7-day Shariah cache, and broadcasts live triggers to the Android overlay.
4. **4-Channel Notifications (No Calling):** Telegram, Push (`ntfy.sh`), Email (Gmail SMTP), and WhatsApp (optional; CallMeBot or Meta Cloud API).
5. **Native Android Floating Overlay (APK):** A dark-minimalist always-on-top pill that stays pinned on **Gold (`XAUT/USDT`)** by default, lets you switch to Crypto/Stocks, and **lights up instantly** when a strategy signal hits Supabase—compiled automatically via GitHub Actions.

---

## 2. Hosting & Architecture Decision

**Why GitHub Actions instead of Vercel:**
- Vercel Hobby (Free) limits cron jobs to **once per day** and cannot run `4H` crypto/gold scans.
- **GitHub Actions** is **100% free on public repositories**, supports exact `4H` + `1D` cron schedules, and compiles the Android `.apk` in the same repo.
- Writing to **Supabase** every 4 hours also keeps Supabase's free tier permanently active (preventing the 7-day inactivity pause).

```text
[GitHub Actions Cron: 4H Crypto/Gold & 1D Stocks]
        │
        ▼
[Multi-Provider Failover Fetcher]
  Crypto/Gold: Bybit v5 ──► Binance ──► OKX
  Stocks:      Massive  ──► TwelveData ──► yfinance
  Earnings:    Finnhub  ──► yfinance
        │
        ▼
[Sharlife API Halal Gate] ◄──► [Supabase: shariah_cache (7-day TTL)]
        │ (PASS ONLY)
        ▼
[Strategy & Retest State Engine] ◄──► [Supabase: active_setups]
        │ (TIER 1 or TIER 2 SIGNAL)
        ├──► [Supabase: signals table] ──(Realtime Push)──► [Android Overlay APK (Lights Up)]
        └──► [4-Channel Notifier] ──► Telegram / ntfy.sh / Email / WhatsApp (Optional)
```

---

## 3. Exact Trading Strategy Specification

The scanner must enforce every rule below strictly on **closed candles only** (always drop the in-progress candle).

| Rule | Crypto & Gold (`XAUT`, `BTC`, `ETH`, `SOL`) | Stocks (`NVDA`, `MSFT`, `GOOGL`, etc.) |
|---|---|---|
| **Timeframe** | `4H` | `1D` (Daily) |
| **Market Filter** | `BTC` close > Daily `EMA 28` AND Daily `EMA 28` sloping up | `SPY` (S&P 500) close > Daily `EMA 28` AND Daily `EMA 28` sloping up |
| **EMA Alignment** | `EMA 7 > EMA 14 > EMA 28` | `EMA 7 > EMA 14 > EMA 28` |
| **Price Filter** | Close > all three EMAs | Close > all three EMAs |
| **RSI (14)** | `50` to `75` | `50` to `70` |
| **Volume Filter** | Breakout ≥ `1.5×` 20-candle avg; Retest < 20-candle avg | Breakout ≥ `1.5×` 20-day avg (on real stock); Retest < 20-day avg |
| **Tier 1 (Breakout)** | Close > 20-candle high on ≥ `1.5×` volume | Same, on daily close |
| **Tier 2 (Entry)** | Pullback to breakout level or `EMA 7–14` within **5 candles** on low volume, then **bullish close** (`close > open` & `close > breakout level`) | Same, on daily close (manual rule: skip first 15 min if entering intraday) |
| **Chase Filter** | Skip if `(Entry − Stop) > 2 × ATR(14)` | Skip if `(Entry − Stop) > 2 × ATR(14)` |
| **Stop-Loss** | `Retest Low − (0.35 × ATR(14))` | `Retest Low − (0.35 × ATR(14))` |
| **Take-Profit** | Fixed `2R` (`Entry + 2 × Risk`) for first 100 trades; later test 50% at 2R + BE stop + trail `EMA 14` | Same |
| **Risk & Sizing** | Max `1%` of account → `Qty = (Account × 0.01) ÷ (Entry − Stop)` | Same |
| **Earnings Filter** | N/A | Block new buys within **5 trading days** of earnings; halve/close open trades unless ≥ `1.5R` |
| **Manual Risk Rules** | Max `2%` open risk (max 2 crypto trades); time stop `12 candles` (48h) if < 1R; stop day after 2 losses; at `-6%` drawdown cut risk to `0.5%` | Max `2–3%` open risk (1–2/sector); time stop `10–12 trading days` if < 1R; pause after 3 losses or `-3%`/week; `-6%` drawdown cut to `0.5%` |

> **Liquidity Note:** Never compute stock volume, RSI, or ATR from thin tokenized pairs (e.g., `NVDAX`, `GOOGLX`, `AAPLX`). Always compute indicators on the **real underlying stock** (`NVDA`, `GOOGL`, `MSFT`), and factor spread/slippage if executing on tokenized spot pairs.

---

## 4. API & Provider Registry (100% Free Stack)

| Category | Provider | Endpoint / Portal | Free Limits | Env Variable |
|---|---|---|---|---|
| **Database** | Supabase | `supabase.com` | 500 MB DB, 2M Realtime msgs/mo | `SUPABASE_URL`, `SUPABASE_SERVICE_KEY`, `SUPABASE_ANON_KEY` |
| **Halal Gate** | Sharlife API | `dev.sharlife.my` | Free: Top 50 Crypto; Stocks via allowlist (or Builder plan) | `SHARLIFE_API_KEY`, `SHARLIFE_STOCK_API_ENABLED` |
| **Crypto/Gold #1** | Bybit v5 | `api.bybit.com/v5/market/kline` | Free, no key | *(Public)* |
| **Crypto/Gold #2** | Binance | `api.binance.com/api/v3/klines` | Free, no key (`PAXGUSDT` for Gold) | *(Public)* |
| **Crypto/Gold #3** | OKX v5 | `www.okx.com/api/v5/market/candles` | Free, no key (`XAUT-USDT`) | *(Public)* |
| **Stocks #1** | Massive *(ex-Polygon)* | `massive.com` (`api.massive.com`) | 5 req/min, EOD daily bars | `MASSIVE_API_KEY` |
| **Stocks #2** | Twelve Data | `twelvedata.com` | 800 req/day, 8 req/min | `TWELVEDATA_API_KEY` |
| **Stocks #3** | Yahoo Finance | `yfinance` Python package | Free, no key | *(Public)* |
| **Quotes/Earnings** | Finnhub | `finnhub.io` | 60 req/min | `FINNHUB_API_KEY` |
| **Telegram** | Bot API | `t.me/BotFather` + `t.me/userinfobot` | Free | `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` |
| **Push Alerts** | ntfy.sh | `docs.ntfy.sh` | Free (Urgent priority) | `NTFY_TOPIC` |
| **Email** | Gmail SMTP | `myaccount.google.com/apppasswords` | Free | `EMAIL_FROM`, `EMAIL_TO`, `GMAIL_APP_PASSWORD` |
| **WhatsApp** | CallMeBot *(Optional)* | `callmebot.com` | Free (can hit capacity; skip if blank) | `WHATSAPP_PHONE`, `WHATSAPP_API_KEY` |

### `env.temp.txt` Template (Local Only — Gitignored)
```env
ACCOUNT_BALANCE_USD=1000

# Supabase
SUPABASE_URL=https://YOUR_PROJECT.supabase.co
SUPABASE_SERVICE_KEY=your_service_role_key
SUPABASE_ANON_KEY=your_anon_public_key

# Sharlife Halal Gate
SHARLIFE_API_KEY=shl_api_...
SHARLIFE_STOCK_API_ENABLED=false

# Market Data Providers
MASSIVE_API_KEY=
TWELVEDATA_API_KEY=
FINNHUB_API_KEY=

# Notifications (leave WhatsApp blank to safely skip)
TELEGRAM_BOT_TOKEN=
TELEGRAM_CHAT_ID=
NTFY_TOPIC=
EMAIL_FROM=
EMAIL_TO=
GMAIL_APP_PASSWORD=
WHATSAPP_PHONE=
WHATSAPP_API_KEY=
```

---

## 5. Repository Structure

```text
halal-spot-overlay/
├── .gitignore                       # Ignores env.temp.txt, .env, __pycache__, android/local.properties
├── build.md                         # This master blueprint
├── env.temp.txt                     # LOCAL ONLY — all API keys (never pushed)
├── .github/
│   └── workflows/
│       ├── scanner.yml              # 24/7 cron: 4H crypto/gold + 1D stocks
│       └── build-apk.yml            # Compiles & uploads Android APK artifact on push
├── supabase/
│   └── schema.sql                   # Postgres schema + Realtime publication
├── scanner/
│   ├── requirements.txt             # requests, pandas, numpy, yfinance, supabase, python-dotenv
│   ├── config.py                    # Watchlists, Sharlife IDs, fallback mappings, risk params
│   ├── db.py                        # Supabase CRUD for active_setups, signals, shariah_cache
│   ├── providers.py                 # Failover chain (Bybit→Binance→OKX; Massive→TwelveData→yfinance; Finnhub)
│   ├── sharlife_gate.py             # Fail-closed Shariah verification + 7-day Supabase cache
│   ├── strategy.py                  # Indicators, market filter, 5-candle retest state machine, 2R math
│   ├── notifier.py                  # 4-channel dispatcher (Tier 1 vs Tier 2 routing)
│   └── main.py                      # CLI entry point: `python scanner/main.py [crypto|stocks|all]`
└── android/
    ├── settings.gradle.kts
    ├── build.gradle.kts
    ├── gradlew / gradlew.bat
    └── app/
        ├── build.gradle.kts         # Injects SUPABASE_URL & SUPABASE_ANON_KEY via BuildConfig
        └── src/main/
            ├── AndroidManifest.xml  # SYSTEM_ALERT_WINDOW, FOREGROUND_SERVICE, POST_NOTIFICATIONS
            └── java/com/halalspot/overlay/
                ├── MainActivity.kt      # Permission flow, start/stop overlay, ticker switcher, test glow
                ├── OverlayService.kt    # Draggable floating pill (Gold default) + live price loop + alert glow
                ├── PriceFetcher.kt      # Live quotes (Bybit/Binance for Gold & Crypto; Finnhub for Stocks)
                └── SupabaseListener.kt  # WebSocket/Realtime listener on `signals` table
```

---

## 6. Database Schema Blueprint (`supabase/schema.sql`)

Create 4 tables in Supabase SQL Editor and enable Realtime on `signals`:

1. **`active_setups`** (`symbol` PK, `asset_type`, `breakout_level`, `retest_low`, `candles_since`, `retested`, `last_seen_time`, `updated_at`)
   - Persists the 5-candle pullback window between stateless GitHub Actions runs.
2. **`signals`** (`id` PK, `created_at`, `tier`, `symbol`, `asset_type`, `shariah_status`, `entry_price`, `stop_loss`, `tp_2r`, `atr14`, `rsi14`, `position_qty`, `risk_usd`, `provider_used`, `acknowledged`)
   - Permanent audit log for 100-trade testing and the live trigger source for the Android overlay.
3. **`shariah_cache`** (`cache_key` PK, `compliant`, `status`, `checked_at`)
   - 7-day cache for Sharlife API verdicts to protect rate limits.
4. **`overlay_config`** (`id` PK = 1, `pinned_symbol` default `'XAUTUSDT'`, `pinned_label` default `'GOLD'`, `pinned_type` default `'gold'`, `updated_at`)
   - Syncs default pinned ticker preference.
5. **Realtime:** `alter publication supabase_realtime add table signals;`

---

## 7. Module-by-Module Implementation Specs

### A. Python Scanner (`scanner/`)
- **`config.py`**
  - Loads `env.temp.txt` locally if present (falls back to OS env vars in GitHub Actions).
  - Defines `CRYPTO_AND_GOLD_ASSETS` (`XAUTUSDT`, `BTCUSDT`, `ETHUSDT`, `SOLUSDT`) with each asset's `sharlife_id`, `binance` symbol (`PAXGUSDT` for gold), and `okx` symbol (`XAUT-USDT`).
  - Defines `STOCK_ASSETS` (`NVDA`, `MSFT`, `GOOGL`, `AAPL`) with `sharlife_id` plus `HALAL_STOCK_ALLOWLIST = {"NVDA", "MSFT", "GOOGL"}` for Free Sharlife tier.
- **`providers.py`**
  - `fetch_crypto_with_failover(symbol, meta, interval)`: tries Bybit → Binance → OKX; requires ≥ 35 closed candles; drops the last (unclosed) candle; returns `(df, provider_name)`.
  - `fetch_stock_with_failover(ticker)`: tries Massive (`time.sleep(13)` for 5 req/min free limit) → Twelve Data → `yfinance`; returns `(df, provider_name)`.
  - `is_within_earnings_window(ticker, trading_days_buffer=5)`: checks Finnhub earnings calendar first, falls back to `yfinance`.
- **`sharlife_gate.py`**
  - Checks `shariah_cache` in Supabase (< 7 days old).
  - If expired/missing: hits `https://api.sharlife.my/crypto/v1/status` (`shariah`) or `/stock/v1/status` (`passed`) with header `x-api-key`.
  - If `SHARLIFE_STOCK_API_ENABLED=false`, uses `HALAL_STOCK_ALLOWLIST` for stocks.
  - **Fail-closed:** any HTTP error, missing key, or unrecognized status returns `(False, reason)`.
- **`strategy.py`**
  - Computes `EMA 7`, `EMA 14`, `EMA 28`, Wilder `RSI 14`, Wilder `ATR 14`, shifted `high20`, and shifted `vol20`.
  - `market_filter_ok(df)`: verifies `close > ema28` and `ema28[-1] > ema28[-2]`.
  - `evaluate_asset(symbol, asset_type, df, existing_setup)`:
    - If `existing_setup` exists and `last_seen_time != candle_time`: increments `candles_since`, updates `retest_low`, marks `retested=True` if price touched breakout level or `EMA 7–14` on `< vol20`. If `retested` + bullish close above breakout level + EMAs/RSI pass + `(entry − stop) ≤ 2 × ATR(14)` → emits **Tier 2** signal and clears setup. Expires setup after 5 candles.
    - If no `existing_setup`: if `close > high20` on `≥ 1.5 × vol20` + EMAs/RSI pass → saves new setup to `active_setups` and emits **Tier 1** signal.
- **`notifier.py`**
  - **Tier 1 (Setup Forming):** Telegram + ntfy (`default` priority) + Email.
  - **Tier 2 (Confirmed Entry):** Telegram + ntfy (`urgent` priority) + Email + WhatsApp (only if `WHATSAPP_PHONE` & `WHATSAPP_API_KEY` are set).
  - Every alert includes: Sharlife status, Entry, Stop-Loss, 2R Target, Position Size (`qty` & USD risk), RSI, ATR, and provider used.
- **`main.py`**
  - Mode `crypto`: checks `BTC` daily market filter → loops `CRYPTO_AND_GOLD_ASSETS` → Sharlife gate → `4H` failover data → strategy → updates Supabase `active_setups` → logs to `signals` + fires `notifier`.
  - Mode `stocks`: checks `SPY` daily market filter → loops `STOCK_ASSETS` → Sharlife gate → earnings check → `1D` failover data → strategy → updates Supabase + fires `notifier`.

### B. Android Floating Overlay (`android/`)
- **Visual Style:** Dark minimalist (`#111216` fill, `#2A2D34` subtle border, `#F5F1E8` Pearl White typography, rounded pill).
- **Default State:** Stays pinned on **Gold (`GOLD $XXXX.XX`)**, refreshing every 5 seconds via Bybit/Binance spot ticker.
- **Controls:**
  - Drag anywhere on screen.
  - Single tap cycles pinned ticker (`GOLD → BTC → ETH → SOL → NVDA → MSFT → GOOGL`) or acknowledges an active alert.
  - In-app dashboard (`MainActivity.kt`) lets you toggle the overlay, grant `SYSTEM_ALERT_WINDOW` + notification permissions, set your default pinned ticker, and fire a local test glow.
- **Alert Light-Up Behavior (`SupabaseListener.kt`):**
  - Subscribes to Supabase Realtime `INSERT` events on `signals`.
  - **Tier 1 (Forming):** Pill border glows **Amber (`#F59E0B`)**, displays `👀 NVDA BREAKOUT`.
  - **Tier 2 (Confirmed Entry):** Pill pulses **Emerald (`#10B981`)**, expands to `⚡ BUY NVDA | E:145.2 SL:140.1 2R:155.4`, triggers a high-priority local Android notification/vibration, and stays lit until tapped (marking `acknowledged = true`).

### C. GitHub Actions Workflows (`.github/workflows/`)
- **`scanner.yml`**
  - Schedule: `2 0,4,8,12,16,20 * * *` (runs `python scanner/main.py crypto`) and `10 21 * * 1-5` (runs `python scanner/main.py stocks`), plus `workflow_dispatch` for manual runs.
- **`build-apk.yml`**
  - Triggers on pushes to `android/**` or manual dispatch.
  - Sets up JDK 17, injects `SUPABASE_URL` and `SUPABASE_ANON_KEY` into `android/local.properties`, runs `./gradlew assembleDebug`, and uploads `app-debug.apk` as a downloadable GitHub Artifact.

---

## 8. Step-by-Step Build & Launch Workflow

1. **Repo & Secrets Setup**
   - Initialize public GitHub repo with `.gitignore` blocking `env.temp.txt`.
   - Create Supabase project and run `supabase/schema.sql`.
   - Copy all keys from `env.temp.txt` into GitHub Repository Secrets.
2. **Build & Verify Scanner Locally (PC)**
   - Implement `scanner/` modules per Section 7A.
   - Run `pip install -r scanner/requirements.txt` and `python scanner/main.py all`.
   - Verify failover logs, Sharlife cache rows in Supabase, and test Tier 1 + Tier 2 notifications across Telegram, ntfy, and Email.
3. **Go Live with 24/7 Cloud Scanning**
   - Push `scanner/` and `.github/workflows/scanner.yml`.
   - Trigger `24/7 Halal Spot Scanner` manually in GitHub Actions to verify zero errors in the cloud.
4. **Build & Ship Android Overlay APK**
   - Implement `android/` Gradle project per Section 7B and push `.github/workflows/build-apk.yml`.
   - Download `halal-spot-overlay-apk` from GitHub Actions Artifacts onto your phone, install it, grant **Display over other apps**, and test the overlay light-up by inserting a test row into Supabase `signals`.
5. **100-Trade Validation Phase**
   - Keep `Take-Profit` fixed at `2R` and log every signal outcome in Supabase `signals` until reaching 100 trades (with realistic fees/slippage) before scaling risk or enabling trailing stops.

