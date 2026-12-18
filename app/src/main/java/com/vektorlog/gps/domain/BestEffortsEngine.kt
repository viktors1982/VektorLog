package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.max

data class BestDistanceEffort(
    val label: String,
    val targetDistanceM: Double,
    val elapsedMs: Long,
    val avgSpeedMps: Float,
    val startPointIndex: Int,
    val endPointIndex: Int,
    val trackId: Long = 0L,
    val trackName: String = ""
)

data class SpeedDurationPoint(
    val label: String,
    val windowSeconds: Int,
    val peakAvgSpeedMps: Float,
    val distanceMeters: Double
)

data class BestEffortsResult(
    val distanceEfforts: List<BestDistanceEffort>,
    val speedDurationCurve: List<SpeedDurationPoint>
)

/**
 * Strava/Runalyze-grade Best Efforts & Intervals.icu-style Speed-Duration Curve engine:
 * - Two-pointer sliding window over cumulative distance with exact linear boundary interpolation
 * - Two-pointer sliding window over elapsed time for peak sustained speed across 5s..60m windows
 */
object BestEffortsEngine {

    val STANDARD_DISTANCES: List<Pair<String, Double>> = listOf(
        "100m" to 100.0,
        "400m" to 400.0,
        "1 km" to 1_000.0,
        "5 km" to 5_000.0,
        "10 km" to 10_000.0,
        "21.1 km" to 21_097.5
    )

    val SPEED_DURATION_WINDOWS: List<Pair<String, Int>> = listOf(
        "5s" to 5,
        "30s" to 30,
        "1m" to 60,
        "5m" to 300,
        "20m" to 1_200,
        "60m" to 3_600
    )

    fun analyzeTrack(
        points: List<TrackPointEntity>,
        trackId: Long = 0L,
        trackName: String = ""
    ): BestEffortsResult {
        if (points.size < 2) {
            return BestEffortsResult(emptyList(), emptyList())
        }
        val sorted = points.sortedBy { it.timestampMs }
        val n = sorted.size
        val cumDist = DoubleArray(n)
        val timesMs = LongArray(n)
        timesMs[0] = sorted[0].timestampMs

        for (i in 1 until n) {
            timesMs[i] = max(sorted[i].timestampMs, timesMs[i - 1])
            val segDist = GeoMath.distanceMeters(
                sorted[i - 1].latitude, sorted[i - 1].longitude,
                sorted[i].latitude, sorted[i].longitude
            )
            val dtSec = ((timesMs[i] - timesMs[i - 1]) / 1000.0).coerceAtLeast(0.001)
            // Guard against corrupt single-step teleport spikes skewing PRs
            val cleanSeg = if (segDist > 150.0 && segDist / dtSec > 320.0) 0.0 else segDist
            cumDist[i] = cumDist[i - 1] + cleanSeg
        }

        val totalDist = cumDist[n - 1]
        val totalDurMs = timesMs[n - 1] - timesMs[0]

        val efforts = mutableListOf<BestDistanceEffort>()
        for ((label, targetM) in STANDARD_DISTANCES) {
            if (totalDist + 1e-6 < targetM) continue
            findFastestDistanceWindow(cumDist, timesMs, targetM)?.let { (bestMs, sIdx, eIdx) ->
                if (bestMs > 0L) {
                    val avgSpeed = (targetM / (bestMs / 1000.0)).toFloat()
                    if (avgSpeed <= 320f) {
                        efforts.add(
                            BestDistanceEffort(
                                label = label,
                                targetDistanceM = targetM,
                                elapsedMs = bestMs,
                                avgSpeedMps = avgSpeed,
                                startPointIndex = sIdx,
                                endPointIndex = eIdx,
                                trackId = trackId,
                                trackName = trackName
                            )
                        )
                    }
                }
            }
        }

        val sdc = mutableListOf<SpeedDurationPoint>()
        for ((label, windowSec) in SPEED_DURATION_WINDOWS) {
            val windowMs = windowSec * 1_000L
            if (totalDurMs < windowMs) continue
            val maxDist = findMaxDistanceInTimeWindow(cumDist, timesMs, windowMs)
            if (maxDist > 0.5) {
                val spd = (maxDist / windowSec.toDouble()).toFloat()
                if (spd <= 320f) {
                    sdc.add(
                        SpeedDurationPoint(
                            label = label,
                            windowSeconds = windowSec,
                            peakAvgSpeedMps = spd,
                            distanceMeters = maxDist
                        )
                    )
                }
            }
        }

        return BestEffortsResult(distanceEfforts = efforts, speedDurationCurve = sdc)
    }

