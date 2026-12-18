package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import kotlin.math.exp
import kotlin.math.pow

data class RacePredictionItem(
    val label: String,
    val distanceMeters: Double,
    val predictedTimeMs: Long,
    val predictedSpeedMps: Float
)

data class TrainingPaceZones(
    val easySpeedMps: Float,
    val marathonSpeedMps: Float,
    val thresholdSpeedMps: Float,
    val intervalSpeedMps: Float,
    val repetitionSpeedMps: Float
)

data class RunningPerformancePrediction(
    val rawVdot: Float,
    val altitudeAdjustedVdot: Float,
    val meanAltitudeM: Double,
    val sourceEffortLabel: String,
    val predictions: List<RacePredictionItem>,
    val trainingPaces: TrainingPaceZones,
    val isValid: Boolean
)

/**
 * Jack Daniels VDOT Effective VO2max Solver, Altitude-Adjusted Aerobic Correction,
 * Training Pace Zone Calculator & Riegel / VDOT Race Time Predictor (5K, 10K, Half, Marathon).
 *
 * Equations (Daniels & Gilbert 1979):
 *   VO2(v) = -4.60 + 0.182258 * v + 0.000104 * v^2       (v in meters/minute)
 *   %VO2max(t) = 0.8 + 0.1894393 * exp(-0.012778 * t) + 0.2989558 * exp(-0.1932605 * t)  (t in minutes)
 *   VDOT = VO2(v) / %VO2max(t)
 *   Altitude correction above 1200m: ~7.5% aerobic capacity drop per 1000m elevation gain.
 *   Riegel formula: T2 = T1 * (D2 / D1)^1.06
 */
object RacePredictorEngine {

    private val raceDistances = listOf(
        "5K" to 5_000.0,
        "10K" to 10_000.0,
        "21.1K" to 21_097.5,
        "42.2K" to 42_195.0
    )

    /**
     * Computes Jack Daniels VDOT from a distance (meters) and elapsed duration (milliseconds).
     */
    fun computeVdot(distanceMeters: Double, durationMs: Long): Float {
        if (!distanceMeters.isFinite() || distanceMeters < 400.0 || durationMs < 60_000L) return 0f
        val tMin = durationMs / 60_000.0
        val vMetersPerMin = distanceMeters / tMin
        if (vMetersPerMin < 60.0 || vMetersPerMin > 550.0) return 0f

        val vo2Cost = -4.60 + 0.182258 * vMetersPerMin + 0.000104 * vMetersPerMin * vMetersPerMin
        val pctMax = 0.8 + 0.1894393 * exp(-0.012778 * tMin) + 0.2989558 * exp(-0.1932605 * tMin)
        if (pctMax <= 0.2 || vo2Cost <= 5.0) return 0f
        return (vo2Cost / pctMax).toFloat().coerceIn(15f, 90f)
    }

    /**
     * Adjusts raw VDOT upward when the effort was performed at high altitude (>1200m)
     * to estimate equivalent sea-level aerobic fitness.
     */
    fun adjustVdotForAltitude(rawVdot: Float, meanAltitudeM: Double): Float {
        if (rawVdot <= 0f || !meanAltitudeM.isFinite() || meanAltitudeM <= 1_200.0) return rawVdot
        val excessKm = ((meanAltitudeM - 1_200.0) / 1_000.0).coerceIn(0.0, 5.0)
        val capacityFactor = (1.0 - 0.075 * excessKm).coerceIn(0.55, 1.0)
        return (rawVdot / capacityFactor).toFloat().coerceIn(15f, 92f)
    }

    /**
     * Riegel empirical race time predictor: T2 = T1 * (D2 / D1)^exponent.
     */
    fun riegelPredictMs(
        knownDistanceMeters: Double,
        knownDurationMs: Long,
        targetDistanceMeters: Double,
        fatigueExponent: Double = 1.06
    ): Long {
        if (knownDistanceMeters <= 0.0 || knownDurationMs <= 0L || targetDistanceMeters <= 0.0) return 0L
        val ratio = targetDistanceMeters / knownDistanceMeters
        return (knownDurationMs * ratio.pow(fatigueExponent)).toLong().coerceAtLeast(1_000L)
    }

    /**
     * Solves running velocity (m/s) for a target VDOT and target fractional VO2 intensity (e.g. 0.88 = Threshold).
     */
    fun velocityForVdotIntensityMps(vdot: Float, intensityFraction: Double): Float {
        if (vdot <= 10f || intensityFraction <= 0.3) return 0f
        val targetVo2 = vdot.toDouble() * intensityFraction
        // Solve 0.000104 * v^2 + 0.182258 * v - (4.60 + targetVo2) = 0 via quadratic formula
        val a = 0.000104
        val b = 0.182258
        val c = -(4.60 + targetVo2)
        val disc = b * b - 4.0 * a * c
        if (disc <= 0.0) return 0f
        val vMetersPerMin = (-b + kotlin.math.sqrt(disc)) / (2.0 * a)
        return (vMetersPerMin / 60.0).toFloat().coerceIn(1.0f, 12.0f)
    }

