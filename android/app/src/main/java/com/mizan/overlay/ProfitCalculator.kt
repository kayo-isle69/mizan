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
 * Pure fee-aware spot target-sell-price calculator backed by BigDecimal arithmetic.
 *
 * Uses exact spot compounding math and ceiling display rounding so selling at
 * [formatTargetPrice] guarantees AT LEAST the exact requested net profit AFTER
 * both buy and sell exchange fees (defaults: 0.1% buy + 0.1% sell = 0.2% round-trip),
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
        if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
        if (!investedUsd.isFinite() || investedUsd <= 0.0) return null
        if (!desiredProfit.isFinite() || desiredProfit < 0.0) return null
        if (!buyFeePct.isFinite() || buyFeePct < 0.0 || buyFeePct >= 100.0) return null
        if (!sellFeePct.isFinite() || sellFeePct < 0.0 || sellFeePct >= 100.0) return null

        val entryBd = BigDecimal.valueOf(entryPrice)
        val investedBd = BigDecimal.valueOf(investedUsd)
        val desiredBd = BigDecimal.valueOf(desiredProfit)
        val buyFeeBd = BigDecimal.valueOf(buyFeePct)
        val sellFeeBd = BigDecimal.valueOf(sellFeePct)

        val fBuy = buyFeeBd.divide(HUNDRED, MC)
        val fSell = sellFeeBd.divide(HUNDRED, MC)
        val oneMinusBuy = BigDecimal.ONE.subtract(fBuy, MC)
        val oneMinusSell = BigDecimal.ONE.subtract(fSell, MC)
        val netFactor = oneMinusBuy.multiply(oneMinusSell, MC)
        if (netFactor <= BigDecimal.ZERO) return null

        val targetProfitBd = when (mode) {
            ProfitTargetMode.USDT -> desiredBd
            ProfitTargetMode.PERCENT -> investedBd.multiply(desiredBd.divide(HUNDRED, MC), MC)
        }
        val targetProfitPctBd = targetProfitBd.divide(investedBd, MC).multiply(HUNDRED, MC)

        val requiredReturnFactor = BigDecimal.ONE.add(targetProfitBd.divide(investedBd, MC), MC)
        val targetSellBd = entryBd.multiply(requiredReturnFactor, MC).divide(netFactor, MC)
        val breakevenBd = entryBd.divide(netFactor, MC)

        // Forward verification from invested USDT through buy fee -> sell -> sell fee
        val qtyNetBoughtBd = investedBd.divide(entryBd, MC).multiply(oneMinusBuy, MC)
        val buyFeeUsdBd = investedBd.multiply(fBuy, MC)
        val grossProceedsBd = qtyNetBoughtBd.multiply(targetSellBd, MC)
        val sellFeeUsdBd = grossProceedsBd.multiply(fSell, MC)
        val netProceedsBd = grossProceedsBd.subtract(sellFeeUsdBd, MC)
        val netProfitBd = netProceedsBd.subtract(investedBd, MC)
        val netProfitPctBd = netProfitBd.divide(investedBd, MC).multiply(HUNDRED, MC)
        val priceChangePctBd = targetSellBd.subtract(entryBd, MC).divide(entryBd, MC).multiply(HUNDRED, MC)

        return ProfitCalcResult(
            entryPrice = entryPrice,
            investedUsd = investedUsd,
            desiredProfitUsd = targetProfitBd.toDouble(),
            desiredProfitPct = targetProfitPctBd.toDouble(),
            buyFeePct = buyFeePct,
            sellFeePct = sellFeePct,
            totalFeePctDisplay = buyFeeBd.add(sellFeeBd).toDouble(),
            targetSellPrice = targetSellBd.toDouble(),
            targetSellPriceDecimal = targetSellBd,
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
