package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity

/**
 * Post-processing toolkit for recorded or imported tracks:
 * - Douglas-Peucker simplification (meter tolerance)
 * - Statistical GPS glitch / teleport spike cleaner
 * - Start/end trim
 * - Split track into two parts
 * - Merge multiple tracks chronologically
 * - Recompute exact TrackEntity metrics from edited point list
 */
object TrackEditorEngine {

    /**
     * Simplifies a track using the Ramer-Douglas-Peucker algorithm with perpendicular
     * distance measured in meters. Always preserves first and last points.
     */
    fun simplifyDouglasPeucker(
        points: List<TrackPointEntity>,
        toleranceMeters: Double
    ): List<TrackPointEntity> {
        if (points.size <= 2 || toleranceMeters <= 0.0) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true

        // Iterative stack avoids StackOverflowError on 100k+ point tracks
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)

        while (stack.isNotEmpty()) {
            val (startIdx, endIdx) = stack.removeLast()
            var maxDist = -1.0
            var maxIdx = -1
            val a = points[startIdx]
            val b = points[endIdx]

            for (i in (startIdx + 1) until endIdx) {
                val p = points[i]
                val d = GeoMath.perpendicularDistanceMeters(
                    p.latitude, p.longitude,
                    a.latitude, a.longitude,
                    b.latitude, b.longitude
                )
                if (d > maxDist) {
                    maxDist = d
                    maxIdx = i
                }
            }

            if (maxDist > toleranceMeters && maxIdx != -1) {
                keep[maxIdx] = true
                stack.addLast(startIdx to maxIdx)
                stack.addLast(maxIdx to endIdx)
            }
        }

