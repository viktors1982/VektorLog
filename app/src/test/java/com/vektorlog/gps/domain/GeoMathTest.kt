package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.MapStyleMode
import com.vektorlog.gps.service.MapTileCacheManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoMathTest {

    @Test
    fun distanceMeters_rigaToTallinn_withinExpectedRange() {
        // Riga (56.9496, 24.1052) to Tallinn (59.4370, 24.7536) ~ 279 km
        val dist = GeoMath.distanceMeters(56.9496, 24.1052, 59.4370, 24.7536)
        assertTrue("Expected ~279km, got $dist", dist in 275_000.0..283_000.0)
    }

    @Test
    fun distanceMeters_identicalOrNan_returnsZero() {
        assertEquals(0.0, GeoMath.distanceMeters(56.95, 24.10, 56.95, 24.10), 1e-6)
        assertEquals(0.0, GeoMath.distanceMeters(Double.NaN, 24.10, 56.95, 24.10), 1e-6)
    }

    @Test
    fun bearingAndRelativeTurn_cardinalDirections() {
        // Due north
        val north = GeoMath.bearingDegrees(56.0, 24.0, 57.0, 24.0)
        assertEquals(0f, north, 0.5f)
        assertEquals("N", GeoMath.cardinalDirection(north))

        // Due east
        val east = GeoMath.bearingDegrees(0.0, 0.0, 0.0, 1.0)
        assertEquals(90f, east, 0.5f)
        assertEquals("E", GeoMath.cardinalDirection(east))

        // Shortest turn across 0°/360° wrap
        assertEquals(-20f, GeoMath.relativeTurnDegrees(10f, 350f), 0.1f)
        assertEquals(20f, GeoMath.relativeTurnDegrees(350f, 10f), 0.1f)
    }

    @Test
    fun mercatorProjection_roundTripPreservesCoords() {
        val samples = listOf(
            56.9496 to 24.1052,
            0.0 to 0.0,
            -33.8688 to 151.2093,
            37.7749 to -122.4194
        )
        for ((lat, lon) in samples) {
            val norm = GeoMath.latLonToNormalized(lat, lon)
            val back = GeoMath.normalizedToLatLon(norm.x, norm.y)
            assertEquals(lat, back.latitude, 1e-5)
            assertEquals(lon, back.longitude, 1e-5)
        }
    }

    @Test
    fun perpendicularDistance_midpointDeviation() {
        // Line from (56.95, 24.10) to (56.95, 24.12), point offset north by 0.001 deg (~111m)
        val perp = GeoMath.perpendicularDistanceMeters(
            56.951, 24.11,
            56.950, 24.10,
            56.950, 24.12
        )
        assertTrue("Expected ~111m, got $perp", perp in 105.0..118.0)
    }

    @Test
    fun formatCoordinate_allFormats() {
        val dd = GeoMath.formatCoordinate(56.9496, 24.1052, CoordinateFormat.DECIMAL_DEGREES)
        assertTrue(dd.contains("56.949600"))

        val dms = GeoMath.formatCoordinate(56.9496, -24.1052, CoordinateFormat.DMS)
        assertTrue(dms.contains("56°56'") && dms.contains("N") && dms.contains("W"))

        val ddm = GeoMath.formatCoordinate(-10.5, 20.25, CoordinateFormat.DDM)
        assertTrue(ddm.contains("S") && ddm.contains("E"))
    }

    @Test
    fun computeBounds_emptyAndValid() {
        assertNull(GeoMath.computeBounds(emptyList()))
        val b = GeoMath.computeBounds(listOf(GeoPoint(56.0, 24.0), GeoPoint(57.0, 25.0)))
        assertNotNull(b)
        assertEquals(56.5, b!!.centerLat, 1e-6)
        assertEquals(24.5, b.centerLon, 1e-6)
    }

    @Test
    fun fitBoundsViewport_accountsForHighLatitudeWebMercatorScalingWithoutClipping() {
        // Identical 1.0 deg north-south tall track at equator vs Latvia (~57°N) vs Arctic (~70°N)
        val equatorBounds = GeoBounds(minLat = -0.5, maxLat = 0.5, minLon = 24.0, maxLon = 24.1)
        val latviaBounds = GeoBounds(minLat = 56.5, maxLat = 57.5, minLon = 24.0, maxLon = 24.1)
        val arcticBounds = GeoBounds(minLat = 69.5, maxLat = 70.5, minLon = 18.9, maxLon = 19.0)

        val eqFit = GeoMath.fitBoundsViewport(equatorBounds, viewportWidthPx = 1080.0, viewportHeightPx = 750.0)
        val lvFit = GeoMath.fitBoundsViewport(latviaBounds, viewportWidthPx = 1080.0, viewportHeightPx = 750.0)
        val arFit = GeoMath.fitBoundsViewport(arcticBounds, viewportWidthPx = 1080.0, viewportHeightPx = 750.0)

        // Higher latitude stretches Mercator Y by 1/cos(lat), so zoom MUST decrease monotonically
        assertTrue("Latvia fit zoom (${lvFit.zoom}) must be lower than equator (${eqFit.zoom})", lvFit.zoom < eqFit.zoom - 0.7)
        assertTrue("Arctic fit zoom (${arFit.zoom}) must be lower than Latvia (${lvFit.zoom})", arFit.zoom < lvFit.zoom - 0.5)

        // Verify all corners project strictly inside the 1080x750 canvas with padding margin
        for ((bounds, fit) in listOf(latviaBounds to lvFit, arcticBounds to arFit)) {
            val worldPx = 256.0 * Math.pow(2.0, fit.zoom)
            val centerN = GeoMath.latLonToNormalized(fit.centerLat, fit.centerLon)
            val corners = listOf(
                GeoPoint(bounds.maxLat, bounds.minLon),
                GeoPoint(bounds.minLat, bounds.maxLon)
            )
            for (c in corners) {
                val n = GeoMath.latLonToNormalized(c.latitude, c.longitude)
                val sx = (n.x - centerN.x) * worldPx + 1080.0 / 2.0
                val sy = (n.y - centerN.y) * worldPx + 750.0 / 2.0
                assertTrue("Corner X=$sx clipped outside [0, 1080]", sx in 20.0..1060.0)
                assertTrue("Corner Y=$sy clipped outside [0, 750]", sy in 20.0..730.0)
            }
        }

        // Single-point degenerate bounds must not produce NaN/Infinity
        val singlePt = GeoMath.fitBoundsViewport(GeoBounds(56.9496, 56.9496, 24.1052, 24.1052))
        assertTrue(singlePt.zoom.isFinite() && singlePt.zoom <= 17.5)
        assertEquals(56.9496, singlePt.centerLat, 1e-4)
        assertEquals(24.1052, singlePt.centerLon, 1e-4)

        // Non-finite viewport dimensions, padding, or bounds must stay finite and valid
        val nanViewport = GeoMath.fitBoundsViewport(
            bounds = latviaBounds,
            viewportWidthPx = Double.NaN,
            viewportHeightPx = -100.0,
            paddingFraction = Double.POSITIVE_INFINITY
        )
        assertTrue(nanViewport.zoom.isFinite() && nanViewport.zoom in 2.0..17.5)
        assertTrue(nanViewport.centerLat.isFinite() && nanViewport.centerLon.isFinite())

        val nanBounds = GeoMath.fitBoundsViewport(GeoBounds(Double.NaN, Double.NaN, Double.NaN, Double.NaN))
        assertTrue(nanBounds.zoom.isFinite() && nanBounds.centerLat.isFinite() && nanBounds.centerLon.isFinite())
    }

    @Test
    fun hiDpiTileSizingAndZeroApiKeyTileUrls_workCleanly() {
        assertEquals(256.0, GeoMath.mapTileBasePx(1.0f), 1e-6)
        assertEquals(256.0, GeoMath.mapTileBasePx(1.5f), 1e-6)
        assertEquals(512.0, GeoMath.mapTileBasePx(3.0f), 1e-6)
        assertEquals(256.0, GeoMath.mapTileBasePx(Float.NaN), 1e-6)

        val bounds = GeoBounds(56.90, 57.00, 24.05, 24.15)
        val fit256 = GeoMath.fitBoundsViewport(bounds, 1080.0, 1920.0, tileSizePx = 256.0)
        val fit512 = GeoMath.fitBoundsViewport(bounds, 1080.0, 1920.0, tileSizePx = 512.0)
        assertEquals(fit256.zoom - 1.0, fit512.zoom, 1e-6)

        // CARTO_DARK must reuse zero-API-key OpenStreetMap tiles (never Carto's API-key-walled endpoint)
        assertEquals(MapStyleMode.OSM_STANDARD, MapTileCacheManager.storageStyleFor(MapStyleMode.CARTO_DARK))
        val darkUrl = MapTileCacheManager.resolveTileUrl(MapStyleMode.CARTO_DARK, 13, 4644, 2506)
        assertNotNull(darkUrl)
        assertTrue(darkUrl!!.startsWith("https://tile.openstreetmap.org/13/4644/2506.png"))
        assertFalse(darkUrl.contains("cartocdn"))

        // OpenTopoMap rotates a/b/c subdomains and caps reliable zoom at Z17
        assertEquals(17, MapTileCacheManager.maxZoomFor(MapStyleMode.OPEN_TOPO))
        val topoUrls = (0..2).mapNotNull { dx ->
            MapTileCacheManager.resolveTileUrl(MapStyleMode.OPEN_TOPO, 16, 37152 + dx, 20048)
        }
        assertEquals(3, topoUrls.size)
        assertTrue(topoUrls.any { it.contains("://a.tile.opentopomap.org/") })
        assertTrue(topoUrls.any { it.contains("://b.tile.opentopomap.org/") })
        assertTrue(topoUrls.any { it.contains("://c.tile.opentopomap.org/") })
        assertNull(MapTileCacheManager.resolveTileUrl(MapStyleMode.OPEN_TOPO, 18, 100, 100))
        assertNull(MapTileCacheManager.resolveTileUrl(MapStyleMode.OFFLINE_TACTICAL, 13, 4644, 2506))
    }
}
