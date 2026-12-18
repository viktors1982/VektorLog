package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class MatchedRouteEffort(
    val trackId: Long,
    val trackName: String,
    val startedAtMs: Long,
    val distanceMeters: Double,
    val durationMs: Long,
    val avgSpeedMps: Float,
    val frechetDistanceM: Double,
    val similarityPercent: Int,
    val isReversedDirection: Boolean,
    val rank: Int, // 1 = PR (fastest avg speed / shortest duration)
    val deltaFromPrMs: Long
)

data class RouteMatchSummary(
    val currentTrackRank: Int,
    val totalMatchedEfforts: Int,
    val isPersonalBest: Boolean,
    val deltaFromPrMs: Long,
    val matchedEfforts: List<MatchedRouteEffort>
)

/**
 * Local-first Strava "Matched Runs / Commute PR" engine using Arc-Length Uniform Resampling
 * and exact Discrete Fréchet Distance ("dog-leash distance") in meters, supporting both
 * identical-direction and reversed out-and-back comparisons.
 */
object RouteSimilarityEngine {

    private const val RESAMPLE_COUNT = 28

    /**
     * Resamples a polyline to [sampleCount] points spaced uniformly by cumulative arc length.
     */
    fun resampleUniform(points: List<GeoPoint>, sampleCount: Int = RESAMPLE_COUNT): List<GeoPoint> {
        if (points.size < 2 || sampleCount < 2) return points
        val cumDist = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(
                points[i - 1].latitude, points[i - 1].longitude,
                points[i].latitude, points[i].longitude
            )
        }
        val total = cumDist.last()
        if (total < 1.0) return List(sampleCount) { points.first() }

