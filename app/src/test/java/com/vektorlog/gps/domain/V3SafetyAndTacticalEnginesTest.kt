package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.CoordinateFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class V3SafetyAndTacticalEnginesTest {

    @Test
    fun tacticalGridEngine_utmMgrsAndPlusCodeRoundTripAccuracy() {
        // Riga, Latvia (56.9496°N, 24.1052°E) -> UTM Zone 35V, MGRS starts with "35V"
        val utmRiga = TacticalGridEngine.toUtm(56.9496, 24.1052)
        assertNotNull(utmRiga)
        assertEquals(35, utmRiga!!.zoneNumber)
        assertEquals('V', utmRiga.zoneLetter)
        val mgrsRiga = TacticalGridEngine.toMgrs(56.9496, 24.1052, 5)
        assertTrue("Expected 35V prefix, got $mgrsRiga", mgrsRiga.startsWith("35V "))

        // Norway special zone exception (Bergen ~60.39°N, 5.32°E -> Zone 32V instead of 31V)
        val utmBergen = TacticalGridEngine.toUtm(60.3913, 5.3221)
        assertNotNull(utmBergen)
        assertEquals(32, utmBergen!!.zoneNumber)

        // Polar latitude (>84°N) safely returns null for UTM and UPS fallback for MGRS
        assertNull(TacticalGridEngine.toUtm(88.0, 10.0))
        assertTrue(TacticalGridEngine.toMgrs(88.0, 10.0).startsWith("UPS"))

        // Open Location Code (Plus Code) 11-char round-trip within < 5 meters across 4 hemispheres
        val testCoords = listOf(
            56.9496 to 24.1052,    // Riga
            47.365590 to 8.524997, // Zurich (known OLC ref: 8FVC9G8F+6X)
            -33.8688 to 151.2093,  // Sydney
            37.7749 to -122.4194   // San Francisco
        )
        for ((lat, lon) in testCoords) {
            val code = TacticalGridEngine.encodePlusCode(lat, lon, 11)
            assertEquals('+', code[8])
            val decoded = TacticalGridEngine.decodePlusCode(code)
            assertNotNull("Failed to decode $code", decoded)
            val errM = GeoMath.distanceMeters(lat, lon, decoded!!.latitude, decoded.longitude)
            assertTrue("Plus Code round-trip error too high ($errM m) for $code", errM < 5.0)
        }

        // Verify GeoMath.formatCoordinate supports MGRS and PLUS_CODE
        assertTrue(GeoMath.formatCoordinate(56.9496, 24.1052, CoordinateFormat.MGRS).startsWith("35V"))
        assertTrue(GeoMath.formatCoordinate(56.9496, 24.1052, CoordinateFormat.PLUS_CODE).contains("+"))
    }

    @Test
    fun crashFallDetectionEngine_triggersOnImpactPlusImmobilityAndCancelsOnMotion() {
        val engine = CrashFallDetectionEngine(countdownDurationSec = 30)
        val g = CrashFallDetectionEngine.GRAVITY_MPS2
        var t = 1_730_000_000_000L

        // Normal walking: ~1.1g -> stays MONITORING
        val calm = engine.onAccelerometerSample(0f, 0f, 1.05f * g, t)
        assertEquals(CrashDetectorPhase.MONITORING, calm.phase)

        // Scenario A: False positive — dropped phone (3.8g) but user immediately picks it up & moves
        t += 1_000L
        val impact1 = engine.onAccelerometerSample(3.8f * g, 0f, 0f, t)
        assertEquals(CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY, impact1.phase)
        // After 2s settling, active motion samples (1.7g) cancel false alarm
        for (k in 1..6) {
            t += 500L
            engine.onAccelerometerSample(0f, 1.75f * g, 0f, t)
        }
        assertEquals(CrashDetectorPhase.MONITORING, engine.currentState(t).phase)

        // Scenario B: Genuine fall — free-fall (0.3g) -> impact (3.5g) -> 10.5s motionless (~1.0g) -> countdown -> SOS
        t += 2_000L
        engine.onAccelerometerSample(0f, 0f, 0.3f * g, t)
        t += 300L
        val impact2 = engine.onAccelerometerSample(0f, 3.5f * g, 0f, t)
        assertEquals(CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY, impact2.phase)
        assertTrue(impact2.hadFreeFallBeforeImpact)

        for (sec in 1..11) {
            t += 1_000L
            engine.onAccelerometerSample(0f, 0f, 1.01f * g, t)
        }
        val countdown = engine.currentState(t)
        assertEquals(CrashDetectorPhase.ALERT_COUNTDOWN, countdown.phase)
        assertTrue(countdown.countdownRemainingSec in 28..30)

        // Advance 31 seconds -> SOS triggered
        val sos = engine.onTick(t + 31_000L)
        assertEquals(CrashDetectorPhase.SOS_TRIGGERED, sos.phase)

        // Manual cancel resets cleanly
        assertEquals(CrashDetectorPhase.MONITORING, engine.cancelAlert().phase)
    }

    @Test
    fun safetyBeaconEngine_deadManSwitchSosPayloadAndMorseCadence() {
        val now = 1_730_000_000_000L
        val deadline = now + 10 * 60_000L
        val ok = SafetyBeaconEngine.evaluateDeadManSwitch(30, deadline, now, false)
        assertTrue(ok.enabled)
        assertFalse(ok.isOverdue)
        assertFalse(ok.isWarningWindow)
        assertEquals(600L, ok.remainingSeconds)

        // 3 minutes remaining -> warning window
        val warn = SafetyBeaconEngine.evaluateDeadManSwitch(30, deadline, deadline - 180_000L, false)
        assertTrue(warn.isWarningWindow)
        assertFalse(warn.isOverdue)

        // Past deadline -> overdue
        val overdue = SafetyBeaconEngine.evaluateDeadManSwitch(30, deadline, deadline + 1_000L, false)
        assertTrue(overdue.isOverdue)
        assertEquals(0L, overdue.remainingSeconds)

        // SOS message contains MGRS, Plus Code, DMS, GPS, Map URL
        val msg = SafetyBeaconEngine.buildSosDispatchMessage(
            latitude = 56.9496, longitude = 24.1052, altitudeM = 45.0,
            accuracyM = 5f, speedMps = 1.5f, bearingDeg = 90f,
            batteryPercent = 42, timestampMs = now, reasonLabel = "Test", contactName = "Janis"
        )
        assertTrue(msg.contains("MGRS: 35V"))
        assertTrue(msg.contains("Plus Code:"))
        assertTrue(msg.contains("Batt: 42%"))
        assertTrue(msg.contains("maps.google.com"))

        // Morse SOS has exactly 9 lit pulses (3 dots + 3 dashes + 3 dots)
        val morse = SafetyBeaconEngine.morseSosPattern(200L)
        assertEquals(9, morse.count { it.lightOn })
        assertEquals(3, morse.count { it.lightOn && it.durationMs == 600L })
    }

    @Test
    fun magneticDeclinationManualBarometerAndReverseTrack() {
        // WMM2025 degree-3 spherical harmonic validation across Northern & Southern hemispheres
        val rigaDecl = MagneticDeclinationEngine.estimateDeclinationDeg(56.95, 24.10)
        assertTrue("Expected Riga declination ~+9.3°E, got $rigaDecl", rigaDecl in 7.0f..12.0f)
        val nycDecl = MagneticDeclinationEngine.estimateDeclinationDeg(40.71, -74.00)
        assertTrue("Expected NYC declination negative West, got $nycDecl", nycDecl in -16.0f..-7.0f)
        val seattleDecl = MagneticDeclinationEngine.estimateDeclinationDeg(47.60, -122.33)
        assertTrue("Expected Seattle declination ~+15°E, got $seattleDecl", seattleDecl in 12.0f..19.0f)
        val capeTownDecl = MagneticDeclinationEngine.estimateDeclinationDeg(-33.92, 18.42)
        assertTrue("Expected Cape Town declination ~-25°W, got $capeTownDecl", capeTownDecl in -29.0f..-21.0f)
        assertEquals(0f, MagneticDeclinationEngine.estimateDeclinationDeg(Double.NaN, 24.0), 0.001f)
        val magBrg = MagneticDeclinationEngine.trueToMagneticBearing(90f, 8f)
        assertEquals(82f, magBrg, 0.01f)

        // Manual barometer calibration locks QNH immediately to known elevation
        val baro = BarometerAltitudeEngine()
        val p0 = baro.calibrateKnownAltitudeManual(pressureHpa = 954.6f, knownAltitudeM = 500.0)
        assertTrue("Expected sea-level QNH near 1013 hPa, got $p0", abs(p0 - 1013.25f) < 3.0f)
        assertEquals(500.0, baro.pressureToAltitudeM(954.6f), 1.5)

        // Reversed track reverses spatial coordinates & flips bearings while maintaining monotonic timestamps
        val pts = (0 until 6).map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = 1_730_000_000_000L + i * 5_000L,
                latitude = 56.95 + i * 0.001,
                longitude = 24.10,
                bearingDeg = 0f,
                gradePercent = 5f
            )
        }
        val rev = TrackEditorEngine.reverseTrackPoints(pts, targetTrackId = 2L)
        assertEquals(6, rev.size)
        assertEquals(pts.last().latitude, rev.first().latitude, 1e-6)
        assertEquals(pts.first().latitude, rev.last().latitude, 1e-6)
        assertEquals(180f, rev.first().bearingDeg, 0.01f)
        assertEquals(-5f, rev.first().gradePercent, 0.01f)
        for (i in 1 until rev.size) {
            assertTrue("Reversed timestamps must be strictly increasing", rev[i].timestampMs > rev[i - 1].timestampMs)
        }
    }
}
