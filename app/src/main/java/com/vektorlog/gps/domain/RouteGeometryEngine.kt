package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.abs
import kotlin.math.ln

enum class TurnDirection {
    LEFT,
    RIGHT
}

data class SwitchbackHairpin(
    val pointIndex: Int,
    val latitude: Double,
    val longitude: Double,
    val altitudeM: Double,
    val turnAngleDeg: Float,
    val direction: TurnDirection
)

data class RouteGeometrySummary(
    val pathLengthMeters: Double,
    val crowFliesMeters: Double,
    val straightnessIndex: Float,
    val tortuosityRatio: Float,
    val sinuosityIndex: Float,
    val fractalDimension: Float,
    val totalHeadingTurnDeg: Double,
    val switchbacks: List<SwitchbackHairpin>,
    /** 8-sector directional distance share [N, NE, E, SE, S, SW, W, NW] summing to 1.0 */
    val compassWindRose: List<Float>,
    val dominantDirection: String,
    val isValid: Boolean
)

/**
 * Spatial Trajectory Geometry & Curvature Mining Engine:
 * - Straightness / Detour Index (d_crow / L_path) & Tortuosity Ratio (L / d)
 * - Benhamou (2004) Sinuosity Index (turns per sqrt(length))
 * - Richardson Divider Fractal Dimension D_f in [1.0, 2.0] across 25m / 50m / 100m / 250m spatial scales
 * - Automated Mountain Switchback & Hairpin Turn Detector (cumulative heading reversal >= 125 deg within 120m)
 * - 8-Sector Directional Wind-Rose Compass Distribution
 */
object RouteGeometryEngine {

    private val compassLabels = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    private val dividerScalesM = listOf(25.0, 50.0, 100.0, 250.0)

    fun analyze(points: List<TrackPointEntity>): RouteGeometrySummary {
        if (points.size < 4) return emptySummary()
        val sorted = points.sortedBy { it.timestampMs }

        var pathLen = 0.0
        val sectorDist = DoubleArray(8)
        val segBearings = ArrayList<Triple<Int, Double, Float>>() // (pointIdx, segDistM, bearingDeg)

        for (i in 1 until sorted.size) {
            val a = sorted[i - 1]
            val b = sorted[i]
            val d = GeoMath.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            if (d < 2.0 || d > 5_000.0) continue
            pathLen += d
            val brg = GeoMath.bearingDegrees(a.latitude, a.longitude, b.latitude, b.longitude)
            if (!brg.isFinite()) continue
            segBearings.add(Triple(i, d, brg))
            val sector = ((((brg + 22.5f) / 45f).toInt() % 8) + 8) % 8
            sectorDist[sector] += d
        }

        if (pathLen < 25.0 || segBearings.size < 2) return emptySummary()

        val crowFlies = GeoMath.distanceMeters(
            sorted.first().latitude,
            sorted.first().longitude,
            sorted.last().latitude,
            sorted.last().longitude
        )
        val straightness = (crowFlies / pathLen).toFloat().coerceIn(0f, 1f)
        // Closed loops (crowFlies < 10m) have high tortuosity (capped at 50x), never 1.0x straight
        val tortuosity = (pathLen / crowFlies.coerceAtLeast(10.0)).toFloat().coerceIn(1f, 50f)

        // Cumulative heading turn & switchback/hairpin detection
        var totalTurnDeg = 0.0
        val hairpins = ArrayList<SwitchbackHairpin>()
        var lastHairpinCumDist = -1000.0
        val cumDists = DoubleArray(segBearings.size)
        var accD = 0.0
        for (i in segBearings.indices) {
            accD += segBearings[i].second
            cumDists[i] = accD
        }

        for (i in 1 until segBearings.size) {
            val turn = GeoMath.relativeTurnDegrees(segBearings[i - 1].third, segBearings[i].third)
            if (abs(turn) >= 5f) {
                totalTurnDeg += abs(turn)
            }
        }

        // Sliding window (40m..120m) heading reversal check for switchbacks / hairpins
        for (i in 0 until segBearings.size - 1) {
            if (cumDists[i] - lastHairpinCumDist < 65.0) continue
            val entryBrg = segBearings[i].third
            var signedNetTurn = 0.0
            var j = i + 1
            while (j < segBearings.size && cumDists[j] - cumDists[i] <= 120.0) {
                val stepTurn = GeoMath.relativeTurnDegrees(segBearings[j - 1].third, segBearings[j].third)
                signedNetTurn += stepTurn
                val directReversal = abs(GeoMath.relativeTurnDegrees(entryBrg, segBearings[j].third))
                if (abs(signedNetTurn) >= 125.0 && directReversal >= 115f && (cumDists[j] - cumDists[i]) >= 12.0) {
                    val apexSeg = segBearings[(i + j) / 2]
                    val apexPt = sorted[apexSeg.first]
                    hairpins.add(
                        SwitchbackHairpin(
                            pointIndex = apexSeg.first,
                            latitude = apexPt.latitude,
                            longitude = apexPt.longitude,
                            altitudeM = apexPt.altitudeM,
                            turnAngleDeg = abs(signedNetTurn).toFloat().coerceAtMost(210f),
                            direction = if (signedNetTurn > 0.0) TurnDirection.RIGHT else TurnDirection.LEFT
                        )
                    )
                    lastHairpinCumDist = cumDists[j]
                    break
                }
                j++
            }
        }

        // Sinuosity index: radians of turning per sqrt(km) normalized cleanly
        val totalTurnRad = Math.toRadians(totalTurnDeg)
        val pathKm = (pathLen / 1000.0).coerceAtLeast(0.05)
        val sinuosity = (totalTurnRad / (2.0 * kotlin.math.PI * pathKm)).toFloat().coerceIn(0f, 99f)

        // Richardson divider fractal dimension D_f = 1 - slope(ln(L(s)) vs ln(s))
        val fractalD = computeFractalDimension(sorted, pathLen)

        val sectorSum = sectorDist.sum().coerceAtLeast(1.0)
        val windRose = sectorDist.map { (it / sectorSum).toFloat() }
        val domIdx = windRose.indices.maxByOrNull { windRose[it] } ?: 0

        return RouteGeometrySummary(
            pathLengthMeters = pathLen,
            crowFliesMeters = crowFlies,
            straightnessIndex = straightness,
            tortuosityRatio = tortuosity,
            sinuosityIndex = sinuosity,
            fractalDimension = fractalD,
            totalHeadingTurnDeg = totalTurnDeg,
            switchbacks = hairpins,
            compassWindRose = windRose,
            dominantDirection = compassLabels[domIdx],
            isValid = true
        )
    }

