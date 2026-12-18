package com.vektorlog.gps.domain

import kotlin.math.abs
import kotlin.math.pow

data class ElevationDelta(
    val fusedAltitudeM: Double,
    val gainAddedM: Double,
    val lossAddedM: Double,
    val gradePercent: Float
)

data class PressureTrend(
    val hpaPerHour: Float,
    val stormWarning: Boolean
)

/**
 * Fuses hardware barometer pressure (hPa) with GPS altitude using a GPS-calibrated
 * sea-level pressure anchor (P0), hysteresis elevation gain/loss filtering (preventing
 * noisy GPS vertical jitter from inflating climb stats), slope grade %, and storm trend detection.
 */
class BarometerAltitudeEngine(
    private val elevationHysteresisMeters: Double = 3.0
) {
    private var seaLevelPressureHpa: Double = 1013.25
    private var calibratedFromGps = false
    private var lastElevationAnchorM: Double? = null
    private var lastAltitudeM: Double? = null
    private val pressureHistory = ArrayDeque<Pair<Long, Float>>()

    @Synchronized
    fun reset() {
        seaLevelPressureHpa = 1013.25
        calibratedFromGps = false
        lastElevationAnchorM = null
        lastAltitudeM = null
        pressureHistory.clear()
    }

    @Synchronized
    fun seedFromLastAltitude(altitudeM: Double) {
        if (!altitudeM.isFinite()) return
        lastAltitudeM = altitudeM
        lastElevationAnchorM = altitudeM
    }

    /**
     * Standard International Atmosphere hypsometric formula:
     * altitude = 44330 * (1 - (P / P0)^(1 / 5.255))
     */
    @Synchronized
    fun pressureToAltitudeM(pressureHpa: Float, p0Hpa: Double = seaLevelPressureHpa): Double {
        if (!pressureHpa.isFinite() || pressureHpa <= 100f || p0Hpa <= 100.0) return 0.0
        return 44330.0 * (1.0 - (pressureHpa / p0Hpa).pow(1.0 / 5.255))
    }

    /**
     * Inverse hypsometric formula to solve sea-level pressure P0 given a known GPS altitude.
     */
    @Synchronized
    fun calibrateSeaLevelPressure(pressureHpa: Float, gpsAltitudeM: Double): Double {
        if (!pressureHpa.isFinite() || pressureHpa <= 100f || !gpsAltitudeM.isFinite()) {
            return seaLevelPressureHpa
        }
        val ratio = (1.0 - gpsAltitudeM / 44330.0).coerceIn(0.1, 1.5)
        val computedP0 = pressureHpa / ratio.pow(5.255)
        if (computedP0 in 870.0..1085.0) {
            seaLevelPressureHpa = if (!calibratedFromGps) {
                calibratedFromGps = true
                computedP0
            } else {
                // Slow complementary drift tracking (2% weight per good GPS vertical fix)
                seaLevelPressureHpa * 0.98 + computedP0 * 0.02
            }
        }
        return seaLevelPressureHpa
    }

    @Synchronized
    fun recordPressureSample(timestampMs: Long, pressureHpa: Float): PressureTrend {
        if (pressureHpa.isFinite() && pressureHpa in 300f..1100f) {
            val last = pressureHistory.lastOrNull()
            // Throttle samples to >= 15s spacing so 25Hz Android hardware sensors don't bloat memory
            if (last == null || timestampMs - last.first >= 15_000L) {
                pressureHistory.addLast(timestampMs to pressureHpa)
                val cutoff = timestampMs - 3 * 3_600_000L // keep 3-hour window
                while (pressureHistory.size > 2 && pressureHistory.first().first < cutoff) {
                    pressureHistory.removeFirst()
                }
            }
        }
        if (pressureHistory.size < 2) {
            return PressureTrend(0f, false)
        }
        val oldest = pressureHistory.first()
        val newest = pressureHistory.last()
        val dtHours = (newest.first - oldest.first) / 3_600_000.0
        if (dtHours < 0.08) { // need at least ~5 min span for meaningful rate
            return PressureTrend(0f, false)
        }
        val rate = ((newest.second - oldest.second) / dtHours).toFloat()
        // Rapid drop > 2.0 hPa/h is classic meteorological storm/front warning
        return PressureTrend(
            hpaPerHour = rate,
            stormWarning = rate <= -2.0f
        )
    }

    @Synchronized
    fun updateElevation(
        gpsAltitudeM: Double,
        verticalAccuracyM: Float?,
        pressureHpa: Float?,
        horizontalDistanceM: Double,
        useBarometerFusion: Boolean
    ): ElevationDelta {
        val fusedAlt = if (useBarometerFusion && pressureHpa != null && pressureHpa in 300f..1100f) {
            val goodVerticalFix = verticalAccuracyM == null || verticalAccuracyM <= 18f
            if (goodVerticalFix && gpsAltitudeM.isFinite() && gpsAltitudeM != 0.0) {
                calibrateSeaLevelPressure(pressureHpa, gpsAltitudeM)
            }
            pressureToAltitudeM(pressureHpa, seaLevelPressureHpa)
        } else {
            val prev = lastAltitudeM
            if (prev != null && gpsAltitudeM.isFinite()) {
                // Mild smoothing for raw GPS altitude noise
                prev * 0.35 + gpsAltitudeM * 0.65
            } else {
                gpsAltitudeM
            }
        }

        val prevAlt = lastAltitudeM
        val grade = if (prevAlt != null && horizontalDistanceM >= 5.0) {
            val rise = fusedAlt - prevAlt
            ((rise / horizontalDistanceM) * 100.0).toFloat().coerceIn(-45f, 45f)
        } else {
            0f
        }
        lastAltitudeM = fusedAlt

        val anchor = lastElevationAnchorM
        if (anchor == null) {
            lastElevationAnchorM = fusedAlt
            return ElevationDelta(fusedAlt, 0.0, 0.0, grade)
        }

        val diff = fusedAlt - anchor
        return if (abs(diff) >= elevationHysteresisMeters) {
            lastElevationAnchorM = fusedAlt
            if (diff > 0) {
                ElevationDelta(fusedAlt, gainAddedM = diff, lossAddedM = 0.0, gradePercent = grade)
            } else {
                ElevationDelta(fusedAlt, gainAddedM = 0.0, lossAddedM = abs(diff), gradePercent = grade)
            }
        } else {
            ElevationDelta(fusedAlt, 0.0, 0.0, grade)
        }
    }

    @Synchronized
    fun currentSeaLevelPressureHpa(): Float = seaLevelPressureHpa.toFloat()

    /**
     * Manual known-altitude QNH benchmark calibration (e.g., at a trailhead elevation sign).
     * Immediately locks sea-level pressure P0 without complementary lag.
     */
    @Synchronized
    fun calibrateKnownAltitudeManual(pressureHpa: Float, knownAltitudeM: Double): Float {
        if (!pressureHpa.isFinite() || pressureHpa !in 300f..1100f || !knownAltitudeM.isFinite()) {
            return seaLevelPressureHpa.toFloat()
        }
        val ratio = (1.0 - knownAltitudeM.coerceIn(-400.0, 9_000.0) / 44330.0).coerceIn(0.1, 1.5)
        val computedP0 = pressureHpa / ratio.pow(5.255)
        if (computedP0 in 870.0..1085.0) {
            seaLevelPressureHpa = computedP0
            calibratedFromGps = true
            lastAltitudeM = knownAltitudeM
            lastElevationAnchorM = knownAltitudeM
        }
        return seaLevelPressureHpa.toFloat()
    }

    companion object {
        /**
         * Stateless elevation gain/loss recomputation for an existing point list (e.g., after edit/import).
         */
        fun computeGainLoss(altitudes: List<Double>, hysteresisM: Double = 3.0): Pair<Double, Double> {
            if (altitudes.size < 2) return 0.0 to 0.0
            var anchor = altitudes.first()
            var gain = 0.0
            var loss = 0.0
            for (i in 1 until altitudes.size) {
                val alt = altitudes[i]
                if (!alt.isFinite()) continue
                val diff = alt - anchor
                if (abs(diff) >= hysteresisM) {
                    if (diff > 0) gain += diff else loss += abs(diff)
                    anchor = alt
                }
            }
            return gain to loss
        }
    }
}
