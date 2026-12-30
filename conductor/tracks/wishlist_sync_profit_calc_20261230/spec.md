# Track Specification: Custom Multi-Asset Wishlist, Account Cloud Sync & Fee-Aware Profit Calculator

## 1. Overview
Upgrade **Mizan** (`com.mizan.overlay`, Supabase `eeSee`, and Python `scanner/`) with three cohesive capabilities following `DESIGN.md` (Binance Dark Terminal) and Ponytail pragmatism:
1. **Custom In-App Wishlist & Simultaneous Multi-Asset Overlay:** Pick your own wishlist inside the app (no forced defaults). The floating overlay polls **all** wishlist assets live in parallel—auto-cycling in a single-row pill when collapsed (`BTC $94,210 • 1/4`) and showing the full live multi-asset table when tapped open.
2. **Account Sign-In & Cloud Sync (Keys + Wishlist + Cloud Scanner):** Email + Password sign-up / sign-in via Supabase Auth REST (`/auth/v1/*`) privately syncs your **Wishlist**, **Mizan Owner Token**, and **Finnhub API Key** to your account (`public.mizan_user_profiles`, strict `auth.uid() = user_id` RLS, zero `anon` access). When an Owner Token is present, your custom wishlist also syncs to `public.mizan_overlay_config` so the cloud Python scanner automatically watches your custom wishlist while preserving the fail-closed Sharlife Halal gate.
3. **Fee-Aware Target Sell Price Calculator (`Calc` Tab):** New dedicated tab in the bottom navigation (`Chart | Calc | Alerts | Journal | Settings`) that computes the exact sell price required to pocket your desired net profit **after both buy and sell fees** (defaulting to **0.1% buy + 0.1% sell = 0.2% round-trip**).

## 2. Functional Requirements
- **FR1 — In-App Wishlist Manager (Android):**
  - Accessible directly from the Chart tab (`Manage` chip beside wishlist strip) and Settings.
  - Add any Material, Stock, or Crypto via search/catalog, remove any item (including defaults—allowing any 1+ custom items), or reset to defaults.
  - Changes immediately update the Chart strip, notify `OverlayService` to refresh its watched asset list, and push to Supabase (user account profile + scanner watchlist RPC).
- **FR2 — Simultaneous Multi-Asset Overlay (`OverlayService.kt`):**
  - Polls live spot prices for **all** assets in the user's wishlist concurrently in parallel (with per-asset latest price cache).
  - **Collapsed pill:** Auto-cycles every ~3.5s through all watched wishlist items (`LABEL $PRICE • i/N`), unless an urgent Tier 1 / Tier 2 strategy signal overrides the pill.
  - **Expanded card:** Displays a live scrollable list of **all watched wishlist assets at once** with live prices (tap any row to open its chart in the app), plus any active strategy signal card and quick actions (`Open Chart`, `Refresh`, `Ack`).
- **FR3 — Supabase Auth & Cloud Sync (Supabase + Android + Python Scanner):**
  - **Supabase schema (`supabase/schema.sql`):**
    - `public.mizan_user_profiles` (`user_id uuid pk references auth.users(id) on delete cascade`, `wishlist jsonb`, `owner_token text`, `finnhub_api_key text`, `updated_at timestamptz`) with strict RLS (`auth.uid() = user_id` for `authenticated` only; zero `anon` access).
    - Add `watchlist jsonb` column to `public.mizan_overlay_config` + owner-token-verified RPC `mizan_set_watchlist(p_watchlist jsonb, p_owner_token text)` so the cloud scanner can read the synced wishlist.
  - **Android Auth (`SupabaseAuthClient.kt` + `DevicePrefs.kt`):**
    - Email + Password Sign Up, Sign In, Sign Out, automatic access-token refresh (`refresh_token`), and Sync Now / Auto-Sync in **Settings**.
    - Signing in on a new device pulls the saved `wishlist`, `owner_token`, and `finnhub_api_key` into local `DevicePrefs` and refreshes overlay/triggers immediately.
  - **Python Scanner (`scanner/db.py`, `scanner/main.py`):**
    - Loads synced `watchlist` from `mizan_overlay_config` when present (normalized into `gold` / `crypto` / `stocks` groups with fallback to `scanner/watchlist.json`).
    - Strictly preserves the **fail-closed Sharlife Halal gate**: crypto/gold entries derive `sharlife_ticker` and must pass Sharlife `"shariah"`; stocks must pass Sharlife Stock API (if enabled) or match the verified halal allowlist in `watchlist.json` (never silently bypassing Shariah verification).
- **FR4 — Fee-Aware Target Sell Price Calculator (`ProfitCalculator.kt` + `Calc` Tab):**
  - **Inputs:**
    - Entry Price (with 1-tap **"Use Live Chart Price"** fill button from the currently selected chart asset)
    - Invested Amount (USDT)
    - Desired Profit + **USDT ($) / %** toggle (**USDT ($)** default)
    - **Buy Fee %** (default `0.1`) and **Sell Fee %** (default `0.1`) side-by-side with live `Total Round-Trip: 0.20%` readout + quick presets (`0.1%×2`, `0.075%×2`, `0%`)
  - **Exact Spot Compounding Math:**
    - `targetProfitUsd = if (mode == USDT) desiredValue else invested * (desiredValue / 100.0)`
    - `netFactor = (1.0 - buyFeePct / 100.0) * (1.0 - sellFeePct / 100.0)`
    - `targetSellPrice = entryPrice * (1.0 + targetProfitUsd / invested) / netFactor`
    - `breakevenPrice = entryPrice / netFactor`
    - Forward-verified outputs: `qtyBought = (invested / entryPrice) * (1 - f_buy)`, `buyFeeUsd = invested * f_buy`, `grossProceeds = qtyBought * targetSellPrice`, `sellFeeUsd = grossProceeds * f_sell`, `netProceeds = grossProceeds - sellFeeUsd`, `netProfitUsd = netProceeds - invested` (guaranteed `== targetProfitUsd`, never `$0.999` instead of `$1.00`).
    - Input validation guards against zero/negative prices/investment, fees `< 0%` or `>= 100%`, and `NaN`/infinite values.
  - **Quick Action:** **"+ Set Price Alert at Target"** button opens the price trigger dialog pre-filled with the active chart asset and the calculated `targetSellPrice` (`UP`).

## 3. Acceptance Criteria
1. User can customize their wishlist in-app (add/remove/clear defaults); the floating overlay polls all selected assets concurrently, auto-cycles them in the collapsed pill, and shows every watched asset's live price simultaneously when tapped open.
2. User can sign up / sign in with Email & Password in Settings; Wishlist, Owner Token, and Finnhub key persist privately under their Supabase account (`auth.uid() = user_id` RLS) and restore on sign-in, while the synced wishlist feeds the Python scanner with the fail-closed Halal gate preserved.
3. The new `Calc` tab defaults to **USDT ($)** profit mode and **0.1% buy + 0.1% sell (0.2% round-trip)** fees, supports `$`/`%` toggle, fills live chart price in one tap, creates a price alert at target in one tap, and guarantees exact net profit after both fees.
4. All Kotlin (`ProfitCalculatorTest`, `StrategyEvaluatorTest`, `PriceTriggerMatcherTest`) and Python (`pytest`) unit tests pass, Android Gradle build succeeds, and CodeRabbit review passes with zero critical/high findings.

## 4. Out of Scope
- Automated order placement / broker execution.
- Third-party OAuth providers (Google/Apple Sign-In) beyond Email + Password.
- Heavy third-party Supabase Android SDKs (keeping lightweight `OkHttp3` REST per Ponytail).
