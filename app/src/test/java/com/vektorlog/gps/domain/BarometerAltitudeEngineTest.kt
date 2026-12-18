package com.vektorlog.gps.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BarometerAltitudeEngineTest {

    @Test
    fun hypsometricFormulaAndCalibrationAreConsistent() {
        val engine = BarometerAltitudeEngine()
        assertEquals(0.0, engine.pressureToAltitudeM(1013.25f, 1013.25), 0.5)

        // Calibrate at 250m elevation where pressure is 990 hPa
        val p0 = engine.calibrateSeaLevelPressure(990f, 250.0)
        val reconstructed = engine.pressureToAltitudeM(990f, p0)
        assertEquals(250.0, reconstructed, 1.0)
    }

    @Test
    fun hysteresisIgnoresSmallVerticalNoiseAndCountsTrueClimb() {
        val altitudes = listOf(100.0, 101.0, 99.5, 100.8, 104.5, 110.0, 108.5, 105.0)
        val (gain, loss) = BarometerAltitudeEngine.computeGainLoss(altitudes, hysteresisM = 3.0)
        // Anchor 100 -> 104.5 (+4.5) -> 110.0 (+5.5) = 10.0 gain; 110.0 -> 105.0 (-5.0) = 5.0 loss
        assertEquals(10.0, gain, 0.01)
        assertEquals(5.0, loss, 0.01)
    }

    @Test
    fun stormWarningTriggersOnRapidPressureDrop() {
        val engine = BarometerAltitudeEngine()
        val t0 = 1_000_000L
        val tr1 = engine.recordPressureSample(t0, 1015.0f)
        assertFalse(tr1.stormWarning)

        // Drop 3.5 hPa in 1 hour -> clear storm front warning
        val tr2 = engine.recordPressureSample(t0 + 3_600_000L, 1011.5f)
        assertTrue(tr2.stormWarning)
        assertEquals(-3.5f, tr2.hpaPerHour, 0.05f)
    }
}
