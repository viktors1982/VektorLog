package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode

sealed class TimelineSegment {
    abstract val startTimeMs: Long
    abstract val endTimeMs: Long
    val durationMs: Long get() = (endTimeMs - startTimeMs).coerceAtLeast(0L)

    data class Stay(
        override val startTimeMs: Long,
        override val endTimeMs: Long,
        val latitude: Double,
        val longitude: Double,
        val matchedPlaceName: String?,
        val matchedPlaceId: Long?,
        val pointCount: Int
    ) : TimelineSegment()

    data class Trip(
        override val startTimeMs: Long,
        override val endTimeMs: Long,
        val transportMode: TransportMode,
        val distanceMeters: Double,
        val avgSpeedMps: Float,
        val maxSpeedMps: Float,
        val elevationGainM: Double,
        val startLat: Double,
        val startLon: Double,
        val endLat: Double,
        val endLon: Double,
        val trackIds: Set<Long>,
        val points: List<TrackPointEntity>
    ) : TimelineSegment()
}

/**
 * Converts a chronological sequence of GPS track points into a semantic Google-Timeline / Arc-style
 * sequence of Stays (stationary visits matched against Saved Places) and Trips (classified by transport mode).
 */
object TimelineSegmentationEngine {

    fun segment(
        points: List<TrackPointEntity>,
        savedPlaces: List<SavedPlaceEntity>,
        stayRadiusMeters: Double = 75.0,
        minStayDurationMs: Long = 3 * 60_000L, // 3 minutes
        minTripDistanceMeters: Double = 40.0,
        maxTripGapMs: Long = 20 * 60_000L // split disconnected trips across >20 min tracking gaps
    ): List<TimelineSegment> {
        if (points.isEmpty()) return emptyList()
        val sorted = points.sortedBy { it.timestampMs }
        if (sorted.size == 1) {
            val p = sorted.first()
            val match = findMatchingPlace(p.latitude, p.longitude, savedPlaces)
            return listOf(
                TimelineSegment.Stay(
                    startTimeMs = p.timestampMs,
                    endTimeMs = p.timestampMs,
                    latitude = p.latitude,
                    longitude = p.longitude,
                    matchedPlaceName = match?.name,
                    matchedPlaceId = match?.id,
                    pointCount = 1
                )
            )
        }

        // Step 1: detect stationary stay clusters via spatial-temporal diameter scanning
        val stayRanges = mutableListOf<IntRange>()
        var i = 0
        while (i < sorted.size) {
            val anchor = sorted[i]
            var j = i + 1
            var sumLat = anchor.latitude
            var sumLon = anchor.longitude
            var count = 1
            while (j < sorted.size) {
                val cLat = sumLat / count
                val cLon = sumLon / count
                val d = GeoMath.distanceMeters(cLat, cLon, sorted[j].latitude, sorted[j].longitude)
                if (d <= stayRadiusMeters) {
                    sumLat += sorted[j].latitude
                    sumLon += sorted[j].longitude
                    count++
                    j++
                } else {
                    break
                }
            }
            val lastIdx = j - 1
            val duration = sorted[lastIdx].timestampMs - sorted[i].timestampMs
            if (duration >= minStayDurationMs && count >= 2) {
                stayRanges.add(i..lastIdx)
                i = j
            } else {
                i++
            }
        }

        // Step 2: build alternating Trip and Stay segments
        val segments = mutableListOf<TimelineSegment>()
        var cursor = 0

        for (range in stayRanges) {
            if (range.first > cursor) {
                val tripPoints = sorted.subList(cursor, (range.first + 1).coerceAtMost(sorted.size))
                addTripsSplitByGaps(tripPoints, minTripDistanceMeters, maxTripGapMs, segments)
            }
            val stayPoints = sorted.subList(range.first, range.last + 1)
            val avgLat = stayPoints.map { it.latitude }.average()
            val avgLon = stayPoints.map { it.longitude }.average()
            val match = findMatchingPlace(avgLat, avgLon, savedPlaces)
            segments.add(
                TimelineSegment.Stay(
                    startTimeMs = stayPoints.first().timestampMs,
                    endTimeMs = stayPoints.last().timestampMs,
                    latitude = avgLat,
                    longitude = avgLon,
                    matchedPlaceName = match?.name,
                    matchedPlaceId = match?.id,
                    pointCount = stayPoints.size
                )
            )
            // Keep stay's last point as departure anchor for any subsequent trip
            cursor = range.last
        }

        if (cursor < sorted.size - 1) {
            val remaining = sorted.subList(cursor, sorted.size)
            addTripsSplitByGaps(remaining, minTripDistanceMeters, maxTripGapMs, segments)
        } else if (segments.isEmpty()) {
            addTripsSplitByGaps(sorted, 0.0, maxTripGapMs, segments)
        }

        return segments
    }

