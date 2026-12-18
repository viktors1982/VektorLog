package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import kotlin.math.sqrt

enum class PacingStrategy {
    NEGATIVE_SPLIT,
    EVEN_PACING,
    POSITIVE_SPLIT,
    INSUFFICIENT_DATA
}

data class SpeedZoneBucket(
    val zoneIndex: Int, // 1..5
    val minSpeedMps: Float,
    val maxSpeedMps: Float?,
    val durationMs: Long,
    val distanceMeters: Double,
    val timeShareFraction: Float
)

data class PacingAnalysis(
    val zones: List<SpeedZoneBucket>,
    val firstHalfAvgSpeedMps: Float,
    val secondHalfAvgSpeedMps: Float,
    val fadePercent: Float, // positive = sped up in 2nd half (negative split), negative = slowed down (fade)
    val strategy: PacingStrategy,
    val pacingConsistencyScore: Int // 0..100 (higher = steadier splits)
)

/**
 * Adaptive 5-zone speed/pace distribution + Negative/Positive Split Fatigue Fade analyzer.
 * Thresholds automatically adapt to TransportMode (Walking / Running / Cycling / Driving / Transit).
 */
object PacingAndZonesEngine {

    /**
     * Returns 4 zone boundary speeds in m/s separating Z1..Z5 for the given mode.
     */
    fun zoneBoundariesMps(mode: TransportMode): FloatArray = when (mode) {
        TransportMode.WALKING -> floatArrayOf(0.9f, 1.3f, 1.65f, 2.0f)        // ~3.2 / 4.7 / 5.9 / 7.2 km/h
        TransportMode.RUNNING -> floatArrayOf(2.2f, 2.85f, 3.45f, 4.15f)      // ~7:35 / 5:51 / 4:50 / 4:01 /km
        TransportMode.CYCLING -> floatArrayOf(4.2f, 6.2f, 8.2f, 10.5f)        // ~15 / 22 / 30 / 38 km/h
        TransportMode.DRIVING -> floatArrayOf(8.3f, 13.9f, 22.2f, 29.2f)      // ~30 / 50 / 80 / 105 km/h
        TransportMode.TRANSIT -> floatArrayOf(5.5f, 11.1f, 18.0f, 26.0f)      // ~20 / 40 / 65 / 94 km/h
        TransportMode.FLIGHT -> floatArrayOf(80f, 140f, 200f, 240f)
        else -> floatArrayOf(1.5f, 3.5f, 7.0f, 14.0f)
    }

    fun analyze(
        points: List<TrackPointEntity>,
        mode: TransportMode,
        splits: List<DistanceSplit> = emptyList()
    ): PacingAnalysis {
        val bounds = zoneBoundariesMps(mode)
        if (points.size < 2) {
            return PacingAnalysis(
                zones = buildEmptyZones(bounds),
                firstHalfAvgSpeedMps = 0f,
                secondHalfAvgSpeedMps = 0f,
                fadePercent = 0f,
                strategy = PacingStrategy.INSUFFICIENT_DATA,
                pacingConsistencyScore = 0
            )
        }

        val sorted = points.sortedBy { it.timestampMs }
        val zoneDur = LongArray(5)
        val zoneDist = DoubleArray(5)

        val segDistances = DoubleArray(sorted.size - 1)
        val segDurationsMs = LongArray(sorted.size - 1)
        var totalDist = 0.0

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            val dtMs = (cur.timestampMs - prev.timestampMs).coerceIn(0L, 120_000L)
            val speed = when {
                cur.speedMps.isFinite() && cur.speedMps > 0.05f -> cur.speedMps
                dtMs >= 500L -> (dist / (dtMs / 1000.0)).toFloat()
                else -> 0f
            }

            segDistances[i - 1] = dist
            segDurationsMs[i - 1] = dtMs
            totalDist += dist

            if (speed >= 0.35f && dtMs > 0L) {
                val zIdx = when {
                    speed < bounds[0] -> 0
                    speed < bounds[1] -> 1
                    speed < bounds[2] -> 2
                    speed < bounds[3] -> 3
                    else -> 4
                }
                zoneDur[zIdx] += dtMs
                zoneDist[zIdx] += dist
            }
        }

        val totalMovingDur = zoneDur.sum().coerceAtLeast(1L)
        val zones = (0..4).map { idx ->
            SpeedZoneBucket(
                zoneIndex = idx + 1,
                minSpeedMps = if (idx == 0) 0f else bounds[idx - 1],
                maxSpeedMps = if (idx < 4) bounds[idx] else null,
                durationMs = zoneDur[idx],
                distanceMeters = zoneDist[idx],
                timeShareFraction = (zoneDur[idx].toFloat() / totalMovingDur.toFloat()).coerceIn(0f, 1f)
            )
        }

