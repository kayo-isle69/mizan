package com.mizan.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfitCalculatorTest {

    @Test
    fun `default 0_1 percent buy plus 0_1 percent sell guarantees exact target USDT profit`() {
        val res = ProfitCalculator.calculate(
            entryPrice = 100.0,
            investedUsd = 100.0,
            desiredProfit = 1.0,
            mode = ProfitTargetMode.USDT,
            buyFeePct = 0.1,
            sellFeePct = 0.1,
        )
        assertNotNull(res)
        res!!

        // Exact compounding: 100 * (101 / 100) / (0.999 * 0.999) = 101.2023034...
        assertEquals(101.2023034, res.targetSellPrice, 1e-6)
        assertEquals(0.2, res.totalFeePctDisplay, 1e-9)

        // Forward verification: buying with 100 USDT (0.1% fee deducted from qty)
        // and selling at targetSellPrice (0.1% fee deducted from proceeds)
        // MUST yield exact +$1.000000 net profit, never $0.999.
        val qty = (100.0 / 100.0) * (1.0 - 0.001)
        val gross = qty * res.targetSellPrice
        val netProceeds = gross * (1.0 - 0.001)
        val actualNetProfit = netProceeds - 100.0
        assertEquals(1.0, actualNetProfit, 1e-9)
        assertEquals(1.0, res.netProfitUsd, 1e-9)
        assertEquals(1.0, res.netProfitPct, 1e-9)
        assertTrue(res.targetSellPrice > 101.0)
        assertTrue(res.breakevenPrice > 100.0)
    }

    @Test
    fun `user example around 112 with 0_2 percent round-trip fee returns exact 1 dollar net`() {
        val res = ProfitCalculator.calculate(
            entryPrice = 111.0,
            investedUsd = 111.0,
            desiredProfit = 1.0,
            mode = ProfitTargetMode.USDT,
        )
        assertNotNull(res)
        res!!
        // Naive fee-ignoring price would be 112.00; fee-aware target must be > 112.22
        assertTrue(res.targetSellPrice > 112.22)
        assertEquals(1.0, res.netProfitUsd, 1e-9)
        assertEquals(112.0, res.netProceedsUsd, 1e-9)
    }

    @Test
    fun `percent mode matches equivalent USDT mode`() {
        val byUsd = ProfitCalculator.calculate(
            entryPrice = 3500.0,
            investedUsd = 500.0,
            desiredProfit = 25.0,
            mode = ProfitTargetMode.USDT,
            buyFeePct = 0.1,
            sellFeePct = 0.1,
        )!!
        val byPct = ProfitCalculator.calculate(
            entryPrice = 3500.0,
            investedUsd = 500.0,
            desiredProfit = 5.0, // 5% of $500 = $25
            mode = ProfitTargetMode.PERCENT,
            buyFeePct = 0.1,
            sellFeePct = 0.1,
        )!!

        assertEquals(byUsd.targetSellPrice, byPct.targetSellPrice, 1e-9)
        assertEquals(byUsd.netProfitUsd, byPct.netProfitUsd, 1e-9)
        assertEquals(25.0, byPct.netProfitUsd, 1e-9)
        assertEquals(5.0, byPct.netProfitPct, 1e-9)
    }

    @Test
    fun `zero desired profit yields exact breakeven price`() {
        val res = ProfitCalculator.calculate(
            entryPrice = 200.0,
            investedUsd = 1000.0,
            desiredProfit = 0.0,
            mode = ProfitTargetMode.USDT,
            buyFeePct = 0.1,
            sellFeePct = 0.1,
        )!!
        assertEquals(res.breakevenPrice, res.targetSellPrice, 1e-9)
        assertEquals(0.0, res.netProfitUsd, 1e-9)
        assertEquals(1000.0, res.netProceedsUsd, 1e-9)
    }

    @Test
    fun `zero fees equals simple ratio without markup`() {
        val res = ProfitCalculator.calculate(
            entryPrice = 50.0,
            investedUsd = 200.0,
            desiredProfit = 20.0,
            mode = ProfitTargetMode.USDT,
            buyFeePct = 0.0,
            sellFeePct = 0.0,
        )!!
        assertEquals(55.0, res.targetSellPrice, 1e-9)
        assertEquals(50.0, res.breakevenPrice, 1e-9)
        assertEquals(0.0, res.totalFeesUsd, 1e-9)
        assertEquals(10.0, res.priceChangePct, 1e-9)
    }

    @Test
    fun `asymmetric maker and taker fees work accurately`() {
        val res = ProfitCalculator.calculate(
            entryPrice = 0.0045,
            investedUsd = 250.0,
            desiredProfit = 15.0,
            mode = ProfitTargetMode.USDT,
            buyFeePct = 0.05,
            sellFeePct = 0.15,
        )!!
        assertEquals(15.0, res.netProfitUsd, 1e-9)
        assertEquals(0.20, res.totalFeePctDisplay, 1e-9)
        assertTrue(res.targetSellPrice > 0.0045)
    }

    @Test
    fun `formatted and parsed target price never shortchanges requested profit including micro coins`() {
        val cases = listOf(
            Triple(111.0, 111.0, 1.0),
            Triple(100.0, 100.0, 1.0),
            Triple(3590.50, 500.0, 12.50),
            Triple(0.000001, 100.0, 1.0), // micro-priced coin regression check
            Triple(0.0045, 250.0, 15.0),
        )
        for ((entry, invested, desired) in cases) {
            val res = ProfitCalculator.calculate(
                entryPrice = entry,
                investedUsd = invested,
                desiredProfit = desired,
                mode = ProfitTargetMode.USDT,
                buyFeePct = 0.1,
                sellFeePct = 0.1,
            )!!
            val formatted = ProfitCalculator.formatTargetPrice(res.targetSellPriceDecimal, withGrouping = false)
            val parsedTarget = formatted.toDouble()
            // Forward-verify selling at the formatted/parsed price yields AT LEAST the exact requested profit
            val qty = (invested / entry) * (1.0 - 0.001)
            val actualNetProfit = qty * parsedTarget * (1.0 - 0.001) - invested
            assertTrue(
                "Expected net profit >= $desired for entry=$entry, formatted=$formatted, got $actualNetProfit",
                actualNetProfit >= desired - 1e-12,
            )
        }
    }

    @Test
    fun `invalid or boundary inputs return null safely`() {
        assertNull(ProfitCalculator.calculate(0.0, 100.0, 5.0))
        assertNull(ProfitCalculator.calculate(-10.0, 100.0, 5.0))
        assertNull(ProfitCalculator.calculate(100.0, 0.0, 5.0))
        assertNull(ProfitCalculator.calculate(100.0, -50.0, 5.0))
        assertNull(ProfitCalculator.calculate(100.0, 100.0, -1.0))
        assertNull(ProfitCalculator.calculate(100.0, 100.0, 5.0, buyFeePct = -0.1))
        assertNull(ProfitCalculator.calculate(100.0, 100.0, 5.0, sellFeePct = 100.0))
        assertNull(ProfitCalculator.calculate(Double.NaN, 100.0, 5.0))
        assertNull(ProfitCalculator.calculate(100.0, Double.POSITIVE_INFINITY, 5.0))
    }
}
