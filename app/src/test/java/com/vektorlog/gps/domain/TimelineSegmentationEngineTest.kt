package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineSegmentationEngineTest {

    @Test
    fun segmentsStayTripStayWithSavedPlaceLabeling() {
        val home = SavedPlaceEntity(
            id = 10L, name = "Home", category = PlaceCategory.HOME,
            latitude = 56.9500, longitude = 24.1000, radiusMeters = 120f, createdAtMs = 1L
        )
        val office = SavedPlaceEntity(
            id = 20L, name = "Office", category = PlaceCategory.WORK,
            latitude = 56.9700, longitude = 24.1000, radiusMeters = 120f, createdAtMs = 1L
        )

        val pts = mutableListOf<TrackPointEntity>()
        var ts = 1_700_000_000_000L

        // Stay 1 at Home for 6 minutes
        repeat(7) {
            pts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = 56.9500, longitude = 24.1000, speedMps = 0f))
            ts += 60_000L
        }

        // Trip North (~2.2 km) over 5 minutes
        for (step in 1..10) {
            val lat = 56.9500 + (0.0200 * step / 10.0)
            pts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = 24.1000, speedMps = 8f))
            ts += 30_000L
        }

        // Stay 2 at Office for 6 minutes
        repeat(7) {
            pts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = 56.9700, longitude = 24.1000, speedMps = 0f))
            ts += 60_000L
        }

        val segments = TimelineSegmentationEngine.segment(pts, listOf(home, office))
        assertEquals(3, segments.size)

        val s1 = segments[0] as TimelineSegment.Stay
        val trip = segments[1] as TimelineSegment.Trip
        val s2 = segments[2] as TimelineSegment.Stay

        assertEquals("Home", s1.matchedPlaceName)
        assertTrue(trip.distanceMeters > 1800.0)
        assertEquals("Office", s2.matchedPlaceName)
    }
}