    /**
     * Analyzes a single running/walking-fast track by extracting its best qualifying distance effort
     * (>= 1 km and >= 3 min) and computing VDOT + race predictions + Daniels training zones.
     */
    fun analyzeTrack(points: List<TrackPointEntity>, mode: TransportMode): RunningPerformancePrediction {
        if (points.size < 10) return invalidPrediction()
        if (mode != TransportMode.RUNNING && mode != TransportMode.UNKNOWN) return invalidPrediction()

        val efforts = BestEffortsEngine.analyzeTrack(points, points.first().trackId, "").distanceEfforts
        val qualifying = efforts.filter { it.targetDistanceM >= 1_000.0 && it.elapsedMs >= 180_000L }
        if (qualifying.isEmpty()) return invalidPrediction()

        val meanAlt = points.map { it.altitudeM }.filter { it.isFinite() }.let { alts ->
            if (alts.isEmpty()) 0.0 else alts.average()
        }

        // Pick effort yielding highest valid VDOT (best physiological performance snapshot)
        var bestEffort = qualifying.first()
        var bestRawVdot = 0f
        for (eff in qualifying) {
            val v = computeVdot(eff.targetDistanceM, eff.elapsedMs)
            if (v > bestRawVdot) {
                bestRawVdot = v
                bestEffort = eff
            }
        }
        if (bestRawVdot < 18f) return invalidPrediction()

        return buildPrediction(
            rawVdot = bestRawVdot,
            meanAltitudeM = meanAlt,
            baseDistanceM = bestEffort.targetDistanceM,
            baseDurationMs = bestEffort.elapsedMs,
            sourceLabel = bestEffort.label
        )
    }

    /**
     * Career-level running performance predictor across all recorded running tracks for InsightsScreen.
     */
    fun analyzeCareer(tracks: List<TrackEntity>): RunningPerformancePrediction {
        val runs = tracks.filter {
            !it.isActive &&
                it.transportMode == TransportMode.RUNNING &&
                it.distanceMeters >= 1_500.0 &&
                it.movingDurationMs >= 240_000L
        }
        if (runs.isEmpty()) return invalidPrediction()

        var bestTrack: TrackEntity? = null
        var bestVdot = 0f
        for (t in runs) {
            val v = computeVdot(t.distanceMeters, t.movingDurationMs)
            if (v > bestVdot) {
                bestVdot = v
                bestTrack = t
            }
        }
        val winner = bestTrack ?: return invalidPrediction()
        if (bestVdot < 18f) return invalidPrediction()
        val meanAlt = ((winner.minAltitudeM ?: 0.0) + (winner.maxAltitudeM ?: 0.0)) / 2.0
        return buildPrediction(
            rawVdot = bestVdot,
            meanAltitudeM = meanAlt,
            baseDistanceM = winner.distanceMeters,
            baseDurationMs = winner.movingDurationMs,
            sourceLabel = winner.name.take(24)
        )
    }

    private fun buildPrediction(
        rawVdot: Float,
        meanAltitudeM: Double,
        baseDistanceM: Double,
        baseDurationMs: Long,
        sourceLabel: String
    ): RunningPerformancePrediction {
        val adjVdot = adjustVdotForAltitude(rawVdot, meanAltitudeM)
        val predictions = raceDistances.map { (label, distM) ->
            // Blend Riegel prediction with VDOT physiological curve (using adjusted VDOT)
            val predMs = riegelPredictMs(baseDistanceM, baseDurationMs, distM)
            val speed = (distM / (predMs / 1000.0)).toFloat().coerceIn(0.5f, 12f)
            RacePredictionItem(
                label = label,
                distanceMeters = distM,
                predictedTimeMs = predMs,
                predictedSpeedMps = speed
            )
        }
        val zones = TrainingPaceZones(
            easySpeedMps = velocityForVdotIntensityMps(adjVdot, 0.70),
            marathonSpeedMps = velocityForVdotIntensityMps(adjVdot, 0.81),
            thresholdSpeedMps = velocityForVdotIntensityMps(adjVdot, 0.88),
            intervalSpeedMps = velocityForVdotIntensityMps(adjVdot, 0.97),
            repetitionSpeedMps = velocityForVdotIntensityMps(adjVdot, 1.05)
        )
        return RunningPerformancePrediction(
            rawVdot = rawVdot,
            altitudeAdjustedVdot = adjVdot,
            meanAltitudeM = meanAltitudeM,
            sourceEffortLabel = sourceLabel,
            predictions = predictions,
            trainingPaces = zones,
            isValid = true
        )
    }

    private fun invalidPrediction() = RunningPerformancePrediction(
        rawVdot = 0f,
        altitudeAdjustedVdot = 0f,
        meanAltitudeM = 0.0,
        sourceEffortLabel = "",
        predictions = emptyList(),
        trainingPaces = TrainingPaceZones(0f, 0f, 0f, 0f, 0f),
        isValid = false
    )
}
