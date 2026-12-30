# Track Implementation Plan: Custom Multi-Asset Wishlist, Account Cloud Sync & Fee-Aware Profit Calculator

## Phase 1: Supabase Account Profile, RLS & Synced Watchlist Schema
- [x] Task: Extend `supabase/schema.sql` with `public.mizan_user_profiles` (`user_id`, `wishlist`, `owner_token`, `finnhub_api_key`, `updated_at`) protected by strict `authenticated`-only `auth.uid() = user_id` RLS (zero `anon` access).
- [x] Task: Add `watchlist jsonb` column to `public.mizan_overlay_config` and owner-token-verified RPC `public.mizan_set_watchlist(p_watchlist jsonb, p_owner_token text)`.
- [x] Task: Apply the migration directly to Supabase project `eeSee` (`wklwucmkepsulsukaquz`) and verify tables, RLS policies, and RPCs.
- [x] Task: Phase Verification & Checkpoint (verify SQL constraints, RLS isolation, and zero anon exposure on `mizan_user_profiles`).

## Phase 2: Python Scanner Synced Wishlist Integration (TDD)
- [x] Task: Write deterministic `pytest` unit tests in `scanner/tests/test_watchlist_sync.py` covering Supabase watchlist normalization (`gold`/`crypto`/`stock`/`material`), fallback to `watchlist.json`, invalid payload handling, and fail-closed Sharlife Halal gate enforcement on synced stocks/crypto.
- [x] Task: Add `get_synced_watchlist()` to `scanner/db.py`, add watchlist merger/normalizer helper, and wire into `scanner/main.py` while preserving fail-closed Shariah compliance.
- [x] Task: Phase Verification & Checkpoint (run `pytest -v` and `python scanner/main.py --dry-run`).

## Phase 3: Fee-Aware Profit Calculator Core & Supabase Auth/Profile Sync (TDD)
- [x] Task: Write deterministic Kotlin JUnit4 unit tests in `android/app/src/test/java/com/mizan/overlay/ProfitCalculatorTest.kt` covering default `0.1%` buy + `0.1%` sell (`0.2%` round-trip) compounding exactness, `$` vs `%` modes, asymmetric/`0%` fees, breakeven, micro-priced coins, and invalid inputs.
- [x] Task: Implement `ProfitCalculator.kt` (pure Kotlin, zero Android dependencies) passing all tests.
- [x] Task: Implement `SupabaseAuthClient.kt` (lightweight `OkHttp3` wrapper for Supabase GoTrue `/auth/v1/*` and authenticated `mizan_user_profiles` GET/UPSERT) + extend `DevicePrefs.kt` and `SupabaseClient.kt`.
- [x] Task: Phase Verification & Checkpoint (verified via pure unit tests & CI Gradle build in Phase 5).

## Phase 4: Android Multi-Asset Overlay, Wishlist Manager, Account UI & Calc Tab
- [x] Task: Upgrade `OverlayService.kt` to poll all wishlist assets concurrently in parallel, auto-cycle them in the single-row collapsed pill (`LABEL $PRICE • i/N`, ~3.5s), render the full live multi-asset watchlist table when expanded (with tap-to-open-chart), and react immediately to `ACTION_REFRESH_WATCHLIST`.
- [x] Task: Update `MainActivity.kt` to 5-tab layout (`Chart | Calc | Alerts | Journal | Settings`) with in-app Wishlist Manager, Fee-Aware Target Sell Price Calculator (`Calc` tab), and Account Sign-In / Cloud Sync UI in `Settings`.
- [x] Task: Phase Verification & Checkpoint (verified via CodeRabbit & GitHub Actions Gradle APK build in Phase 5).

## Phase 5: Verification, CodeRabbit Review & Documentation Sync
- [x] Task: Run full Python `pytest` suite (18/18 passed) and Android CI `gradle testDebugUnitTest assembleDebug` (Run `52825369719` passed & uploaded `mizan-overlay-apk`).
- [x] Task: Run CodeRabbit review (`coderabbit-review` CLI) and apply all 13 validated fixes (5 major + 8 minor) plus unverified hardening checks.
- [x] Task: Update `DESIGN.md` and Conductor docs (`tracks.md`, `product.md`, `tech-stack.md`), verify secret hygiene, and commit cleanly.
