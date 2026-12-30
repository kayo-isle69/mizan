# Mizan — Technology Stack

- **Cloud Scheduler & CI/CD:** GitHub Actions (`scanner.yml` 4H/1D cron; `build-apk.yml` Android APK build)
- **Scanner Backend:** Python 3.12+ (compatible with 3.14), `numpy`, `requests`, `pytest` (direct PostgREST calls to Supabase; Yahoo Finance chart API / `yfinance` fallback)
- **Database, Auth & Realtime:** Supabase Postgres (`eeSee` project, isolated `public.mizan_*` tables, strict `auth.uid() = user_id` RLS on `mizan_user_profiles`, owner-token RPCs including `mizan_set_watchlist`, GoTrue Email/Password REST Auth, Realtime publication on `mizan_signals` & `mizan_price_triggers`)
- **Market Data Providers:** Bybit v5, OKX v5, Binance, Massive (`api.massive.com`), Twelve Data, Yahoo Finance, Finnhub
- **Halal Compliance:** Sharlife API (`https://api.sharlife.my/crypto/v1/status`) + 7-day Supabase cache
- **Notifications:** Telegram Bot API, `ntfy.sh`, Gmail SMTP (`smtplib` TLS), optional WhatsApp CallMeBot
- **Android App:** Native Kotlin (`com.mizan.overlay`), Gradle 8.x, Min SDK 26 / Target SDK 35, `OkHttp3` (REST + Supabase Realtime Phoenix WebSocket + Yahoo Finance / Bybit / Binance / OKX live chart & search feeds), native Canvas candlestick + EMA chart, `WindowManager` floating chat-head overlay & independent foreground price-trigger watcher, JUnit4 unit tests
