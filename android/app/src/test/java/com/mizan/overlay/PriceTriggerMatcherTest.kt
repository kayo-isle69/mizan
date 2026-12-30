package com.mizan.overlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceTriggerMatcherTest {

    @Test
    fun upAndDownTriggersMatchExactThresholds() {
        assertFalse(PriceTriggerMatcher.isHit("UP", 150.0, 149.99, 140.0))
        assertTrue(PriceTriggerMatcher.isHit("UP", 150.0, 150.0, 140.0))
        assertTrue(PriceTriggerMatcher.isHit("UP", 150.0, 153.2, 140.0))

        assertFalse(PriceTriggerMatcher.isHit("DOWN", 120.0, 120.01, 130.0))
        assertTrue(PriceTriggerMatcher.isHit("DOWN", 120.0, 120.0, 130.0))
        assertTrue(PriceTriggerMatcher.isHit("DOWN", 120.0, 117.5, 130.0))
    }

    @Test
    fun touchTriggerCrossesFromEitherSideOrWithinBand() {
        assertFalse(PriceTriggerMatcher.isHit("TOUCH", 100.0, 98.0, 95.0))
        assertTrue(PriceTriggerMatcher.isHit("TOUCH", 100.0, 99.90, 95.0))
        assertTrue(PriceTriggerMatcher.isHit("TOUCH", 100.0, 102.0, 95.0))

        assertFalse(PriceTriggerMatcher.isHit("TOUCH", 100.0, 102.0, 108.0))
        assertTrue(PriceTriggerMatcher.isHit("TOUCH", 100.0, 100.10, 108.0))
        assertTrue(PriceTriggerMatcher.isHit("TOUCH", 100.0, 97.0, 108.0))

        assertTrue(PriceTriggerMatcher.isHit("TOUCH", 100.0, 100.12, null))
        assertFalse(PriceTriggerMatcher.isHit("TOUCH", 100.0, 101.0, null))
    }

    @Test
    fun invalidValuesFailClosed() {
        assertFalse(PriceTriggerMatcher.isHit("UP", 100.0, Double.NaN, 90.0))
        assertFalse(PriceTriggerMatcher.isHit("DOWN", 0.0, 5.0, 10.0))
        assertFalse(PriceTriggerMatcher.isHit("INVALID", 100.0, 100.0, 90.0))
    }
}
