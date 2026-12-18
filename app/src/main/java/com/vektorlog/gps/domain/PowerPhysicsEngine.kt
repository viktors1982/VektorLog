package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

data class PowerPhysicsSummary(
    val avgPowerWatts: Int,
    val normalizedPowerWatts: Int,
    val maxPowerWatts: Int,
    val peak5sWatts: Int,
    val peak60sWatts: Int,
    val peak300sWatts: Int,
    val wattsPerKg: Float,
    val variabilityIndex: Float,
    val totalWorkKj: Int,
    val wattsSeries: List<Float>,
    val isValid: Boolean
)

/**
 * Physics-Based Mechanical Power Estimator (Martin et al. Cycling Power Model & Running Form/Aero Power):
 *
 *   P_total = P_rolling + P_aero + P_gravity + P_kinetic
 *   - Air density rho(h) computed from International Standard Atmosphere altitude model
 *   - Cycling: m_total = rider + 9.5kg bike, Crr = 0.0045, CdA = 0.34 m^2, drivetrain efficiency 0.97
 *   - Running: Minetti metabolic-to-mechanical + aerodynamic drag (CdA = 0.45 m^2)
 *   - Coggan 30-second rolling 4th-power Normalized Power (NP) & Variability Index (VI = NP / AvgP)
 *   - Mechanical work (kJ) and peak 5s / 1m / 5m power windows
 */
object PowerPhysicsEngine {

    private const val GRAVITY = 9.80665

    fun instantaneousPowerWatts(
        speedMps: Double,
        gradeFraction: Double,
        accelMps2: Double,
        altitudeM: Double,
        mode: TransportMode,
        bodyMassKg: Double = 75.0
    ): Double {
        if (!speedMps.isFinite() || speedMps <= 0.15) return 0.0
        val mass = bodyMassKg.coerceIn(35.0, 180.0)
        val gFrac = if (gradeFraction.isFinite()) gradeFraction.coerceIn(-0.35, 0.35) else 0.0
        val acc = if (accelMps2.isFinite()) accelMps2.coerceIn(-3.0, 3.0) else 0.0
        val rho = AltitudePhysiologyEngine.isaAirDensityKgM3(altitudeM)
        val theta = atan(gFrac)

        return when (mode) {
            TransportMode.CYCLING -> {
                val totalMass = mass + 9.5 // rider + bike + gear
                val crr = 0.0045
                val cda = 0.34
                val pRoll = crr * totalMass * GRAVITY * cos(theta) * speedMps
                val pAero = 0.5 * rho * cda * speedMps * speedMps * speedMps
                val pGrav = totalMass * GRAVITY * sin(theta) * speedMps
                val pAccel = totalMass * acc * speedMps
                val wheelWatts = (pRoll + pAero + pGrav + pAccel).coerceAtLeast(0.0)
                (wheelWatts / 0.97).coerceIn(0.0, 1_800.0)
            }
            TransportMode.RUNNING -> {
                // External mechanical + metabolic-equivalent running power (~25% efficiency -> ~0.98 W/kg per m/s flat)
                val effRatio = BiomechanicsAnalyticsEngine.minettiEffortRatio(gFrac)
                val pForm = 0.98 * mass * speedMps * effRatio
                val pAero = 0.5 * rho * 0.42 * speedMps * speedMps * speedMps
                val pAccel = max(0.0, 0.5 * mass * acc * speedMps)
                (pForm + pAero + pAccel).coerceIn(0.0, 1_200.0)
            }
            TransportMode.WALKING -> {
                val effRatio = BiomechanicsAnalyticsEngine.minettiEffortRatio(gFrac)
                val pWalk = 0.68 * mass * speedMps * effRatio
                val pAero = 0.5 * rho * 0.45 * speedMps * speedMps * speedMps
                (pWalk + pAero).coerceIn(0.0, 600.0)
            }
            else -> 0.0
        }
    }

