package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import kotlin.math.min

data class ExplorerTile(
    val x: Int,
    val y: Int,
    val zoom: Int,
    val inMaxSquare: Boolean = false,
    val inMaxCluster: Boolean = false
)

data class SquareExpansionHint(
    val tileX: Int,
    val tileY: Int,
    val centerLat: Double,
    val centerLon: Double,
    val distanceFromCenterM: Double,
    val bearingDeg: Float
)

data class ExplorerTileSummary(
    val tileZoom: Int,
    val totalTilesZ14: Int,
    val squadratinhosZ17: Int,
    val maxSquareSize: Int,          // N for an N x N contiguous Max Square
    val maxSquareOriginX: Int?,      // top-left tile X of Max Square
    val maxSquareOriginY: Int?,      // top-left tile Y of Max Square
    val maxClusterSize: Int,         // largest 4-connected tile cluster (StatsHunters / VeloViewer)
    val tiles: List<ExplorerTile>,
    val nextExpansionHint: SquareExpansionHint?
)

/**
 * VeloViewer / StatsHunters / Squadrats Tile-Hunting Engine:
 * - Collects standard OSM Zoom-14 Explorer Tiles (~1.6km x 1.6km) + Zoom-17 Squadratinhos (~200m)
 * - Dynamic Programming O(W*H) exact Max Square (Übersquadrat N x N) solver
 * - 4-connected BFS Max Cluster solver
 * - Computes nearest missing border tile to grow the Max Square to (N+1) x (N+1)
 */
object ExplorerTileEngine {

    const val EXPLORER_ZOOM = 14
    const val SQUADRATINHO_ZOOM = 17

