package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.CoordinateFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class GeoBounds(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double
) {
    val centerLat: Double get() = (minLat + maxLat) / 2.0
    val centerLon: Double get() = (minLon + maxLon) / 2.0
    val isValid: Boolean get() = minLat <= maxLat && minLon <= maxLon
}

data class NormalizedMercator(
    val x: Double,
    val y: Double
)

data class TileCoord(
    val zoom: Int,
    val x: Int,
    val y: Int
)

data class FittedViewport(
    val centerLat: Double,
    val centerLon: Double,
    val zoom: Double
)

object GeoMath {
    const val EARTH_RADIUS_METERS = 6_371_008.8
    const val MAX_MERCATOR_LAT = 85.05112878

    /**
     * Great-circle distance in meters using the Haversine formula.
     */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        if (!lat1.isFinite() || !lon1.isFinite() || !lat2.isFinite() || !lon2.isFinite()) return 0.0
        if (lat1 == lat2 && lon1 == lon2) return 0.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLon / 2.0).pow(2)
        val c = 2.0 * asin(min(1.0, sqrt(max(0.0, a))))
        return EARTH_RADIUS_METERS * c
    }

    /**
     * Initial forward bearing in degrees [0, 360).
     */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        if (!lat1.isFinite() || !lon1.isFinite() || !lat2.isFinite() || !lon2.isFinite()) return 0f
        if (lat1 == lat2 && lon1 == lon2) return 0f
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lon2 - lon1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val theta = Math.toDegrees(atan2(y, x))
        return (((theta % 360.0) + 360.0) % 360.0).toFloat()
    }

    /**
     * Shortest signed angular difference (target - current) in degrees [-180, 180].
     */
    fun relativeTurnDegrees(currentHeadingDeg: Float, targetBearingDeg: Float): Float {
        var diff = (targetBearingDeg - currentHeadingDeg) % 360f
        if (diff > 180f) diff -= 360f
        if (diff < -180f) diff += 360f
        return diff
    }

    /**
     * Converts WGS84 (lat, lon) into normalized Web Mercator coordinates in [0, 1] x [0, 1].
     */
    fun latLonToNormalized(lat: Double, lon: Double): NormalizedMercator {
        val clampedLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val clampedLon = lon.coerceIn(-180.0, 180.0)
        val x = (clampedLon + 180.0) / 360.0
        val latRad = Math.toRadians(clampedLat)
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0
        return NormalizedMercator(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
    }

    /**
     * Inverse Web Mercator projection from normalized [0, 1] x [0, 1] back to (lat, lon).
     */
    fun normalizedToLatLon(nx: Double, ny: Double): GeoPoint {
        val x = nx.coerceIn(0.0, 1.0)
        val y = ny.coerceIn(0.0, 1.0)
        val lon = x * 360.0 - 180.0
        val n = PI - 2.0 * PI * y
        val lat = Math.toDegrees(atan(sinh(n)))
        return GeoPoint(lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT), lon)
    }

    /**
     * Slippy map tile coordinates at integer zoom level.
     */
    fun latLonToTile(lat: Double, lon: Double, zoom: Int): TileCoord {
        val z = zoom.coerceIn(0, 20)
        val scale = 1 shl z
        val norm = latLonToNormalized(lat, lon)
        val tx = (norm.x * scale).toInt().coerceIn(0, scale - 1)
        val ty = (norm.y * scale).toInt().coerceIn(0, scale - 1)
        return TileCoord(z, tx, ty)
    }

    /**
     * Ground resolution in meters per CSS pixel at given latitude and zoom (256px tile).
     */
    fun metersPerPixel(lat: Double, zoom: Double, tileSizePx: Double = 256.0): Double {
        val clampedLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val worldCircumference = 2.0 * PI * EARTH_RADIUS_METERS
        return (cos(Math.toRadians(clampedLat)) * worldCircumference) / (tileSizePx * 2.0.pow(zoom))
    }

    /**
     * Shortest signed longitude delta (lon2 - lon1) wrapped into [-180, 180] degrees
     * so antimeridian (±180°) crossings never wrap the wrong way around Earth.
     */
    fun wrapDeltaLon(dLon: Double): Double {
        if (!dLon.isFinite()) return 0.0
        var d = dLon % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    /**
     * Normalizes any longitude angle into [-180, 180] degrees.
     */
    fun normalizeLon(lon: Double): Double {
        if (!lon.isFinite()) return 0.0
        var l = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (l == -180.0 && lon > 0.0) l = 180.0
        return l
    }

    /**
     * Perpendicular distance in meters from point P to segment AB using local equirectangular tangent plane.
     */
    fun perpendicularDistanceMeters(
        pLat: Double,
        pLon: Double,
        aLat: Double,
        aLon: Double,
        bLat: Double,
        bLon: Double
    ): Double {
        if (aLat == bLat && aLon == bLon) return distanceMeters(pLat, pLon, aLat, aLon)
        val refLatRad = Math.toRadians((aLat + bLat) / 2.0)
        val metersPerDegLat = 111_132.92
        val metersPerDegLon = 111_319.49 * cos(refLatRad)

        val px = wrapDeltaLon(pLon - aLon) * metersPerDegLon
        val py = (pLat - aLat) * metersPerDegLat
        val bx = wrapDeltaLon(bLon - aLon) * metersPerDegLon
        val by = (bLat - aLat) * metersPerDegLat

        val lenSq = bx * bx + by * by
        if (lenSq <= 1e-9) return sqrt(px * px + py * py)
        val t = ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
        val projX = t * bx
        val projY = t * by
        val dx = px - projX
        val dy = py - projY
        return sqrt(dx * dx + dy * dy)
    }

    fun computeBounds(points: List<GeoPoint>): GeoBounds? {
        if (points.isEmpty()) return null
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
            if (p.latitude < minLat) minLat = p.latitude
            if (p.latitude > maxLat) maxLat = p.latitude
            if (p.longitude < minLon) minLon = p.longitude
            if (p.longitude > maxLon) maxLon = p.longitude
        }
        if (!minLat.isFinite()) return null
        return GeoBounds(minLat, maxLat, minLon, maxLon)
    }

    /**
     * Computes mobile hi-DPI base tile size in physical pixels so 256px slippy tiles remain
     * crisp and readable on high-density displays (e.g. 512px on 3x screens) while reducing
     * simultaneous tile requests per viewport.
     */
    fun mapTileBasePx(density: Float): Double {
        if (!density.isFinite() || density <= 0f) return 256.0
        return 256.0 * (density.toDouble().coerceIn(1.0, 3.5) / 1.5).coerceAtLeast(1.0)
    }

    /**
     * Computes the Web-Mercator center and zoom level to fit [bounds] cleanly inside a canvas
     * of [viewportWidthPx] x [viewportHeightPx] (matching `worldPx = tileSizePx * 2^zoom`).
     * Uses normalized Web-Mercator spans so tall tracks at high latitudes (e.g. Latvia ~57°N)
     * are never vertically clipped.
     */
    fun fitBoundsViewport(
        bounds: GeoBounds,
        viewportWidthPx: Double = 720.0,
        viewportHeightPx: Double = 720.0,
        paddingFraction: Double = 0.78,
        minZoom: Double = 2.0,
        maxZoom: Double = 17.5,
        minNormalizedSpan: Double = 2e-5,
        tileSizePx: Double = 256.0
    ): FittedViewport {
        val safeMinLat = if (bounds.minLat.isFinite()) bounds.minLat else 0.0
        val safeMaxLat = if (bounds.maxLat.isFinite()) bounds.maxLat else safeMinLat
        val safeMinLon = if (bounds.minLon.isFinite()) bounds.minLon else 0.0
        val safeMaxLon = if (bounds.maxLon.isFinite()) bounds.maxLon else safeMinLon

        val southLat = min(safeMinLat, safeMaxLat)
        val northLat = max(safeMinLat, safeMaxLat)
        val westLon = min(safeMinLon, safeMaxLon)
        val eastLon = max(safeMinLon, safeMaxLon)

        val topLeft = latLonToNormalized(northLat, westLon)
        val bottomRight = latLonToNormalized(southLat, eastLon)

        val safeMinSpan = if (minNormalizedSpan.isFinite() && minNormalizedSpan > 0.0) minNormalizedSpan else 2e-5
        val spanX = max(safeMinSpan, abs(bottomRight.x - topLeft.x))
        val spanY = max(safeMinSpan, abs(bottomRight.y - topLeft.y))

        val pad = (if (paddingFraction.isFinite()) paddingFraction else 0.78).coerceIn(0.2, 0.98)
        val safeW = if (viewportWidthPx.isFinite() && viewportWidthPx > 0.0) viewportWidthPx else 720.0
        val safeH = if (viewportHeightPx.isFinite() && viewportHeightPx > 0.0) viewportHeightPx else 720.0
        val usableW = max(64.0, safeW * pad)
        val usableH = max(64.0, safeH * pad)

        val loZoom = if (minZoom.isFinite()) minZoom else 2.0
        val hiZoom = max(loZoom, if (maxZoom.isFinite()) maxZoom else 17.5)
        val safeTilePx = if (tileSizePx.isFinite() && tileSizePx > 0.0) tileSizePx else 256.0
        val zoomX = ln(usableW / (safeTilePx * spanX)) / ln(2.0)
        val zoomY = ln(usableH / (safeTilePx * spanY)) / ln(2.0)
        val zoom = min(zoomX, zoomY).coerceIn(loZoom, hiZoom)

        val center = normalizedToLatLon(
            (topLeft.x + bottomRight.x) / 2.0,
            (topLeft.y + bottomRight.y) / 2.0
        )
        return FittedViewport(
            centerLat = center.latitude,
            centerLon = center.longitude,
            zoom = zoom
        )
    }

    fun cardinalDirection(bearingDeg: Float): String {
        val norm = ((bearingDeg % 360f) + 360f) % 360f
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val index = (((norm + 22.5f) / 45f).toInt()) % 8
        return dirs[index]
    }

    fun formatCoordinate(lat: Double, lon: Double, format: CoordinateFormat): String {
        if (!lat.isFinite() || !lon.isFinite()) return "—"
        val latHem = if (lat >= 0) "N" else "S"
        val lonHem = if (lon >= 0) "E" else "W"
        val absLat = abs(lat)
        val absLon = abs(lon)
        return when (format) {
            CoordinateFormat.DECIMAL_DEGREES ->
                String.format(Locale.US, "%.6f, %.6f", lat, lon)
            CoordinateFormat.DMS -> {
                val (latD, latM, latS) = toDmsComponents(absLat)
                val (lonD, lonM, lonS) = toDmsComponents(absLon)
                String.format(
                    Locale.US,
                    "%d°%02d'%04.1f\"%s  %d°%02d'%04.1f\"%s",
                    latD, latM, latS, latHem,
                    lonD, lonM, lonS, lonHem
                )
            }
            CoordinateFormat.DDM -> {
                val (latD, latM) = toDdmComponents(absLat)
                val (lonD, lonM) = toDdmComponents(absLon)
                String.format(
                    Locale.US,
                    "%d°%06.3f'%s  %d°%06.3f'%s",
                    latD, latM, latHem,
                    lonD, lonM, lonHem
                )
            }
            CoordinateFormat.MGRS -> TacticalGridEngine.toMgrs(lat, lon, precisionDigits = 5)
            CoordinateFormat.PLUS_CODE -> TacticalGridEngine.encodePlusCode(lat, lon, codeLength = 11)
        }
    }

    private fun toDmsComponents(absDeg: Double): Triple<Int, Int, Double> {
        val totalTenthsSec = kotlin.math.round(absDeg * 36000.0).toLong()
        val deg = (totalTenthsSec / 36000L).toInt()
        val remAfterDeg = totalTenthsSec % 36000L
        val min = (remAfterDeg / 600L).toInt()
        val sec = (remAfterDeg % 600L) / 10.0
        return Triple(deg, min, sec)
    }

    private fun toDdmComponents(absDeg: Double): Pair<Int, Double> {
        val totalMilliMin = kotlin.math.round(absDeg * 60000.0).toLong()
        val deg = (totalMilliMin / 60000L).toInt()
        val min = (totalMilliMin % 60000L) / 1000.0
        return deg to min
    }
}
