package com.mizan.overlay

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class Candle(
    val timeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

data class StrategyRuleCheck(
    val name: String,
    val detail: String,
    val passed: Boolean,
    val weight: Int,
)

data class StrategyAssessment(
    val scorePercent: Int,
    val statusLabel: String, // READY | BUILDING | WATCHING | BEARISH
    val rules: List<StrategyRuleCheck>,
    val ema7Series: DoubleArray,
    val ema14Series: DoubleArray,
    val ema28Series: DoubleArray,
    val high20: Double,
    val ema7: Double,
    val ema14: Double,
    val ema28: Double,
    val rsi14: Double,
    val atr14: Double,
    val volumeRatio: Double,
    val latestClose: Double,
    val changePercent: Double,
)

object StrategyEvaluator {

    fun ema(values: DoubleArray, span: Int): DoubleArray {
        if (values.isEmpty()) return DoubleArray(0)
        val out = DoubleArray(values.size)
        val alpha = 2.0 / (span + 1.0)
        out[0] = values[0]
        for (i in 1 until values.size) {
            out[i] = alpha * values[i] + (1.0 - alpha) * out[i - 1]
        }
        return out
    }

    fun wilderRsi(closes: DoubleArray, period: Int = 14): DoubleArray {
        val out = DoubleArray(closes.size) { Double.NaN }
        if (closes.size <= period) return out
        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val diff = closes[i] - closes[i - 1]
            if (diff > 0) gainSum += diff else lossSum += -diff
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period

        fun calc(g: Double, l: Double): Double = when {
            l == 0.0 -> if (g > 0.0) 100.0 else 50.0
            else -> 100.0 - (100.0 / (1.0 + g / l))
        }

        out[period] = calc(avgGain, avgLoss)
        for (i in (period + 1) until closes.size) {
            val diff = closes[i] - closes[i - 1]
            val gain = if (diff > 0) diff else 0.0
            val loss = if (diff < 0) -diff else 0.0
            avgGain = (avgGain * (period - 1) + gain) / period
            avgLoss = (avgLoss * (period - 1) + loss) / period
            out[i] = calc(avgGain, avgLoss)
        }
        return out
    }

    fun wilderAtr(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray, period: Int = 14): DoubleArray {
        val n = closes.size
        val out = DoubleArray(n) { Double.NaN }
        if (n <= period) return out
        val tr = DoubleArray(n)
        tr[0] = highs[0] - lows[0]
        for (i in 1 until n) {
            tr[i] = max(
                highs[i] - lows[i],
                max(abs(highs[i] - closes[i - 1]), abs(lows[i] - closes[i - 1])),
            )
        }
        var sum = 0.0
        for (i in 1..period) sum += tr[i]
        var atrVal = sum / period
        out[period] = atrVal
        for (i in (period + 1) until n) {
            atrVal = (atrVal * (period - 1) + tr[i]) / period
            out[i] = atrVal
        }
        return out
    }

    fun checkDailyRegime(dailyCandles: List<Candle>, label: String): Pair<Boolean, String> {
        if (dailyCandles.size < 30) {
            return false to "$label 1D data insufficient (${dailyCandles.size} bars)"
        }
        val closes = DoubleArray(dailyCandles.size) { dailyCandles[it].close }
        val e28 = ema(closes, 28)
        val cNow = closes.last()
        val eNow = e28.last()
        val ePrev = e28[e28.size - 2]
        if (!cNow.isFinite() || !eNow.isFinite() || !ePrev.isFinite()) {
            return false to "$label regime data invalid"
        }
        val ok = cNow > eNow && eNow > ePrev
        val slope = if (eNow > ePrev) "rising" else "falling"
        return ok to "$label 1D ${formatPrice(cNow)} vs EMA28 ${formatPrice(eNow)} ($slope)"
    }

    fun evaluate(
        candles: List<Candle>,
        dailyRegimeCandles: List<Candle>?,
        regimeLabel: String,
        assetType: String,
    ): StrategyAssessment? {
        if (candles.size < 35) return null
        val n = candles.size
        val highs = DoubleArray(n) { candles[it].high }
        val lows = DoubleArray(n) { candles[it].low }
        val closes = DoubleArray(n) { candles[it].close }
        val vols = DoubleArray(n) { candles[it].volume }

        val e7 = ema(closes, 7)
        val e14 = ema(closes, 14)
        val e28 = ema(closes, 28)
        val rsi = wilderRsi(closes, 14)
        val atr = wilderAtr(highs, lows, closes, 14)

        var high20 = Double.NEGATIVE_INFINITY
        var volSum = 0.0
        for (i in (n - 21) until (n - 1)) {
            if (highs[i] > high20) high20 = highs[i]
            volSum += vols[i]
        }
        val vol20 = volSum / 20.0

        val cNow = closes[n - 1]
        val cPrev = closes[n - 2]
        val vNow = vols[n - 1]
        val e7Now = e7[n - 1]
        val e14Now = e14[n - 1]
        val e28Now = e28[n - 1]
        val rsiNow = rsi[n - 1]
        val atrNow = atr[n - 1]

        if (!cNow.isFinite() || !e7Now.isFinite() || !e14Now.isFinite() || !e28Now.isFinite() || !rsiNow.isFinite() || !atrNow.isFinite()) {
            return null
        }

        val volRatio = if (vol20 > 0.0) vNow / vol20 else 0.0
        val changePct = if (cPrev > 0.0) ((cNow - cPrev) / cPrev) * 100.0 else 0.0

        val (regimeOk, regimeDetail) = if (dailyRegimeCandles != null && dailyRegimeCandles.size >= 30) {
            checkDailyRegime(dailyRegimeCandles, regimeLabel)
        } else {
            false to "$regimeLabel 1D regime data unavailable"
        }

        val emasAligned = e7Now > e14Now && e14Now > e28Now
        val priceAboveEmas = cNow > e7Now && cNow > e14Now && cNow > e28Now
        val rsiMax = if (assetType.equals("stock", true)) 70.0 else 75.0
        val rsiOk = rsiNow in 50.0..rsiMax
        val breakoutOk = cNow > high20
        val volumeOk = volRatio >= 1.5

        val rules = listOf(
            StrategyRuleCheck(
                name = "Daily Regime Filter",
                detail = regimeDetail,
                passed = regimeOk,
                weight = 20,
            ),
            StrategyRuleCheck(
                name = "EMA Stack (7 > 14 > 28)",
                detail = "${formatPrice(e7Now)} / ${formatPrice(e14Now)} / ${formatPrice(e28Now)}",
                passed = emasAligned,
                weight = 20,
            ),
            StrategyRuleCheck(
                name = "Price Above All EMAs",
                detail = "Close ${formatPrice(cNow)} vs EMA7 ${formatPrice(e7Now)}",
                passed = priceAboveEmas,
                weight = 15,
            ),
            StrategyRuleCheck(
                name = "RSI 14 Momentum (50–${rsiMax.toInt()})",
                detail = String.format(Locale.US, "RSI %.1f", rsiNow),
                passed = rsiOk,
                weight = 15,
            ),
            StrategyRuleCheck(
                name = "20-Bar High Breakout",
                detail = "Close ${formatPrice(cNow)} vs High20 ${formatPrice(high20)}",
                passed = breakoutOk,
                weight = 15,
            ),
            StrategyRuleCheck(
                name = "Breakout Volume (≥1.5×)",
                detail = String.format(Locale.US, "%.2fx 20-bar avg", volRatio),
                passed = volumeOk,
                weight = 15,
            ),
        )

        val totalWeight = rules.sumOf { it.weight }.coerceAtLeast(1)
        val passedWeight = rules.filter { it.passed }.sumOf { it.weight }
        val scorePct = ((passedWeight * 100.0) / totalWeight).roundToInt().coerceIn(0, 100)

        val statusLabel = when {
            scorePct == 100 -> "TIER 1 READY"
            !regimeOk -> "BEARISH REGIME"
            scorePct >= 70 -> "BUILDING"
            scorePct >= 40 -> "WATCHING"
            else -> "WEAK"
        }

        return StrategyAssessment(
            scorePercent = scorePct,
            statusLabel = statusLabel,
            rules = rules,
            ema7Series = e7,
            ema14Series = e14,
            ema28Series = e28,
            high20 = high20,
            ema7 = e7Now,
            ema14 = e14Now,
            ema28 = e28Now,
            rsi14 = rsiNow,
            atr14 = atrNow,
            volumeRatio = volRatio,
            latestClose = cNow,
            changePercent = changePct,
        )
    }
}
