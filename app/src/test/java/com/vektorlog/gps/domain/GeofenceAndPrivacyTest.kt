package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.GeofenceEventType
import com.vektorlog.gps.data.model.PlaceCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceAndPrivacyTest {

    private val home = SavedPlaceEntity(
        id = 1L,
        name = "Home",
        category = PlaceCategory.HOME,
        latitude = 56.9496,
        longitude = 24.1052,
        radiusMeters = 100f,
        isPrivacyZone = true,
        notifyOnEnter = true,
        notifyOnExit = true,
        createdAtMs = 1L
    )

    @Test
    fun geofenceEngine_hysteresisPreventsBoundarySpam() {
        val engine = GeofenceEngine(exitHysteresisMeters = 30.0)
        // Initial fix outside home (~500m away) -> silent seed
        assertTrue(engine.evaluate(56.9540, 24.1052, 1000L, listOf(home)).isEmpty())

        // Enter home (at center)
        val enterEvents = engine.evaluate(56.9496, 24.1052, 2000L, listOf(home))
        assertEquals(1, enterEvents.size)
        assertEquals(GeofenceEventType.ENTER, enterEvents.first().eventType)

        // Drift to 112m away (outside 100m radius, still inside 130m hysteresis) -> NO exit spam
        val edgeDrift = engine.evaluate(56.9506, 24.1052, 3000L, listOf(home))
        assertTrue(edgeDrift.isEmpty())

        // Truly leave (~500m away) -> EXIT event
        val exitEvents = engine.evaluate(56.9540, 24.1052, 4000L, listOf(home))
        assertEquals(1, exitEvents.size)
        assertEquals(GeofenceEventType.EXIT, exitEvents.first().eventType)
    }

    @Test
    fun privacyZoneRedactor_stripsPointsAndWaypointsInsidePrivacyZonesOnly() {
        val pts = listOf(
            TrackPointEntity(trackId = 1, timestampMs = 1000L, latitude = 56.9496, longitude = 24.1052), // inside home
            TrackPointEntity(trackId = 1, timestampMs = 2000L, latitude = 56.9498, longitude = 24.1052), // inside home (~22m)
            TrackPointEntity(trackId = 1, timestampMs = 3000L, latitude = 56.9550, longitude = 24.1052), // outside (~600m)
            TrackPointEntity(trackId = 1, timestampMs = 4000L, latitude = 56.9600, longitude = 24.1052)  // outside
        )
        val wpts = listOf(
            WaypointEntity(timestampMs = 1000L, latitude = 56.9496, longitude = 24.1052, title = "Garage"),
            WaypointEntity(timestampMs = 4000L, latitude = 56.9600, longitude = 24.1052, title = "Park")
        )

        val res = PrivacyZoneRedactor.redact(pts, wpts, listOf(home), enabled = true)
        assertEquals(2, res.points.size)
        assertEquals(2, res.redactedPointCount)
        assertEquals(1, res.waypoints.size)
        assertEquals("Park", res.waypoints.first().title)
        assertEquals(1, res.redactedWaypointCount)

        // When disabled, nothing is stripped
        val off = PrivacyZoneRedactor.redact(pts, wpts, listOf(home), enabled = false)
        assertEquals(4, off.points.size)
        assertEquals(0, off.redactedPointCount)
    }
}
