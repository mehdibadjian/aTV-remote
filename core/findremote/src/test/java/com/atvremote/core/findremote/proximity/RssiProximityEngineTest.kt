package com.atvremote.core.findremote.proximity

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RssiProximityEngineTest {

    @Test
    fun `initial evaluate returns Searching with null metrics`() {
        val engine = RssiProximityEngine(nowMs = { 1_000L })

        val reading = engine.evaluate()

        assertEquals(ProximityZone.Searching, reading.zone)
        assertNull(reading.smoothedRssi)
        assertEquals(0f, reading.normalizedStrength)
        assertEquals(ProximityTrend.Steady, reading.trend)
        assertNull(reading.hapticIntervalMs)
        assertNull(reading.lastSeenAgeMs)
        assertEquals("Searching…", reading.signalLabel)
    }

    @Test
    fun `median-of-3 suppresses single-packet multipath outlier`() {
        var now = 0L
        val engine = RssiProximityEngine(nowMs = { now })

        engine.recordSample(-60, now)
        now += 300L
        engine.recordSample(-60, now)
        now += 300L
        val reading = engine.recordSample(-110, now)

        assertEquals(-60f, reading.smoothedRssi)
        assertEquals(ProximityZone.Near, reading.zone)
    }

    @Test
    fun `EMA smoothing applies alpha 0_30 after median filtering`() {
        var now = 0L
        val engine = RssiProximityEngine(nowMs = { now })

        // Prime median window with steady -70 dBm.
        engine.recordSample(-70, now)
        now += 100L
        engine.recordSample(-70, now)
        now += 100L
        val baseline = engine.recordSample(-70, now)
        assertEquals(-70f, baseline.smoothedRssi)

        // Introduce -50 dBm: first sample stays at median -70, second becomes median -50.
        now += 100L
        val firstStep = engine.recordSample(-50, now)
        assertEquals(-70f, firstStep.smoothedRssi)

        now += 100L
        val secondStep = engine.recordSample(-50, now)
        // Expected EMA: 0.30 * (-50) + 0.70 * (-70) = -64.0
        assertTrue(abs((secondStep.smoothedRssi ?: 0f) - (-64f)) < 0.001f)
    }

    @Test
    fun `normalizedStrength maps linearly from -92 to -38 dBm and clamps`() {
        var now = 0L
        val engine = RssiProximityEngine(nowMs = { now })

        val belowMin = engine.recordSample(-105, now)
        assertEquals(0f, belowMin.normalizedStrength)

        engine.reset()
        now += 100L
        val atMin = engine.recordSample(-92, now)
        assertEquals(0f, atMin.normalizedStrength)

        engine.reset()
        now += 100L
        val midpoint = engine.recordSample(-65, now)
        assertTrue(abs(midpoint.normalizedStrength - 0.5f) < 0.001f)

        engine.reset()
        now += 100L
        val atMax = engine.recordSample(-38, now)
        assertEquals(1f, atMax.normalizedStrength)

        engine.reset()
        now += 100L
        val aboveMax = engine.recordSample(-20, now)
        assertEquals(1f, aboveMax.normalizedStrength)
    }

    @Test
    fun `zone labels and haptic intervals match specification`() {
        val engine = RssiProximityEngine(nowMs = { 0L })

        val here = engine.recordSample(-42, 0L)
        assertEquals(ProximityZone.Here, here.zone)
        assertEquals(180L, here.hapticIntervalMs)
        assertEquals("Right here", here.signalLabel)

        engine.reset()
        val veryClose = engine.recordSample(-52, 0L)
        assertEquals(ProximityZone.VeryClose, veryClose.zone)
        assertEquals(340L, veryClose.hapticIntervalMs)
        assertEquals("Very close", veryClose.signalLabel)

        engine.reset()
        val near = engine.recordSample(-65, 0L)
        assertEquals(ProximityZone.Near, near.zone)
        assertEquals(620L, near.hapticIntervalMs)
        assertEquals("Near", near.signalLabel)

        engine.reset()
        val far = engine.recordSample(-80, 0L)
        assertEquals(ProximityZone.Far, far.zone)
        assertEquals(1150L, far.hapticIntervalMs)
        assertEquals("Far", far.signalLabel)
    }

    @Test
    fun `hysteresis prevents flickering across zone boundaries on small dips`() {
        var now = 0L
        val engine = RssiProximityEngine(nowMs = { now })

        // Enter Here at -45 dBm.
        assertEquals(ProximityZone.Here, engine.recordSample(-45, now).zone)

        // Move slightly below -46 dBm entry threshold, but above -48.5 dBm exit threshold.
        repeat(6) {
            now += 200L
            engine.recordSample(-48, now)
        }
        val stillHere = engine.evaluate(now)
        assertEquals(ProximityZone.Here, stillHere.zone)

        // Drop well past -48.5 dBm exit threshold -> should transition to VeryClose.
        repeat(6) {
            now += 200L
            engine.recordSample(-51, now)
        }
        val movedToVeryClose = engine.evaluate(now)
        assertEquals(ProximityZone.VeryClose, movedToVeryClose.zone)

        // Climb to -47 dBm (above exit threshold -48.5, below entry threshold -46) -> stays VeryClose.
        repeat(10) {
            now += 200L
            engine.recordSample(-47, now)
        }
        assertEquals(ProximityZone.VeryClose, engine.evaluate(now).zone)

        // Climb to -44 dBm -> re-enters Here.
        repeat(10) {
            now += 200L
            engine.recordSample(-44, now)
        }
        assertEquals(ProximityZone.Here, engine.evaluate(now).zone)
    }

    @Test
    fun `trend detects GettingCloser MovingAway and Steady accurately`() {
        var now = 0L
        val engine = RssiProximityEngine(nowMs = { now })

        // First 4 samples around -75 dBm.
        repeat(4) {
            now += 300L
            engine.recordSample(-75, now)
        }
        assertEquals(ProximityTrend.Steady, engine.evaluate(now).trend)

        // Next 4+ samples stepping closer around -62 dBm (delta > +2.5 dB).
        repeat(5) {
            now += 300L
            engine.recordSample(-62, now)
        }
        assertEquals(ProximityTrend.GettingCloser, engine.evaluate(now).trend)

        // Stabilize at -62 dBm for 8 samples -> Steady.
        repeat(8) {
            now += 300L
            engine.recordSample(-62, now)
        }
        assertEquals(ProximityTrend.Steady, engine.evaluate(now).trend)

        // Step further away to -76 dBm -> MovingAway.
        repeat(5) {
            now += 300L
            engine.recordSample(-76, now)
        }
        assertEquals(ProximityTrend.MovingAway, engine.evaluate(now).trend)
    }

    @Test
    fun `signal decays to Searching after 5 seconds and recovers cleanly on new sample`() {
        var now = 1_000L
        val engine = RssiProximityEngine(nowMs = { now })

        engine.recordSample(-42, now)

        val stillFresh = engine.evaluate(timestampMs = 6_000L)
        assertEquals(ProximityZone.Here, stillFresh.zone)
        assertEquals(5_000L, stillFresh.lastSeenAgeMs)

        val stale = engine.evaluate(timestampMs = 6_001L)
        assertEquals(ProximityZone.Searching, stale.zone)
        assertNull(stale.smoothedRssi)
        assertEquals(0f, stale.normalizedStrength)
        assertNull(stale.hapticIntervalMs)
        assertEquals(ProximityTrend.Steady, stale.trend)
        assertEquals(5_001L, stale.lastSeenAgeMs)
        assertEquals("Searching…", stale.signalLabel)

        // After stale timeout, new sample starts fresh without lingering old -42 EMA state.
        val recovered = engine.recordSample(-81, timestampMs = 7_000L)
        assertEquals(ProximityZone.Far, recovered.zone)
        assertEquals(-81f, recovered.smoothedRssi)
        assertEquals(0L, recovered.lastSeenAgeMs)
    }

    @Test
    fun `reset clears all buffered history`() {
        val engine = RssiProximityEngine(nowMs = { 500L })
        repeat(8) { index ->
            engine.recordSample(-45, 500L + index * 200L)
        }

        engine.reset()
        val reading = engine.evaluate(2_000L)

        assertEquals(ProximityZone.Searching, reading.zone)
        assertNull(reading.smoothedRssi)
        assertEquals(0f, reading.normalizedStrength)
        assertNull(reading.hapticIntervalMs)
        assertNull(reading.lastSeenAgeMs)
    }
}