    private fun addTripsSplitByGaps(
        tripPoints: List<TrackPointEntity>,
        minDistanceM: Double,
        maxTripGapMs: Long,
        out: MutableList<TimelineSegment>
    ) {
        if (tripPoints.size < 2) return
        var segStart = 0
        for (i in 1 until tripPoints.size) {
            val prev = tripPoints[i - 1]
            val cur = tripPoints[i]
            val dt = cur.timestampMs - prev.timestampMs
            val trackChangedWithJump = prev.trackId != cur.trackId &&
                (dt > 5 * 60_000L || GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude) > 250.0)
            if (dt > maxTripGapMs || trackChangedWithJump) {
                buildTrip(tripPoints.subList(segStart, i), minDistanceM)?.let { out.add(it) }
                segStart = i
            }
        }
        buildTrip(tripPoints.subList(segStart, tripPoints.size), minDistanceM)?.let { out.add(it) }
    }

    private fun buildTrip(
        tripPoints: List<TrackPointEntity>,
        minDistanceM: Double
    ): TimelineSegment.Trip? {
        if (tripPoints.size < 2) return null
        var distance = 0.0
        var maxSpeed = 0f
        for (i in 1 until tripPoints.size) {
            val prev = tripPoints[i - 1]
            val cur = tripPoints[i]
            val seg = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            distance += seg
            val s = if (cur.speedMps > 0f) {
                cur.speedMps
            } else {
                val dt = (cur.timestampMs - prev.timestampMs) / 1000.0
                if (dt > 0.2) (seg / dt).toFloat() else 0f
            }
            if (s > maxSpeed && s < 350f) maxSpeed = s
        }
        if (distance < minDistanceM) return null

        val durationMs = (tripPoints.last().timestampMs - tripPoints.first().timestampMs).coerceAtLeast(1_000L)
        val avgSpeed = (distance / (durationMs / 1000.0)).toFloat()
        val mode = ActivityModeClassifier.classifyPoints(tripPoints)
        val (gain, _) = BarometerAltitudeEngine.computeGainLoss(tripPoints.map { it.altitudeM })

        return TimelineSegment.Trip(
            startTimeMs = tripPoints.first().timestampMs,
            endTimeMs = tripPoints.last().timestampMs,
            transportMode = mode,
            distanceMeters = distance,
            avgSpeedMps = avgSpeed,
            maxSpeedMps = maxOf(maxSpeed, avgSpeed),
            elevationGainM = gain,
            startLat = tripPoints.first().latitude,
            startLon = tripPoints.first().longitude,
            endLat = tripPoints.last().latitude,
            endLon = tripPoints.last().longitude,
            trackIds = tripPoints.mapTo(HashSet()) { it.trackId },
            points = tripPoints
        )
    }

    private fun findMatchingPlace(
        lat: Double,
        lon: Double,
        places: List<SavedPlaceEntity>
    ): SavedPlaceEntity? {
        var best: SavedPlaceEntity? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (p in places) {
            val d = GeoMath.distanceMeters(lat, lon, p.latitude, p.longitude)
            if (d <= p.radiusMeters.toDouble() && d < bestDist) {
                bestDist = d
                best = p
            }
        }
        return best
    }
}
