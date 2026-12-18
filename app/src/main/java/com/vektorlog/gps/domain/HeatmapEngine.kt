package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import kotlin.math.ln

data class HeatmapCell(
    val normalizedX: Double,
    val normalizedY: Double,
    val hitCount: Int,
    val intensity: Float // [0f, 1f] log-scaled
)

data class HeatmapResult(
    val gridZoom: Int,
    val cells: List<HeatmapCell>,
    val maxHitCount: Int
)

/**
 * Aggregates historical GPS coordinates into a spatial Web-Mercator density grid
 * with logarithmic normalization so both frequently driven highways and neighborhood walks glow clearly.
 */
object HeatmapEngine {

    fun build(
        points: List<PointCoordProjection>,
        gridZoom: Int = 16
    ): HeatmapResult {
        if (points.isEmpty()) return HeatmapResult(gridZoom, emptyList(), 0)
        val z = gridZoom.coerceIn(8, 19)
        val gridDim = 1 shl z
        val counts = HashMap<Long, Int>(minOf(points.size, 8192))

        for (p in points) {
            if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
            val norm = GeoMath.latLonToNormalized(p.latitude, p.longitude)
            val gx = (norm.x * gridDim).toInt().coerceIn(0, gridDim - 1)
            val gy = (norm.y * gridDim).toInt().coerceIn(0, gridDim - 1)
            val key = (gx.toLong() shl 24) or (gy.toLong() and 0xFFFFFFL)
            counts[key] = (counts[key] ?: 0) + 1
        }

        if (counts.isEmpty()) return HeatmapResult(z, emptyList(), 0)
        val maxHits = counts.values.maxOrNull() ?: 1
        val denom = ln(1.0 + maxHits.toDouble()).coerceAtLeast(1e-6)

        val cells = ArrayList<HeatmapCell>(counts.size)
        for ((key, hits) in counts) {
            val gx = (key ushr 24).toInt()
            val gy = (key and 0xFFFFFFL).toInt()
            val nx = (gx + 0.5) / gridDim.toDouble()
            val ny = (gy + 0.5) / gridDim.toDouble()
            val intensity = (ln(1.0 + hits.toDouble()) / denom).toFloat().coerceIn(0.15f, 1f)
            cells.add(HeatmapCell(nx, ny, hits, intensity))
        }
        return HeatmapResult(gridZoom = z, cells = cells, maxHitCount = maxHits)
    }
}
