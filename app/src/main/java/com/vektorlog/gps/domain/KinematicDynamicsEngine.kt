package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.abs
import kotlin.math.max

data class FrictionSampleG(
    val lateralG: Float,       // + right turn, - left turn
    val longitudinalG: Float   // + acceleration, - braking
)

data class KinematicDynamicsSummary(
    val ecoSmoothnessScore: Int, // 0..100 (100 = ultra smooth)
    val peakAccelerationG: Float,
    val peakBrakingG: Float,     // positive magnitude of peak decel in G
    val peakLateralG: Float,
    val harshAccelCount: Int,
    val harshBrakeCount: Int,
    val sharpCornerCount: Int,
    val positiveKineticEnergyMps2: Double,
    val ggSamples: List<FrictionSampleG>
)

/**
 * Vehicular & sport kinematic telemetry analyzer:
 * - Longitudinal acceleration/braking (dv/dt / g)
 * - Lateral cornering acceleration (v * omega / g) from speed & bearing angular rate
 * - Positive Kinetic Energy (PKE = sum(v2^2 - v1^2 for v2 > v1) / totalDistance)
 * - Harsh braking, harsh acceleration, sharp corner counters & 0..100 Eco-Smoothness Score
 * - G-G Friction Circle sample set for Canvas telemetry visualization
 */
object KinematicDynamicsEngine {

    private const val GRAVITY = 9.80665

    fun analyze(
        points: List<TrackPointEntity>,
        harshAccelThresholdMps2: Double = 2.6,
        harshBrakeThresholdMps2: Double = -2.8,
        sharpCornerThresholdG: Double = 0.35
    ): KinematicDynamicsSummary {
        if (points.size < 3) {
            return KinematicDynamicsSummary(
                ecoSmoothnessScore = 100,
                peakAccelerationG = 0f,
                peakBrakingG = 0f,
                peakLateralG = 0f,
                harshAccelCount = 0,
                harshBrakeCount = 0,
                sharpCornerCount = 0,
                positiveKineticEnergyMps2 = 0.0,
                ggSamples = emptyList()
            )
        }

        val sorted = points.sortedBy { it.timestampMs }
        var peakAccelG = 0.0
        var peakBrakeG = 0.0
        var peakLatG = 0.0
        var harshAccel = 0
        var harshBrake = 0
        var sharpCorner = 0
        var pkeNumerator = 0.0
        var totalDistM = 0.0
        var lastHarshAccelTs: Long? = null
        var lastHarshBrakeTs: Long? = null
        var lastSharpCornerTs: Long? = null

        val rawSamples = ArrayList<FrictionSampleG>(sorted.size)

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dtSec = (cur.timestampMs - prev.timestampMs) / 1000.0
            if (dtSec < 0.4 || dtSec > 15.0) continue

            val segDist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            totalDistM += segDist

            val v1 = effectiveSpeed(prev, if (i >= 2) sorted[i - 2] else null)
            val v2 = effectiveSpeed(cur, prev)
            if (v1 == null || v2 == null) continue

            val longAccelMps2 = ((v2 - v1) / dtSec).coerceIn(-14.0, 14.0)
            val longG = longAccelMps2 / GRAVITY

            // Positive Kinetic Energy accumulates positive speed-squared increases
            if (v2 > v1) {
                pkeNumerator += (v2 * v2 - v1 * v1)
            }

            // Compute lateral cornering G only when moving fast enough (> 2.5 m/s) AND both headings are known
            val avgSpeed = (v1 + v2) / 2.0
            val latG = if (avgSpeed >= 2.5 && segDist >= 3.0) {
                val bearings = resolveBearingPair(sorted, i)
                if (bearings != null) {
                    val dDeg = GeoMath.relativeTurnDegrees(bearings.first, bearings.second).toDouble()
                    val omegaRadPerSec = Math.toRadians(dDeg) / dtSec
                    ((avgSpeed * omegaRadPerSec) / GRAVITY).coerceIn(-1.5, 1.5)
                } else {
                    0.0
                }
            } else {
                0.0
            }

            if (longG > peakAccelG) peakAccelG = longG
            if (-longG > peakBrakeG) peakBrakeG = -longG
            if (abs(latG) > peakLatG) peakLatG = abs(latG)

            // Cooldown of 4s prevents double-counting one braking/turn maneuver across 1Hz fixes
            if (longAccelMps2 >= harshAccelThresholdMps2 &&
                (lastHarshAccelTs == null || cur.timestampMs - lastHarshAccelTs >= 4_000L)
            ) {
                harshAccel++
                lastHarshAccelTs = cur.timestampMs
            }
            if (longAccelMps2 <= harshBrakeThresholdMps2 &&
                (lastHarshBrakeTs == null || cur.timestampMs - lastHarshBrakeTs >= 4_000L)
            ) {
                harshBrake++
                lastHarshBrakeTs = cur.timestampMs
            }
            if (abs(latG) >= sharpCornerThresholdG &&
                (lastSharpCornerTs == null || cur.timestampMs - lastSharpCornerTs >= 4_000L)
            ) {
                sharpCorner++
                lastSharpCornerTs = cur.timestampMs
            }

            if (abs(longG) > 0.015 || abs(latG) > 0.015) {
                rawSamples.add(FrictionSampleG(lateralG = latG.toFloat(), longitudinalG = longG.toFloat()))
            }
        }

