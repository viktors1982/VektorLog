package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

enum class TrailDifficulty {
    EASY,
    MODERATE,
    STRENUOUS,
    ALPINE
}

data class BiomechanicsSummary(
    val avgGradeAdjustedSpeedMps: Float,
    val metabolicEffortMultiplier: Float,
    val estimatedCaloriesKcal: Int,
    val flatEquivalentDistanceM: Double,
    val toblerExpectedDurationMs: Long,
    val naismithExpectedDurationMs: Long,
    val trailDifficulty: TrailDifficulty,
    val gapSpeedSeriesMps: List<Float>
)

/**
 * Endurance biomechanics & mountain route profiling engine:
 * - Minetti et al. (2002) polynomial metabolic energy cost C(i) for Grade-Adjusted Pace (GAP)
 * - Tobler's Hiking Function W(S) = 6 * exp(-3.5 * |S + 0.05|) km/h
 * - Naismith's Rule (5 km/h flat + 1h per 600m ascent) & flat-equivalent distance
 * - Mode-aware kcal expenditure estimate
 */
object BiomechanicsAnalyticsEngine {

    private const val MINETTI_FLAT_COST = 3.6 // J / (kg * m) at 0% grade

    /**
     * Minetti et al. (2002) energy cost of running/walking on slope grade fraction [gradeFraction]
     * (e.g. +0.10 for +10% uphill, -0.10 for -10% downhill), in J/(kg*m).
     * Clamped to [-0.45, +0.45] to prevent polynomial divergence on GPS vertical glitches.
     */
    fun minettiEnergyCostJPerKgM(gradeFraction: Double): Double {
        if (!gradeFraction.isFinite()) return MINETTI_FLAT_COST
        val i = gradeFraction.coerceIn(-0.45, 0.45)
        val i2 = i * i
        val i3 = i2 * i
        val i4 = i3 * i
        val i5 = i4 * i
        val cost = 155.4 * i5 - 30.4 * i4 - 43.3 * i3 + 46.3 * i2 + 19.5 * i + MINETTI_FLAT_COST
        return cost.coerceIn(1.8, 30.0)
    }

    /**
     * Normalized metabolic effort ratio relative to flat terrain (1.0 on 0% grade).
     */
    fun minettiEffortRatio(gradeFraction: Double): Double =
        minettiEnergyCostJPerKgM(gradeFraction) / MINETTI_FLAT_COST

    /**
     * Converts instantaneous speed at [gradePercent] into Grade-Adjusted Speed (flat-equivalent m/s).
     */
    fun gradeAdjustedSpeedMps(speedMps: Float, gradePercent: Float): Float {
        if (!speedMps.isFinite() || speedMps <= 0f) return 0f
        val gradeFrac = if (gradePercent.isFinite()) gradePercent.toDouble() / 100.0 else 0.0
        val ratio = minettiEffortRatio(gradeFrac)
        return (speedMps.toDouble() * ratio).toFloat().coerceAtMost(speedMps * 3.5f)
    }

    /**
     * Tobler's Hiking Function walking speed in m/s for slope fraction dH/dX.
     * Peak speed (~5.04 km/h = 1.40 m/s) occurs at slight downhill (-5% grade).
     */
    fun toblerWalkingSpeedMps(gradeFraction: Double): Double {
        val s = if (gradeFraction.isFinite()) gradeFraction.coerceIn(-0.6, 0.6) else 0.0
        val kmh = 6.0 * exp(-3.5 * abs(s + 0.05))
        return (kmh / 3.6).coerceAtLeast(0.15)
    }

    /**
     * Naismith + Tobler ETA in seconds to traverse [horizontalDistanceM] with net [elevationDeltaM].
     */
    fun toblerEtaSeconds(horizontalDistanceM: Double, elevationDeltaM: Double): Long {
        if (!horizontalDistanceM.isFinite() || horizontalDistanceM <= 0.0) return 0L
        val grade = if (elevationDeltaM.isFinite() && horizontalDistanceM >= 1.0) {
            elevationDeltaM / horizontalDistanceM
        } else {
            0.0
        }
        val speedMps = toblerWalkingSpeedMps(grade)
        return (horizontalDistanceM / speedMps).toLong().coerceAtLeast(1L)
    }

