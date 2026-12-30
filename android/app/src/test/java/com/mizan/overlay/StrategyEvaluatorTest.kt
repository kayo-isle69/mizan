package com.mizan.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyEvaluatorTest {

    private fun makeConsolidationCandles(count: Int = 50): MutableList<Candle> {
        val wave = doubleArrayOf(0.6, -0.45, 0.55, -0.40, 0.50, -0.35)
        val list = mutableListOf<Candle>()
        var c = 100.0
        for (i in 0 until count) {
            if (i > 0) c += wave[i % wave.size]
            list.add(
                Candle(
                    timeMs = 1_700_000_000_000L + i * 14_400_000L,
                    open = c - 0.1,
                    high = c + 0.45,
                    low = c - 0.45,
                    close = c,
                    volume = 1000.0,
                ),
            )
        }
        return list
    }

    @Test
    fun breakoutWithVolumeScores100Percent() {
        val candles = makeConsolidationCandles(50)
        val high20 = candles.takeLast(20).maxOf { it.high }
        candles.add(
            Candle(
                timeMs = candles.last().timeMs + 14_400_000L,
                open = high20 - 0.1,
                high = high20 + 0.7,
                low = high20 - 0.2,
                close = high20 + 0.45,
                volume = 1800.0,
            ),
        )

        val assessment = StrategyEvaluator.evaluate(
            candles = candles,
            dailyRegimeCandles = candles,
            regimeLabel = "XAUT",
            assetType = "gold",
        )

        assertNotNull(assessment)
        assertEquals(100, assessment!!.scorePercent)
        assertEquals("TIER 1 READY", assessment.statusLabel)
        assertTrue(assessment.rules.all { it.passed })
    }

    @Test
    fun downtrendScoresLowAndBearishRegime() {
        val down = (0 until 50).map { i ->
            val c = 200.0 - i * 0.8
            Candle(
                timeMs = 1_700_000_000_000L + i * 86_400_000L,
                open = c + 0.2,
                high = c + 0.5,
                low = c - 0.5,
                close = c,
                volume = 900.0,
            )
        }

        val assessment = StrategyEvaluator.evaluate(
            candles = down,
            dailyRegimeCandles = down,
            regimeLabel = "SPY",
            assetType = "stock",
        )

        assertNotNull(assessment)
        assertEquals(0, assessment!!.scorePercent)
        assertEquals("BEARISH REGIME", assessment.statusLabel)
        assertFalse(assessment.rules.first().passed)
    }

    @Test
    fun missingDailyRegimeFailsClosedWithoutSubstitutingChartCandles() {
        val candles = makeConsolidationCandles(50)
        val assessment = StrategyEvaluator.evaluate(
            candles = candles,
            dailyRegimeCandles = emptyList(),
            regimeLabel = "BTC",
            assetType = "crypto",
        )
        assertNotNull(assessment)
        assertFalse(assessment!!.rules.first().passed)
        assertTrue(assessment.rules.first().detail.contains("unavailable"))
    }
}
