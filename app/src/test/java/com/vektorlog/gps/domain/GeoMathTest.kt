package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.CoordinateFormat
import org.junit.Assert.assertEquals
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
}
