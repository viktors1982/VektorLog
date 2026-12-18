package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.util.RouteCardRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ReviewRegressionTest {

    @Test
    fun routeCardRenderer_neverLeaksUnredactedPointsWhenEntireTrackInsidePrivacyZone() {
        val homeZone = SavedPlaceEntity(
            id = 1L, name = "Home", category = PlaceCategory.HOME,
            latitude = 56.9496, longitude = 24.1052, radiusMeters = 250f,
            isPrivacyZone = true, createdAtMs = 1L
        )
        val allInsideHome = listOf(
            TrackPointEntity(trackId = 1, timestampMs = 1000L, latitude = 56.9496, longitude = 24.1052),
            TrackPointEntity(trackId = 1, timestampMs = 2000L, latitude = 56.9497, longitude = 24.1053),
            TrackPointEntity(trackId = 1, timestampMs = 3000L, latitude = 56.9498, longitude = 24.1054)
        )
        val redactedSegments = RouteCardRenderer.selectVisibleSegments(allInsideHome, listOf(homeZone), redactPrivacy = true)
        assertTrue("Entirely private track MUST NOT fall back to unredacted points", redactedSegments.isEmpty())

        // Track passing through Home should split into 2 disconnected visible segments
        val passingThrough = listOf(
            TrackPointEntity(trackId = 1, timestampMs = 1000L, latitude = 56.9400, longitude = 24.1052),
            TrackPointEntity(trackId = 1, timestampMs = 2000L, latitude = 56.9410, longitude = 24.1052),
            TrackPointEntity(trackId = 1, timestampMs = 3000L, latitude = 56.9496, longitude = 24.1052), // inside Home
            TrackPointEntity(trackId = 1, timestampMs = 4000L, latitude = 56.9600, longitude = 24.1052),
            TrackPointEntity(trackId = 1, timestampMs = 5000L, latitude = 56.9610, longitude = 24.1052)
        )
        val splitSegs = RouteCardRenderer.selectVisibleSegments(passingThrough, listOf(homeZone), redactPrivacy = true)
        assertEquals(2, splitSegs.size)
        assertEquals(2, splitSegs[0].size)
        assertEquals(2, splitSegs[1].size)
    }

    @Test
    fun backupRoundTrip_preservesWaypointTrackAssociationsAndStandalonePinsAndTelemetry() {
        val t1 = TrackEntity(id = 10L, name = "Track One", startedAtMs = 1000L, batteryStartPct = 95, batteryEndPct = 90)
        val t2 = TrackEntity(id = 20L, name = "Track Two", startedAtMs = 50_000L, batteryStartPct = 88, batteryEndPct = 82)
        val p1 = listOf(
            TrackPointEntity(
                trackId = 10L, timestampMs = 1000L, latitude = 56.95, longitude = 24.10,
                altitudeM = 12.0, barometricAltitudeM = 11.5, verticalAccuracyM = 4.2f, batteryPercent = 95
            )
        )
        val p2 = listOf(
            TrackPointEntity(trackId = 20L, timestampMs = 50_000L, latitude = 56.96, longitude = 24.11)
        )
        val wpts = listOf(
            WaypointEntity(trackId = 20L, timestampMs = 51_000L, latitude = 56.96, longitude = 24.11, title = "Track 2 Pin"),
            WaypointEntity(trackId = null, timestampMs = 60_000L, latitude = 56.97, longitude = 24.12, title = "Parked Car", category = WaypointCategory.PARKING)
        )
        val places = listOf(
            SavedPlaceEntity(
                id = 5L, name = "Office", category = PlaceCategory.WORK,
                latitude = 56.96, longitude = 24.11, radiusMeters = 120f,
                createdAtMs = 100L, visitCount = 14, lastVisitedMs = 55_000L
            )
        )

        val payload = TrackExporter.exportFullBackupJson(listOf(t1, t2), mapOf(10L to p1, 20L to p2), wpts, places)
        val imported = TrackImporter.importAuto(payload.content)

        assertEquals("VEKTORLOG_JSON", imported.sourceFormat)
        assertEquals(2, imported.tracks.size)
        assertEquals(95, imported.tracks[0].track.batteryStartPct)
        assertEquals(90, imported.tracks[0].track.batteryEndPct)
        assertEquals(11.5, imported.tracks[0].points[0].barometricAltitudeM ?: 0.0, 0.01)
        assertEquals(4.2f, imported.tracks[0].points[0].verticalAccuracyM ?: 0f, 0.01f)
        assertEquals(95, imported.tracks[0].points[0].batteryPercent)

        // Waypoint 0 belongs to Track index 1 (t2), Waypoint 1 is standalone (null)
        assertEquals(2, imported.waypoints.size)
        assertEquals(1, imported.waypointTrackIndexMap[0])
        assertNull(imported.waypointTrackIndexMap[1])

        // Saved place stats preserved
        assertEquals(14, imported.places.first().visitCount)
        assertEquals(55_000L, imported.places.first().lastVisitedMs)
    }

    @Test
    fun importer_fixesXmlDoubleUnescapeCdataMultiTrackGpxKmlWaypointsGeoJsonMultiLineAndGoogleActivity() {
        // 1. GPX: &amp;lt; literal, CDATA, multi-track, self-closing trkpt, vektor:mode
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1">
              <trk>
                <name><![CDATA[Rīga &amp;lt;North&amp;gt;]]></name>
                <type>CYCLING</type>
                <trkseg>
                  <trkpt lat="56.95" lon="24.10"><ele>10</ele><extensions><vektor:mode>CYCLING</vektor:mode></extensions></trkpt>
                  <trkpt lat="56.96" lon="24.11"/>
                  <trkpt lat="99.0" lon="24.11"/>
                </trkseg>
              </trk>
              <trk>
                <name>Second &amp;amp; Track</name>
                <trkseg>
                  <trkpt lat="56.97" lon="24.12"/>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()
        val gpxRes = TrackImporter.importAuto(gpx)
        assertEquals(2, gpxRes.tracks.size)
        assertEquals("Rīga &lt;North&gt;", gpxRes.tracks[0].track.name)
        assertEquals(2, gpxRes.tracks[0].points.size) // invalid lat=99 rejected, self-closing accepted
        assertEquals(TransportMode.CYCLING, gpxRes.tracks[0].points[0].transportMode)
        assertEquals("Second &amp; Track", gpxRes.tracks[1].track.name)

        // 2. KML: preserves Point placemarks (waypoints) AND parses gx:Track
        val kml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:gx="http://www.google.com/kml/ext/2.2">
              <Document>
                <name>KML Test</name>
                <Placemark>
                  <name>Coffee Pin</name>
                  <description>Best espresso</description>
                  <Point><coordinates>24.1052,56.9496,12.0</coordinates></Point>
                </Placemark>
                <Placemark>
                  <name>GX Ride</name>
                  <gx:Track>
                    <when>2026-06-15T08:00:00Z</when>
                    <when>2026-06-15T08:01:00Z</when>
                    <gx:coord>24.1052 56.9496 10</gx:coord>
                    <gx:coord>24.1100 56.9520 15</gx:coord>
                  </gx:Track>
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()
        val kmlRes = TrackImporter.importAuto(kml)
        assertEquals(1, kmlRes.waypoints.size)
        assertEquals("Coffee Pin", kmlRes.waypoints[0].title)
        assertEquals(1, kmlRes.tracks.size)
        assertEquals(2, kmlRes.tracks[0].points.size)

        // 3. GeoJSON MultiLineString + out-of-range Point rejection
        val geoJson = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "properties": { "name": "Multi" },
                  "geometry": {
                    "type": "MultiLineString",
                    "coordinates": [
                      [[24.10, 56.95], [24.11, 56.96]],
                      [[24.20, 56.97], [24.21, 56.98]]
                    ]
                  }
                },
                {
                  "type": "Feature",
                  "properties": { "title": "Bad Pin" },
                  "geometry": { "type": "Point", "coordinates": [999.0, 999.0] }
                }
              ]
            }
        """.trimIndent()
        val geoRes = TrackImporter.importAuto(geoJson)
        assertEquals(2, geoRes.tracks.size)
        assertTrue(geoRes.waypoints.isEmpty())

        // 4. Google Maps Timeline modern `activity` segment without timelinePath + `rawSignals`
        val googleTimeline = """
            {
              "semanticSegments": [
                {
                  "startTime": "2026-07-01T09:00:00Z",
                  "endTime": "2026-07-01T09:20:00Z",
                  "activity": {
                    "start": { "latLng": "56.9500°, 24.1000°" },
                    "end": { "latLng": "56.9700°, 24.1200°" },
                    "topCandidate": { "type": "CYCLING" }
                  }
                }
              ],
              "rawSignals": [
                {
                  "position": {
                    "LatLng": "56.9710°, 24.1210°",
                    "timestamp": "2026-07-01T09:25:00Z",
                    "accuracyMeters": 8.0,
                    "altitudeMeters": 14.0
                  }
                }
              ]
            }
        """.trimIndent()
        val gtRes = TrackImporter.importAuto(googleTimeline)
        assertEquals("GOOGLE_TIMELINE", gtRes.sourceFormat)
        assertEquals(1, gtRes.tracks.size)
        assertEquals(3, gtRes.tracks[0].points.size)
        assertEquals(TransportMode.CYCLING, gtRes.tracks[0].points[0].transportMode)
    }

    @Test
    fun removeOutliers_dropsLeadingColdStartSpikeWithoutDiscardingRealTrack() {
        val pts = listOf(
            TrackPointEntity(trackId = 1, timestampMs = 1_000L, latitude = 59.0000, longitude = 24.1000, accuracyM = 20f), // 228km cold-start glitch!
            TrackPointEntity(trackId = 1, timestampMs = 2_000L, latitude = 56.9500, longitude = 24.1000, accuracyM = 6f),
            TrackPointEntity(trackId = 1, timestampMs = 3_000L, latitude = 56.9501, longitude = 24.1000, accuracyM = 6f),
            TrackPointEntity(trackId = 1, timestampMs = 4_000L, latitude = 56.9502, longitude = 24.1000, accuracyM = 6f)
        )
        val cleaned = TrackEditorEngine.removeOutliers(pts, maxSpeedMps = 80f)
        assertEquals(3, cleaned.size)
        assertTrue(cleaned.all { it.latitude < 57.0 })
    }

    @Test
    fun timelineSegmentation_splitsDisconnectedTripsAcrossLongTimeGap() {
        val t0 = 1_700_000_000_000L
        val morning = (0..5).map { i ->
            TrackPointEntity(trackId = 1, timestampMs = t0 + i * 30_000L, latitude = 56.9500 + i * 0.001, longitude = 24.1000, speedMps = 2f)
        }
        // 5 hours later, different part of town
        val tAfternoon = t0 + 5 * 3_600_000L
        val afternoon = (0..5).map { i ->
            TrackPointEntity(trackId = 2, timestampMs = tAfternoon + i * 30_000L, latitude = 56.9900 + i * 0.002, longitude = 24.2000, speedMps = 12f)
        }

        val segs = TimelineSegmentationEngine.segment(morning + afternoon, emptyList())
        assertEquals("Expected 2 separate trips across 5-hour gap, got $segs", 2, segs.size)
        val trip1 = segs[0] as TimelineSegment.Trip
        val trip2 = segs[1] as TimelineSegment.Trip
        assertTrue(trip1.distanceMeters < 1000.0)
        assertTrue(trip2.distanceMeters < 2000.0)
    }

    @Test
    fun trackingGuard_disablingAutoPauseImmediatelyClearsAutoPausedState() {
        val guard = TrackingGuardEngine()
        val t0 = 1_000_000L
        guard.evaluate(t0, 0f, 80, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        val paused = guard.evaluate(t0 + 40_000L, 0f, 80, false, TrackingProfile.BALANCED_SMART, 5_000L, true, 0.5f, 30, 20, true, 20, 10)
        assertTrue(paused.shouldAutoPause)

        // User toggles Auto-Pause OFF while still stationary -> must immediately clear shouldAutoPause
        val cleared = guard.evaluate(t0 + 45_000L, 0f, 80, false, TrackingProfile.BALANCED_SMART, 5_000L, false, 0.5f, 30, 20, true, 20, 10)
        assertFalse(cleared.shouldAutoPause)
    }

    @Test
    fun geoMathFormatCoordinate_neverProduces60SecondsOr60Minutes() {
        val dms = GeoMath.formatCoordinate(56.999999, -24.999999, CoordinateFormat.DMS)
        assertFalse("DMS must carry over instead of 60.0\": $dms", dms.contains("60.0"))
        assertTrue("Expected 57°00'00.0\"N in $dms", dms.contains("57°00'00.0\"N"))
        assertTrue("Expected 25°00'00.0\"W in $dms", dms.contains("25°00'00.0\"W"))

        val ddm = GeoMath.formatCoordinate(56.999999, 24.0, CoordinateFormat.DDM)
        assertFalse("DDM must carry over instead of 60.000': $ddm", ddm.contains("60.000"))
        assertTrue("Expected 57°00.000'N in $ddm", ddm.contains("57°00.000'N"))

        assertEquals("—", GeoMath.formatCoordinate(Double.NaN, 24.0, CoordinateFormat.DECIMAL_DEGREES))
    }

    @Test
    fun trackPointFilter_handlesAntimeridianCrossingAndNanSpeedAndResumedSeed() {
        val filter = TrackPointFilter()
        val cfg = FilterConfig(kalmanEnabled = true, antiDriftEnabled = false, maxAccuracyMeters = 50f)

        val p1 = filter.process(RawGpsFix(1_000L, 10.0, 179.9995, 0.0, Float.NaN, 90f, 5f), cfg) as FilterDecision.Accepted
        assertTrue(p1.speedMps.isFinite() && p1.speedMps == 0f)

        val p2 = filter.process(RawGpsFix(2_000L, 10.0, -179.9995, 0.0, 10f, 90f, 10f), cfg) as FilterDecision.Accepted
        assertTrue("Kalman across antimeridian must stay near ±180°, got ${p2.longitude}", abs(p2.longitude) > 179.99)

        // Seeding from recovered SQLite point
        val resumed = TrackPointFilter()
        resumed.seedFromLastPoint(56.9500, 24.1000, 10_000L, 8f)
        val after = resumed.process(RawGpsFix(15_000L, 56.9505, 24.1000, 10.0, 10f, 0f, 8f), cfg) as FilterDecision.Accepted
        assertTrue("Resumed point should compute positive distance from seeded anchor", after.distanceFromPreviousM > 10.0)
    }

    @Test
    fun exporterSanitizeFilename_handlesDotsOnlyTrackName() {
        val weirdTrack = TrackEntity(id = 1L, name = "...", startedAtMs = 1000L)
        val gpx = TrackExporter.exportGpx(weirdTrack, emptyList(), emptyList())
        assertEquals("vektorlog_track.gpx", gpx.fileName)
    }

    @Test
    fun barometerEngine_throttlesHighFrequencySamplesAndIsThreadSafe() {
        val engine = BarometerAltitudeEngine()
        val t0 = 1_000_000L
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

        // Simulate concurrent 50Hz sensor thread + GPS elevation fusion thread
        val sensorThread = Thread {
            runCatching {
                for (i in 0 until 500) {
                    engine.recordPressureSample(t0 + i * 20L, 1013.25f - i * 0.001f)
                }
            }.onFailure { errors.add(it) }
        }
        val gpsThread = Thread {
            runCatching {
                for (i in 0 until 200) {
                    engine.updateElevation(100.0 + i * 0.2, 5f, 1001.0f, 10.0, useBarometerFusion = true)
                }
            }.onFailure { errors.add(it) }
        }
        sensorThread.start()
        gpsThread.start()
        sensorThread.join()
        gpsThread.join()

        assertTrue("Expected zero concurrency errors, got $errors", errors.isEmpty())
    }
}
