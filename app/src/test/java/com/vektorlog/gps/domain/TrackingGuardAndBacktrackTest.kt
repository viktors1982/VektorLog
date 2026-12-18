package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.AppLanguage
import com.vektorlog.gps.util.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingGuardAndBacktrackTest {

    @Test
    fun trackingGuard_triggersAutoPauseAutoSplitAndLowBatterySafely() {
        val guard = TrackingGuardEngine()
        val t0 = 1_000_000L

        // Moving normally at 50% battery
        val e1 = guard.evaluate(
            timestampMs = t0, speedMps = 4.0f, batteryPercent = 50, isCharging = false,
            profile = TrackingProfile.BALANCED_SMART, baseIntervalMs = 5_000L,
            autoPauseEnabled = true, autoPauseSpeedMps = 0.5f, autoPauseDelaySec = 30,
            autoSplitGapMinutes = 20, lowBatteryGuardEnabled = true, lowBatterySaverPct = 20, lowBatteryStopPct = 10
        )
        assertFalse(e1.shouldAutoPause)
        assertFalse(e1.shouldAutoSplit)
        assertFalse(e1.shouldStopForCriticalBattery)

        // Stationary for 40 seconds -> Auto-Pause engages and interval throttles up
        guard.evaluate(t0 + 5_000L, 0.1f, 50, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        val paused = guard.evaluate(t0 + 40_000L, 0.0f, 50, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        assertTrue(paused.shouldAutoPause)
        assertTrue(paused.recommendedIntervalMs >= 15_000L)

        // Resume moving 25 minutes later -> Auto-Split fires!
        val split = guard.evaluate(t0 + 25 * 60_000L, 6.0f, 18, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        assertTrue(split.shouldAutoSplit)
        assertTrue(split.shouldDowngradeToBatterySaver)
        assertFalse(split.shouldStopForCriticalBattery)

        // Battery hits 9% unplugged -> critical safe stop
        val stop = guard.evaluate(t0 + 26 * 60_000L, 6.0f, 9, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        assertTrue(stop.shouldStopForCriticalBattery)

        // Battery 9% while CHARGING -> does NOT stop
        val chargingOk = guard.evaluate(t0 + 27 * 60_000L, 6.0f, 9, true, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        assertFalse(chargingOk.shouldStopForCriticalBattery)
    }

    @Test
    fun backtrackCalculator_computesBearingDistanceAndEta() {
        val g = BacktrackCalculator.calculate(
            currentLat = 56.9500, currentLon = 24.1000, currentAltM = 20.0,
            currentHeadingDeg = 90f, currentSpeedMps = 2.0f,
            targetName = "Parked Car", targetLat = 56.9590, targetLon = 24.1000, targetAltM = 35.0
        )
        assertEquals("N", g.cardinalDirection)
        assertEquals(-90f, g.relativeTurnDeg, 1.0f) // Facing East (90°), target is North (0°) -> turn left -90°
        assertTrue(g.distanceMeters in 950.0..1050.0)
        assertEquals(15.0, g.elevationDeltaMeters ?: 0.0, 0.1)
        assertTrue((g.estimatedEtaSeconds ?: 0L) in 450L..550L)
    }

    @Test
    fun formatUtilsAndLocaleTagParsing() {
        assertEquals("1.50 km", FormatUtils.formatDistance(1500.0, UnitSystem.METRIC))
        assertEquals("36.0 km/h", FormatUtils.formatSpeed(10f, UnitSystem.METRIC))
        assertEquals("01:05", FormatUtils.formatDuration(65_000L))
        assertEquals(AppLanguage.LATVIAN, AppLanguage.fromLanguageTag("lv-LV"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromLanguageTag("en-US"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguageTag(""))
    }
}
