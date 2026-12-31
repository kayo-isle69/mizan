# Track Specification: 3-Variant Fee-Aware Calculator (Target, Close P&L, Stop Loss)

## 1. Overview
Upgrade the existing **Calc** tab in **Mizan** (`com.mizan.overlay`) from a single target-sell-price calculator into a **3-variant fee-aware trade exit calculator** without adding any new bottom navigation tab, keeping all Binance Dark Terminal design tokens (`DESIGN.md`) and Ponytail pragmatism:

1. **Target** *(existing Variant 1, unchanged)*: Enter desired net profit (`USDT ($)` or `Percent (%)`) → exact target sell price after buy & sell fees (`RoundingMode.CEILING`), breakeven, fee breakdown, and 1-tap `UP ≥` price alert.
2. **Close P&L** *(Variant 2, reversed)*: Enter an actual or planned **Close Price** (with optional 1-tap live fill) → exact net profit or net loss (`+$` / `-$` and `%`), net payout after both buy & sell fees, breakeven, and 1-tap price alert (`UP ≥` if close ≥ entry, `DOWN ≤` if close < entry).
3. **Stop Loss** *(Variant 3, dual-direction)*: Supports both **By Price** (default — type your stop-loss close price to see exact net loss & remaining payout after fees, or trailing-stop profit if above breakeven) and **Max $ / Max %** (type max acceptable loss to compute the exact stop-loss price using `RoundingMode.CEILING` so you never lose more than your limit), with 1-tap **`+ Set Stop-Loss Alert (DOWN ≤)`**.

## 2. Functional Requirements
- **FR1 — Pure `BigDecimal` Calculator Engine (`ProfitCalculator.kt`):**
  - Keep `ProfitCalculator.calculate(...)` (Variant 1) 100% backward-compatible.
  - Add `ProfitCalculator.calculateFromClosePrice(entryPrice, investedUsd, closePrice, buyFeePct, sellFeePct): ProfitCalcResult?`:
    - Forward spot compounding: `qtyNetBought = (invested / entry) * (1 - fBuy)`, `grossProceeds = qtyNetBought * closePrice`, `sellFeeUsd = grossProceeds * fSell`, `netProceeds = grossProceeds - sellFeeUsd`, `netProfitUsd = netProceeds - invested`.
    - Returns signed `netProfitUsd`, `netProfitPct`, `priceChangePct`, and exact `breakevenPrice`.
    - Rejects non-finite, `<= 0` prices/invested, or invalid fee percentages (`< 0` or `>= 100`).
  - Add `ProfitCalculator.calculateStopLoss(entryPrice, investedUsd, maxLoss, mode, buyFeePct, sellFeePct): ProfitCalcResult?`:
    - Computes `maxLossUsd` from `USDT` or `PERCENT` mode.
    - Enforces `0 <= maxLossUsd < invested` (spot cannot lose `>= 100%` because exit price must be `> 0`).
    - Exact fee-aware stop-loss price: `stopPrice = entry * (1 - maxLossUsd / invested) / netFactor`.
    - Forward-verifies `netProfitUsd == -maxLossUsd`, `netProceeds == invested - maxLossUsd`, and `RoundingMode.CEILING` via `formatTargetPrice(...)` guarantees actual loss at the formatted price is `<= maxLossUsd`.
  - Add `ProfitCalculator.formatSignedUsd(value: Double): String` and `ProfitCalculator.formatSignedPct(value: Double): String` (or concise helper) so gain/loss formatting is deterministic and avoids `-$0.00` glitches.
- **FR2 — Single-Tab 3-Variant Calc UI (`MainActivity.kt`):**
  - Top 3-way segmented mode bar inside the **Calc** tab: **`Target` | `Close P&L` | `Stop Loss`**.
  - **Shared inputs** (`Entry Price`, `Amount Invested (USDT)`, `Buy Fee %`, `Sell Fee %`, quick fee presets) stay intact when switching variants.
  - **Per-mode 3rd-field memory:** Switching between `Target`, `Close P&L`, `Stop Loss (Price)`, and `Stop Loss (Max Loss)` preserves each sub-mode's typed value independently so profit/loss amounts never leak into price inputs.
  - **Semantic coloring (`DESIGN.md`):**
    - Gains / Target price: `#0ECB81` (`TRADING_UP`).
    - Losses / Stop-Loss price: `#F6465D` (`TRADING_DOWN`).
    - Neutral/empty state: `#2B3139` (`HAIRLINE`) border and `#EAECEF` / `#929AA5` text.
  - **Alert Integration:**
    - `Target` → `UP` alert at `formatTargetPrice(targetSellPriceDecimal)` with note `"Sell target (+$X net)"`.
    - `Close P&L` → `UP` if `closePrice >= entryPrice` else `DOWN` at the user's close price with note `"Close target (+$X net)"` or `"Close stop (-$X net)"`.
    - `Stop Loss` → always `DOWN` alert (`+ Set Stop-Loss Alert`) at either the user's stop-loss price (`By Price`) or `formatTargetPrice(targetSellPriceDecimal)` (`Max $` / `Max %`), with note reflecting max/estimated loss (or trailing profit).
  - **Clear button** resets Entry, Invested, all saved variant inputs, and fees back to `0.1% / 0.1%`.

## 3. Acceptance Criteria
1. All 3 variants live inside the existing **Calc** tab with zero extra bottom tabs.
2. Variant 1 (`Target`) behaves identically to before and passes all existing unit tests without modification.
3. Variant 2 (`Close P&L`) computes exact net profit (green) above breakeven, exact fee-only loss at entry, and exact net loss (red) below breakeven.
4. Variant 3 (`Stop Loss`) defaults to `Price` (close price → exact net loss) and supports `Max $` / `Max %` (max loss → exact ceiling-rounded stop-loss price that never exceeds max loss), always pre-filling a `DOWN` price trigger.
5. Comprehensive JUnit4 tests in `ProfitCalculatorTest.kt` cover all 3 variants + micro-coins + boundary/invalid cases; CodeRabbit review passes cleanly; `DESIGN.md` and Conductor docs stay in sync.

## 4. Out of Scope
- Margin/leverage short-selling or futures liquidation math (Mizan is strictly halal spot trading).
- Automated exchange order execution.
