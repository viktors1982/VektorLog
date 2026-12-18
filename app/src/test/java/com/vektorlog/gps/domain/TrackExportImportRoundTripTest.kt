package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackExportImportRoundTripTest {

    private val sampleTrack = TrackEntity(
        id = 7L,
        name = "Riga & Jurmala Ride",
        notes = "Coastal breeze",
        startedAtMs = 1_734_500_000_000L,
        transportMode = TransportMode.CYCLING,
        distanceMeters = 500.0
    )

    private val samplePoints = listOf(
        TrackPointEntity(trackId = 7L, timestampMs = 1_734_500_000_000L, latitude = 56.9496, longitude = 24.1052, altitudeM = 12.0, speedMps = 5.5f),
        TrackPointEntity(trackId = 7L, timestampMs = 1_734_500_010_000L, latitude = 56.9520, longitude = 24.1080, altitudeM = 15.0, speedMps = 6.2f),
        TrackPointEntity(trackId = 7L, timestampMs = 1_734_500_020_000L, latitude = 56.9550, longitude = 24.1110, altitudeM = 18.0, speedMps = 6.8f)
    )

    private val sampleWaypoints = listOf(
        WaypointEntity(
            trackId = 7L,
            timestampMs = 1_734_500_010_000L,
            latitude = 56.9520,
            longitude = 24.1080,
            altitudeM = 15.0,
            title = "Coffee Stop",
            category = WaypointCategory.FOOD
        )
    )

    @Test
    fun gpxExportAndImport_roundTripAndPrivacyZoneRedaction() {
        val privacyHome = SavedPlaceEntity(
            id = 1L, name = "Home", category = PlaceCategory.HOME,
            latitude = 56.9496, longitude = 24.1052, radiusMeters = 100f,
            isPrivacyZone = true, createdAtMs = 1L
        )
        val gpx = TrackExporter.exportGpx(sampleTrack, samplePoints, sampleWaypoints, listOf(privacyHome), redactPrivacyZones = true)
        assertEquals(1, gpx.redactedPoints)
        assertTrue(gpx.content.contains("Riga &amp; Jurmala Ride"))

        val imported = TrackImporter.importAuto(gpx.content)
        assertEquals("GPX", imported.sourceFormat)
        assertEquals(1, imported.tracks.size)
        assertEquals(2, imported.tracks.first().points.size)
        assertEquals("Riga & Jurmala Ride", imported.tracks.first().track.name)
        assertEquals(1, imported.waypoints.size)
        assertEquals("Coffee Stop", imported.waypoints.first().title)
    }

    @Test
    fun kmlAndGeoJsonAndBackupJson_roundTrip() {
        val kml = TrackExporter.exportKml(sampleTrack, samplePoints, sampleWaypoints, redactPrivacyZones = false)
        val fromKml = TrackImporter.importAuto(kml.content)
        assertEquals("KML", fromKml.sourceFormat)
        assertEquals(3, fromKml.tracks.first().points.size)
        assertEquals(1, fromKml.waypoints.size)
        assertEquals("Coffee Stop", fromKml.waypoints.first().title)

        val geo = TrackExporter.exportGeoJson(sampleTrack, samplePoints, sampleWaypoints, redactPrivacyZones = false)
        val fromGeo = TrackImporter.importAuto(geo.content)
        assertEquals("GEOJSON", fromGeo.sourceFormat)
        assertEquals(3, fromGeo.tracks.first().points.size)
        assertEquals(1, fromGeo.waypoints.size)

        val backup = TrackExporter.exportFullBackupJson(
            tracks = listOf(sampleTrack),
            pointsByTrack = mapOf(7L to samplePoints),
            waypoints = sampleWaypoints,
            places = emptyList()
        )
        val fromBackup = TrackImporter.importAuto(backup.content)
        assertEquals("VEKTORLOG_JSON", fromBackup.sourceFormat)
        assertEquals(1, fromBackup.tracks.size)
        assertEquals(3, fromBackup.tracks.first().points.size)
    }

    @Test
    fun googleMapsTimelineImport_supportsModernSemanticSegmentsAndLegacyE7() {
        val modernJson = """
            {
              "semanticSegments": [
                {
                  "startTime": "2026-06-15T08:00:00Z",
                  "endTime": "2026-06-15T08:30:00Z",
                  "timelinePath": [
                    { "point": "56.9496°, 24.1052°", "time": "2026-06-15T08:00:00Z" },
                    { "point": "geo:56.9550,24.1150", "time": "2026-06-15T08:15:00Z" }
                  ]
                },
                {
                  "startTime": "2026-06-15T08:30:00Z",
                  "visit": {
                    "topCandidate": {
                      "semanticType": "WORK",
                      "placeLocation": { "latLng": "56.9550°, 24.1150°" }
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val modernResult = TrackImporter.importAuto(modernJson)
        assertEquals("GOOGLE_TIMELINE", modernResult.sourceFormat)
        assertEquals(1, modernResult.tracks.size)
        assertEquals(2, modernResult.tracks.first().points.size)
        assertEquals(1, modernResult.waypoints.size)
        assertEquals("WORK", modernResult.waypoints.first().title)

        val legacyTakeout = """
            {
              "locations": [
                { "latitudeE7": 569496000, "longitudeE7": 241052000, "timestamp": "2025-05-01T10:00:00Z", "accuracy": 12 },
                { "latitudeE7": 569596000, "longitudeE7": 241152000, "timestamp": "2025-05-01T10:05:00Z", "accuracy": 10 }
              ]
            }
        """.trimIndent()

        val legacyResult = TrackImporter.importAuto(legacyTakeout)
        assertEquals("GOOGLE_TIMELINE", legacyResult.sourceFormat)
        assertEquals(1, legacyResult.tracks.size)
        assertEquals(56.9496, legacyResult.tracks.first().points.first().latitude, 1e-4)
    }
}