    fun compute(points: List<PointCoordProjection>): ExplorerTileSummary {
        if (points.isEmpty()) {
            return ExplorerTileSummary(
                tileZoom = EXPLORER_ZOOM,
                totalTilesZ14 = 0,
                squadratinhosZ17 = 0,
                maxSquareSize = 0,
                maxSquareOriginX = null,
                maxSquareOriginY = null,
                maxClusterSize = 0,
                tiles = emptyList(),
                nextExpansionHint = null
            )
        }

        val dim14 = 1 shl EXPLORER_ZOOM
        val dim17 = 1 shl SQUADRATINHO_ZOOM
        val tiles14 = LinkedHashSet<Long>(min(points.size, 4096))
        val tiles17 = HashSet<Long>(min(points.size * 2, 16384))

        var prev: PointCoordProjection? = null
        for (p in points) {
            if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
            addPointTiles(p.latitude, p.longitude, dim14, dim17, tiles14, tiles17)

            // Interpolate fast-moving segments (<10km within same track) so highways don't skip tiles
            val pr = prev
            if (pr != null && pr.trackId == p.trackId) {
                val dist = GeoMath.distanceMeters(pr.latitude, pr.longitude, p.latitude, p.longitude)
                if (dist in 150.0..10_000.0) {
                    val steps = (dist / 120.0).toInt().coerceIn(1, 50)
                    val dLon = GeoMath.wrapDeltaLon(p.longitude - pr.longitude)
                    for (s in 1 until steps) {
                        val f = s.toDouble() / steps.toDouble()
                        val iLat = pr.latitude + (p.latitude - pr.latitude) * f
                        val iLon = GeoMath.normalizeLon(pr.longitude + dLon * f)
                        addPointTiles(iLat, iLon, dim14, dim17, tiles14, tiles17)
                    }
                }
            }
            prev = p
        }

        if (tiles14.isEmpty()) {
            return ExplorerTileSummary(EXPLORER_ZOOM, 0, 0, 0, null, null, 0, emptyList(), null)
        }

        // Exact Max Square (N x N) using sparse hash-DP: dp[(x, y)] = 1 + min(left, top, top-left)
        // Process tiles sorted by (y, x) so predecessors are always already solved!
        val sortedKeys = tiles14.sortedWith(compareBy<Long> { unpackY(it) }.thenBy { unpackX(it) })
        val dp = HashMap<Long, Int>(sortedKeys.size * 2)
        var bestSquareSize = 0
        var bestBottomRightX = 0
        var bestBottomRightY = 0

        for (key in sortedKeys) {
            val x = unpackX(key)
            val y = unpackY(key)
            val left = if (x > 0) dp[pack(x - 1, y)] ?: 0 else 0
            val top = if (y > 0) dp[pack(x, y - 1)] ?: 0 else 0
            val diag = if (x > 0 && y > 0) dp[pack(x - 1, y - 1)] ?: 0 else 0
            val sizeHere = 1 + minOf(left, top, diag)
            dp[key] = sizeHere
            if (sizeHere > bestSquareSize) {
                bestSquareSize = sizeHere
                bestBottomRightX = x
                bestBottomRightY = y
            }
        }

        val sqOriginX = if (bestSquareSize > 0) bestBottomRightX - bestSquareSize + 1 else null
        val sqOriginY = if (bestSquareSize > 0) bestBottomRightY - bestSquareSize + 1 else null

        // 4-connected Max Cluster via BFS
        val visited = HashSet<Long>(tiles14.size * 2)
        var maxClusterKeys: Set<Long> = emptySet()
        val dirs = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

        for (startKey in tiles14) {
            if (!visited.add(startKey)) continue
            val cluster = HashSet<Long>()
            val queue = ArrayDeque<Long>()
            queue.addLast(startKey)
            cluster.add(startKey)

            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                val cx = unpackX(cur)
                val cy = unpackY(cur)
                for ((dx, dy) in dirs) {
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx in 0 until dim14 && ny in 0 until dim14) {
                        val nKey = pack(nx, ny)
                        if (nKey in tiles14 && visited.add(nKey)) {
                            cluster.add(nKey)
                            queue.addLast(nKey)
                        }
                    }
                }
            }
            if (cluster.size > maxClusterKeys.size) {
                maxClusterKeys = cluster
            }
        }

        val tileList = sortedKeys.map { key ->
            val x = unpackX(key)
            val y = unpackY(key)
            val inSq = sqOriginX != null && sqOriginY != null &&
                x in sqOriginX..(sqOriginX + bestSquareSize - 1) &&
                y in sqOriginY..(sqOriginY + bestSquareSize - 1)
            ExplorerTile(
                x = x,
                y = y,
                zoom = EXPLORER_ZOOM,
                inMaxSquare = inSq,
                inMaxCluster = key in maxClusterKeys
            )
        }

        // Find nearest missing tile adjacent to the Max Square to expand N -> N+1
        val expansionHint = findNextExpansionHint(sqOriginX, sqOriginY, bestSquareSize, dim14, tiles14)

        return ExplorerTileSummary(
            tileZoom = EXPLORER_ZOOM,
            totalTilesZ14 = tiles14.size,
            squadratinhosZ17 = tiles17.size,
            maxSquareSize = bestSquareSize,
            maxSquareOriginX = sqOriginX,
            maxSquareOriginY = sqOriginY,
            maxClusterSize = maxClusterKeys.size,
            tiles = tileList,
            nextExpansionHint = expansionHint
        )
    }

    private fun findNextExpansionHint(
        originX: Int?,
        originY: Int?,
        sqSize: Int,
        dim: Int,
        visited: Set<Long>
    ): SquareExpansionHint? {
        if (originX == null || originY == null || sqSize <= 0) return null
        val centerLatLon = tileCenterLatLon(originX + sqSize / 2.0, originY + sqSize / 2.0, dim)
        val candidates = mutableListOf<Pair<Int, Int>>()

        // Check all 4 candidate (N+1)x(N+1) expansions around the current Max Square and pick the one needing fewest missing tiles
        val origins = listOf(
            originX to originY,
            (originX - 1).coerceAtLeast(0) to originY,
            originX to (originY - 1).coerceAtLeast(0),
            (originX - 1).coerceAtLeast(0) to (originY - 1).coerceAtLeast(0)
        ).distinct()

        var bestMissingList: List<Pair<Int, Int>>? = null
        val nextSize = sqSize + 1
        for ((ox, oy) in origins) {
            if (ox + nextSize > dim || oy + nextSize > dim) continue
            val missing = mutableListOf<Pair<Int, Int>>()
            for (tx in ox until ox + nextSize) {
                for (ty in oy until oy + nextSize) {
                    if (pack(tx, ty) !in visited) missing.add(tx to ty)
                }
            }
            if (missing.isNotEmpty() && (bestMissingList == null || missing.size < bestMissingList.size)) {
                bestMissingList = missing
            }
        }

        candidates.addAll(bestMissingList.orEmpty())
        val closest = candidates.minByOrNull { (tx, ty) ->
            val target = tileCenterLatLon(tx + 0.5, ty + 0.5, dim)
            GeoMath.distanceMeters(centerLatLon.latitude, centerLatLon.longitude, target.latitude, target.longitude)
        } ?: return null

        val targetCenter = tileCenterLatLon(closest.first + 0.5, closest.second + 0.5, dim)
        val dist = GeoMath.distanceMeters(centerLatLon.latitude, centerLatLon.longitude, targetCenter.latitude, targetCenter.longitude)
        val brg = GeoMath.bearingDegrees(centerLatLon.latitude, centerLatLon.longitude, targetCenter.latitude, targetCenter.longitude)
        return SquareExpansionHint(
            tileX = closest.first,
            tileY = closest.second,
            centerLat = targetCenter.latitude,
            centerLon = targetCenter.longitude,
            distanceFromCenterM = dist,
            bearingDeg = brg
        )
    }

    private fun tileCenterLatLon(tileXFloat: Double, tileYFloat: Double, dim: Int): GeoPoint =
        GeoMath.normalizedToLatLon(tileXFloat / dim.toDouble(), tileYFloat / dim.toDouble())

    private fun addPointTiles(
        lat: Double,
        lon: Double,
        dim14: Int,
        dim17: Int,
        tiles14: MutableSet<Long>,
        tiles17: MutableSet<Long>
    ) {
        val norm = GeoMath.latLonToNormalized(lat, lon)
        val x14 = (norm.x * dim14).toInt().coerceIn(0, dim14 - 1)
        val y14 = (norm.y * dim14).toInt().coerceIn(0, dim14 - 1)
        tiles14.add(pack(x14, y14))

        val x17 = (norm.x * dim17).toInt().coerceIn(0, dim17 - 1)
        val y17 = (norm.y * dim17).toInt().coerceIn(0, dim17 - 1)
        tiles17.add(pack(x17, y17))
    }

    private fun pack(x: Int, y: Int): Long = (x.toLong() shl 24) or (y.toLong() and 0xFFFFFFL)
    private fun unpackX(key: Long): Int = (key ushr 24).toInt()
    private fun unpackY(key: Long): Int = (key and 0xFFFFFFL).toInt()
}