    /**
     * O(N) two-pass (left-anchored + right-anchored) sliding window with exact linear timestamp
     * interpolation at the floating boundary. Checking both knot-anchored directions guarantees
     * the exact global optimum for any continuous piecewise-linear distance-time curve.
     */
    internal fun findFastestDistanceWindow(
        cumDist: DoubleArray,
        timesMs: LongArray,
        targetDistanceM: Double
    ): Triple<Long, Int, Int>? {
        val n = cumDist.size
        if (n < 2 || targetDistanceM <= 0.0 || cumDist[n - 1] < targetDistanceM) return null

        var bestElapsedMs = Long.MAX_VALUE
        var bestStart = 0
        var bestEnd = 0

        // Pass 1: anchor left at knot `left`, interpolate exact crossing time on the right
        var right = 1
        for (left in 0 until n - 1) {
            val targetCum = cumDist[left] + targetDistanceM
            while (right < n && cumDist[right] < targetCum) {
                right++
            }
            if (right >= n) break

            val dPrev = cumDist[right - 1]
            val dCur = cumDist[right]
            val segSpan = dCur - dPrev
            val frac = if (segSpan > 1e-6) ((targetCum - dPrev) / segSpan).coerceIn(0.0, 1.0) else 1.0
            val interpolatedEndMs = timesMs[right - 1] + ((timesMs[right] - timesMs[right - 1]) * frac).toLong()
            val elapsed = interpolatedEndMs - timesMs[left]
            if (elapsed in 1L until bestElapsedMs) {
                bestElapsedMs = elapsed
                bestStart = left
                bestEnd = right
            }
        }

        // Pass 2: anchor right at knot `r`, interpolate exact start time on the left
        var left = 0
        for (r in 1 until n) {
            val startTargetCum = cumDist[r] - targetDistanceM
            if (startTargetCum < cumDist[0] - 1e-6) continue
            while (left + 1 < r && cumDist[left + 1] <= startTargetCum) {
                left++
            }
            val d0 = cumDist[left]
            val d1 = cumDist[left + 1]
            val segSpan = d1 - d0
            val frac = if (segSpan > 1e-6) ((startTargetCum - d0) / segSpan).coerceIn(0.0, 1.0) else 0.0
            val interpolatedStartMs = timesMs[left] + ((timesMs[left + 1] - timesMs[left]) * frac).toLong()
            val elapsed = timesMs[r] - interpolatedStartMs
            if (elapsed in 1L until bestElapsedMs) {
                bestElapsedMs = elapsed
                bestStart = left
                bestEnd = r
            }
        }

        return if (bestElapsedMs < Long.MAX_VALUE) Triple(bestElapsedMs, bestStart, bestEnd) else null
    }

    /**
     * O(N) two-pass (left-anchored + right-anchored) sliding window finding exact max distance
     * covered in any continuous [windowMs] interval.
     */
    internal fun findMaxDistanceInTimeWindow(
        cumDist: DoubleArray,
        timesMs: LongArray,
        windowMs: Long
    ): Double {
        val n = cumDist.size
        if (n < 2 || windowMs <= 0L) return 0.0
        var maxDist = 0.0

        // Pass 1: anchor window start at knot `left`, interpolate distance at `left + windowMs`
        var right = 1
        for (left in 0 until n - 1) {
            val targetTime = timesMs[left] + windowMs
            while (right < n && timesMs[right] < targetTime) {
                right++
            }
            if (right >= n) break

            val tPrev = timesMs[right - 1]
            val tCur = timesMs[right]
            val tSpan = (tCur - tPrev).toDouble()
            val frac = if (tSpan > 1e-6) ((targetTime - tPrev) / tSpan).coerceIn(0.0, 1.0) else 1.0
            val interpDist = cumDist[right - 1] + (cumDist[right] - cumDist[right - 1]) * frac
            val covered = interpDist - cumDist[left]
            if (covered > maxDist) maxDist = covered
        }

        // Pass 2: anchor window end at knot `r`, interpolate distance at `r - windowMs`
        var left = 0
        for (r in 1 until n) {
            val startTargetTime = timesMs[r] - windowMs
            if (startTargetTime < timesMs[0]) continue
            while (left + 1 < r && timesMs[left + 1] <= startTargetTime) {
                left++
            }
            val t0 = timesMs[left]
            val t1 = timesMs[left + 1]
            val tSpan = (t1 - t0).toDouble()
            val frac = if (tSpan > 1e-6) ((startTargetTime - t0) / tSpan).coerceIn(0.0, 1.0) else 0.0
            val interpStartDist = cumDist[left] + (cumDist[left + 1] - cumDist[left]) * frac
            val covered = cumDist[r] - interpStartDist
            if (covered > maxDist) maxDist = covered
        }
        return maxDist
    }
}
