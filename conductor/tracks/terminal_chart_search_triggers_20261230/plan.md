# Track Implementation Plan: Chart-First Trading Terminal, Universal Search & Multi-Asset Price Triggers

## Phase 1: Design System (`DESIGN.md`) & Supabase Price-Trigger Schema
- [x] Task: Create project `DESIGN.md` adapted from `awesome-design-md` (`binance` dark terminal tokens for Mizan).
- [x] Task: Extend `supabase/schema.sql` with `public.mizan_price_triggers`, RLS, owner-token RPCs, and `material` asset-type support.
- [x] Task: Apply migration to Supabase `eeSee` and verify tables, RLS, and RPCs.
- [x] Task: Phase Verification & Checkpoint (Refer to workflow.md).

## Phase 2: Python Scanner Multi-Asset Price Triggers (TDD)
- [x] Task: Write deterministic unit tests in `scanner/tests/test_price_triggers.py` covering `UP`, `DOWN`, `TOUCH`, touch tolerance, deduplication, and multi-asset quote failover.
- [x] Task: Implement `scanner/price_triggers.py`, add trigger RPC methods to `scanner/db.py`, add price-trigger alert formatter to `scanner/notifier.py`, and integrate into `scanner/main.py`.
- [x] Task: Phase Verification & Checkpoint (`pytest -v` and live `--dry-run`).

## Phase 3: Android Market Data, Strategy Match % Engine & Universal Search (TDD)
- [x] Task: Check Android 15 / Kotlin APIs via Context7 and configure JUnit4 unit tests in `android/app/build.gradle.kts`.
- [x] Task: Write Kotlin unit tests (`StrategyEvaluatorTest.kt`, `PriceTriggerMatcherTest.kt`).
- [x] Task: Implement `MarketDataRepository.kt`, `StrategyEvaluator.kt`, `AssetSearchRepository.kt`, `PriceTrigger.kt`, and update `Signal.kt`, `DevicePrefs.kt`, `SupabaseClient.kt`, and `PriceFetcher.kt`.
- [x] Task: Phase Verification & Checkpoint (verify Kotlin tests and compilation).

## Phase 4: Android Chart-First Terminal UI, Multi-Asset Alerts Tab & Live Price Watcher
- [x] Task: Implement `DesignTokens.kt` and native `CandlestickChartView.kt`.
- [x] Task: Redesign `MainActivity.kt` into a 4-tab Binance-dark trading terminal (`Chart`, `Alerts`, `Journal`, `Settings`) with universal search bar, live strategy % checklist, and multi-asset batch price trigger creator.
- [x] Task: Upgrade `OverlayService.kt` to support `material` assets and live background price-trigger watching with high-priority Android notifications and Supabase/local sync.
- [x] Task: Phase Verification & Checkpoint (verify Android CI/Gradle build and unit tests).

## Phase 5: Quality Verification, CodeRabbit Review & Documentation Sync
- [x] Task: Run full Python & Android verification checks.
- [x] Task: Run CodeRabbit review (`coderabbit-review`) and apply validated fixes.
- [x] Task: Synchronize Conductor project docs (`product.md`, `product-guidelines.md`, `tech-stack.md`, `tracks.md`) and verify secret hygiene.
