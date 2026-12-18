package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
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
 * - Clusters contiguous same-direction GPS-jitter ripples into distinct route passes while
 *   keeping turnarounds, intersections, and multi-lap overlaps strictly separate
 * - Uses forward-biased local continuity around `previousProgressDistM` and optional
 *   `movementBearingDeg` course alignment so out-and-back, figure-8, and multi-lap routes
 *   stay locked on the active leg instead of jumping across overlaps
 * - Computes exact perpendicular off-route distance, progress %, remaining distance & remaining climb
 * - Computes Virtual Ghost position at user's current elapsed time & ahead/behind time delta (seconds)
 */
object GhostRouteEngine {

    private const val FORWARD_PROGRESS_PENALTY = 0.45
    private const val BACKWARD_PROGRESS_PENALTY = 1.60
    private const val HEADING_MAX_PENALTY_M = 35.0
    private const val PASS_MERGE_STEP_ARC_M = 50.0
    private const val PASS_MERGE_TOTAL_ARC_M = 100.0
    private const val PASS_MERGE_MAX_RIDGE_M = 8.0
    private const val PASS_MERGE_MIN_CHORD_RATIO = 0.70
    private const val PASS_MERGE_MAX_ANGLE_DEG = 65.0
    private const val TANGENT_HALF_WINDOW_M = 8.0

    private data class CandidateMatch(
        val segIdx: Int,
        val distanceM: Double,
        val t: Double,
        val progressDistM: Double,
        val nearest: GeoPoint,
        val tangentBearingDeg: Float
    )

    private data class RawLocalMinimum(
        val candidate: CandidateMatch,
        val maxDistSincePrevM: Double
    )

