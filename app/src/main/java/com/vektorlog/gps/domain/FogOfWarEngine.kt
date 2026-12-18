package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

data class FogCell(
    val gridX: Int,
    val gridY: Int,
    val normalizedX: Double,
    val normalizedY: Double
)

data class FogOfWarStats(
    val gridZoom: Int,
    val exploredCells: List<FogCell>,
    val uniqueCellCount: Int,
    val exploredAreaKm2: Double,
    val explorerLevel: Int,
    val levelProgress: Float,
    val rankTitleKey: String
)

/**
 * "Fog of World" exploration tracker: quantizes every recorded track point (with segment
 * interpolation so fast highway driving doesn't leave skipped holes!) into ~100m Mercator cells,
 * computing total explored area in km², level, and rank.
 */
object FogOfWarEngine {

    // Zoom 18 in Mercator gives ~152m cells at equator and ~85m cells at 56°N (Riga/Northern Europe)
    const val DEFAULT_GRID_ZOOM = 18

    fun compute(
        points: List<PointCoordProjection>,
        gridZoom: Int = DEFAULT_GRID_ZOOM
    ): FogOfWarStats {
        if (points.isEmpty()) {
            return FogOfWarStats(
                gridZoom = gridZoom,
                exploredCells = emptyList(),
                uniqueCellCount = 0,
                exploredAreaKm2 = 0.0,
                explorerLevel = 1,
                levelProgress = 0f,
                rankTitleKey = "Scout"
            )
        }

        val z = gridZoom.coerceIn(12, 19)
        val gridDim = 1 shl z
        val visitedKeys = LinkedHashSet<Long>(minOf(points.size * 2, 16384))
        var latSum = 0.0
        var latCount = 0

        var prevPoint: PointCoordProjection? = null
        for (p in points) {
            if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
            val norm = GeoMath.latLonToNormalized(p.latitude, p.longitude)
            val gx = (norm.x * gridDim).toInt().coerceIn(0, gridDim - 1)
            val gy = (norm.y * gridDim).toInt().coerceIn(0, gridDim - 1)
            visitedKeys.add(pack(gx, gy))
            latSum += p.latitude
            latCount++

            // Interpolate intermediate cells along continuous track segments (same track & < 5km jump)
            val prev = prevPoint
            if (prev != null && prev.trackId == p.trackId) {
                val distM = GeoMath.distanceMeters(prev.latitude, prev.longitude, p.latitude, p.longitude)
                if (distM in 100.0..5000.0) {
                    val steps = (distM / 80.0).toInt().coerceIn(1, 60)
                    for (s in 1 until steps) {
                        val f = s.toDouble() / steps.toDouble()
                        val iLat = prev.latitude + (p.latitude - prev.latitude) * f
                        val iLon = prev.longitude + (p.longitude - prev.longitude) * f
                        val iNorm = GeoMath.latLonToNormalized(iLat, iLon)
                        val igx = (iNorm.x * gridDim).toInt().coerceIn(0, gridDim - 1)
                        val igy = (iNorm.y * gridDim).toInt().coerceIn(0, gridDim - 1)
                        visitedKeys.add(pack(igx, igy))
                    }
                }
            }
            prevPoint = p
        }

        val avgLat = if (latCount > 0) latSum / latCount else 0.0
        val worldCircumferenceKm = (2.0 * PI * GeoMath.EARTH_RADIUS_METERS) / 1000.0
        val cellEdgeKm = (worldCircumferenceKm * cos(Math.toRadians(avgLat.coerceIn(-80.0, 80.0)))) / gridDim.toDouble()
        val cellAreaKm2 = cellEdgeKm * cellEdgeKm
        val areaKm2 = visitedKeys.size * cellAreaKm2

        // Progressive level curve: Level = floor(sqrt(cells / 10)) + 1
        val levelRaw = sqrt(visitedKeys.size.toDouble() / 10.0) + 1.0
        val level = max(1, levelRaw.toInt())
        val progress = (levelRaw - level).toFloat().coerceIn(0f, 1f)

        val rank = when {
            level >= 40 -> "Cartographer"
            level >= 25 -> "Navigator"
            level >= 15 -> "Pathfinder"
            level >= 8 -> "Wayfarer"
            level >= 4 -> "Explorer"
            else -> "Scout"
        }

        val cells = visitedKeys.map { key ->
            val gx = (key ushr 24).toInt()
            val gy = (key and 0xFFFFFFL).toInt()
            FogCell(
                gridX = gx,
                gridY = gy,
                normalizedX = (gx + 0.5) / gridDim.toDouble(),
                normalizedY = (gy + 0.5) / gridDim.toDouble()
            )
        }

        return FogOfWarStats(
            gridZoom = z,
            exploredCells = cells,
            uniqueCellCount = cells.size,
            exploredAreaKm2 = areaKm2,
            explorerLevel = level,
            levelProgress = progress,
            rankTitleKey = rank
        )
    }

    private fun pack(gx: Int, gy: Int): Long = (gx.toLong() shl 24) or (gy.toLong() and 0xFFFFFFL)
}
