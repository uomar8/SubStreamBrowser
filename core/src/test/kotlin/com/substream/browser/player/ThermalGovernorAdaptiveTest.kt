package com.substream.browser.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalGovernorAdaptiveTest {

    @Test
    fun slowPhoneGetsHigherResumeFloorThanFastFlagship() {
        val fast = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = 0.4f,
            measuredRtf = 0.30,
            windowSec = 6.5,
            availRamMb = 3000L,
            maxBufferLeadSec = 90.0,
        )
        val slow = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = 0.4f,
            measuredRtf = 0.75,
            windowSec = 6.5,
            availRamMb = 3000L,
            maxBufferLeadSec = 90.0,
        )
        assertTrue(
            "Slow phone floor (${slow.sleepResumeFloorSec}) must exceed fast flagship floor (${fast.sleepResumeFloorSec})",
            slow.sleepResumeFloorSec > fast.sleepResumeFloorSec,
        )
        assertEquals(ThermalTier.COOL, fast.tier)
        assertTrue(fast.dualLineSrcEnabled)
    }

    @Test
    fun risingThermalSlopeShrinksLookaheadCeiling() {
        val steady = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = 0.70f,
            measuredRtf = 0.35,
            windowSec = 6.5,
            headroomSlopePerSec = 0.0,
            availRamMb = 3000L,
            maxBufferLeadSec = 90.0,
        )
        val heatingFast = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = 0.70f,
            measuredRtf = 0.35,
            windowSec = 6.5,
            headroomSlopePerSec = 0.015, // +0.30 in 20s -> ~20s to severe 1.0
            availRamMb = 3000L,
            maxBufferLeadSec = 90.0,
        )
        assertTrue(
            "Rising thermal slope (${heatingFast.lookaheadCeilingSec}) must tighten ceiling below steady (${steady.lookaheadCeilingSec})",
            heatingFast.lookaheadCeilingSec < steady.lookaheadCeilingSec,
        )
    }

    @Test
    fun criticalClampsToMinimumFloorAndDropsSrc() {
        val crit = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = 1.05f,
            thermalStatusCode = 3,
            measuredRtf = 0.90,
            windowSec = 6.5,
            availRamMb = 3000L,
            maxBufferLeadSec = 90.0,
        )
        assertEquals(ThermalTier.CRITICAL, crit.tier)
        assertEquals(crit.sleepResumeFloorSec, crit.lookaheadCeilingSec, 0.001)
        assertFalse(crit.dualLineSrcEnabled)
        assertTrue(crit.allowOverflowFallback)
    }
}