    fun analyzeTrack(
        points: List<TrackPointEntity>,
        mode: TransportMode,
        bodyMassKg: Double = 75.0
    ): PowerPhysicsSummary {
        if (points.size < 4 ||
            (mode != TransportMode.CYCLING && mode != TransportMode.RUNNING && mode != TransportMode.WALKING)
        ) {
            return invalidSummary()
        }

        val sorted = points.sortedBy { it.timestampMs }
        val smoothedAlt = TrackSmoothingEngine.smoothAltitudeValues(sorted.map { it.altitudeM })
        val mass = bodyMassKg.coerceIn(35.0, 180.0)

        val powerSamples = DoubleArray(sorted.size)
        val timeSec = DoubleArray(sorted.size)
        val t0 = sorted.first().timestampMs
        var prevSpeed = sorted.first().speedMps.let { if (it.isFinite() && it > 0f) it.toDouble() else 0.0 }

        var weightedWattsSum = 0.0
        var activeTimeSec = 0.0
        var totalWorkJoules = 0.0
        var maxWatts = 0.0

        for (i in sorted.indices) {
            timeSec[i] = ((sorted[i].timestampMs - t0) / 1000.0).coerceAtLeast(0.0)
            if (i == 0) {
                powerSamples[0] = instantaneousPowerWatts(prevSpeed, 0.0, 0.0, smoothedAlt[0], mode, mass)
                continue
            }
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dt = ((cur.timestampMs - prev.timestampMs) / 1000.0).coerceAtLeast(0.0)
            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            if (dt <= 0.0 || dt > 60.0 || (dist > 120.0 && dist / dt > 60.0)) {
                powerSamples[i] = 0.0
                prevSpeed = 0.0
                continue
            }
            val speed = when {
                cur.speedMps.isFinite() && cur.speedMps > 0.05f -> cur.speedMps.toDouble()
                else -> (dist / dt).coerceIn(0.0, 35.0)
            }
            val dAlt = smoothedAlt[i] - smoothedAlt[i - 1]
            val grade = if (dist >= 4.0) (dAlt / dist).coerceIn(-0.35, 0.35) else 0.0
            val accel = (speed - prevSpeed) / dt.coerceAtLeast(0.5)
            prevSpeed = speed

            val w = instantaneousPowerWatts(speed, grade, accel, smoothedAlt[i], mode, mass)
            powerSamples[i] = w
            if (w > maxWatts) maxWatts = w
            if (speed >= 0.45) {
                weightedWattsSum += w * dt
                activeTimeSec += dt
            }
            totalWorkJoules += w * dt
        }

        if (activeTimeSec < 5.0 || maxWatts < 10.0) return invalidSummary()
        val avgWatts = weightedWattsSum / activeTimeSec

        // Build gap-aware 1 Hz active segments (recording pauses > 60s split segments instead of
        // smearing pre-pause watts across cafe stops or bridging separate surges).
        val segments = ArrayList<DoubleArray>()
        val curSeg = ArrayList<Double>()
        var totalOneHz = 0
        val maxTotalOneHz = 86_400
        curSeg.add(powerSamples[0])
        totalOneHz++
        for (i in 1 until sorted.size) {
            if (totalOneHz >= maxTotalOneHz) break
            val dtSec = ((sorted[i].timestampMs - sorted[i - 1].timestampMs) / 1000.0)
            if (dtSec > 60.0) {
                if (curSeg.isNotEmpty()) {
                    segments.add(curSeg.toDoubleArray())
                    curSeg.clear()
                }
                curSeg.add(powerSamples[i])
                totalOneHz++
            } else if (dtSec >= 0.5) {
                val steps = dtSec.toInt().coerceIn(1, minOf(60, maxTotalOneHz - totalOneHz))
                val w = powerSamples[i]
                repeat(steps) {
                    curSeg.add(w)
                    totalOneHz++
                }
            }
        }
        if (curSeg.isNotEmpty()) {
            segments.add(curSeg.toDoubleArray())
        }

        val np = computeNormalizedPowerSegmented(segments, avgWatts)
        val peak5s = segments.maxOfOrNull { peakRollingMean(it, 5) } ?: 0.0
        val peak60s = segments.maxOfOrNull { peakRollingMean(it, 60) } ?: 0.0
        val peak300s = segments.maxOfOrNull { peakRollingMean(it, 300) } ?: 0.0
        val vi = if (avgWatts > 1.0) (np / avgWatts).toFloat().coerceIn(1.0f, 3.0f) else 1.0f

        // Downsample watts series for Canvas chart
        val step = (powerSamples.size / 180).coerceAtLeast(1)
        val series = ArrayList<Float>(185)
        var idx = 0
        while (idx < powerSamples.size) {
            series.add(powerSamples[idx].toFloat())
            idx += step
        }

        return PowerPhysicsSummary(
            avgPowerWatts = avgWatts.toInt(),
            normalizedPowerWatts = np.toInt(),
            maxPowerWatts = maxWatts.toInt(),
            peak5sWatts = peak5s.toInt(),
            peak60sWatts = peak60s.toInt(),
            peak300sWatts = peak300s.toInt(),
            wattsPerKg = (avgWatts / mass).toFloat(),
            variabilityIndex = vi,
            totalWorkKj = (totalWorkJoules / 1000.0).toInt(),
            wattsSeries = series,
            isValid = true
        )
    }

    /**
     * Coggan Normalized Power across contiguous 1 Hz segments (excluding >60s recording pauses):
     * 30s rolling average raised to 4th power, averaged across all valid 30s windows, then 4th root.
     */
    private fun computeNormalizedPowerSegmented(segments: List<DoubleArray>, fallbackAvg: Double): Double {
        var fourthSum = 0.0
        var count = 0
        for (seg in segments) {
            if (seg.size < 30) continue
            var windowSum = 0.0
            for (i in 0 until 30) windowSum += seg[i]
            fourthSum += (windowSum / 30.0).pow(4.0)
            count++
            for (i in 30 until seg.size) {
                windowSum += seg[i] - seg[i - 30]
                val mean30 = windowSum / 30.0
                fourthSum += mean30.pow(4.0)
                count++
            }
        }
        return if (count > 0) (fourthSum / count).pow(0.25) else fallbackAvg
    }

    private fun peakRollingMean(oneHz: DoubleArray, windowSec: Int): Double {
        if (oneHz.size < windowSec) return 0.0
        var sum = 0.0
        for (i in 0 until windowSec) sum += oneHz[i]
        var best = sum / windowSec
        for (i in windowSec until oneHz.size) {
            sum += oneHz[i] - oneHz[i - windowSec]
            val m = sum / windowSec
            if (m > best) best = m
        }
        return best
    }

    private fun invalidSummary() = PowerPhysicsSummary(
        avgPowerWatts = 0,
        normalizedPowerWatts = 0,
        maxPowerWatts = 0,
        peak5sWatts = 0,
        peak60sWatts = 0,
        peak300sWatts = 0,
        wattsPerKg = 0f,
        variabilityIndex = 1f,
        totalWorkKj = 0,
        wattsSeries = emptyList(),
        isValid = false
    )
}