        val result = ArrayList<TrackPointEntity>(points.size)
        for (i in points.indices) {
            if (keep[i]) result.add(points[i])
        }
        return result
    }

    /**
     * Removes GPS spike outliers where implied speed from the last kept point exceeds maxSpeedMps
     * OR accuracy exceeds maxAccuracyMeters.
     */
    fun removeOutliers(
        points: List<TrackPointEntity>,
        maxSpeedMps: Float = 100f,
        maxAccuracyMeters: Float = 65f
    ): List<TrackPointEntity> {
        if (points.size <= 2) return points
        val sorted = points.sortedBy { it.timestampMs }
        val accFiltered = sorted.filter { it.accuracyM <= 0f || it.accuracyM <= maxAccuracyMeters }
        if (accFiltered.size < 2) return sorted

        fun isPlausibleTransition(a: TrackPointEntity, b: TrackPointEntity): Boolean {
            val dtSec = ((b.timestampMs - a.timestampMs) / 1000.0).coerceAtLeast(0.5)
            val dist = GeoMath.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            return (dist / dtSec) <= maxSpeedMps.toDouble() || dist < 40.0
        }

        // Skip leading cold-start glitch spike(s) if the next pair of points is mutually consistent
        var startIdx = 0
        while (startIdx + 2 < accFiltered.size &&
            !isPlausibleTransition(accFiltered[startIdx], accFiltered[startIdx + 1]) &&
            isPlausibleTransition(accFiltered[startIdx + 1], accFiltered[startIdx + 2])
        ) {
            startIdx++
        }

        val result = ArrayList<TrackPointEntity>(accFiltered.size - startIdx)
        result.add(accFiltered[startIdx])
        for (i in (startIdx + 1) until accFiltered.size) {
            val p = accFiltered[i]
            val prev = result.last()
            if (isPlausibleTransition(prev, p)) {
                result.add(p)
            }
        }
        return if (result.size >= 2) result else sorted
    }

    /**
     * Trims the track to inclusive index bounds [startIndex, endIndex].
     */
    fun trim(
        points: List<TrackPointEntity>,
        startIndex: Int,
        endIndex: Int
    ): List<TrackPointEntity> {
        if (points.size <= 2) return points
        val s = startIndex.coerceIn(0, points.lastIndex - 1)
        val e = endIndex.coerceIn(s + 1, points.lastIndex)
        return points.subList(s, e + 1)
    }

    /**
     * Splits a track into two non-empty point lists at splitIndex.
     */
    fun split(
        points: List<TrackPointEntity>,
        splitIndex: Int
    ): Pair<List<TrackPointEntity>, List<TrackPointEntity>>? {
        if (points.size < 4) return null
        val idx = splitIndex.coerceIn(1, points.lastIndex - 1)
        return points.subList(0, idx + 1) to points.subList(idx, points.size)
    }

    /**
     * Reverses a track's geographic traversal order (Finish -> Start) while reconstructing
     * strictly monotonic chronological timestamps and flipped bearings/grades so the reversed
     * copy works immediately as a return/out-and-back Ghost Reference Route.
     */
    fun reverseTrackPoints(
        points: List<TrackPointEntity>,
        targetTrackId: Long
    ): List<TrackPointEntity> {
        if (points.size < 2) return points.map { it.copy(id = 0L, trackId = targetTrackId) }
        val sorted = points.sortedBy { it.timestampMs }
        val startTs = sorted.first().timestampMs
        val reversed = sorted.asReversed()
        val out = ArrayList<TrackPointEntity>(reversed.size)
        var cursorTs = startTs

        for (i in reversed.indices) {
            val src = reversed[i]
            if (i > 0) {
                val origPrev = sorted[sorted.size - i]
                val origCur = sorted[sorted.size - 1 - i]
                val stepMs = (origPrev.timestampMs - origCur.timestampMs).coerceIn(1_000L, 120_000L)
                cursorTs += stepMs
            }
            val flippedBearing = ((src.bearingDeg + 180f) % 360f + 360f) % 360f
            out.add(
                src.copy(
                    id = 0L,
                    trackId = targetTrackId,
                    timestampMs = cursorTs,
                    bearingDeg = flippedBearing,
                    gradePercent = -src.gradePercent
                )
            )
        }
        return out
    }

    /**
     * Merges points from multiple tracks into a single chronological stream assigned to targetTrackId.
     */
    fun mergePoints(
        trackPointLists: List<List<TrackPointEntity>>,
        targetTrackId: Long
    ): List<TrackPointEntity> {
        return trackPointLists
            .flatten()
            .sortedBy { it.timestampMs }
            .map { it.copy(id = 0L, trackId = targetTrackId) }
    }

    /**
     * Recomputes all aggregate fields on a TrackEntity after editing, cleaning, or importing points.
     */
    fun recomputeTrackMetadata(
        base: TrackEntity,
        points: List<TrackPointEntity>,
        preserveManualMode: Boolean = false
    ): TrackEntity {
        if (points.isEmpty()) {
            return base.copy(
                distanceMeters = 0.0,
                movingDurationMs = 0L,
                totalDurationMs = 0L,
                avgSpeedMps = 0f,
                maxSpeedMps = 0f,
                minAltitudeM = null,
                maxAltitudeM = null,
                elevationGainM = 0.0,
                elevationLossM = 0.0,
                pointCount = 0
            )
        }
        val sorted = points.sortedBy { it.timestampMs }
        val analytics = TrackAnalyticsEngine.analyzeTrack(base, sorted)
        val mode = if (preserveManualMode && base.transportMode != com.vektorlog.gps.data.model.TransportMode.UNKNOWN) {
            base.transportMode
        } else {
            ActivityModeClassifier.classifyPoints(sorted)
        }
        return base.copy(
            startedAtMs = sorted.first().timestampMs,
            endedAtMs = if (base.isActive) null else sorted.last().timestampMs,
            transportMode = mode,
            distanceMeters = analytics.distanceMeters,
            movingDurationMs = analytics.movingDurationMs,
            totalDurationMs = analytics.totalDurationMs,
            avgSpeedMps = analytics.avgSpeedMovingMps,
            maxSpeedMps = analytics.maxSpeedMps,
            minAltitudeM = analytics.minAltitudeM,
            maxAltitudeM = analytics.maxAltitudeM,
            elevationGainM = analytics.elevationGainM,
            elevationLossM = analytics.elevationLossM,
            pointCount = sorted.size,
            startLat = sorted.first().latitude,
            startLon = sorted.first().longitude,
            endLat = sorted.last().latitude,
            endLon = sorted.last().longitude
        )
    }
}
