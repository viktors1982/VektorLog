package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.max

enum class ClimbCategory(val badge: String) {
    HC("HC"),
    CAT_1("CAT 1"),
    CAT_2("CAT 2"),
    CAT_3("CAT 3"),
    CAT_4("CAT 4"),
    CAT_5("CAT 5"),
    UNCATEGORIZED("CLIMB")
}

data class DetectedClimb(
    val index: Int,
    val startPointIndex: Int,
    val endPointIndex: Int,
    val startDistanceM: Double,
    val distanceMeters: Double,
    val elevationGainM: Double,
    val startAltitudeM: Double,
    val summitAltitudeM: Double,
    val avgGradePercent: Float,
    val maxGradePercent: Float,
    val durationMs: Long,
    val vamMetersPerHour: Double,
    val fietsIndex: Double,
    val category: ClimbCategory
)

data class ClimbAnalysisResult(
    val climbs: List<DetectedClimb>,
    val peakVamMetersPerHour: Double,
    val hardestFietsIndex: Double,
    val totalCategorizedGainM: Double
)

/**
 * Automated GPS climb detector, Fiets Index difficulty scorer (HC / Cat 1..5),
 * and Michele Ferrari VAM (Velocità Ascensionale Media, m/h) engine.
 *
 * Fiets Index formula:
 *   FI = (H^2) / (D * 10) + max(0, (T - 1000) / 1000)
 * where H = net gain (m), D = climb length (m), T = summit altitude (m).
 */
object ClimbDetectionEngine {

    /**
     * Exact Fiets Index climb difficulty formula used by Runalyze / Tredict / Intervals.icu.
     */
    fun computeFietsIndex(elevationGainM: Double, distanceMeters: Double, summitAltitudeM: Double): Double {
        if (!elevationGainM.isFinite() || !distanceMeters.isFinite() || elevationGainM <= 0.0 || distanceMeters < 50.0) {
            return 0.0
        }
        val base = (elevationGainM * elevationGainM) / (distanceMeters * 10.0)
        val altitudeBonus = if (summitAltitudeM.isFinite() && summitAltitudeM > 1000.0) {
            (summitAltitudeM - 1000.0) / 1000.0
        } else {
            0.0
        }
        return (base + altitudeBonus).coerceAtLeast(0.0)
    }

    fun categorizeFiets(fietsIndex: Double): ClimbCategory = when {
        fietsIndex >= 6.5 -> ClimbCategory.HC
        fietsIndex >= 5.0 -> ClimbCategory.CAT_1
        fietsIndex >= 3.5 -> ClimbCategory.CAT_2
        fietsIndex >= 2.0 -> ClimbCategory.CAT_3
        fietsIndex >= 0.5 -> ClimbCategory.CAT_4
        fietsIndex >= 0.25 -> ClimbCategory.CAT_5
        else -> ClimbCategory.UNCATEGORIZED
    }

    /**
     * VAM = vertical ascent speed in meters per hour: gainM / (durationMs / 3_600_000).
     */
    fun computeVam(elevationGainM: Double, durationMs: Long): Double {
        if (!elevationGainM.isFinite() || elevationGainM <= 0.0 || durationMs < 10_000L) return 0.0
        val hours = durationMs / 3_600_000.0
        return (elevationGainM / hours).coerceAtMost(5_000.0)
    }

