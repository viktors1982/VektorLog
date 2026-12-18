package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.abs

data class ComparisonStationDelta(
    val progressFraction: Float,
    val distanceMeters: Double,
    /** Negative = current track is AHEAD (faster) than reference; Positive = BEHIND (slower). */
    val cumulativeTimeDeltaSec: Float,
    val speedDeltaMps: Float
)

data class TrackComparisonSummary(
    val referenceTrackName: String,
    val totalDistanceComparedM: Double,
    /** Negative means current track finished faster than reference by |finalTimeDeltaSec| seconds. */
    val finalTimeDeltaSec: Float,
    val avgSpeedDeltaMps: Float,
    val maxAheadSec: Float,
    val maxBehindSec: Float,
    val bestGainProgressPct: Int,
    val worstLossProgressPct: Int,
    val stations: List<ComparisonStationDelta>,
    val isValid: Boolean
)

/**
 * Distance-Aligned Route Comparison & Split-Delta Engine:
 * Resamples two matched tracks onto uniform cumulative distance stations (0%..100%)
 * to compute exact cumulative ahead/behind time delta curves, speed deltas, and
 * biggest gain/loss segments (matching Strava Matched Runs & Garmin Compare Activity locally).
 */
object TrackComparisonEngine {

    fun compareByDistance(
        currentPoints: List<TrackPointEntity>,
        referencePoints: List<TrackPointEntity>,
        referenceName: String,
        stationCount: Int = 40
    ): TrackComparisonSummary {
        if (currentPoints.size < 4 || referencePoints.size < 4) return emptySummary(referenceName)

        val curProfile = buildDistanceTimeProfile(currentPoints.sortedBy { it.timestampMs })
        val refProfile = buildDistanceTimeProfile(referencePoints.sortedBy { it.timestampMs })

        val curDist = curProfile.distances.lastOrNull() ?: 0.0
        val refDist = refProfile.distances.lastOrNull() ?: 0.0
        val comparedDist = minOf(curDist, refDist)
        if (comparedDist < 50.0) return emptySummary(referenceName)

        val count = stationCount.coerceIn(10, 100)
        val stations = ArrayList<ComparisonStationDelta>(count + 1)

        var maxAhead = 0f
        var maxBehind = 0f
        var bestGainDelta = Float.POSITIVE_INFINITY // most negative segment slope = fastest gain
        var bestGainPct = 0
        var worstLossDelta = Float.NEGATIVE_INFINITY
        var worstLossPct = 0
        var prevDelta = 0f

        for (s in 0..count) {
            val frac = s.toFloat() / count.toFloat()
            val d = comparedDist * frac
            val tCur = interpolateTimeSec(curProfile, d)
            val tRef = interpolateTimeSec(refProfile, d)
            val delta = (tCur - tRef).toFloat() // negative = ahead of reference

            val vCur = interpolateSpeedMps(curProfile, d)
            val vRef = interpolateSpeedMps(refProfile, d)
            val speedDelta = (vCur - vRef).toFloat()

            if (delta < 0f && abs(delta) > maxAhead) maxAhead = abs(delta)
            if (delta > 0f && delta > maxBehind) maxBehind = delta

            if (s > 0) {
                val segDelta = delta - prevDelta
                if (segDelta < bestGainDelta) {
                    bestGainDelta = segDelta
                    bestGainPct = (frac * 100f).toInt()
                }
                if (segDelta > worstLossDelta) {
                    worstLossDelta = segDelta
                    worstLossPct = (frac * 100f).toInt()
                }
            }
            prevDelta = delta
            stations.add(
                ComparisonStationDelta(
                    progressFraction = frac,
                    distanceMeters = d,
                    cumulativeTimeDeltaSec = delta,
                    speedDeltaMps = speedDelta
                )
            )
        }

        val curTotalSec = interpolateTimeSec(curProfile, comparedDist).coerceAtLeast(1.0)
        val refTotalSec = interpolateTimeSec(refProfile, comparedDist).coerceAtLeast(1.0)
        val avgSpeedDelta = ((comparedDist / curTotalSec) - (comparedDist / refTotalSec)).toFloat()

        return TrackComparisonSummary(
            referenceTrackName = referenceName,
            totalDistanceComparedM = comparedDist,
            finalTimeDeltaSec = stations.last().cumulativeTimeDeltaSec,
            avgSpeedDeltaMps = avgSpeedDelta,
            maxAheadSec = maxAhead,
            maxBehindSec = maxBehind,
            bestGainProgressPct = bestGainPct,
            worstLossProgressPct = worstLossPct,
            stations = stations,
            isValid = true
        )
    }

