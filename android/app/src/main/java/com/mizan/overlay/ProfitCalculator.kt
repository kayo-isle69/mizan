package com.mizan.overlay

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs

enum class ProfitTargetMode {
    USDT,
    PERCENT,
}

enum class CalcVariant {
    TARGET,
    CLOSE_PNL,
    STOP_LOSS,
}

enum class StopLossInputMode {
    PRICE,
    MAX_LOSS_USDT,
    MAX_LOSS_PERCENT,
}

data class ProfitCalcResult(
    val entryPrice: Double,
    val investedUsd: Double,
    val desiredProfitUsd: Double,
    val desiredProfitPct: Double,
    val buyFeePct: Double,
    val sellFeePct: Double,
    val totalFeePctDisplay: Double,
    val targetSellPrice: Double,
    val targetSellPriceDecimal: BigDecimal,
    val breakevenPrice: Double,
    val breakevenPriceDecimal: BigDecimal,
    val priceChangePct: Double,
    val qtyNetBought: Double,
    val buyFeeUsd: Double,
    val grossProceedsUsd: Double,
    val sellFeeUsd: Double,
    val totalFeesUsd: Double,
    val netProceedsUsd: Double,
    val netProfitUsd: Double,
    val netProfitPct: Double,
)

/**
 * Pure fee-aware spot calculator backed by BigDecimal arithmetic.
 *
 * Supports three variants over the same exact spot compounding model
 * (defaults: 0.1% buy + 0.1% sell = 0.2% round-trip):
 * 1. [calculate] — Desired net profit (USDT or %) -> exact target sell price.
 * 2. [calculateFromClosePrice] — Actual/planned close price -> exact net P&L & payout.
 * 3. [calculateStopLoss] — Max acceptable loss (USDT or %) -> exact stop-loss price.
 *
 * Ceiling display rounding via [formatTargetPrice] ensures computed prices never
 * under-deliver requested profit (Variant 1) and never exceed max loss (Variant 3),
 * even on micro-priced assets (e.g. 0.000001).
 */
object ProfitCalculator {

    const val DEFAULT_BUY_FEE_PCT = 0.1
    const val DEFAULT_SELL_FEE_PCT = 0.1

    private val MC = MathContext(18, RoundingMode.HALF_UP)
    private val HUNDRED = BigDecimal("100")

    fun calculate(
        entryPrice: Double,
        investedUsd: Double,
        desiredProfit: Double,
        mode: ProfitTargetMode = ProfitTargetMode.USDT,
        buyFeePct: Double = DEFAULT_BUY_FEE_PCT,
        sellFeePct: Double = DEFAULT_SELL_FEE_PCT,
    ): ProfitCalcResult? {
        if (!desiredProfit.isFinite() || desiredProfit < 0.0) return null
        val fees = validateBase(entryPrice, investedUsd, buyFeePct, sellFeePct) ?: return null

        val desiredBd = BigDecimal.valueOf(desiredProfit)
        val targetProfitBd = when (mode) {
            ProfitTargetMode.USDT -> desiredBd
            ProfitTargetMode.PERCENT -> fees.investedBd.multiply(desiredBd.divide(HUNDRED, MC), MC)
        }
        val targetProfitPctBd = targetProfitBd.divide(fees.investedBd, MC).multiply(HUNDRED, MC)
        val requiredReturnFactor = BigDecimal.ONE.add(targetProfitBd.divide(fees.investedBd, MC), MC)
        val targetSellBd = fees.entryBd.multiply(requiredReturnFactor, MC).divide(fees.netFactor, MC)

        return buildResult(fees, targetSellBd, targetProfitBd, targetProfitPctBd)
    }

    /**
     * Reversed spot calculation: given a close/exit price, returns the exact net payout,
     * signed net profit/loss (positive = profit, negative = loss), and fee breakdown.
     */
    fun calculateFromClosePrice(
        entryPrice: Double,
        investedUsd: Double,
        closePrice: Double,
        buyFeePct: Double = DEFAULT_BUY_FEE_PCT,
        sellFeePct: Double = DEFAULT_SELL_FEE_PCT,
    ): ProfitCalcResult? {
        if (!closePrice.isFinite() || closePrice <= 0.0) return null
        val fees = validateBase(entryPrice, investedUsd, buyFeePct, sellFeePct) ?: return null

        val closeBd = BigDecimal.valueOf(closePrice)
        return buildResult(fees, closeBd, desiredProfitBd = null, desiredProfitPctBd = null)
    }