    fun analyze(
        points: List<TrackPointEntity>,
        transportMode: TransportMode,
        bodyWeightKg: Double = 75.0
    ): BiomechanicsSummary {
        if (points.size < 2) {
            return BiomechanicsSummary(
                avgGradeAdjustedSpeedMps = 0f,
                metabolicEffortMultiplier = 1f,
                estimatedCaloriesKcal = 0,
                flatEquivalentDistanceM = 0.0,
                toblerExpectedDurationMs = 0L,
                naismithExpectedDurationMs = 0L,
                trailDifficulty = TrailDifficulty.EASY,
                gapSpeedSeriesMps = emptyList()
            )
        }

        val sorted = points.sortedBy { it.timestampMs }
        val smoothedAlt = TrackSmoothingEngine.smoothAltitudeValues(sorted.map { it.altitudeM })
        val gapSeries = ArrayList<Float>(sorted.size)
        gapSeries.add(gradeAdjustedSpeedMps(sorted.first().speedMps, sorted.first().gradePercent))

        var totalDistM = 0.0
        var weightedEffortDist = 0.0
        var movingWeightedEffortDist = 0.0
        var movingSec = 0.0
        var toblerSec = 0.0

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            val dtSec = ((cur.timestampMs - prev.timestampMs) / 1000.0).coerceAtLeast(0.0)
            // Guard against GPS teleport glitches inflating calories or GAP speed
            if (dist > 150.0 && dtSec > 0.0 && dist / dtSec > 320.0) {
                gapSeries.add(0f)
                continue
            }
            val dAlt = smoothedAlt[i] - smoothedAlt[i - 1]
            val gradeFrac = if (dist >= 4.0) (dAlt / dist).coerceIn(-0.45, 0.45) else 0.0
            val gradePct = (gradeFrac * 100.0).toFloat()

            val segSpeed = when {
                cur.speedMps.isFinite() && cur.speedMps > 0.05f -> cur.speedMps
                dtSec >= 0.5 -> (dist / dtSec).toFloat().coerceAtMost(120f)
                else -> 0f
            }

            gapSeries.add(gradeAdjustedSpeedMps(segSpeed, gradePct))
            totalDistM += dist

            val ratio = minettiEffortRatio(gradeFrac)
            val segWeighted = dist * ratio
            if (dtSec < 300.0) {
                weightedEffortDist += segWeighted
            }
            if (segSpeed >= 0.45f && dtSec < 300.0) {
                movingSec += dtSec
                movingWeightedEffortDist += segWeighted
            }
            if (dist > 0.5) {
                toblerSec += dist / toblerWalkingSpeedMps(gradeFrac)
            }
        }

        // Hysteresis elevation gain for Naismith & flat-equivalent distance so GPS noise doesn't inflate difficulty
        val (hystGainM, _) = BarometerAltitudeEngine.computeGainLoss(smoothedAlt)
        val effectiveGainM = max(hystGainM, 0.0)

        val effortMult = if (totalDistM > 1.0 && weightedEffortDist > 0.0) {
            (weightedEffortDist / totalDistM).toFloat().coerceIn(0.65f, 3.0f)
        } else {
            1f
        }
        val avgGapSpeed = if (movingSec > 1.0 && movingWeightedEffortDist > 0.0) {
            (movingWeightedEffortDist / movingSec).toFloat()
        } else {
            0f
        }

        // Flat-equivalent distance (ITRA / mountain running rule: +10m horizontal per +1m vertical gain)
        val flatEquivDistM = totalDistM + effectiveGainM * 10.0

        // Naismith's Rule: 5 km/h horizontal + 1 hour per 600 m climb
        val naismithHours = (totalDistM / 5_000.0) + (effectiveGainM / 600.0)
        val naismithMs = (naismithHours * 3_600_000.0).toLong().coerceAtLeast(0L)
        val toblerMs = (toblerSec * 1000.0).toLong().coerceAtLeast(0L)

        val kcal = estimateCaloriesKcal(
            mode = transportMode,
            distanceM = totalDistM,
            weightedEffortDistM = weightedEffortDist,
            elevationGainM = effectiveGainM,
            movingSec = movingSec,
            bodyWeightKg = bodyWeightKg
        )

        val difficulty = classifyTrailDifficulty(flatEquivDistM, effectiveGainM)

        return BiomechanicsSummary(
            avgGradeAdjustedSpeedMps = avgGapSpeed,
            metabolicEffortMultiplier = effortMult,
            estimatedCaloriesKcal = kcal,
            flatEquivalentDistanceM = flatEquivDistM,
            toblerExpectedDurationMs = toblerMs,
            naismithExpectedDurationMs = naismithMs,
            trailDifficulty = difficulty,
            gapSpeedSeriesMps = gapSeries
        )
    }

    private fun estimateCaloriesKcal(
        mode: TransportMode,
        distanceM: Double,
        weightedEffortDistM: Double,
        elevationGainM: Double,
        movingSec: Double,
        bodyWeightKg: Double
    ): Int {
        val weight = bodyWeightKg.coerceIn(35.0, 180.0)
        val kcal = when (mode) {
            TransportMode.RUNNING -> {
                // Minetti metabolic energy: 3.6 J/kg/m flat * effort-weighted meters / 4184 J/kcal * efficiency factor
                (weightedEffortDistM * MINETTI_FLAT_COST * weight) / 4184.0
            }
            TransportMode.WALKING -> {
                (weightedEffortDistM * 2.55 * weight) / 4184.0
            }
            TransportMode.CYCLING -> {
                // Rolling + aero + gravitational climb work (25% human gross mechanical efficiency)
                val flatKcal = (distanceM / 1000.0) * (weight * 0.36)
                val climbKcal = (weight * 9.81 * elevationGainM) / (4184.0 * 0.24)
                flatKcal + climbKcal
            }
            TransportMode.DRIVING, TransportMode.TRANSIT, TransportMode.FLIGHT -> {
                // Seated baseline (~1.4 MET)
                (movingSec / 3600.0) * 1.4 * weight
            }
            else -> {
                (movingSec / 3600.0) * 2.2 * weight
            }
        }
        return kcal.toInt().coerceAtLeast(0)
    }

    private fun classifyTrailDifficulty(flatEquivDistanceM: Double, elevationGainM: Double): TrailDifficulty {
        val km = flatEquivDistanceM / 1000.0
        return when {
            km >= 25.0 || elevationGainM >= 1_200.0 -> TrailDifficulty.ALPINE
            km >= 14.0 || elevationGainM >= 600.0 -> TrailDifficulty.STRENUOUS
            km >= 6.0 || elevationGainM >= 200.0 -> TrailDifficulty.MODERATE
            else -> TrailDifficulty.EASY
        }
    }
}
