package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.cos
import kotlin.math.sqrt

data class GhostRouteStatus(
    val ghostTrackId: Long,
    val ghostTrackName: String,
    val offRouteDistanceM: Double,
    val isOffRoute: Boolean,
    val progressFraction: Float,     // 0f..1f along reference polyline
    val remainingDistanceM: Double,
    val remainingElevationGainM: Double,
    val ghostAheadOrBehindSec: Long?, // positive = user AHEAD of ghost, negative = BEHIND ghost
    val ghostPosition: GeoPoint?,     // virtual ghost location at user's current elapsed time
    val nearestPointOnRoute: GeoPoint,
    val progressDistanceM: Double = 0.0
)

/**
 * Real-time GPX Reference Route Follower, Off-Route Deviation Guard & Virtual Ghost Pacer:
 * - Projects live GPS coordinates onto the reference polyline segments
 * - Uses forward-biased local continuity around `previousProgressDistM` so out-and-back
 *   and figure-8 routes stay locked on the active leg instead of jumping across overlaps
 * - Computes exact perpendicular off-route distance, progress %, remaining distance & remaining climb
 * - Computes Virtual Ghost position at user's current elapsed time & ahead/behind time delta (seconds)
 */
object GhostRouteEngine {

    private const val FORWARD_PROGRESS_PENALTY = 0.15
    private const val BACKWARD_PROGRESS_PENALTY = 0.60

    private data class CandidateMatch(
        val segIdx: Int,
        val distanceM: Double,
        val t: Double,
        val progressDistM: Double,
        val nearest: GeoPoint
    )