    /**
     * Stop-loss target calculation: given a maximum acceptable net loss (USDT or %),
     * returns the exact stop-loss sell price after both buy & sell fees.
     *
     * Spot exits require exit price > 0, so max loss must be strictly less than 100% of invested.
     */
    fun calculateStopLoss(
        entryPrice: Double,
        investedUsd: Double,
        maxLoss: Double,
        mode: ProfitTargetMode = ProfitTargetMode.USDT,
        buyFeePct: Double = DEFAULT_BUY_FEE_PCT,
        sellFeePct: Double = DEFAULT_SELL_FEE_PCT,
    ): ProfitCalcResult? {
        if (!maxLoss.isFinite() || maxLoss < 0.0) return null
        val fees = validateBase(entryPrice, investedUsd, buyFeePct, sellFeePct) ?: return null

        val maxLossInputBd = BigDecimal.valueOf(maxLoss)
        val maxLossUsdBd = when (mode) {
            ProfitTargetMode.USDT -> maxLossInputBd
            ProfitTargetMode.PERCENT -> fees.investedBd.multiply(maxLossInputBd.divide(HUNDRED, MC), MC)
        }
        // Spot cannot recover from or exit at <= 0 price, so net loss must stay strictly below invested.
        if (maxLossUsdBd >= fees.investedBd) return null

        val maxLossPctBd = maxLossUsdBd.divide(fees.investedBd, MC).multiply(HUNDRED, MC)
        val remainingFactor = BigDecimal.ONE.subtract(maxLossUsdBd.divide(fees.investedBd, MC), MC)
        if (remainingFactor <= BigDecimal.ZERO) return null

        val stopLossPriceBd = fees.entryBd.multiply(remainingFactor, MC).divide(fees.netFactor, MC)
        if (stopLossPriceBd <= BigDecimal.ZERO) return null

        return buildResult(
            fees = fees,
            exitPriceBd = stopLossPriceBd,
            desiredProfitBd = maxLossUsdBd.negate(),
            desiredProfitPctBd = maxLossPctBd.negate(),
        )
    }

    private data class BaseInputs(
        val entryPrice: Double,
        val investedUsd: Double,
        val buyFeePct: Double,
        val sellFeePct: Double,
        val entryBd: BigDecimal,
        val investedBd: BigDecimal,
        val buyFeeBd: BigDecimal,
        val sellFeeBd: BigDecimal,
        val fBuy: BigDecimal,
        val fSell: BigDecimal,
        val oneMinusBuy: BigDecimal,
        val netFactor: BigDecimal,
    )

    private fun validateBase(
        entryPrice: Double,
        investedUsd: Double,
        buyFeePct: Double,
        sellFeePct: Double,
    ): BaseInputs? {
        if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
        if (!investedUsd.isFinite() || investedUsd <= 0.0) return null
        if (!buyFeePct.isFinite() || buyFeePct < 0.0 || buyFeePct >= 100.0) return null
        if (!sellFeePct.isFinite() || sellFeePct < 0.0 || sellFeePct >= 100.0) return null

        val entryBd = BigDecimal.valueOf(entryPrice)
        val investedBd = BigDecimal.valueOf(investedUsd)
        val buyFeeBd = BigDecimal.valueOf(buyFeePct)
        val sellFeeBd = BigDecimal.valueOf(sellFeePct)

        val fBuy = buyFeeBd.divide(HUNDRED, MC)
        val fSell = sellFeeBd.divide(HUNDRED, MC)
        val oneMinusBuy = BigDecimal.ONE.subtract(fBuy, MC)
        val oneMinusSell = BigDecimal.ONE.subtract(fSell, MC)
        val netFactor = oneMinusBuy.multiply(oneMinusSell, MC)
        if (netFactor <= BigDecimal.ZERO) return null

        return BaseInputs(
            entryPrice = entryPrice,
            investedUsd = investedUsd,
            buyFeePct = buyFeePct,
            sellFeePct = sellFeePct,
            entryBd = entryBd,
            investedBd = investedBd,
            buyFeeBd = buyFeeBd,
            sellFeeBd = sellFeeBd,
            fBuy = fBuy,
            fSell = fSell,
            oneMinusBuy = oneMinusBuy,
            netFactor = netFactor,
        )
    }

    private fun buildResult(
        fees: BaseInputs,
        exitPriceBd: BigDecimal,
        desiredProfitBd: BigDecimal?,
        desiredProfitPctBd: BigDecimal?,
    ): ProfitCalcResult {
        val breakevenBd = fees.entryBd.divide(fees.netFactor, MC)
        // Forward verification from invested USDT through buy fee -> sell -> sell fee
        val qtyNetBoughtBd = fees.investedBd.divide(fees.entryBd, MC).multiply(fees.oneMinusBuy, MC)
        val buyFeeUsdBd = fees.investedBd.multiply(fees.fBuy, MC)
        val grossProceedsBd = qtyNetBoughtBd.multiply(exitPriceBd, MC)
        val sellFeeUsdBd = grossProceedsBd.multiply(fees.fSell, MC)
        val netProceedsBd = grossProceedsBd.subtract(sellFeeUsdBd, MC)
        val netProfitBd = netProceedsBd.subtract(fees.investedBd, MC)
        val netProfitPctBd = netProfitBd.divide(fees.investedBd, MC).multiply(HUNDRED, MC)
        val priceChangePctBd = exitPriceBd.subtract(fees.entryBd, MC).divide(fees.entryBd, MC).multiply(HUNDRED, MC)

        val resolvedDesiredUsd = desiredProfitBd ?: netProfitBd
        val resolvedDesiredPct = desiredProfitPctBd ?: netProfitPctBd

        return ProfitCalcResult(
            entryPrice = fees.entryPrice,
            investedUsd = fees.investedUsd,
            desiredProfitUsd = resolvedDesiredUsd.toDouble(),
            desiredProfitPct = resolvedDesiredPct.toDouble(),
            buyFeePct = fees.buyFeePct,
            sellFeePct = fees.sellFeePct,
            totalFeePctDisplay = fees.buyFeeBd.add(fees.sellFeeBd).toDouble(),
            targetSellPrice = exitPriceBd.toDouble(),
            targetSellPriceDecimal = exitPriceBd,
            breakevenPrice = breakevenBd.toDouble(),
            breakevenPriceDecimal = breakevenBd,
            priceChangePct = priceChangePctBd.toDouble(),
            qtyNetBought = qtyNetBoughtBd.toDouble(),
            buyFeeUsd = buyFeeUsdBd.toDouble(),
            grossProceedsUsd = grossProceedsBd.toDouble(),
            sellFeeUsd = sellFeeUsdBd.toDouble(),
            totalFeesUsd = buyFeeUsdBd.add(sellFeeUsdBd).toDouble(),
            netProceedsUsd = netProceedsBd.toDouble(),
            netProfitUsd = netProfitBd.toDouble(),
            netProfitPct = netProfitPctBd.toDouble(),
        )
    }

