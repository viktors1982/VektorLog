package com.vektorlog.gps.domain

import androidx.core.location.LocationListenerCompat
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.data.repository.TrackingRepository
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.util.RouteCardRenderer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Instant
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

    @Test
    fun locationService_stickyRestartResumesExistingWithoutCreatingGhostTrack() {
        // OS START_STICKY restart delivers intent == null -> must resume active track and never create a phantom track
        val (stickyResume, stickyAllowNew) = LocationTrackerService.resolveStartCommandResumePolicy(
            hasIntent = false,
            extraResumeExisting = false
        )
        assertTrue("START_STICKY null intent must default resumeExisting=true", stickyResume)
        assertFalse("START_STICKY null intent must not create phantom empty track if none active", stickyAllowNew)

        // Explicit normal start from UI
        val (normalResume, normalAllowNew) = LocationTrackerService.resolveStartCommandResumePolicy(
            hasIntent = true,
            extraResumeExisting = false
        )
        assertFalse(normalResume)
        assertTrue(normalAllowNew)

        // Explicit resume from recovery banner
        val (explicitResume, explicitAllowNew) = LocationTrackerService.resolveStartCommandResumePolicy(
            hasIntent = true,
            extraResumeExisting = true
        )
        assertTrue(explicitResume)
        assertTrue(explicitAllowNew)
    }

    @Test
    fun locationService_providerPlannerPreventsCoarseOnlyAndGpsDisabledDeadlocks() {
        // 1. Coarse-only permission on GPS-preferring profile (ULTRA_PRECISION / SPORT) -> MUST fall back to Fused/Network
        val coarseFused = LocationTrackerService.buildProviderRegistrationPlan(
            hasFinePermission = false,
            gpsEnabled = true,
            fusedAvailable = true,
            networkEnabled = true,
            preferGpsOnly = true,
            baseIntervalMs = 1_000L,
            baseMinDistanceM = 1f
        )
        assertFalse(coarseFused.useGps)
        assertTrue("Coarse-only on preferGpsOnly must fall back to Fused", coarseFused.useFused)
        assertEquals(1_000L, coarseFused.fusedIntervalMs)

        val coarseNetworkOnly = LocationTrackerService.buildProviderRegistrationPlan(
            hasFinePermission = false,
            gpsEnabled = true,
            fusedAvailable = false,
            networkEnabled = true,
            preferGpsOnly = true,
            baseIntervalMs = 2_000L,
            baseMinDistanceM = 3f
        )
        assertFalse(coarseNetworkOnly.useGps)
        assertFalse(coarseNetworkOnly.useFused)
        assertTrue("Coarse-only without Fused must fall back to Network", coarseNetworkOnly.useNetwork)
        assertEquals(2_000L, coarseNetworkOnly.networkIntervalMs)

        // 2. Fine permission but GPS provider disabled on preferGpsOnly -> MUST fall back
        val gpsDisabled = LocationTrackerService.buildProviderRegistrationPlan(
            hasFinePermission = true,
            gpsEnabled = false,
            fusedAvailable = true,
            networkEnabled = true,
            preferGpsOnly = true,
            baseIntervalMs = 1_000L,
            baseMinDistanceM = 1f
        )
        assertFalse(gpsDisabled.useGps)
        assertTrue(gpsDisabled.useFused)

        // 3. Fine permission + GPS enabled + preferGpsOnly -> pure GPS only
        val pureGps = LocationTrackerService.buildProviderRegistrationPlan(
            hasFinePermission = true,
            gpsEnabled = true,
            fusedAvailable = true,
            networkEnabled = true,
            preferGpsOnly = true,
            baseIntervalMs = 1_000L,
            baseMinDistanceM = 1f
        )
        assertTrue(pureGps.useGps)
        assertFalse(pureGps.useFused)
        assertFalse(pureGps.useNetwork)

        // 4. Fine permission + GPS enabled + balanced profile -> GPS + throttled Fused
        val balanced = LocationTrackerService.buildProviderRegistrationPlan(
            hasFinePermission = true,
            gpsEnabled = true,
            fusedAvailable = true,
            networkEnabled = true,
            preferGpsOnly = false,
            baseIntervalMs = 1_000L,
            baseMinDistanceM = 5f
        )
        assertTrue(balanced.useGps)
        assertTrue(balanced.useFused)
        assertEquals(3_000L, balanced.fusedIntervalMs)
    }

    @Test
    fun streamingImporter_parsesLargeGoogleTakeoutRecordsInBoundedBatchesWithoutFullStringAllocation() {
        // Generate a synthetic 15+ MB multi-day Google Takeout Records.json stream (30 days x 1,000 points = 30,000 points)
        // with bloated nested activity/wifiScan objects, mixed timestamp formats, escaped quotes, and invalid coords.
        val days = 30
        val pointsPerDay = 1_000
        val totalValidPoints = days * pointsPerDay
        val startEpochMs = Instant.parse("2025-01-01T08:00:00Z").toEpochMilli()

        // Synthetic InputStream emitting JSON chunks on the fly (never allocates the ~15 MB JSON in heap)
        val syntheticStream = object : InputStream() {
            private var phase = 0 // 0 = header, 1 = records, 2 = invalid record, 3 = footer, 4 = EOF
            private var recIndex = 0
            private var currentBuf = ByteArray(0)
            private var pos = 0

            private fun refill(): Boolean {
                pos = 0
                when (phase) {
                    0 -> {
                        // Include UTF-8 BOM + >16 KB preamble metadata before "locations" to test streaming past peek window
                        val padding = "x".repeat(18_000)
                        val header = "\uFEFF{\"metadata\":{\"note\":\"escaped \\\"quote\\\" $padding\"},\"locations\":["
                        currentBuf = header.toByteArray(Charsets.UTF_8)
                        phase = 1
                        return true
                    }
                    1 -> {
                        if (recIndex >= totalValidPoints) {
                            // Inject an invalid-coordinate entry to ensure it is filtered out cleanly
                            currentBuf = ",{\"latitudeE7\":999000000,\"longitudeE7\":241052000,\"timestampMs\":\"1735718400000\"}".toByteArray(Charsets.UTF_8)
                            phase = 2
                            return true
                        }
                        val day = recIndex / pointsPerDay
                        val idxInDay = recIndex % pointsPerDay
                        val tsMs = startEpochMs + day * 86_400_000L + idxInDay * 10_000L
                        val latE7 = 569496000L + idxInDay * 10L
                        val lonE7 = 241052000L + day * 500L
                        val comma = if (recIndex == 0) "" else ","
                        // Alternate legacy numeric/string timestampMs and modern ISO timestamp, plus bloated nested arrays
                        val tsField = if (recIndex % 2 == 0) {
                            "\"timestamp\":\"${Instant.ofEpochMilli(tsMs)}\""
                        } else {
                            "\"timestampMs\":\"$tsMs\""
                        }
                        val record = "$comma{\"latitudeE7\":$latE7,\"longitudeE7\":$lonE7,$tsField," +
                            "\"accuracy\":9,\"altitude\":18,\"velocity\":4.5," +
                            "\"deviceTag\":12345,\"source\":\"GPS\"," +
                            "\"activity\":[{\"timestamp\":\"2025-01-01T08:00:00Z\",\"activity\":[{\"type\":\"ON_FOOT\",\"confidence\":92},{\"type\":\"IN_VEHICLE\",\"confidence\":4}]}]," +
                            "\"locationMetadata\":[{\"wifiScan\":{\"accessPoints\":[{\"mac\":111,\"strength\":-65},{\"mac\":222,\"strength\":-70}]}}]}"
                        currentBuf = record.toByteArray(Charsets.UTF_8)
                        recIndex++
                        return true
                    }
                    2 -> {
                        currentBuf = "]}".toByteArray(Charsets.UTF_8)
                        phase = 3
                        return true
                    }
                    else -> {
                        phase = 4
                        return false
                    }
                }
            }

            override fun read(): Int {
                while (pos >= currentBuf.size) {
                    if (!refill()) return -1
                }
                return currentBuf[pos++].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                while (pos >= currentBuf.size) {
                    if (!refill()) return -1
                }
                val toCopy = minOf(len, currentBuf.size - pos)
                System.arraycopy(currentBuf, pos, b, off, toCopy)
                pos += toCopy
                return toCopy
            }
        }

        var batchCalls = 0
        var maxPointsInSingleBatch = 0
        val receivedTrackNames = mutableListOf<String>()
        var receivedPoints = 0
        var firstLat = 0.0

        val summary = TrackImporter.importStreamBatchedSync(
            inputStream = syntheticStream,
            fallbackName = "Records.json",
            maxBufferedPoints = 5_000,
            onTrackBatch = { bundles ->
                batchCalls++
                val batchPts = bundles.sumOf { it.points.size }
                if (batchPts > maxPointsInSingleBatch) maxPointsInSingleBatch = batchPts
                if (firstLat == 0.0) firstLat = bundles.first().points.first().latitude
                receivedTrackNames.addAll(bundles.map { it.track.name })
                receivedPoints += batchPts
            }
        )

        assertEquals("GOOGLE_TIMELINE", summary.sourceFormat)
        assertEquals(days, summary.tracksCount)
        assertEquals(totalValidPoints, summary.pointsCount)
        assertEquals(totalValidPoints, receivedPoints)
        assertEquals(days, receivedTrackNames.toSet().size) // Zero split days in chronological stream!
        assertTrue("Expected bounded multi-batch flushing (>=5 batches), got $batchCalls", batchCalls >= 5)
        assertTrue("Peak points per batch ($maxPointsInSingleBatch) should stay <= 5000", maxPointsInSingleBatch <= 5_000)
        assertEquals(56.9496, firstLat, 1e-4)
    }

    @Test
    fun streamingImporter_handlesModernSemanticSegmentsOutOfOrderKeysAndEdgeCases() {
        // Key order intentionally reversed: timelinePath & visit BEFORE startTime/endTime
        val modern = """
            {
              "semanticSegments": [
                {
                  "timelinePath": [
                    { "point": "56.9496°, 24.1052°" },
                    { "point": "geo:56.9550,24.1150", "time": "2026-08-10T09:15:00Z" }
                  ],
                  "visit": {
                    "topCandidate": {
                      "placeLocation": { "latLng": "56.9550°, 24.1150°" },
                      "semanticType": "HOME"
                    }
                  },
                  "startTime": "2026-08-10T09:00:00Z",
                  "endTime": "2026-08-10T09:30:00Z"
                }
              ],
              "rawSignals": [
                {
                  "wifiScan": { "devices": [1, 2, 3] },
                  "position": {
                    "LatLng": "56.9600°, 24.1200°",
                    "timestamp": "2026-08-10T09:40:00Z",
                    "altitudeMeters": 22.5,
                    "accuracyMeters": 6.0,
                    "speedMetersPerSecond": 3.5
                  }
                }
              ]
            }
        """.trimIndent()

        val res = TrackImporter.importStream(ByteArrayInputStream(modern.toByteArray(Charsets.UTF_8)))
        assertEquals("GOOGLE_TIMELINE", res.sourceFormat)
        assertEquals(1, res.tracks.size)
        assertEquals(3, res.tracks.first().points.size)
        assertEquals(1, res.waypoints.size)
        assertEquals("HOME", res.waypoints.first().title)

        // Malformed JSON -> JSON_ERROR cleanly
        val badJson = TrackImporter.importStream(ByteArrayInputStream("{ \"locations\": [ { broken".toByteArray()))
        assertEquals("JSON_ERROR", badJson.sourceFormat)
        assertTrue(badJson.warnings.isNotEmpty())

        // Empty stream -> EMPTY cleanly
        val emptyRes = TrackImporter.importStream(ByteArrayInputStream(ByteArray(0)))
        assertEquals("EMPTY", emptyRes.sourceFormat)

        // Unknown JSON schema -> JSON_UNKNOWN cleanly
        val unknownRes = TrackImporter.importStream(ByteArrayInputStream("{\"hello\":\"world\"}".toByteArray()))
        assertEquals("JSON_UNKNOWN", unknownRes.sourceFormat)

        // Deeply nested skipped container must not overflow stack
        val deepNested = "{\"deep\":" + "[".repeat(200) + "1" + "]".repeat(200) + ",\"locations\":[{\"latitudeE7\":569496000,\"longitudeE7\":241052000,\"timestamp\":\"2026-08-10T10:00:00Z\"}]}"
        val deepRes = TrackImporter.importStream(ByteArrayInputStream(deepNested.toByteArray()))
        assertEquals("GOOGLE_TIMELINE", deepRes.sourceFormat)
        assertEquals(1, deepRes.tracks.size)
    }

    @Test
    fun streamingImporter_classifiesTopLevelJsonWithoutNestedKeyMisrouting() {
        // 1. VektorLog backup with >20 KB tracks array BEFORE "format": "vektorlog_backup"
        val longNotes = "a".repeat(22_000)
        val reorderedBackup = """
            {
              "tracks": [
                {
                  "name": "Reordered Backup",
                  "notes": "$longNotes",
                  "points": [
                    { "ts": 1700000000000, "lat": 56.95, "lon": 24.10 },
                    { "ts": 1700000010000, "lat": 56.96, "lon": 24.11 }
                  ]
                }
              ],
              "format": "vektorlog_backup"
            }
        """.trimIndent()
        val backupRes = TrackImporter.importStream(ByteArrayInputStream(reorderedBackup.toByteArray(Charsets.UTF_8)))
        assertEquals("VEKTORLOG_JSON", backupRes.sourceFormat)
        assertEquals(1, backupRes.tracks.size)
        assertEquals(2, backupRes.tracks[0].points.size)

        // 2. GeoJSON with nested "locations" property AND >20 KB features array BEFORE "type": "FeatureCollection"
        val geoWithNestedLocations = """
            {
              "features": [
                {
                  "type": "Feature",
                  "properties": { "name": "Geo Nested", "locations": "should_not_trigger_google_timeline", "pad": "$longNotes" },
                  "geometry": { "type": "LineString", "coordinates": [[24.10, 56.95], [24.11, 56.96]] }
                }
              ],
              "type": "FeatureCollection"
            }
        """.trimIndent()
        val geoRes = TrackImporter.importStream(ByteArrayInputStream(geoWithNestedLocations.toByteArray(Charsets.UTF_8)))
        assertEquals("GEOJSON", geoRes.sourceFormat)
        assertEquals(1, geoRes.tracks.size)
        assertEquals("Geo Nested", geoRes.tracks[0].track.name)

        // 3. Google Timeline with >20 KB metadata preamble containing nested "type":"Point" BEFORE "locations"
        val takeoutWithNestedType = """
            {
              "userLocationProfile": { "type": "Point", "note": "$longNotes" },
              "locations": [
                { "latitudeE7": 569496000, "longitudeE7": 241052000, "timestamp": "2026-08-10T10:00:00Z" }
              ]
            }
        """.trimIndent()
        assertEquals(
            TrackImporter.JsonStreamMode.GOOGLE_TIMELINE_STREAM,
            TrackImporter.classifyJsonStreamMode(takeoutWithNestedType.take(64 * 1024))
        )
        val takeoutRes = TrackImporter.importStream(ByteArrayInputStream(takeoutWithNestedType.toByteArray(Charsets.UTF_8)))
        assertEquals("GOOGLE_TIMELINE", takeoutRes.sourceFormat)
        assertEquals(1, takeoutRes.tracks.size)

        // 4. Null latitudeE7/longitudeE7 in legacy Records.json must be skipped (not inserted as 0.0, 0.0)
        val nullE7Json = """
            {
              "locations": [
                { "latitudeE7": null, "longitudeE7": null, "timestamp": "2026-08-10T10:00:00Z" },
                { "latitudeE7": 569496000, "longitudeE7": 241052000, "timestamp": "2026-08-10T10:01:00Z" }
              ]
            }
        """.trimIndent()
        val inMemNullRes = TrackImporter.importAuto(nullE7Json)
        assertEquals(1, inMemNullRes.tracks.size)
        assertEquals(1, inMemNullRes.tracks[0].points.size)
        assertEquals(56.9496, inMemNullRes.tracks[0].points[0].latitude, 1e-4)

        // 5. Direct string placeLocation in semanticSegments visit
        val directPlaceLoc = """
            {
              "semanticSegments": [
                {
                  "startTime": "2026-08-10T11:00:00Z",
                  "visit": {
                    "topCandidate": {
                      "semanticType": "WORK",
                      "placeLocation": "geo:56.9510,24.1110"
                    }
                  }
                }
              ]
            }
        """.trimIndent()
        val visitRes = TrackImporter.importStream(ByteArrayInputStream(directPlaceLoc.toByteArray(Charsets.UTF_8)))
        assertEquals(1, visitRes.waypoints.size)
        assertEquals("WORK", visitRes.waypoints[0].title)
        assertEquals(56.9510, visitRes.waypoints[0].latitude, 1e-4)
    }

    @Test
    fun repositoryPersistImportStream_mergesSameDayChunksAcrossBatchesAndDualSections() = runTest {
        // Build a dual-section Android Timeline export where:
        // - semanticSegments has 550 points on 2026-05-01 (+ 2 visits)
        // - rawSignals has 350 MORE points on 2026-05-01 AND 250 points on 2026-05-02
        // With maxBufferedPoints = 200, multiple batches flush for 2026-05-01!
        val day1Base = Instant.parse("2026-05-01T08:00:00Z").toEpochMilli()
        val day2Base = Instant.parse("2026-05-02T09:00:00Z").toEpochMilli()
        val sb = StringBuilder(128 * 1024)
        sb.append("{\"semanticSegments\":[{\"startTime\":\"2026-05-01T08:00:00Z\",\"timelinePath\":[")
        for (i in 0 until 550) {
            if (i > 0) sb.append(',')
            val lat = 56.9400 + i * 0.0001
            val ts = Instant.ofEpochMilli(day1Base + i * 10_000L)
            sb.append("{\"point\":\"$lat°, 24.1000°\",\"time\":\"$ts\"}")
        }
        sb.append("],\"visit\":{\"topCandidate\":{\"semanticType\":\"HOME\",\"placeLocation\":{\"latLng\":\"56.9400°, 24.1000°\"}}}},")
        sb.append("{\"startTime\":\"2026-05-02T09:00:00Z\",\"visit\":{\"topCandidate\":{\"semanticType\":\"WORK\",\"placeLocation\":{\"latLng\":\"56.9600°, 24.1200°\"}}}}],")
        sb.append("\"rawSignals\":[")
        for (i in 0 until 350) {
            if (i > 0) sb.append(',')
            val lat = 56.9950 + i * 0.0001
            val ts = Instant.ofEpochMilli(day1Base + (550 + i) * 10_000L)
            sb.append("{\"position\":{\"LatLng\":\"$lat°, 24.1000°\",\"timestamp\":\"$ts\"}}")
        }
        for (i in 0 until 250) {
            sb.append(',')
            val lat = 56.9500 + i * 0.0001
            val ts = Instant.ofEpochMilli(day2Base + i * 10_000L)
            sb.append("{\"position\":{\"LatLng\":\"$lat°, 24.1200°\",\"timestamp\":\"$ts\"}}")
        }
        sb.append("]}")

        val tracksStore = LinkedHashMap<Long, TrackEntity>()
        val pointsStore = LinkedHashMap<Long, MutableList<TrackPointEntity>>()
        val waypointsStore = mutableListOf<WaypointEntity>()
        var nextTrackId = 1L
        var transactionCount = 0

        val summary = TrackingRepository.persistImportStream(
            inputStream = ByteArrayInputStream(sb.toString().toByteArray(Charsets.UTF_8)),
            fallbackName = "Timeline.json",
            maxBufferedPoints = 200,
            runInTransaction = { block ->
                transactionCount++
                block()
            },
            insertTrack = { t ->
                val id = nextTrackId++
                tracksStore[id] = t.copy(id = id)
                pointsStore[id] = mutableListOf()
                id
            },
            insertPoints = { pts ->
                pts.forEach { pt -> pointsStore.getOrPut(pt.trackId) { mutableListOf() }.add(pt) }
            },
            getTrackById = { id -> tracksStore[id] },
            getPointsForTrack = { id -> pointsStore[id].orEmpty().sortedBy { it.timestampMs } },
            updateTrack = { t -> tracksStore[t.id] = t },
            insertWaypoints = { wpts -> waypointsStore.addAll(wpts) },
            insertPlace = { }
        )

        assertEquals("GOOGLE_TIMELINE", summary.sourceFormat)
        assertEquals("Same-day multi-batch chunks MUST merge into exactly 2 distinct daily tracks", 2, tracksStore.size)
        assertEquals(2, summary.tracksCount)
        assertEquals(1150, summary.pointsCount)
        assertEquals(2, summary.waypointsCount)
        assertEquals(2, waypointsStore.size)
        assertTrue("Expected multi-batch transactions (>= 5), got $transactionCount", transactionCount >= 5)

        val day1Track = tracksStore.values.first { it.name == "Timeline 2026-05-01" }
        val day2Track = tracksStore.values.first { it.name == "Timeline 2026-05-02" }
        assertEquals(900, day1Track.pointCount)
        assertEquals(900, pointsStore[day1Track.id]?.size)
        assertEquals(250, day2Track.pointCount)
        assertEquals(250, pointsStore[day2Track.id]?.size)
        assertTrue("Merged day 1 track must recompute full-day distance (> 5 km)", day1Track.distanceMeters > 5_000.0)
        assertEquals(day1Base, day1Track.startedAtMs)
    }

    @Test
    fun locationService_implementsLocationListenerCompatForApi26To28Safety() {
        assertTrue(
            "LocationTrackerService must implement LocationListenerCompat to avoid API 26-28 AbstractMethodError",
            LocationListenerCompat::class.java.isAssignableFrom(LocationTrackerService::class.java)
        )
        val methods = LocationTrackerService::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue("onProviderEnabled must be overridden for dynamic fallback", "onProviderEnabled" in methods)
        assertTrue("onProviderDisabled must be overridden for dynamic fallback", "onProviderDisabled" in methods)
    }
}