    fun evaluate(
        ghostTrackId: Long,
        ghostTrackName: String,
        referencePoints: List<TrackPointEntity>,
        currentLat: Double,
        currentLon: Double,
        currentElapsedMs: Long,
        offRouteThresholdM: Double = 35.0,
        previousProgressDistM: Double? = null
    ): GhostRouteStatus? {
        if (referencePoints.size < 2 || !currentLat.isFinite() || !currentLon.isFinite()) return null

        val effectiveThresholdM = if (offRouteThresholdM.isFinite() && offRouteThresholdM >= 0.0) {
            offRouteThresholdM
        } else {
            35.0
        }

        val n = referencePoints.size
        val segCount = n - 1
        val cumDist = DoubleArray(n)
        for (i in 1 until n) {
            cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(
                referencePoints[i - 1].latitude, referencePoints[i - 1].longitude,
                referencePoints[i].latitude, referencePoints[i].longitude
            )
        }
        val rawTotalDist = cumDist[n - 1]
        val totalDist = rawTotalDist.coerceAtLeast(1.0)

        val projections = Array(segCount) { i ->
            val a = referencePoints[i]
            val b = referencePoints[i + 1]
            projectOntoSegment(currentLat, currentLon, a.latitude, a.longitude, b.latitude, b.longitude)
        }

        var globalBest: CandidateMatch? = null
        for (i in 0 until segCount) {
            val proj = projections[i]
            if (globalBest == null || proj.distanceM < globalBest.distanceM) {
                val segLen = cumDist[i + 1] - cumDist[i]
                globalBest = CandidateMatch(
                    segIdx = i,
                    distanceM = proj.distanceM,
                    t = proj.t,
                    progressDistM = cumDist[i] + segLen * proj.t,
                    nearest = GeoPoint(proj.projLat, proj.projLon)
                )
            }
        }
        val fallbackBest = globalBest ?: return null

        val chosen = if (previousProgressDistM != null && previousProgressDistM.isFinite()) {
            val prevDist = previousProgressDistM.coerceIn(0.0, rawTotalDist)
            val backwardWindowM = (effectiveThresholdM * 2.0).coerceIn(60.0, 150.0)
            val forwardWindowM = (effectiveThresholdM * 10.0).coerceIn(350.0, 600.0)
            val windowMin = (prevDist - backwardWindowM).coerceAtLeast(0.0)
            val windowMax = (prevDist + forwardWindowM).coerceAtMost(rawTotalDist)

            var lastNonDegenerateIdx = -1
            for (i in segCount - 1 downTo 0) {
                if (cumDist[i + 1] - cumDist[i] > 1e-6) {
                    lastNonDegenerateIdx = i
                    break
                }
            }

            var bestLocalOnRoute: CandidateMatch? = null
            var bestLocalOnRouteScore = Double.POSITIVE_INFINITY
            var bestGlobalOnRoute: CandidateMatch? = null
            var bestGlobalOnRouteScore = Double.POSITIVE_INFINITY
            var bestLocalAny: CandidateMatch? = null
            var bestLocalAnyScore = Double.POSITIVE_INFINITY

            var prevNonDegenerateT = Double.NaN
            for (i in 0 until segCount) {
                val segLen = cumDist[i + 1] - cumDist[i]
                if (segLen <= 1e-6) continue

                val proj = projections[i]
                val isInteriorMin = proj.t > 1e-9 && proj.t < 1.0 - 1e-9
                val isStartVertexMin = proj.t <= 1e-9 && (prevNonDegenerateT.isNaN() || prevNonDegenerateT >= 1.0 - 1e-9)
                val isEndVertexMin = proj.t >= 1.0 - 1e-9 && i == lastNonDegenerateIdx
                prevNonDegenerateT = proj.t

                if (!isInteriorMin && !isStartVertexMin && !isEndVertexMin) continue

                val progressDistM = cumDist[i] + segLen * proj.t
                val delta = progressDistM - prevDist
                val continuityPenalty = if (delta >= 0.0) {
                    delta * FORWARD_PROGRESS_PENALTY
                } else {
                    (-delta) * BACKWARD_PROGRESS_PENALTY
                }
                val score = proj.distanceM + continuityPenalty
                val inWindow = progressDistM >= windowMin - 1e-6 && progressDistM <= windowMax + 1e-6

                if (proj.distanceM <= effectiveThresholdM) {
                    if (inWindow && score < bestLocalOnRouteScore) {
                        bestLocalOnRouteScore = score
                        bestLocalOnRoute = CandidateMatch(
                            segIdx = i,
                            distanceM = proj.distanceM,
                            t = proj.t,
                            progressDistM = progressDistM,
                            nearest = GeoPoint(proj.projLat, proj.projLon)
                        )
                    }
                    if (score < bestGlobalOnRouteScore) {
                        bestGlobalOnRouteScore = score
                        bestGlobalOnRoute = CandidateMatch(
                            segIdx = i,
                            distanceM = proj.distanceM,
                            t = proj.t,
                            progressDistM = progressDistM,
                            nearest = GeoPoint(proj.projLat, proj.projLon)
                        )
                    }
                }
                if (inWindow && score < bestLocalAnyScore) {
                    bestLocalAnyScore = score
                    bestLocalAny = CandidateMatch(
                        segIdx = i,
                        distanceM = proj.distanceM,
                        t = proj.t,
                        progressDistM = progressDistM,
                        nearest = GeoPoint(proj.projLat, proj.projLon)
                    )
                }
            }

            when {
                bestLocalOnRoute != null -> bestLocalOnRoute
                bestGlobalOnRoute != null -> bestGlobalOnRoute
                fallbackBest.distanceM <= effectiveThresholdM -> fallbackBest
                bestLocalAny != null && bestLocalAny.distanceM <= fallbackBest.distanceM + effectiveThresholdM -> bestLocalAny
                else -> fallbackBest
            }
        } else {
            fallbackBest
        }

        val bestDistM = chosen.distanceM
        val bestSegIdx = chosen.segIdx
        val bestFrac = chosen.t
        val bestNearest = chosen.nearest
        val bestProgressDistM = chosen.progressDistM

        val progress = (bestProgressDistM / totalDist).toFloat().coerceIn(0f, 1f)
        val remainingDist = (totalDist - bestProgressDistM).coerceAtLeast(0.0)

        // Compute remaining elevation gain from nearest index to summit/finish
        val remainingAlts = referencePoints.subList(bestSegIdx, n).map { it.altitudeM }
        val (remGain, _) = BarometerAltitudeEngine.computeGainLoss(remainingAlts)

        // Compute ghost elapsed time at the user's current spatial progress -> ahead/behind delta
        val refStartMs = referencePoints.first().timestampMs
        val segStartTime = referencePoints[bestSegIdx].timestampMs - refStartMs
        val segEndTime = referencePoints[bestSegIdx + 1].timestampMs - refStartMs
        val ghostTimeAtProgressMs = segStartTime + ((segEndTime - segStartTime) * bestFrac).toLong()
        val deltaSec = if (currentElapsedMs > 0L && segEndTime >= segStartTime && ghostTimeAtProgressMs > 0L) {
            // Positive = ghost took longer to reach this spot -> USER IS AHEAD!
            (ghostTimeAtProgressMs - currentElapsedMs) / 1000L
        } else {
            null
        }

        // Virtual Ghost's map position at the user's current elapsed time
        val ghostPos = if (currentElapsedMs > 0L) {
            interpolatePositionAtElapsed(referencePoints, currentElapsedMs)
        } else {
            null
        }

        return GhostRouteStatus(
            ghostTrackId = ghostTrackId,
            ghostTrackName = ghostTrackName,
            offRouteDistanceM = bestDistM,
            isOffRoute = bestDistM > effectiveThresholdM,
            progressFraction = progress,
            remainingDistanceM = remainingDist,
            remainingElevationGainM = remGain,
            ghostAheadOrBehindSec = deltaSec,
            ghostPosition = ghostPos,
            nearestPointOnRoute = bestNearest,
            progressDistanceM = bestProgressDistM
        )
    }