    private fun computeFractalDimension(sorted: List<TrackPointEntity>, totalPathM: Double): Float {
        val logS = ArrayList<Double>()
        val logL = ArrayList<Double>()
        for (scale in dividerScalesM) {
            if (scale * 3.0 > totalPathM) continue
            val measured = dividerMeasureLength(sorted, scale)
            if (measured > scale) {
                logS.add(ln(scale))
                logL.add(ln(measured))
            }
        }
        if (logS.size < 2) return 1.0f
        val meanX = logS.average()
        val meanY = logL.average()
        var sXX = 0.0
        var sXY = 0.0
        for (i in logS.indices) {
            val dx = logS[i] - meanX
            sXX += dx * dx
            sXY += dx * (logL[i] - meanY)
        }
        if (sXX <= 1e-9) return 1.0f
        val slope = sXY / sXX
        return (1.0 - slope).toFloat().coerceIn(1.0f, 1.95f)
    }

    private fun dividerMeasureLength(points: List<TrackPointEntity>, stepMeters: Double): Double {
        var anchorLat = points.first().latitude
        var anchorLon = points.first().longitude
        var steps = 0
        for (i in 1 until points.size) {
            val p = points[i]
            var d = GeoMath.distanceMeters(anchorLat, anchorLon, p.latitude, p.longitude)
            if (d >= stepMeters) {
                val segSteps = kotlin.math.floor(d / stepMeters).toInt().coerceAtLeast(1)
                steps += segSteps
                // Advance anchor along the segment to exact multiple of stepMeters for sparse segments
                val frac = (segSteps * stepMeters / d).coerceIn(0.0, 1.0)
                anchorLat += (p.latitude - anchorLat) * frac
                anchorLon += (p.longitude - anchorLon) * frac
            }
        }
        val rem = GeoMath.distanceMeters(anchorLat, anchorLon, points.last().latitude, points.last().longitude)
        return steps * stepMeters + rem
    }

    private fun emptySummary() = RouteGeometrySummary(
        pathLengthMeters = 0.0,
        crowFliesMeters = 0.0,
        straightnessIndex = 1f,
        tortuosityRatio = 1f,
        sinuosityIndex = 0f,
        fractalDimension = 1f,
        totalHeadingTurnDeg = 0.0,
        switchbacks = emptyList(),
        compassWindRose = List(8) { 0f },
        dominantDirection = "N",
        isValid = false
    )
}