        // First half vs. second half by distance
        val halfDist = totalDist / 2.0
        var accumDist = 0.0
        var firstDist = 0.0
        var firstDurMs = 0L
        var secondDist = 0.0
        var secondDurMs = 0L
        for (k in segDistances.indices) {
            val d = segDistances[k]
            val t = segDurationsMs[k]
            if (accumDist + d <= halfDist) {
                firstDist += d
                firstDurMs += t
            } else if (accumDist >= halfDist) {
                secondDist += d
                secondDurMs += t
            } else {
                val remFirst = (halfDist - accumDist).coerceIn(0.0, d)
                val frac = if (d > 1e-6) remFirst / d else 0.5
                firstDist += remFirst
                firstDurMs += (t * frac).toLong()
                secondDist += (d - remFirst)
                secondDurMs += (t * (1.0 - frac)).toLong()
            }
            accumDist += d
        }

        val firstAvg = if (firstDurMs >= 1_000L) (firstDist / (firstDurMs / 1000.0)).toFloat() else 0f
        val secondAvg = if (secondDurMs >= 1_000L) (secondDist / (secondDurMs / 1000.0)).toFloat() else 0f

        val (fadePct, strategy) = if (totalDist < 200.0 || firstAvg < 0.25f || secondAvg < 0.25f) {
            0f to PacingStrategy.INSUFFICIENT_DATA
        } else {
            // Positive value means 2nd half was faster (negative split!)
            val deltaPct = ((secondAvg - firstAvg) / firstAvg * 100f).coerceIn(-100f, 100f)
            val strat = when {
                deltaPct >= 2.5f -> PacingStrategy.NEGATIVE_SPLIT
                deltaPct <= -2.5f -> PacingStrategy.POSITIVE_SPLIT
                else -> PacingStrategy.EVEN_PACING
            }
            deltaPct to strat
        }

        // Consistency score from coefficient of variation of full splits (or 5 equal-distance blocks)
        val consistency = computeConsistencyScore(splits, segDistances, segDurationsMs, totalDist)

        return PacingAnalysis(
            zones = zones,
            firstHalfAvgSpeedMps = firstAvg,
            secondHalfAvgSpeedMps = secondAvg,
            fadePercent = fadePct,
            strategy = strategy,
            pacingConsistencyScore = consistency
        )
    }

    private fun computeConsistencyScore(
        splits: List<DistanceSplit>,
        segDistances: DoubleArray,
        segDurationsMs: LongArray,
        totalDist: Double
    ): Int {
        val speeds: List<Float> = if (splits.size >= 3) {
            // Drop tiny final partial split if < 70% of first split length
            val refLen = splits.first().distanceMeters
            splits.filter { it.distanceMeters >= refLen * 0.7 && it.avgSpeedMps > 0.2f }.map { it.avgSpeedMps }
        } else if (totalDist >= 250.0) {
            val buckets = 5
            val blockLen = totalDist / buckets
            val bDist = DoubleArray(buckets)
            val bDur = LongArray(buckets)
            var acc = 0.0
            for (k in segDistances.indices) {
                val bIdx = ((acc / blockLen).toInt()).coerceIn(0, buckets - 1)
                bDist[bIdx] += segDistances[k]
                bDur[bIdx] += segDurationsMs[k]
                acc += segDistances[k]
            }
            (0 until buckets).mapNotNull { i ->
                if (bDur[i] >= 1_000L && bDist[i] > 1.0) (bDist[i] / (bDur[i] / 1000.0)).toFloat() else null
            }
        } else {
            emptyList()
        }

        if (speeds.size < 2) return 0
        val mean = speeds.average()
        if (mean <= 1e-6) return 0
        val variance = speeds.map { (it - mean) * (it - mean) }.average()
        val cv = sqrt(variance) / mean // 0.0 = robotic even pacing, 0.35+ = erratic
        return ((1.0 - (cv / 0.35).coerceIn(0.0, 1.0)) * 100.0).toInt().coerceIn(0, 100)
    }

    private fun buildEmptyZones(bounds: FloatArray): List<SpeedZoneBucket> = (0..4).map { idx ->
        SpeedZoneBucket(
            zoneIndex = idx + 1,
            minSpeedMps = if (idx == 0) 0f else bounds[idx - 1],
            maxSpeedMps = if (idx < 4) bounds[idx] else null,
            durationMs = 0L,
            distanceMeters = 0.0,
            timeShareFraction = 0f
        )
    }
}
