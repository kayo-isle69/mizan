# Track Implementation Plan: 3-Variant Fee-Aware Calculator (Target, Close P&L, Stop Loss)

## Phase 1: Pure `BigDecimal` Calculator Engine & Unit Tests (TDD)
- [x] Task: Add JUnit4 unit tests in `android/app/src/test/java/com/mizan/overlay/ProfitCalculatorTest.kt` for `calculateFromClosePrice` (profit, fee-drag at entry, loss, breakeven, zero fees, micro-coins, invalid inputs) and `calculateStopLoss` (`USDT` & `PERCENT`, `0` max loss = breakeven, `>= 100%` rejected, ceiling formatting never exceeds max loss including micro-coins).
- [x] Task: Implement `calculateFromClosePrice`, `calculateStopLoss`, and clean signed formatting helpers in `android/app/src/main/java/com/mizan/overlay/ProfitCalculator.kt` while keeping `calculate` 100% backward-compatible.
- [x] Task: Phase Verification & Checkpoint (verify math invariants via deterministic test cases and compile/run checks).

## Phase 2: 3-Variant Calc Tab UI in `MainActivity.kt`
- [x] Task: Add top 3-way variant switcher (`Target | Close P&L | Stop Loss`) inside `buildCalcTab()` preserving shared `Entry`, `Invested`, and `Buy/Sell Fees` plus per-mode 3rd-input memory.
- [x] Task: Wire `Close P&L` mode (close price input + 1-tap asset-locked live fill, signed profit/loss hero card with green/red semantic styling, payout & breakeven breakdown, direction-aware alert button).
- [x] Task: Wire `Stop Loss` mode (`Price | Max $ | Max %` sub-pills, default `Price`, red stop-loss hero card with trailing-stop green handling when `>= 0`, `DOWN` stop-loss alert button).
- [x] Task: Phase Verification & Checkpoint (verify state preservation across variant switching, asset-bound cache invalidation, live price fill race guard, and `Clear` reset).

## Phase 3: CodeRabbit Review, Documentation Sync & Final Verification
- [x] Task: Run CodeRabbit local review (`coderabbit` CLI) on all changes and apply independently validated fixes (2 major asset-binding fixes in `MainActivity.kt`).
- [x] Task: Synchronize `DESIGN.md` and `conductor/product.md`, update track status to `[x]` in `conductor/tracks.md` and `metadata.json`.
- [x] Task: Verify `git status` secret hygiene, run available local/CI checks, and commit cleanly.