        val out = ArrayList<GeoPoint>(sampleCount)
        var segIdx = 0
        for (k in 0 until sampleCount) {
            val target = total * (k.toDouble() / (sampleCount - 1).toDouble())
            while (segIdx < points.lastIndex - 1 && cumDist[segIdx + 1] < target) {
                segIdx++
            }
            val d0 = cumDist[segIdx]
            val d1 = cumDist[segIdx + 1]
            val span = (d1 - d0).coerceAtLeast(1e-6)
            val frac = ((target - d0) / span).coerceIn(0.0, 1.0)
            val a = points[segIdx]
            val b = points[segIdx + 1]
            out.add(
                GeoPoint(
                    latitude = a.latitude + (b.latitude - a.latitude) * frac,
                    longitude = a.longitude + (b.longitude - a.longitude) * frac
                )
            )
        }
        return out
    }

    /**
     * Exact Discrete Fréchet Distance in meters between two polylines via O(N*M) dynamic programming.
     */
    fun discreteFrechetMeters(a: List<GeoPoint>, b: List<GeoPoint>): Double {
        if (a.isEmpty() || b.isEmpty()) return Double.POSITIVE_INFINITY
        val n = a.size
        val m = b.size
        val dp = Array(n) { DoubleArray(m) }
        for (i in 0 until n) {
            for (j in 0 until m) {
                val d = GeoMath.distanceMeters(a[i].latitude, a[i].longitude, b[j].latitude, b[j].longitude)
                dp[i][j] = when {
                    i == 0 && j == 0 -> d
                    i == 0 -> max(dp[0][j - 1], d)
                    j == 0 -> max(dp[i - 1][0], d)
                    else -> max(min(min(dp[i - 1][j], dp[i][j - 1]), dp[i - 1][j - 1]), d)
                }
            }
        }
        return dp[n - 1][m - 1]
    }

    /**
     * Fast metadata-only pre-filter returning historical track IDs that could geometrically match
     * [targetTrack] (within ±22% length & endpoint proximity). Avoids loading all points in the DB.
     */
    fun selectCandidateTrackIds(
        targetTrack: TrackEntity,
        targetPoints: List<TrackPointEntity>,
        allTracks: List<TrackEntity>,
        maxFrechetRatio: Double = 0.08,
        minFrechetAllowanceM: Double = 90.0,
        maxFrechetCapM: Double = 450.0
    ): List<Long> {
        if (targetPoints.size < 4 || targetTrack.distanceMeters < 200.0) return emptyList()
        val allowedFrechetM = (targetTrack.distanceMeters * maxFrechetRatio)
            .coerceIn(minFrechetAllowanceM, maxFrechetCapM)
        val tsLat = targetPoints.first().latitude
        val tsLon = targetPoints.first().longitude
        val teLat = targetPoints.last().latitude
        val teLon = targetPoints.last().longitude

        val ids = ArrayList<Long>()
        for (other in allTracks) {
            if (other.id == targetTrack.id || other.isActive) continue
            if (other.distanceMeters < 200.0) continue
            val lengthRatio = other.distanceMeters / targetTrack.distanceMeters
            if (lengthRatio !in 0.78..1.22) continue

            val sLat = other.startLat
            val sLon = other.startLon
            val eLat = other.endLat
            val eLon = other.endLon
            if (sLat != null && sLon != null && eLat != null && eLon != null) {
                val fwdEndpointErr = max(
                    GeoMath.distanceMeters(tsLat, tsLon, sLat, sLon),
                    GeoMath.distanceMeters(teLat, teLon, eLat, eLon)
                )
                val revEndpointErr = max(
                    GeoMath.distanceMeters(tsLat, tsLon, eLat, eLon),
                    GeoMath.distanceMeters(teLat, teLon, sLat, sLon)
                )
                if (min(fwdEndpointErr, revEndpointErr) > allowedFrechetM * 1.5) continue
            }
            ids.add(other.id)
        }
        return ids
    }

    /**
     * Finds all historical tracks whose trajectory geometry matches [targetTrack]/[targetPoints],
     * ranks them by moving pace (PR = #1), and computes pace-normalized delta vs. Personal Record
     * (always >= 0 for rank >= 2, and exact when distances match).
     */
    fun findMatchedRoutes(
        targetTrack: TrackEntity,
        targetPoints: List<TrackPointEntity>,
        allTracks: List<TrackEntity>,
        allPointCoordsByTrack: Map<Long, List<PointCoordProjection>>,
        maxFrechetRatio: Double = 0.08,
        minFrechetAllowanceM: Double = 90.0,
        maxFrechetCapM: Double = 450.0
    ): RouteMatchSummary? {
        if (targetPoints.size < 4 || targetTrack.distanceMeters < 200.0) return null

        val targetGeo = targetPoints.map { GeoPoint(it.latitude, it.longitude) }
        val targetSignature = resampleUniform(targetGeo)
        val allowedFrechetM = (targetTrack.distanceMeters * maxFrechetRatio)
            .coerceIn(minFrechetAllowanceM, maxFrechetCapM)

        val candidates = mutableListOf<MatchedRouteEffort>()
        val targetDuration = if (targetTrack.movingDurationMs > 0L) targetTrack.movingDurationMs else targetTrack.totalDurationMs

        // Always include target itself as baseline
        candidates.add(
            MatchedRouteEffort(
                trackId = targetTrack.id,
                trackName = targetTrack.name,
                startedAtMs = targetTrack.startedAtMs,
                distanceMeters = targetTrack.distanceMeters,
                durationMs = targetDuration.coerceAtLeast(1_000L),
                avgSpeedMps = targetTrack.avgSpeedMps,
                frechetDistanceM = 0.0,
                similarityPercent = 100,
                isReversedDirection = false,
                rank = 1,
                deltaFromPrMs = 0L
            )
        )

        for (other in allTracks) {
            if (other.id == targetTrack.id || other.isActive) continue
            if (other.distanceMeters < 200.0) continue
            // Fast distance pre-filter: within ±22% length
            val lengthRatio = other.distanceMeters / targetTrack.distanceMeters
            if (lengthRatio !in 0.78..1.22) continue

            // Fast endpoint bounding check before Fréchet DP
            val sLat = other.startLat
            val sLon = other.startLon
            val eLat = other.endLat
            val eLon = other.endLon
            val tsLat = targetPoints.first().latitude
            val tsLon = targetPoints.first().longitude
            val teLat = targetPoints.last().latitude
            val teLon = targetPoints.last().longitude
            if (sLat != null && sLon != null && eLat != null && eLon != null) {
                val fwdEndpointErr = max(
                    GeoMath.distanceMeters(tsLat, tsLon, sLat, sLon),
                    GeoMath.distanceMeters(teLat, teLon, eLat, eLon)
                )
                val revEndpointErr = max(
                    GeoMath.distanceMeters(tsLat, tsLon, eLat, eLon),
                    GeoMath.distanceMeters(teLat, teLon, sLat, sLon)
                )
                if (min(fwdEndpointErr, revEndpointErr) > allowedFrechetM * 1.5) continue
            }

            val otherCoords = allPointCoordsByTrack[other.id] ?: continue
            if (otherCoords.size < 4) continue
            val otherGeo = otherCoords.map { GeoPoint(it.latitude, it.longitude) }
            val otherSig = resampleUniform(otherGeo)

            val fwdDist = discreteFrechetMeters(targetSignature, otherSig)
            val revDist = discreteFrechetMeters(targetSignature, otherSig.asReversed())
            val bestDist = min(fwdDist, revDist)
            val reversed = revDist < fwdDist

            if (bestDist <= allowedFrechetM) {
                val simPct = ((1.0 - (bestDist / (allowedFrechetM * 1.25))).coerceIn(0.0, 1.0) * 100.0).toInt()
                val dur = (if (other.movingDurationMs > 0L) other.movingDurationMs else other.totalDurationMs)
                    .coerceAtLeast(1_000L)
                candidates.add(
                    MatchedRouteEffort(
                        trackId = other.id,
                        trackName = other.name,
                        startedAtMs = other.startedAtMs,
                        distanceMeters = other.distanceMeters,
                        durationMs = dur,
                        avgSpeedMps = other.avgSpeedMps,
                        frechetDistanceM = bestDist,
                        similarityPercent = simPct,
                        isReversedDirection = reversed,
                        rank = 0,
                        deltaFromPrMs = 0L
                    )
                )
            }
        }

        if (candidates.size < 2) return null

        // Rank by fastest moving pace (highest avgSpeedMps, tie-break shortest duration)
        fun effectiveSpeed(e: MatchedRouteEffort): Double =
            if (e.avgSpeedMps.isFinite() && e.avgSpeedMps > 0.1f) {
                e.avgSpeedMps.toDouble()
            } else {
                (e.distanceMeters / (e.durationMs / 1000.0)).coerceAtLeast(0.05)
            }

        val rankedRaw = candidates.sortedWith(
            compareByDescending<MatchedRouteEffort> { effectiveSpeed(it) }.thenBy { it.durationMs }
        )
        val prEffort = rankedRaw.first()
        val prSpeed = effectiveSpeed(prEffort)
        val refDistanceM = targetTrack.distanceMeters.coerceAtLeast(1.0)
        val ranked = rankedRaw.mapIndexed { idx, effort ->
            val deltaMs = if (idx == 0) {
                0L
            } else {
                val distDiffRatio = abs(effort.distanceMeters - prEffort.distanceMeters) / prEffort.distanceMeters.coerceAtLeast(1.0)
                if (distDiffRatio < 0.01 && effort.durationMs >= prEffort.durationMs) {
                    effort.durationMs - prEffort.durationMs
                } else {
                    // Pace-normalized time delta over reference route length (always >= 0 for slower ranks)
                    val effSpeed = effectiveSpeed(effort).coerceAtLeast(0.05)
                    val prEquivSec = refDistanceM / prSpeed
                    val effEquivSec = refDistanceM / effSpeed
                    ((effEquivSec - prEquivSec) * 1000.0).toLong().coerceAtLeast(0L)
                }
            }
            effort.copy(
                rank = idx + 1,
                deltaFromPrMs = deltaMs
            )
        }
        val self = ranked.first { it.trackId == targetTrack.id }

        return RouteMatchSummary(
            currentTrackRank = self.rank,
            totalMatchedEfforts = ranked.size,
            isPersonalBest = self.rank == 1,
            deltaFromPrMs = self.deltaFromPrMs,
            matchedEfforts = ranked
        )
    }
}