    private fun interpolatePositionAtElapsed(points: List<TrackPointEntity>, elapsedMs: Long): GeoPoint {
        val t0 = points.first().timestampMs
        val targetTs = t0 + elapsedMs
        if (targetTs <= points.first().timestampMs) {
            return GeoPoint(points.first().latitude, points.first().longitude)
        }
        if (targetTs >= points.last().timestampMs) {
            return GeoPoint(points.last().latitude, points.last().longitude)
        }
        // Binary search
        var lo = 0
        var hi = points.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].timestampMs <= targetTs) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val span = (b.timestampMs - a.timestampMs).coerceAtLeast(1L).toDouble()
        val f = ((targetTs - a.timestampMs) / span).coerceIn(0.0, 1.0)
        val dLon = GeoMath.wrapDeltaLon(b.longitude - a.longitude)
        return GeoPoint(
            latitude = a.latitude + (b.latitude - a.latitude) * f,
            longitude = GeoMath.normalizeLon(a.longitude + dLon * f)
        )
    }

    private data class SegmentProjection(
        val distanceM: Double,
        val t: Double,
        val projLat: Double,
        val projLon: Double
    )

    private fun projectOntoSegment(
        pLat: Double,
        pLon: Double,
        aLat: Double,
        aLon: Double,
        bLat: Double,
        bLon: Double
    ): SegmentProjection {
        val refLatRad = Math.toRadians((aLat + bLat) / 2.0)
        val mLat = 111_132.92
        val mLon = (111_319.49 * cos(refLatRad)).coerceAtLeast(1000.0)
        val dLonAB = GeoMath.wrapDeltaLon(bLon - aLon)
        val px = GeoMath.wrapDeltaLon(pLon - aLon) * mLon
        val py = (pLat - aLat) * mLat
        val bx = dLonAB * mLon
        val by = (bLat - aLat) * mLat
        val lenSq = bx * bx + by * by
        val t = if (lenSq <= 1e-9) 0.0 else ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return SegmentProjection(
            distanceM = sqrt(dx * dx + dy * dy),
            t = t,
            projLat = aLat + (bLat - aLat) * t,
            projLon = GeoMath.normalizeLon(aLon + dLonAB * t)
        )
    }
}