        val pke = if (totalDistM >= 50.0) (pkeNumerator / totalDistM).coerceIn(0.0, 5.0) else 0.0
        val km = max(0.5, totalDistM / 1000.0)
        val eventsPer10Km = ((harshBrake * 1.4 + harshAccel * 1.1 + sharpCorner * 0.9) / km) * 10.0

        // Eco-smoothness score blends PKE (typical smooth 0.15-0.35, aggressive >0.9) & harsh event rate
        val pkePenalty = ((pke - 0.18).coerceAtLeast(0.0) * 35.0).coerceAtMost(45.0)
        val eventPenalty = (eventsPer10Km * 4.5).coerceAtMost(55.0)
        val ecoScore = (100.0 - pkePenalty - eventPenalty).toInt().coerceIn(0, 100)

        // Downsample G-G samples to max 240 points for crisp 60fps friction circle Canvas rendering
        val sampledGg = if (rawSamples.size <= 240) {
            rawSamples
        } else {
            val step = rawSamples.size / 240.0
            (0 until 240).map { idx -> rawSamples[(idx * step).toInt().coerceAtMost(rawSamples.lastIndex)] }
        }

        return KinematicDynamicsSummary(
            ecoSmoothnessScore = ecoScore,
            peakAccelerationG = peakAccelG.toFloat(),
            peakBrakingG = peakBrakeG.toFloat(),
            peakLateralG = peakLatG.toFloat(),
            harshAccelCount = harshAccel,
            harshBrakeCount = harshBrake,
            sharpCornerCount = sharpCorner,
            positiveKineticEnergyMps2 = pke,
            ggSamples = sampledGg
        )
    }

    private fun resolveBearingPair(sorted: List<TrackPointEntity>, i: Int): Pair<Float, Float>? {
        val prev = sorted[i - 1]
        val cur = sorted[i]
        val prevHasSensor = prev.bearingDeg.isFinite() && prev.bearingDeg > 0f
        val curHasSensor = cur.bearingDeg.isFinite() && cur.bearingDeg > 0f
        if (prevHasSensor && curHasSensor) {
            return prev.bearingDeg to cur.bearingDeg
        }
        // Geometric chord bearings require at least 2 prior points so point 1 never defaults to 0° North
        if (i < 2) return null
        val prevPrev = sorted[i - 2]
        val prevChordDist = GeoMath.distanceMeters(prevPrev.latitude, prevPrev.longitude, prev.latitude, prev.longitude)
        if (prevChordDist < 3.0) return null
        val b1 = if (prevHasSensor) prev.bearingDeg else GeoMath.bearingDegrees(prevPrev.latitude, prevPrev.longitude, prev.latitude, prev.longitude)
        val b2 = if (curHasSensor) cur.bearingDeg else GeoMath.bearingDegrees(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
        return b1 to b2
    }

    private fun effectiveSpeed(pt: TrackPointEntity, prev: TrackPointEntity?): Double? {
        if (pt.speedMps.isFinite() && pt.speedMps >= 0.1f) return pt.speedMps.toDouble()
        if (prev == null) return null
        val dt = (pt.timestampMs - prev.timestampMs) / 1000.0
        if (dt < 0.4) return null
        val d = GeoMath.distanceMeters(prev.latitude, prev.longitude, pt.latitude, pt.longitude)
        return (d / dt).coerceIn(0.0, 120.0)
    }
}