    /**
     * Detects significant climbs in a GPS track after elevation denoising.
     * Merges brief descents/false flats (< 15m drop & < 250m flat) within sustained climbs.
     */
    fun detectClimbs(
        points: List<TrackPointEntity>,
        minDistanceM: Double = 250.0,
        minGainM: Double = 20.0,
        minAvgGradePct: Double = 2.0
    ): ClimbAnalysisResult {
        if (points.size < 4) {
            return ClimbAnalysisResult(emptyList(), 0.0, 0.0, 0.0)
        }

        val sorted = points.sortedBy { it.timestampMs }
        val smoothAlt = TrackSmoothingEngine.smoothAltitudeValues(sorted.map { it.altitudeM })
        val cumDist = DoubleArray(sorted.size)
        for (i in 1 until sorted.size) {
            cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(
                sorted[i - 1].latitude, sorted[i - 1].longitude,
                sorted[i].latitude, sorted[i].longitude
            )
        }

        // Scan for sustained ascending runs allowing small local dips up to maxDipM before ending a climb
        val rawSegments = mutableListOf<Pair<Int, Int>>()
        var inClimb = false
        var startIdx = 0
        var peakIdx = 0
        var peakAlt = smoothAlt[0]
        val maxDipM = 12.0

        for (i in 1 until sorted.size) {
            val alt = smoothAlt[i]
            val prevAlt = smoothAlt[i - 1]
            if (!inClimb) {
                if (alt > prevAlt + 0.05) {
                    inClimb = true
                    startIdx = i - 1
                    peakIdx = i
                    peakAlt = alt
                }
            } else {
                if (alt >= peakAlt) {
                    peakAlt = alt
                    peakIdx = i
                } else if (alt < smoothAlt[startIdx]) {
                    // Dropped below the original climb floor before closing: anchor at the deeper valley floor
                    if (peakIdx > startIdx && peakAlt - smoothAlt[startIdx] >= minGainM) {
                        rawSegments.add(startIdx to peakIdx)
                    }
                    startIdx = i
                    peakIdx = i
                    peakAlt = alt
                } else {
                    val dropFromPeak = peakAlt - alt
                    val flatDistFromPeak = cumDist[i] - cumDist[peakIdx]
                    if (dropFromPeak >= maxDipM || flatDistFromPeak >= 350.0) {
                        if (peakIdx > startIdx) {
                            rawSegments.add(startIdx to peakIdx)
                        }
                        inClimb = false
                        // Check if immediately re-climbing from a trough
                        if (alt > prevAlt + 0.05) {
                            inClimb = true
                            startIdx = i - 1
                            peakIdx = i
                            peakAlt = alt
                        }
                    }
                }
            }
        }
        if (inClimb && peakIdx > startIdx) {
            rawSegments.add(startIdx to peakIdx)
        }

        val climbs = mutableListOf<DetectedClimb>()
        var climbNumber = 1

        for ((sIdx, eIdx) in rawSegments) {
            // Trim leading/trailing flat tail inside candidate segment
            var trimS = sIdx
            while (trimS < eIdx && smoothAlt[trimS + 1] <= smoothAlt[trimS]) trimS++
            var trimE = eIdx
            while (trimE > trimS && smoothAlt[trimE] <= smoothAlt[trimE - 1]) trimE--
            if (trimE <= trimS) continue

            val distM = cumDist[trimE] - cumDist[trimS]
            val gainM = smoothAlt[trimE] - smoothAlt[trimS]
            if (distM < minDistanceM || gainM < minGainM) continue

            val avgGrade = (gainM / distM) * 100.0
            if (avgGrade < minAvgGradePct) continue

            // Compute max rolling ~80m window grade inside the climb via O(N) two-pointer scan
            var maxWindowGrade = avgGrade
            var m = trimS + 1
            for (k in trimS until trimE) {
                if (m <= k) m = k + 1
                while (m < trimE && cumDist[m] - cumDist[k] < 80.0) m++
                val wDist = cumDist[m] - cumDist[k]
                if (wDist >= 30.0) {
                    val g = ((smoothAlt[m] - smoothAlt[k]) / wDist) * 100.0
                    if (g > maxWindowGrade && g < 45.0) maxWindowGrade = g
                }
            }

            val durMs = (sorted[trimE].timestampMs - sorted[trimS].timestampMs).coerceAtLeast(1_000L)
            val summitAlt = smoothAlt[trimE]
            val fiets = computeFietsIndex(gainM, distM, summitAlt)
            val category = categorizeFiets(fiets)
            val vam = computeVam(gainM, durMs)

            climbs.add(
                DetectedClimb(
                    index = climbNumber++,
                    startPointIndex = trimS,
                    endPointIndex = trimE,
                    startDistanceM = cumDist[trimS],
                    distanceMeters = distM,
                    elevationGainM = gainM,
                    startAltitudeM = smoothAlt[trimS],
                    summitAltitudeM = summitAlt,
                    avgGradePercent = avgGrade.toFloat(),
                    maxGradePercent = maxWindowGrade.toFloat(),
                    durationMs = durMs,
                    vamMetersPerHour = vam,
                    fietsIndex = fiets,
                    category = category
                )
            )
        }

        val sortedClimbs = climbs.sortedByDescending { it.fietsIndex }
            .mapIndexed { idx, c -> c.copy(index = idx + 1) }

        return ClimbAnalysisResult(
            climbs = sortedClimbs,
            peakVamMetersPerHour = sortedClimbs.maxOfOrNull { it.vamMetersPerHour } ?: 0.0,
            hardestFietsIndex = sortedClimbs.maxOfOrNull { it.fietsIndex } ?: 0.0,
            totalCategorizedGainM = sortedClimbs.sumOf { max(0.0, it.elevationGainM) }
        )
    }
}
