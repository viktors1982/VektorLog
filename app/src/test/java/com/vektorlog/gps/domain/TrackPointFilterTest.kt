package com.vektorlog.gps.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPointFilterTest {

    @Test
    fun rejectsInvalidZeroAndPoorAccuracyFixes() {
        val filter = TrackPointFilter()
        val cfg = FilterConfig(maxAccuracyMeters = 30f)

        val zeroRes = filter.process(RawGpsFix(1000L, 0.0, 0.0, 10.0, 0f, 0f, 5f), cfg)
        assertEquals(FilterDecision.Rejected(RejectionReason.INVALID_COORDINATES), zeroRes)

        val poorRes = filter.process(RawGpsFix(2000L, 56.95, 24.10, 10.0, 1f, 0f, 85f), cfg)
        assertEquals(FilterDecision.Rejected(RejectionReason.POOR_ACCURACY), poorRes)
    }

    @Test
    fun rejectsTeleportationSpikeAndNonMonotonicTimestamps() {
        val filter = TrackPointFilter()
        val cfg = FilterConfig(maxAccuracyMeters = 50f, antiDriftEnabled = false)

        val first = filter.process(RawGpsFix(10_000L, 56.9496, 24.1052, 10.0, 5f, 0f, 6f), cfg)
        assertTrue(first is FilterDecision.Accepted)

        // Backwards timestamp
        val backTime = filter.process(RawGpsFix(9_000L, 56.9497, 24.1052, 10.0, 5f, 0f, 6f), cfg)
        assertEquals(FilterDecision.Rejected(RejectionReason.NON_MONOTONIC_TIME), backTime)

        // Teleport 50 km in 1 second
        val teleport = filter.process(RawGpsFix(11_000L, 57.4000, 24.1052, 10.0, 5f, 0f, 8f), cfg)
        assertEquals(FilterDecision.Rejected(RejectionReason.TELEPORT_SPIKE), teleport)
    }

    @Test
    fun antiDriftBlocksIndoorStationarySpiderweb() {
        val filter = TrackPointFilter()
        val cfg = FilterConfig(maxAccuracyMeters = 40f, antiDriftEnabled = true, stationarySpeedThresholdMps = 0.5f)

        val first = filter.process(RawGpsFix(1_000L, 56.94960, 24.10520, 10.0, 0f, 0f, 15f), cfg)
        assertTrue(first is FilterDecision.Accepted)

        // Jitter 5m with 0 m/s speed and 15m accuracy -> should be locked out as stationary drift
        val jitter = filter.process(RawGpsFix(6_000L, 56.94964, 24.10522, 10.0, 0.1f, 0f, 15f), cfg)
        assertEquals(FilterDecision.Rejected(RejectionReason.STATIONARY_DRIFT), jitter)

        // Genuine movement 40m away with 2.0 m/s speed -> accepted
        val moved = filter.process(RawGpsFix(20_000L, 56.95000, 24.10520, 10.0, 2.0f, 0f, 6f), cfg)
        assertTrue(moved is FilterDecision.Accepted)
    }

    @Test
    fun kalmanFilterSmoothsNoisyMeasurementTowardTrajectory() {
        val filter = TrackPointFilter()
        val cfg = FilterConfig(kalmanEnabled = true, antiDriftEnabled = false, maxAccuracyMeters = 50f)

        filter.process(RawGpsFix(1_000L, 56.9500, 24.1000, 10.0, 3f, 0f, 5f), cfg)
        val noisy = filter.process(RawGpsFix(2_000L, 56.9503, 24.1000, 10.0, 3f, 0f, 25f), cfg) as FilterDecision.Accepted

        // Kalman should pull the noisy 25m-accuracy measurement back between 56.9500 and 56.9503
        assertTrue("Expected smoothed lat inside (56.9500, 56.9503), got ${noisy.latitude}",
            noisy.latitude > 56.9500 && noisy.latitude < 56.9503)
    }
}