    private data class DistanceTimeProfile(
        val distances: DoubleArray,
        val elapsedSec: DoubleArray,
        val speeds: DoubleArray
    )

    private fun buildDistanceTimeProfile(sorted: List<TrackPointEntity>): DistanceTimeProfile {
        val n = sorted.size
        val dists = DoubleArray(n)
        val times = DoubleArray(n)
        val speeds = DoubleArray(n)
        val t0 = sorted.first().timestampMs
        var accDist = 0.0
        for (i in sorted.indices) {
            times[i] = ((sorted[i].timestampMs - t0) / 1000.0).coerceAtLeast(0.0)
            if (i > 0) {
                val seg = GeoMath.distanceMeters(
                    sorted[i - 1].latitude,
                    sorted[i - 1].longitude,
                    sorted[i].latitude,
                    sorted[i].longitude
                )
                accDist += seg
                val dt = (times[i] - times[i - 1]).coerceAtLeast(0.2)
                val rawSpd = sorted[i].speedMps
                speeds[i] = if (rawSpd.isFinite() && rawSpd > 0.05f) rawSpd.toDouble() else (seg / dt).coerceAtMost(80.0)
            } else {
                val rawSpd0 = sorted[0].speedMps
                speeds[0] = if (rawSpd0.isFinite() && rawSpd0 > 0f) rawSpd0.toDouble() else 0.0
            }
            dists[i] = accDist
        }
        return DistanceTimeProfile(dists, times, speeds)
    }

    private fun interpolateTimeSec(profile: DistanceTimeProfile, targetDistM: Double): Double {
        val d = profile.distances
        if (d.isEmpty() || targetDistM <= d.first()) return profile.elapsedSec.firstOrNull() ?: 0.0
        if (targetDistM >= d.last()) return profile.elapsedSec.last()
        var lo = 0
        var hi = d.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (d[mid] <= targetDistM) lo = mid else hi = mid
        }
        val span = (d[hi] - d[lo]).coerceAtLeast(1e-6)
        val frac = ((targetDistM - d[lo]) / span).coerceIn(0.0, 1.0)
        return profile.elapsedSec[lo] + (profile.elapsedSec[hi] - profile.elapsedSec[lo]) * frac
    }

    private fun interpolateSpeedMps(profile: DistanceTimeProfile, targetDistM: Double): Double {
        val d = profile.distances
        if (d.isEmpty() || targetDistM <= d.first()) return profile.speeds.firstOrNull() ?: 0.0
        if (targetDistM >= d.last()) return profile.speeds.last()
        var lo = 0
        var hi = d.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (d[mid] <= targetDistM) lo = mid else hi = mid
        }
        val span = (d[hi] - d[lo]).coerceAtLeast(1e-6)
        val frac = ((targetDistM - d[lo]) / span).coerceIn(0.0, 1.0)
        return profile.speeds[lo] + (profile.speeds[hi] - profile.speeds[lo]) * frac
    }

    private fun emptySummary(refName: String) = TrackComparisonSummary(
        referenceTrackName = refName,
        totalDistanceComparedM = 0.0,
        finalTimeDeltaSec = 0f,
        avgSpeedDeltaMps = 0f,
        maxAheadSec = 0f,
        maxBehindSec = 0f,
        bestGainProgressPct = 0,
        worstLossProgressPct = 0,
        stations = emptyList(),
        isValid = false
    )
}