    /**
     * Rounds UP (CEILING) with dynamic significant-digit scale so the displayed and alert-editable
     * target price NEVER under-delivers the requested net profit (even for micro-priced coins).
     */
    fun formatTargetPrice(value: BigDecimal, withGrouping: Boolean = false): String {
        if (value <= BigDecimal.ZERO) return "—"
        // Keep at least 6 significant digits (and at least 2 decimals for prices >= 1, up to 12 for micro coins)
        val plain = value.stripTrailingZeros()
        val leadingDigits = plain.precision() - plain.scale() // digits before decimal point (<= 0 for < 1)
        val scale = when {
            leadingDigits >= 4 -> 4
            leadingDigits >= 1 -> 6 - leadingDigits // e.g. 112 -> 4 decimals; 1.2 -> 5 decimals
            else -> (-leadingDigits + 6).coerceAtMost(12) // e.g. 0.000001012 -> 12 decimals (6 sig figs)
        }.coerceAtLeast(2)

        val ceiled = value.setScale(scale, RoundingMode.CEILING)
        val raw = trimExtraZeros(ceiled.toPlainString(), minDecimals = 2)
        if (!withGrouping) return raw
        val parts = raw.split('.')
        val intGrouped = addThousandsCommas(parts[0])
        return if (parts.size > 1) "$intGrouped.${parts[1]}" else intGrouped
    }

    fun formatTargetPrice(value: Double, withGrouping: Boolean = false): String {
        if (!value.isFinite() || value <= 0.0) return "—"
        return formatTargetPrice(BigDecimal.valueOf(value), withGrouping)
    }

    fun formatUsd(value: Double): String {
        if (!value.isFinite()) return "—"
        val mag = abs(value)
        val decimals = when {
            mag == 0.0 -> 2
            mag < 0.01 -> 6
            mag < 1.0 -> 4
            else -> 2
        }
        return String.format(Locale.US, "%,.${decimals}f", value)
    }

    fun formatSignedUsd(value: Double): String {
        if (!value.isFinite()) return "—"
        val formatted = formatUsd(abs(value))
        val isZero = formatted.all { it == '0' || it == '.' || it == ',' }
        if (isZero) return "+$0.00"
        return if (value < 0.0) "-$$formatted" else "+$$formatted"
    }

    fun formatSignedPct(value: Double): String {
        if (!value.isFinite()) return "—"
        val formatted = String.format(Locale.US, "%.2f", abs(value))
        val isZero = formatted.all { it == '0' || it == '.' }
        if (isZero) return "+0.00%"
        return if (value < 0.0) "-$formatted%" else "+$formatted%"
    }

    /** Formats a user-entered close price without ceiling inflation for alerts or display. */
    fun formatPlainPrice(value: BigDecimal, withGrouping: Boolean = false): String {
        if (value <= BigDecimal.ZERO) return "—"
        val raw = value.stripTrailingZeros().toPlainString()
        if (!withGrouping) return raw
        val parts = raw.split('.')
        val intGrouped = addThousandsCommas(parts[0])
        return if (parts.size > 1) "$intGrouped.${parts[1]}" else intGrouped
    }

    private fun trimExtraZeros(formatted: String, minDecimals: Int): String {
        val dot = formatted.indexOf('.')
        if (dot < 0) return formatted
        var end = formatted.length
        while (end - dot - 1 > minDecimals && formatted[end - 1] == '0') {
            end--
        }
        return formatted.substring(0, end)
    }

    private fun addThousandsCommas(intPart: String): String {
        if (intPart.length <= 3) return intPart
        val sb = StringBuilder()
        var count = 0
        for (i in intPart.length - 1 downTo 0) {
            if (count > 0 && count % 3 == 0 && intPart[i] != '-') sb.append(',')
            sb.append(intPart[i])
            count++
        }
        return sb.reverse().toString()
    }
}
