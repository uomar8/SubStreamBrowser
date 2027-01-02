package com.substream.browser.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuGuardPolicyTest {

    private val fp1 = GpuGuardPolicy.buildFingerprint(147, "os/v1", "gemma-2b")
    private val fp2 = GpuGuardPolicy.buildFingerprint(148, "os/v1", "gemma-2b")
    private val dayMs = 24L * 60L * 60L * 1000L

    @Test
    fun initStrikes_moveCleanToProbationThenCpuFallbackWithTtl() {
        val r0 = GpuGuardPolicy.GuardRecord(fingerprint = fp1, inFlightStage = GpuGuardPolicy.Stage.INIT)
        val r1 = GpuGuardPolicy.reconcileOnStart(r0, fp1, nowMs = 1_000L)
        assertEquals(GpuGuardPolicy.State.PROBATION, r1.state)
        assertTrue(GpuGuardPolicy.shouldAllowGpu(r1))

        val r2 = GpuGuardPolicy.reconcileOnStart(r1.copy(inFlightStage = GpuGuardPolicy.Stage.INIT), fp1, nowMs = 2_000L)
        assertEquals(GpuGuardPolicy.State.CPU_FALLBACK, r2.state)
        assertFalse(GpuGuardPolicy.shouldAllowGpu(r2))
        assertEquals(2_000L + 7L * dayMs, r2.retryAfterMs)

        // After 7d TTL expires -> CANARY
        val r3 = GpuGuardPolicy.reconcileOnStart(r2, fp1, nowMs = 2_000L + 7L * dayMs + 1L)
        assertEquals(GpuGuardPolicy.State.CANARY, r3.state)
        assertTrue(GpuGuardPolicy.shouldAllowGpu(r3))
    }

    @Test
    fun fingerprintChange_resetsFallbackImmediatelyToClean() {
        val fb = GpuGuardPolicy.GuardRecord(
            state = GpuGuardPolicy.State.CPU_FALLBACK,
            fingerprint = fp1,
            initStrikes = 2,
            retryAfterMs = 999_999_999L,
        )
        val reset = GpuGuardPolicy.reconcileOnStart(fb, fp2, nowMs = 5_000L)
        assertEquals(GpuGuardPolicy.State.CLEAN, reset.state)
        assertEquals(0, reset.initStrikes)
        assertTrue(GpuGuardPolicy.shouldAllowGpu(reset))
    }

    @Test
    fun serializeAndDecode_roundTrips_and_detectsEveryPrefixTruncation() {
        val orig = GpuGuardPolicy.GuardRecord(
            state = GpuGuardPolicy.State.PROBATION,
            fingerprint = fp1,
            inFlightStage = GpuGuardPolicy.Stage.COMPILE,
            initStrikes = 1,
            decodeStrikes = 2,
            lastCrashMs = 123456L,
            fallbackTier = 1,
            retryAfterMs = 987654L,
        )
        val encoded = GpuGuardPolicy.serialize(orig)
        val decoded = GpuGuardPolicy.decode(encoded)
        assertTrue(decoded is GpuGuardPolicy.DecodeResult.Ok)
        assertEquals(orig, (decoded as GpuGuardPolicy.DecodeResult.Ok).record)

        // Every prefix truncation must fail CRC/magic check and parse safely to CANARY.
        for (cut in 0 until encoded.length) {
            val truncated = encoded.substring(0, cut)
            assertTrue("cut=$cut should be Corrupt", GpuGuardPolicy.decode(truncated) is GpuGuardPolicy.DecodeResult.Corrupt)
            assertEquals(GpuGuardPolicy.State.CANARY, GpuGuardPolicy.parse(truncated).state)
        }
    }

    @Test
    fun backwardClockJump_reAnchorsTtl_and_forwardJumpDoesNotOverflow() {
        val baseTime = 1_750_000_000_000L
        val fb = GpuGuardPolicy.GuardRecord(
            state = GpuGuardPolicy.State.CPU_FALLBACK,
            fingerprint = fp1,
            initStrikes = 2,
            lastCrashMs = baseTime,
            fallbackTier = 1,
            retryAfterMs = baseTime + 7L * dayMs,
        )
        // Jump clock backwards 365 days (dead battery / pre-NTP).
        val skewedNow = baseTime - 365L * dayMs
        val reAnchored = GpuGuardPolicy.reconcileOnStart(fb, fp1, nowMs = skewedNow)
        assertEquals(GpuGuardPolicy.State.CPU_FALLBACK, reAnchored.state)
        assertEquals(skewedNow + 7L * dayMs, reAnchored.retryAfterMs)
        // 7d + 1s after skewedNow must transition to CANARY.
        val canary = GpuGuardPolicy.reconcileOnStart(reAnchored, fp1, nowMs = skewedNow + 7L * dayMs + 1_000L)
        assertEquals(GpuGuardPolicy.State.CANARY, canary.state)

        // Far-future clock jump near Long.MAX_VALUE must not overflow.
        val farFuture = GpuGuardPolicy.reconcileOnStart(fb, fp1, nowMs = Long.MAX_VALUE - 10L)
        assertEquals(GpuGuardPolicy.State.CANARY, farFuture.state)
        val afterFail = GpuGuardPolicy.recordStrike(farFuture, GpuGuardPolicy.Stage.INIT, nowMs = Long.MAX_VALUE - 10L)
        assertEquals(Long.MAX_VALUE, afterFail.retryAfterMs)
    }

    @Test
    fun canaryFailureLoop_capsAt90dTier() {
        var r = GpuGuardPolicy.GuardRecord(state = GpuGuardPolicy.State.CANARY, fingerprint = fp1, fallbackTier = 0)
        val expectedDays = listOf(7L, 30L, 90L, 90L, 90L)
        var now = 1_000_000L
        for (days in expectedDays) {
            r = GpuGuardPolicy.recordStrike(r.copy(state = GpuGuardPolicy.State.CANARY), GpuGuardPolicy.Stage.INIT, now)
            assertEquals(GpuGuardPolicy.State.CPU_FALLBACK, r.state)
            assertEquals(now + days * dayMs, r.retryAfterMs)
            now = r.retryAfterMs + 1L
        }
    }
}
