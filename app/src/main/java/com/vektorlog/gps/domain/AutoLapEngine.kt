package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity

data class DetectedLap(
    val lapNumber: Int,
    val startPointIndex: Int,
    val endPointIndex: Int,
    val distanceMeters: Double,
    val durationMs: Long,
    val avgSpeedMps: Float,
    val elevationGainM: Double,
    val isFastestLap: Boolean = false
)

data class AutoLapResult(
    val laps: List<DetectedLap>,
    val fastestLapNumber: Int?,
    val avgLapDurationMs: Long,
    val lapConsistencyPct: Int
)

/**
 * Automatic closed-circuit / stadium / loop lap detector using spatial start-finish gate
 * hysteresis: a new lap triggers only after departing beyond [departRadiusM] and re-entering
 * within [gateRadiusM] of the start anchor with at least [minLapDistanceM] covered.
 */
object AutoLapEngine {

    fun detectLaps(
        points: List<TrackPointEntity>,
        gateRadiusM: Double = 40.0,
        departRadiusM: Double = 90.0,
        minLapDistanceM: Double = 250.0,
        minLapDurationMs: Long = 15_000L
    ): AutoLapResult {
        if (points.size < 6) {
            return AutoLapResult(emptyList(), null, 0L, 0)
        }
        val sorted = points.sortedBy { it.timestampMs }
        val anchorLat = sorted.first().latitude
        val anchorLon = sorted.first().longitude

        val cumDist = DoubleArray(sorted.size)
        for (i in 1 until sorted.size) {
            cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(
                sorted[i - 1].latitude, sorted[i - 1].longitude,
                sorted[i].latitude, sorted[i].longitude
            )
        }

        val rawLaps = mutableListOf<DetectedLap>()
        var lapStartIdx = 0
        var hasDeparted = false
        var bestEntryIdx = -1
        var bestEntryDistToAnchor = Double.POSITIVE_INFINITY

        fun closeLapAt(endIdx: Int) {
            val dist = cumDist[endIdx] - cumDist[lapStartIdx]
            val dur = (sorted[endIdx].timestampMs - sorted[lapStartIdx].timestampMs).coerceAtLeast(1_000L)
            if (dist >= minLapDistanceM && dur >= minLapDurationMs) {
                val alts = sorted.subList(lapStartIdx, endIdx + 1).map { it.altitudeM }
                val (gain, _) = BarometerAltitudeEngine.computeGainLoss(alts)
                rawLaps.add(
                    DetectedLap(
                        lapNumber = rawLaps.size + 1,
                        startPointIndex = lapStartIdx,
                        endPointIndex = endIdx,
                        distanceMeters = dist,
                        durationMs = dur,
                        avgSpeedMps = (dist / (dur / 1000.0)).toFloat(),
                        elevationGainM = gain
                    )
                )
                lapStartIdx = endIdx
            }
        }

        for (i in 1 until sorted.size) {
            val dAnchor = GeoMath.distanceMeters(anchorLat, anchorLon, sorted[i].latitude, sorted[i].longitude)
            val lapDistSoFar = cumDist[i] - cumDist[lapStartIdx]

            if (!hasDeparted) {
                if (dAnchor >= departRadiusM && lapDistSoFar >= departRadiusM) {
                    hasDeparted = true
                }
            } else {
                if (dAnchor <= gateRadiusM && lapDistSoFar >= minLapDistanceM) {
                    // Track closest point inside the start-finish gate
                    if (dAnchor < bestEntryDistToAnchor) {
                        bestEntryDistToAnchor = dAnchor
                        bestEntryIdx = i
                    }
                } else if (bestEntryIdx != -1) {
                    // Exited gate after passing closest approach -> finalize lap at exact closest approach
                    closeLapAt(bestEntryIdx)
                    hasDeparted = dAnchor >= departRadiusM
                    bestEntryIdx = -1
                    bestEntryDistToAnchor = Double.POSITIVE_INFINITY
                }
            }
        }

        // If track ended right inside the start-finish gate, close the final lap too
        if (bestEntryIdx != -1) {
            closeLapAt(bestEntryIdx)
        }

        // Only report circuit laps when at least 2 laps were detected (a single loop isn't a multi-lap circuit,
        // unless caller still wants to inspect single complete loop — wait: 2+ laps distinguishes circuits cleanly)
        if (rawLaps.size < 2) {
            return AutoLapResult(emptyList(), null, 0L, 0)
        }

        val fastest = rawLaps.maxByOrNull { it.avgSpeedMps }
        val tagged = rawLaps.map { it.copy(isFastestLap = it.lapNumber == fastest?.lapNumber) }
        val avgDur = tagged.map { it.durationMs }.average().toLong()
        val meanSpd = tagged.map { it.avgSpeedMps.toDouble() }.average().coerceAtLeast(1e-6)
        val variance = tagged.map { (it.avgSpeedMps - meanSpd) * (it.avgSpeedMps - meanSpd) }.average()
        val cv = kotlin.math.sqrt(variance) / meanSpd
        val consistency = ((1.0 - (cv / 0.25).coerceIn(0.0, 1.0)) * 100.0).toInt().coerceIn(0, 100)

        return AutoLapResult(
            laps = tagged,
            fastestLapNumber = fastest?.lapNumber,
            avgLapDurationMs = avgDur,
            lapConsistencyPct = consistency
        )
    }
}