    fun evaluate(
        ghostTrackId: Long,
        ghostTrackName: String,
        referencePoints: List<TrackPointEntity>,
        currentLat: Double,
        currentLon: Double,
        currentElapsedMs: Long,
        offRouteThresholdM: Double = 35.0,
        previousProgressDistM: Double? = null,
        movementBearingDeg: Float? = null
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

        val projections = Array(segCount) { i ->
            val a = referencePoints[i]
            val b = referencePoints[i + 1]
            projectOntoSegment(currentLat, currentLon, a.latitude, a.longitude, b.latitude, b.longitude)
        }

        var globalBest: CandidateMatch? = null
        for (i in 0 until segCount) {
            val proj = projections[i]
            if (!proj.distanceM.isFinite()) continue
            if (globalBest == null || proj.distanceM < globalBest.distanceM) {
                val segLen = cumDist[i + 1] - cumDist[i]
                val progressDistM = cumDist[i] + segLen * proj.t
                globalBest = CandidateMatch(
                    segIdx = i,
                    distanceM = proj.distanceM,
                    t = proj.t,
                    progressDistM = progressDistM,
                    nearest = GeoPoint(proj.projLat, proj.projLon),
                    tangentBearingDeg = 0f
                )
            }
        }
        val fallbackBest = globalBest ?: return null

        val hasPrevHint = previousProgressDistM != null && previousProgressDistM.isFinite()
        val hasBearingHint = movementBearingDeg != null && movementBearingDeg.isFinite()

        val chosen = if (hasPrevHint || hasBearingHint) {
            var lastNonDegenerateIdx = -1
            for (i in segCount - 1 downTo 0) {
                if (cumDist[i + 1] - cumDist[i] > 1e-6 && projections[i].distanceM.isFinite()) {
                    lastNonDegenerateIdx = i
                    break
                }
            }

            if (lastNonDegenerateIdx < 0) {
                fallbackBest
            } else {
                // Step 1: Extract exact local minima of d(s) and exact max vertex distance between adjacent minima.
                val rawMins = ArrayList<RawLocalMinimum>()
                var prevNonDegenerateT = Double.NaN
                var runningMaxDist = 0.0

                for (i in 0 until segCount) {
                    val segLen = cumDist[i + 1] - cumDist[i]
                    val proj = projections[i]
                    if (segLen <= 1e-6 || !proj.distanceM.isFinite()) continue

                    val isInteriorMin = proj.t > 1e-9 && proj.t < 1.0 - 1e-9
                    val isStartVertexMin = proj.t <= 1e-9 && (prevNonDegenerateT.isNaN() || prevNonDegenerateT >= 1.0 - 1e-9)
                    val isEndVertexMin = proj.t >= 1.0 - 1e-9 && i == lastNonDegenerateIdx
                    prevNonDegenerateT = proj.t

                    if (isInteriorMin || isStartVertexMin || isEndVertexMin) {
                        val progressDistM = cumDist[i] + segLen * proj.t
                        val maxBetween = if (rawMins.isEmpty()) {
                            proj.distanceM
                        } else {
                            max(runningMaxDist, proj.distToStartM)
                        }
                        val tangentDeg = localRouteBearingDeg(
                            points = referencePoints,
                            cumDist = cumDist,
                            rawTotalDist = rawTotalDist,
                            targetDistM = progressDistM,
                            fallbackSegIdx = i
                        )
                        val cand = CandidateMatch(
                            segIdx = i,
                            distanceM = proj.distanceM,
                            t = proj.t,
                            progressDistM = progressDistM,
                            nearest = GeoPoint(proj.projLat, proj.projLon),
                            tangentBearingDeg = tangentDeg
                        )
                        rawMins.add(RawLocalMinimum(cand, maxBetween))
                        runningMaxDist = max(proj.distanceM, proj.distToEndM)
                    } else if (rawMins.isNotEmpty()) {
                        runningMaxDist = maxOf(runningMaxDist, proj.distToStartM, proj.distToEndM)
                    }
                }

                // Step 2: Merge contiguous noisy GPS ripples belonging to the same pass, while
                // keeping distinct passes (turnarounds, corners, intersections, multi-lap) separate.
                val passes = ArrayList<CandidateMatch>(rawMins.size)
                if (rawMins.isNotEmpty()) {
                    var passFirst = rawMins[0].candidate
                    var passBest = rawMins[0].candidate
                    var passLast = rawMins[0].candidate

                    for (k in 1 until rawMins.size) {
                        val entry = rawMins[k]
                        val cand = entry.candidate
                        val stepArc = cand.progressDistM - passLast.progressDistM
                        val totalArc = cand.progressDistM - passFirst.progressDistM
                        val ridge = entry.maxDistSincePrevM - max(passLast.distanceM, cand.distanceM)
                        val stepChord = GeoMath.distanceMeters(
                            passLast.nearest.latitude, passLast.nearest.longitude,
                            cand.nearest.latitude, cand.nearest.longitude
                        )
                        val totalChord = GeoMath.distanceMeters(
                            passFirst.nearest.latitude, passFirst.nearest.longitude,
                            cand.nearest.latitude, cand.nearest.longitude
                        )
                        val angleFromStart = abs(GeoMath.relativeTurnDegrees(passFirst.tangentBearingDeg, cand.tangentBearingDeg))
                        val angleFromLast = abs(GeoMath.relativeTurnDegrees(passLast.tangentBearingDeg, cand.tangentBearingDeg))

                        val samePass = stepArc <= PASS_MERGE_STEP_ARC_M &&
                            totalArc <= PASS_MERGE_TOTAL_ARC_M &&
                            ridge <= PASS_MERGE_MAX_RIDGE_M &&
                            (stepArc <= 1e-3 || stepChord >= PASS_MERGE_MIN_CHORD_RATIO * stepArc) &&
                            (totalArc <= 1e-3 || totalChord >= PASS_MERGE_MIN_CHORD_RATIO * totalArc) &&
                            angleFromStart <= PASS_MERGE_MAX_ANGLE_DEG &&
                            angleFromLast <= PASS_MERGE_MAX_ANGLE_DEG

                        if (samePass) {
                            if (cand.distanceM < passBest.distanceM - 1e-6) {
                                passBest = cand
                            }
                            passLast = cand
                        } else {
                            passes.add(passBest)
                            passFirst = cand
                            passBest = cand
                            passLast = cand
                        }
                    }
                    passes.add(passBest)
                }

                // Step 3: Score distinct passes with continuity + optional course alignment.
                val prevDist = if (hasPrevHint) previousProgressDistM!!.coerceIn(0.0, rawTotalDist) else null
                val backwardWindowM = (effectiveThresholdM * 2.0).coerceIn(60.0, 150.0)
                val forwardWindowM = (effectiveThresholdM * 10.0).coerceIn(350.0, 600.0)
                val windowMin = if (prevDist != null) (prevDist - backwardWindowM).coerceAtLeast(0.0) else 0.0
                val windowMax = if (prevDist != null) (prevDist + forwardWindowM).coerceAtMost(rawTotalDist) else rawTotalDist

                var bestLocalOnRoute: CandidateMatch? = null
                var bestLocalOnRouteScore = Double.POSITIVE_INFINITY
                var bestGlobalOnRoute: CandidateMatch? = null
                var bestGlobalOnRouteScore = Double.POSITIVE_INFINITY
                var bestLocalAny: CandidateMatch? = null
                var bestLocalAnyScore = Double.POSITIVE_INFINITY
                var bestGlobalAny: CandidateMatch? = null
                var bestGlobalAnyScore = Double.POSITIVE_INFINITY

                for (cand in passes) {
                    var score = cand.distanceM
                    if (prevDist != null) {
                        val delta = cand.progressDistM - prevDist
                        score += if (delta >= 0.0) {
                            delta * FORWARD_PROGRESS_PENALTY
                        } else {
                            (-delta) * BACKWARD_PROGRESS_PENALTY
                        }
                    }
                    if (hasBearingHint) {
                        val angleDiffDeg = abs(GeoMath.relativeTurnDegrees(movementBearingDeg!!, cand.tangentBearingDeg)).toDouble()
                        score += HEADING_MAX_PENALTY_M * 0.5 * (1.0 - cos(Math.toRadians(angleDiffDeg)))
                    }

                    val inWindow = prevDist == null ||
                        (cand.progressDistM >= windowMin - 1e-6 && cand.progressDistM <= windowMax + 1e-6)

                    if (cand.distanceM <= effectiveThresholdM) {
                        if (inWindow && score < bestLocalOnRouteScore) {
                            bestLocalOnRouteScore = score
                            bestLocalOnRoute = cand
                        }
                        if (score < bestGlobalOnRouteScore) {
                            bestGlobalOnRouteScore = score
                            bestGlobalOnRoute = cand
                        }
                    }
                    if (inWindow && score < bestLocalAnyScore) {
                        bestLocalAnyScore = score
                        bestLocalAny = cand
                    }
                    if (score < bestGlobalAnyScore) {
                        bestGlobalAnyScore = score
                        bestGlobalAny = cand
                    }
                }

                when {
                    bestLocalOnRoute != null -> bestLocalOnRoute
                    bestGlobalOnRoute != null -> bestGlobalOnRoute
                    fallbackBest.distanceM <= effectiveThresholdM -> fallbackBest
                    bestLocalAny != null && bestLocalAny.distanceM <= fallbackBest.distanceM + effectiveThresholdM -> bestLocalAny
                    bestGlobalAny != null && bestGlobalAny.distanceM <= fallbackBest.distanceM + effectiveThresholdM -> bestGlobalAny
                    else -> fallbackBest
                }
            }
        } else {
            fallbackBest
        }

        val bestDistM = chosen.distanceM
        val bestSegIdx = chosen.segIdx
        val bestFrac = chosen.t
        val bestNearest = chosen.nearest
        val bestProgressDistM = chosen.progressDistM

        val progress = if (rawTotalDist > 1e-6) {
            (bestProgressDistM / rawTotalDist).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val remainingDist = (rawTotalDist - bestProgressDistM).coerceAtLeast(0.0)

        // Compute remaining elevation gain from exact interpolated current route altitude to finish
        val startAlt = referencePoints[bestSegIdx].altitudeM
        val endAlt = referencePoints[bestSegIdx + 1].altitudeM
        val currentRouteAlt = if (startAlt.isFinite() && endAlt.isFinite()) {
            startAlt + (endAlt - startAlt) * bestFrac
        } else if (endAlt.isFinite()) {
            endAlt
        } else {
            startAlt
        }
        val remainingAlts = ArrayList<Double>(n - bestSegIdx)
        remainingAlts.add(currentRouteAlt)
        for (i in (bestSegIdx + 1) until n) {
            remainingAlts.add(referencePoints[i].altitudeM)
        }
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

    private fun localRouteBearingDeg(
        points: List<TrackPointEntity>,
        cumDist: DoubleArray,
        rawTotalDist: Double,
        targetDistM: Double,
        fallbackSegIdx: Int
    ): Float {
        val segA = points[fallbackSegIdx]
        val segB = points[fallbackSegIdx + 1]
        val segBearing = GeoMath.bearingDegrees(segA.latitude, segA.longitude, segB.latitude, segB.longitude)
        if (rawTotalDist <= 2.0) return segBearing

        val backDist = (targetDistM - TANGENT_HALF_WINDOW_M).coerceAtLeast(0.0)
        val fwdDist = (targetDistM + TANGENT_HALF_WINDOW_M).coerceAtMost(rawTotalDist)
        val span = fwdDist - backDist
        if (span < 2.0) return segBearing

        val pBack = interpolatePositionAtDistance(points, cumDist, backDist)
        val pFwd = interpolatePositionAtDistance(points, cumDist, fwdDist)
        val chord = GeoMath.distanceMeters(pBack.latitude, pBack.longitude, pFwd.latitude, pFwd.longitude)
        // If the ±8m window straddles a sharp hairpin turnaround, fall back to the exact leg segment bearing
        return if (chord >= 0.5 * span && chord >= 1.0) {
            GeoMath.bearingDegrees(pBack.latitude, pBack.longitude, pFwd.latitude, pFwd.longitude)
        } else {
            segBearing
        }
    }

    private fun interpolatePositionAtDistance(
        points: List<TrackPointEntity>,
        cumDist: DoubleArray,
        targetDistM: Double
    ): GeoPoint {
        if (targetDistM <= cumDist[0]) {
            return GeoPoint(points.first().latitude, points.first().longitude)
        }
        val lastIdx = points.lastIndex
        if (targetDistM >= cumDist[lastIdx]) {
            return GeoPoint(points[lastIdx].latitude, points[lastIdx].longitude)
        }
        var lo = 0
        var hi = lastIdx
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumDist[mid] <= targetDistM) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val segSpan = cumDist[hi] - cumDist[lo]
        val f = if (segSpan > 1e-9) ((targetDistM - cumDist[lo]) / segSpan).coerceIn(0.0, 1.0) else 0.0
        val dLon = GeoMath.wrapDeltaLon(b.longitude - a.longitude)
        return GeoPoint(
            latitude = a.latitude + (b.latitude - a.latitude) * f,
            longitude = GeoMath.normalizeLon(a.longitude + dLon * f)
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
        val projLon: Double,
        val distToStartM: Double,
        val distToEndM: Double
    )

    private fun projectOntoSegment(
        pLat: Double,
        pLon: Double,
        aLat: Double,
        aLon: Double,
        bLat: Double,
        bLon: Double
    ): SegmentProjection {
        if (!aLat.isFinite() || !aLon.isFinite() || !bLat.isFinite() || !bLon.isFinite()) {
            return SegmentProjection(
                distanceM = Double.POSITIVE_INFINITY,
                t = 0.0,
                projLat = pLat,
                projLon = pLon,
                distToStartM = Double.POSITIVE_INFINITY,
                distToEndM = Double.POSITIVE_INFINITY
            )
        }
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
        val ex = px - bx
        val ey = py - by
        return SegmentProjection(
            distanceM = sqrt(dx * dx + dy * dy),
            t = t,
            projLat = aLat + (bLat - aLat) * t,
            projLon = GeoMath.normalizeLon(aLon + dLonAB * t),
            distToStartM = sqrt(px * px + py * py),
            distToEndM = sqrt(ex * ex + ey * ey)
        )
    }
}

data class GhostSessionEvalResult(
    val status: GhostRouteStatus?,
    val shouldTriggerOffRouteAlert: Boolean
)

/**
 * Pure per-session state machine for live Ghost Route following:
 * - Tracks ghost identity (resetting continuity anchor when ghost changes, clears, or points update)
 * - Seeds `0.0m` when attaching near the start of a new track (`trackDistanceM < 50m`)
 * - Freezes continuity anchor during off-route detours so GPS spikes cannot poison leg-lock
 * - Estimates straightness-guarded movement bearing from recent accepted fixes (immune to missing
 *   `Location.bearing == 0f`, stationary GPS spiderwebs, and stale pre-turnaround headings)
 * - Enforces off-route alert cooldown
 */
class GhostRouteSessionTracker(
    private val offRouteAlertCooldownMs: Long = 45_000L
) {
    private data class TrailSample(
        val lat: Double,
        val lon: Double,
        val timestampMs: Long
    )

    private val recentFixes = ArrayDeque<TrailSample>()
    private var lastGhostTrackId: Long? = null
    private var lastGhostPointsRef: List<TrackPointEntity>? = null
    private var lastGhostProgressDistM: Double? = null
    private var lastOffRouteAlertMs: Long = 0L

    val currentProgressHintM: Double?
        get() = lastGhostProgressDistM

    fun reset() {
        recentFixes.clear()
        clearGhostStateOnly()
    }

    private fun clearGhostStateOnly() {
        lastGhostTrackId = null
        lastGhostPointsRef = null
        lastGhostProgressDistM = null
        lastOffRouteAlertMs = 0L
    }

    fun evaluateFix(
        ghostTrackId: Long?,
        ghostTrackName: String,
        ghostPoints: List<TrackPointEntity>,
        currentLat: Double,
        currentLon: Double,
        timestampMs: Long,
        elapsedMs: Long,
        trackDistanceM: Double,
        offRouteThresholdM: Double,
        offRouteAlertEnabled: Boolean
    ): GhostSessionEvalResult {
        val movementBearingDeg = recordFixAndEstimateBearing(currentLat, currentLon, timestampMs)

        if (ghostTrackId == null || ghostPoints.size < 2) {
            clearGhostStateOnly()
            return GhostSessionEvalResult(status = null, shouldTriggerOffRouteAlert = false)
        }

        if (lastGhostTrackId != ghostTrackId || lastGhostPointsRef !== ghostPoints) {
            lastGhostTrackId = ghostTrackId
            lastGhostPointsRef = ghostPoints
            lastOffRouteAlertMs = 0L
            lastGhostProgressDistM = if (trackDistanceM < 50.0) 0.0 else null
        }

        val status = GhostRouteEngine.evaluate(
            ghostTrackId = ghostTrackId,
            ghostTrackName = ghostTrackName,
            referencePoints = ghostPoints,
            currentLat = currentLat,
            currentLon = currentLon,
            currentElapsedMs = elapsedMs,
            offRouteThresholdM = offRouteThresholdM,
            previousProgressDistM = lastGhostProgressDistM,
            movementBearingDeg = movementBearingDeg
        )

        if (status != null && !status.isOffRoute) {
            lastGhostProgressDistM = status.progressDistanceM
        }

        val shouldAlert = status != null &&
            status.isOffRoute &&
            offRouteAlertEnabled &&
            (lastOffRouteAlertMs == 0L || timestampMs - lastOffRouteAlertMs >= offRouteAlertCooldownMs)

        if (shouldAlert) {
            lastOffRouteAlertMs = timestampMs
        }

        return GhostSessionEvalResult(status = status, shouldTriggerOffRouteAlert = shouldAlert)
    }

    private fun recordFixAndEstimateBearing(lat: Double, lon: Double, timestampMs: Long): Float? {
        if (!lat.isFinite() || !lon.isFinite()) return null

        val last = recentFixes.lastOrNull()
        if (last != null && timestampMs < last.timestampMs) {
            recentFixes.clear()
        }
        recentFixes.addLast(TrailSample(lat, lon, timestampMs))

        while (recentFixes.size > MAX_TRAIL_SAMPLES) {
            recentFixes.removeFirst()
        }
        while (recentFixes.size > 1 && timestampMs - recentFixes.first().timestampMs > BEARING_WINDOW_MS) {
            recentFixes.removeFirst()
        }

        if (recentFixes.size < 2) return null

        // Walk backward to find the most recent point >= 8m away along a straight path (rejecting U-turns & spiderwebs)
        var pathLenM = 0.0
        var prevLat = lat
        var prevLon = lon
        for (i in recentFixes.size - 2 downTo 0) {
            val sample = recentFixes[i]
            if (timestampMs - sample.timestampMs > BEARING_WINDOW_MS) break
            pathLenM += GeoMath.distanceMeters(sample.lat, sample.lon, prevLat, prevLon)
            prevLat = sample.lat
            prevLon = sample.lon
            val chordM = GeoMath.distanceMeters(sample.lat, sample.lon, lat, lon)
            if (chordM >= MIN_BEARING_DISPLACEMENT_M) {
                return if (pathLenM > 0.0 && chordM >= MIN_BEARING_STRAIGHTNESS * pathLenM) {
                    GeoMath.bearingDegrees(sample.lat, sample.lon, lat, lon)
                } else {
                    null
                }
            }
        }
        return null
    }

    private companion object {
        const val MAX_TRAIL_SAMPLES = 12
        const val BEARING_WINDOW_MS = 25_000L
        const val MIN_BEARING_DISPLACEMENT_M = 8.0
        const val MIN_BEARING_STRAIGHTNESS = 0.75
    }
}
