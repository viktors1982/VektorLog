package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.service.LocationTrackerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.cos

/**
 * Adversarial regression tests proving real defects discovered during skeptical code review
 * of VektorLog v2.0.0 boost engines and verifying their fixes.
 */
class BoostReviewRegressionTest {

    @Test
    fun solarCalculator_beforeSunriseHasNullRemainingDaylight_andDstDayDoesNotShiftBy1Hour() {
        val rigaZone = ZoneId.of("Europe/Riga")

        // 02:00 AM local time in Riga on June 21 (before ~04:29 sunrise): pitch dark!
        val preDawn = LocalDate.of(2026, 6, 21).atTime(2, 0).atZone(rigaZone).toInstant().toEpochMilli()
        val nightInfo = SolarCalculator.compute(56.9496, 24.1052, preDawn, rigaZone)
        assertFalse("02:00 AM must NOT be daylight", nightInfo.isDaylight)
        assertNull("Before sunrise, minutesUntilSunset must be null (not ~19h daylight left)", nightInfo.minutesUntilSunset)
        assertNull("Before sunrise, minutesUntilCivilDusk must be null", nightInfo.minutesUntilCivilDusk)

        // Spring-forward DST transition day in Europe/Riga (2026-03-29: 03:00 EET -> 04:00 EEST)
        val beforeDstJump = LocalDate.of(2026, 3, 29).atTime(0, 30).atZone(rigaZone).toInstant().toEpochMilli()
        val afterDstJump = LocalDate.of(2026, 3, 29).atTime(12, 0).atZone(rigaZone).toInstant().toEpochMilli()
        val s1 = SolarCalculator.compute(56.9496, 24.1052, beforeDstJump, rigaZone)
        val s2 = SolarCalculator.compute(56.9496, 24.1052, afterDstJump, rigaZone)
        assertNotNull(s1.sunriseEpochMs)
        assertNotNull(s2.sunriseEpochMs)
        val sunriseDiffMs = abs(s1.sunriseEpochMs!! - s2.sunriseEpochMs!!)
        assertTrue(
            "Sunrise epoch must not shift by 1 hour across DST transition (diff=${sunriseDiffMs / 60_000L}m)",
            sunriseDiffMs < 120_000L
        )
    }

    @Test
    fun kinematicDynamics_importedGpxHeadingEastWithZeroMetadata_hasNoFakeHarshEvents() {
        val t0 = 1_700_000_000_000L
        val lat = 56.95
        val degPerMeterLon = 1.0 / (111_319.49 * cos(Math.toRadians(lat)))
        // Perfectly straight 20 m/s Eastbound track imported from GPX (speedMps = 0f, bearingDeg = 0f)
        val pts = (0..30).map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 1_000L,
                latitude = lat,
                longitude = 24.10 + i * 20.0 * degPerMeterLon,
                altitudeM = 20.0,
                speedMps = 0f,
                bearingDeg = 0f
            )
        }
        val res = KinematicDynamicsEngine.analyze(pts)
        assertEquals("Steady straight GPX track must have 0 harsh accel", 0, res.harshAccelCount)
        assertEquals("Steady straight GPX track must have 0 harsh brakes", 0, res.harshBrakeCount)
        assertEquals("Steady straight GPX track must have 0 sharp corners", 0, res.sharpCornerCount)
        assertTrue("Peak lateral G (${res.peakLateralG}) must be near zero", res.peakLateralG < 0.05f)
        assertTrue("Peak accel G (${res.peakAccelerationG}) must be near zero", res.peakAccelerationG < 0.1f)
        assertEquals(100, res.ecoSmoothnessScore)
    }

    @Test
    fun gnssGeometry_repairSignalGaps_long50MinGapEliminatesAllGapsAndAvoidsFakeMultipath() {
        val t0 = 1_700_000_000_000L
        val degPerM = 1.0 / 111_132.92
        val pts = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 56.950, longitude = 24.10, altitudeM = 20.0, accuracyM = 5f, satellitesUsed = 12),
            // Pre-tunnel degraded lock (55m accuracy) right before a 50-minute, 10 km gap
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 10_000L, latitude = 56.9501, longitude = 24.10, altitudeM = 20.0, accuracyM = 55f, satellitesUsed = 4),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 3_010_000L, latitude = 56.9501 + 10_000.0 * degPerM, longitude = 24.10, altitudeM = 40.0, accuracyM = 6f, satellitesUsed = 12)
        )
        val beforeAudit = GnssGeometryEngine.auditTrack(pts)
        assertEquals(1, beforeAudit.signalGaps.size)

        val (repaired, inserted) = GnssGeometryEngine.repairSignalGaps(pts)
        assertTrue("Must insert interpolated points", inserted > 0)

        val afterAudit = GnssGeometryEngine.auditTrack(repaired)
        assertTrue("Repaired track must have 0 remaining signal gaps, got ${afterAudit.signalGaps.size}", afterAudit.signalGaps.isEmpty())
        assertTrue(
            "Interpolated points must not add fake multipath spikes (before=${beforeAudit.suspectedMultipathSpikes}, after=${afterAudit.suspectedMultipathSpikes})",
            afterAudit.suspectedMultipathSpikes <= beforeAudit.suspectedMultipathSpikes
        )
        assertTrue(
            "Integrity score after repair (${afterAudit.integrityScore}) should be >= before (${beforeAudit.integrityScore})",
            afterAudit.integrityScore >= beforeAudit.integrityScore
        )

        // Idempotency: running repair a second time inserts 0 points
        val (_, secondInserted) = GnssGeometryEngine.repairSignalGaps(repaired)
        assertEquals("Signal gap repair must be idempotent", 0, secondInserted)
    }

    @Test
    fun nmeaImportAndExport_handlesGgaBeforeRmc_ggaOnly_corruptedChecksum_andMinuteCarry() {
        // 1. NMEA coordinate carry when minutes round to 60.0000
        val (coord, hem) = TrackExporter.toNmeaCoord(56.9999999, isLat = true)
        assertEquals("N", hem)
        assertEquals("5700.0000", coord)

        // 2. Standard u-blox order: GGA precedes RMC for each epoch, plus fractional seconds & comment header
        val gga1 = "GNGGA,120001.50,5657.0000,N,02406.0000,E,1,12,0.8,10.0,M,0.0,M,,"
        val rmc1 = "GNRMC,120001.50,A,5657.0000,N,02406.0000,E,5.00,90.0,150626,,,A"
        val gga2 = "GNGGA,120002.00,5657.0500,N,02406.0000,E,1,11,0.9,50.0,M,0.0,M,,"
        val rmc2 = "GNRMC,120002.00,A,5657.0500,N,02406.0000,E,5.00,90.0,150626,,,A"
        val gga3 = "GNGGA,120002.50,5657.1000,N,02406.0000,E,1,10,1.0,90.0,M,0.0,M,,"
        val rmc3 = "GNRMC,120002.50,A,5657.1000,N,02406.0000,E,5.00,90.0,150626,,,A"
        val badLine = "\$GNRMC,120003.00,A,1000.0000,N,01000.0000,E,5.00,90.0,150626,,,A*FF" // corrupted checksum!

        val nmeaContent = buildString {
            appendLine("# VektorLog / u-blox NMEA capture")
            listOf(gga1, rmc1, gga2, rmc2, gga3, rmc3).forEach { body ->
                appendLine("$${body}*${TrackExporter.nmeaChecksum(body)}")
            }
            appendLine(badLine)
        }

        // Must work via BOTH importAuto and importStream (comment-prefixed NMEA)
        val imported = TrackImporter.importStream(ByteArrayInputStream(nmeaContent.toByteArray()), "ublox")
        assertEquals("NMEA", imported.sourceFormat)
        assertEquals(1, imported.tracks.size)
        val pts = imported.tracks.first().points
        assertEquals("Must parse 3 valid fixes and skip corrupted checksum", 3, pts.size)
        assertEquals("Point 0 altitude must stay 10.0m, not overwritten by epoch 2 GGA", 10.0, pts[0].altitudeM, 0.1)
        assertEquals("Point 1 altitude must stay 50.0m, not overwritten by epoch 3 GGA", 50.0, pts[1].altitudeM, 0.1)
        assertEquals("Point 2 altitude must be 90.0m", 90.0, pts[2].altitudeM, 0.1)
        assertEquals("Fractional seconds (.50 -> 500ms) must be preserved", 500L, pts[1].timestampMs - pts[0].timestampMs)
        assertEquals("Fractional seconds (.00 -> .50 = 500ms) must be preserved", 500L, pts[2].timestampMs - pts[1].timestampMs)

        // 3. GGA-only NMEA log (no RMC sentences at all)
        val ggaOnly = buildString {
            appendLine("$${gga1}*${TrackExporter.nmeaChecksum(gga1)}")
            appendLine("$${gga2}*${TrackExporter.nmeaChecksum(gga2)}")
        }
        val ggaImported = TrackImporter.importAuto(ggaOnly, "GGA Only")
        assertEquals("NMEA", ggaImported.sourceFormat)
        assertEquals("GGA-only log must import 1 track", 1, ggaImported.tracks.size)
        assertEquals(2, ggaImported.tracks.first().points.size)
        assertEquals(10.0, ggaImported.tracks.first().points[0].altitudeM, 0.1)
        assertEquals(50.0, ggaImported.tracks.first().points[1].altitudeM, 0.1)
    }

    @Test
    fun tcxExport_withPrivacyRedaction_recomputesLapHeaderToMatchRedactedPoints() {
        val home = SavedPlaceEntity(
            id = 1L,
            name = "Home",
            category = PlaceCategory.HOME,
            latitude = 56.9500,
            longitude = 24.1000,
            radiusMeters = 200f,
            isPrivacyZone = true,
            createdAtMs = 1_700_000_000_000L
        )
        val t0 = 1_700_000_000_000L
        val degPerM = 1.0 / 111_132.92
        // Pt0 inside home, Pt1 500m North, Pt2 1000m North (so redacted distance is 500m, NOT 1000m!)
        val pts = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 56.9500, longitude = 24.1000, speedMps = 4f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 125_000L, latitude = 56.9500 + 500.0 * degPerM, longitude = 24.1000, speedMps = 4f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 250_000L, latitude = 56.9500 + 1000.0 * degPerM, longitude = 24.1000, speedMps = 4f)
        )
        val track = TrackEntity(
            id = 1L,
            name = "Secret Start Run",
            startedAtMs = t0,
            endedAtMs = t0 + 250_000L,
            transportMode = TransportMode.RUNNING,
            distanceMeters = 1_000.0,
            totalDurationMs = 250_000L,
            movingDurationMs = 250_000L,
            maxSpeedMps = 4f
        )

        val tcx = TrackExporter.exportTcx(track, pts, listOf(home), redactPrivacyZones = true)
        assertEquals(1, tcx.redactedPoints)
        val lapDistMatch = Regex("""<Lap[^>]*>.*?<DistanceMeters>([0-9.]+)</DistanceMeters>""", RegexOption.DOT_MATCHES_ALL)
            .find(tcx.content)
        val lapTimeMatch = Regex("""<Lap[^>]*>.*?<TotalTimeSeconds>([0-9.]+)</TotalTimeSeconds>""", RegexOption.DOT_MATCHES_ALL)
            .find(tcx.content)
        assertNotNull(lapDistMatch)
        assertNotNull(lapTimeMatch)
        val lapDist = lapDistMatch!!.groupValues[1].toDouble()
        val lapSec = lapTimeMatch!!.groupValues[1].toDouble()
        assertTrue("Redacted TCX Lap Distance ($lapDist) must match ~500m redacted segment, not unredacted 1000m", lapDist in 480.0..520.0)
        assertTrue("Redacted TCX Lap TotalTimeSeconds ($lapSec) must match ~125s redacted segment, not 250s", lapSec in 120.0..130.0)
    }

    @Test
    fun routeSimilarity_deltaFromPrIsNonNegativeWhenPrIsLongerAndFaster() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        fun makeLine(trackId: Long, totalDistM: Double, durSec: Long): Pair<TrackEntity, List<TrackPointEntity>> {
            val n = 20
            val pts = (0 until n).map { i ->
                TrackPointEntity(
                    trackId = trackId,
                    timestampMs = t0 + i * (durSec * 1_000L / (n - 1)),
                    latitude = 56.95 + (totalDistM * i / (n - 1)) * degPerM,
                    longitude = 24.10,
                    speedMps = (totalDistM / durSec).toFloat()
                )
            }
            val entity = TrackEntity(
                id = trackId,
                name = "Track $trackId",
                startedAtMs = t0,
                distanceMeters = totalDistM,
                movingDurationMs = durSec * 1_000L,
                totalDurationMs = durSec * 1_000L,
                avgSpeedMps = (totalDistM / durSec).toFloat(),
                startLat = pts.first().latitude,
                startLon = pts.first().longitude,
                endLat = pts.last().latitude,
                endLon = pts.last().longitude
            )
            return entity to pts
        }

        // PR track: 5100m in 1500s (3.40 m/s) -> ranked #1
        // Slower slightly shorter track: 4900m in 1470s (3.33 m/s) -> ranked #2, raw dur is 30s SHORTER than PR!
        val (prTrack, prPts) = makeLine(1L, 5_100.0, 1_500L)
        val (slowerTrack, slowerPts) = makeLine(2L, 4_900.0, 1_470L)
        val coordsMap = mapOf(
            1L to prPts.map { PointCoordProjection(1L, it.latitude, it.longitude, it.speedMps, 0.0, it.timestampMs) },
            2L to slowerPts.map { PointCoordProjection(2L, it.latitude, it.longitude, it.speedMps, 0.0, it.timestampMs) }
        )

        val summary = RouteSimilarityEngine.findMatchedRoutes(slowerTrack, slowerPts, listOf(prTrack, slowerTrack), coordsMap)
        assertNotNull(summary)
        val second = summary!!.matchedEfforts.first { it.rank == 2 }
        assertTrue("Rank #2 deltaFromPrMs (${second.deltaFromPrMs}) must be positive, never negative", second.deltaFromPrMs > 0L)
    }

    @Test
    fun spatialDiscoveryDbscan_rejectsSingleTrackTrafficLight_andClustersHighLatitudePoints() {
        // 1. Single track sitting at a red light for 6 fixes must NOT be discovered as a hotspot when minVisits = 2
        val singleTrack = listOf(
            TrackEntity(id = 1L, name = "Commute", startedAtMs = 1L, startLat = 56.90, startLon = 24.00, endLat = 56.99, endLon = 24.20)
        )
        val redLightDwells = (0 until 6).map { i ->
            PointCoordProjection(1L, 56.9500, 24.1000, 0.1f, 10.0, 1_700_000_000_000L + i * 5_000L)
        }
        val falseHotspots = SpatialDiscoveryEngine.discoverUnnamedHotspots(singleTrack, redLightDwells, emptyList(), minVisits = 2)
        assertTrue("Single-track dwell must not produce a hotspot when minVisits=2, got $falseHotspots", falseHotspots.isEmpty())

        // 2. High latitude Tromsø (69.65°N): two tracks ending 80m apart East-West (eps=85m)
        val lat = 69.65
        val dLon80m = 80.0 / (111_319.49 * cos(Math.toRadians(lat)))
        val arcticTracks = listOf(
            TrackEntity(id = 10L, name = "A1", startedAtMs = 1L, startLat = lat, startLon = 18.9500, endLat = lat + 0.02, endLon = 18.9500),
            TrackEntity(id = 11L, name = "A2", startedAtMs = 2L, startLat = lat, startLon = 18.9500 + dLon80m, endLat = lat + 0.02, endLon = 18.9500)
        )
        val arcticHotspots = SpatialDiscoveryEngine.discoverUnnamedHotspots(arcticTracks, emptyList(), emptyList(), epsMeters = 85.0, minVisits = 2)
        assertTrue("Must cluster 80m-apart tracks at 69.65°N", arcticHotspots.any { abs(it.latitude - lat) < 0.002 })
    }

    @Test
    fun bestEfforts_findsExactFinishAnchoredFastestDistanceAndPeakTimeWindow() {
        // Slow first 50m (60s), fast final 100m (10s). Target 120m: optimal is [30m..150m] = 34s, NOT [0..120m] = 67s!
        val cumDist = doubleArrayOf(0.0, 50.0, 150.0)
        val timesMs = longArrayOf(0L, 60_000L, 70_000L)
        val best120 = BestEffortsEngine.findFastestDistanceWindow(cumDist, timesMs, 120.0)
        assertNotNull(best120)
        assertEquals("Optimal finish-anchored 120m window must be 34_000ms", 34_000L, best120!!.first)

        // Slow first 10s (10m), fast final 2s (30m). 5s window: optimal is [7s..12s] = 33m, NOT [0s..5s] = 5m!
        val dist2 = doubleArrayOf(0.0, 10.0, 40.0)
        val time2 = longArrayOf(0L, 10_000L, 12_000L)
        val max5s = BestEffortsEngine.findMaxDistanceInTimeWindow(dist2, time2, 5_000L)
        assertEquals("Optimal finish-anchored 5s window must cover 33.0m", 33.0, max5s, 0.2)
    }

    @Test
    fun biomechanics_longSignalGapDoesNotBlowUpAvgGapSpeed() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        val pts = mutableListOf<TrackPointEntity>()
        // 10 points running normally at 3 m/s (10s each = 30m)
        for (i in 0..10) {
            pts.add(TrackPointEntity(trackId = 1L, timestampMs = t0 + i * 10_000L, latitude = 56.95 + i * 30.0 * degPerM, longitude = 24.10, altitudeM = 10.0, speedMps = 3.0f))
        }
        // 10-minute signal gap (600s) covering 3000m (e.g. forgot to pause on metro)
        pts.add(TrackPointEntity(trackId = 1L, timestampMs = t0 + 700_000L, latitude = 56.95 + 3300.0 * degPerM, longitude = 24.10, altitudeM = 10.0, speedMps = 5.0f))

        val bio = BiomechanicsAnalyticsEngine.analyze(pts, TransportMode.RUNNING)
        assertTrue(
            "Avg GAP speed (${bio.avgGradeAdjustedSpeedMps} m/s) must NOT be blown up by 600s gap",
            bio.avgGradeAdjustedSpeedMps in 2.0f..6.0f
        )
    }

    @Test
    fun climbDetection_tinyInitialBumpBeforeDipStartsAtTrueValleyFloor() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        // 0..1: tiny bump 100 -> 101m
        // 2..16: gentle descent 101 -> 91m over 300m (dip = 10m < 12m!)
        // 17..46: steep 600m climb from 91m -> 160m (+69m, ~11.5% grade)
        val alts = DoubleArray(47) { i ->
            when {
                i == 0 -> 100.0
                i == 1 -> 101.0
                i <= 16 -> 101.0 - (i - 1) * (10.0 / 15.0)
                else -> 91.0 + (i - 16) * (69.0 / 30.0)
            }
        }
        val pts = alts.indices.map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 5_000L,
                latitude = 56.95 + i * 20.0 * degPerM,
                longitude = 24.10,
                altitudeM = alts[i],
                speedMps = 4f
            )
        }
        val res = ClimbDetectionEngine.detectClimbs(pts)
        assertTrue("Must detect the steep 600m climb", res.climbs.isNotEmpty())
        val climb = res.climbs.first()
        assertTrue("Climb start altitude (${climb.startAltitudeM}m) should be near valley floor ~91m, not 100m", climb.startAltitudeM < 94.0)
        assertTrue("Climb avg grade (${climb.avgGradePercent}%) should not be diluted by 300m descent", climb.avgGradePercent > 9.5f)
    }

    @Test
    fun antimeridianCrossing_wrapsShortestLongitudeAcrossDateLine() {
        val t0 = 1_700_000_000_000L
        // Two points 2.2 km apart across ±180° longitude at equator
        val p1 = PointCoordProjection(1L, 0.0, 179.99, 10f, 5.0, t0)
        val p2 = PointCoordProjection(1L, 0.0, -179.99, 10f, 5.0, t0 + 180_000L)

        // 1. ExplorerTileEngine must NOT spray 50 tiles across the prime meridian
        val tileSummary = ExplorerTileEngine.compute(listOf(p1, p2))
        assertTrue("Antimeridian 2.2km segment should touch <= 4 Z14 tiles, got ${tileSummary.totalTilesZ14}", tileSummary.totalTilesZ14 <= 4)

        // 2. TrackSmoothingEngine RTS Kalman must stay near ±180°
        val tpList = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 0.0, longitude = 179.990, accuracyM = 5f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 10_000L, latitude = 0.0, longitude = 179.998, accuracyM = 5f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 20_000L, latitude = 0.0, longitude = -179.994, accuracyM = 5f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 30_000L, latitude = 0.0, longitude = -179.986, accuracyM = 5f)
        )
        val smoothed = TrackSmoothingEngine.smoothRtsKalman(tpList)
        assertTrue("All RTS-smoothed longitudes must stay near ±180°, got ${smoothed.map { it.longitude }}", smoothed.all { abs(it.longitude) > 179.5 })

        // 3. GnssGeometryEngine.repairSignalGaps across ±180° must keep interpolated longitudes near ±180°
        val gapPts = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 0.0, longitude = 179.990, accuracyM = 5f),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 180_000L, latitude = 0.0, longitude = -179.990, accuracyM = 5f)
        )
        val (repaired, ins) = GnssGeometryEngine.repairSignalGaps(gapPts)
        assertTrue(ins > 0)
        assertTrue("All gap-repaired longitudes must stay near ±180°, got ${repaired.map { it.longitude }}", repaired.all { abs(it.longitude) > 179.5 })

        // 4. GhostRouteEngine projection across ±180° must report near-zero off-route distance
        val ghost = GhostRouteEngine.evaluate(
            ghostTrackId = 1L,
            ghostTrackName = "DateLine",
            referencePoints = gapPts,
            currentLat = 0.0,
            currentLon = -179.995,
            currentElapsedMs = 120_000L
        )
        assertNotNull(ghost)
        assertTrue("Point on antimeridian segment must be on-route (<50m), got ${ghost!!.offRouteDistanceM}m", ghost.offRouteDistanceM < 50.0)
    }

    @Test
    fun splitCueEvaluator_alignsAfterRecoveryAndUsesMovingDurationAcrossPauses() {
        // Recovered at 1750m -> cursor aligned to floor(1750/1000)*1000 = 1000m
        val before2k = LocationTrackerService.evaluateSplitCue(
            trackDistanceM = 1990.0,
            lastAnnouncedMilestoneM = 1000.0,
            stepM = 1000.0,
            trackMovingMs = 590_000L,
            lastAnnouncedMovingMs = 300_000L,
            nowMs = 2_000_000L,
            lastAnnouncedTimeMs = 1_000_000L
        )
        assertNull("Should not fire before crossing 2000m", before2k)

        // Crosses 2005m after a 10-minute pause (wallDelta = 900s, movingDelta = 300s => 1005/300 = 3.35 m/s!)
        val at2k = LocationTrackerService.evaluateSplitCue(
            trackDistanceM = 2005.0,
            lastAnnouncedMilestoneM = 1000.0,
            stepM = 1000.0,
            trackMovingMs = 600_000L,
            lastAnnouncedMovingMs = 300_000L,
            nowMs = 1_900_000L,
            lastAnnouncedTimeMs = 1_000_000L
        )
        assertNotNull("Must fire on crossing 2000m", at2k)
        assertEquals(2000.0, at2k!!.milestoneMeters, 0.01)
        assertTrue("Split speed (${at2k.splitSpeedMps} m/s) must use moving time (~3.35 m/s), ignoring 10-min pause", at2k.splitSpeedMps in 3.2f..3.6f)
    }

    @Test
    fun routeSimilarityCandidatePreFilter_selectsOnlyLengthAndEndpointCompatibleTracks() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        val targetPts = (0..10).map { i ->
            TrackPointEntity(trackId = 1L, timestampMs = t0 + i * 10_000L, latitude = 56.95 + i * 100.0 * degPerM, longitude = 24.10)
        }
        val target = TrackEntity(
            id = 1L, name = "Target", startedAtMs = t0, distanceMeters = 1000.0,
            startLat = targetPts.first().latitude, startLon = targetPts.first().longitude,
            endLat = targetPts.last().latitude, endLon = targetPts.last().longitude
        )
        val sameMatch = target.copy(id = 2L, name = "Same")
        val reversedMatch = target.copy(
            id = 3L, name = "Reversed",
            startLat = target.endLat, startLon = target.endLon,
            endLat = target.startLat, endLon = target.startLon
        )
        val tooLong = target.copy(id = 4L, name = "Marathon", distanceMeters = 42_000.0)
        val differentCity = target.copy(id = 5L, name = "Tallinn", startLat = 59.43, startLon = 24.75, endLat = 59.44, endLon = 24.75)

        val candidates = RouteSimilarityEngine.selectCandidateTrackIds(
            target, targetPts, listOf(target, sameMatch, reversedMatch, tooLong, differentCity)
        )
        assertEquals(listOf(2L, 3L), candidates)
    }

    @Test
    fun ghostRouteEngine_outAndBackStaysLockedOnOutboundLegAndAdvancesOntoReturnAfterTurnaround() {
        val lat0 = 56.95
        val lon0 = 24.10
        val degPerMLat = 1.0 / 111_132.92
        val degPerMLon = 1.0 / (111_319.49 * cos(Math.toRadians(lat0)))
        val t0 = 1_700_000_000_000L

        // 2 km out-and-back: outbound 0..1000m North at lon0, turnaround at 1000m,
        // return 1000..2000m South offset 3m East (realistic GPS parallel overlap).
        val refPts = mutableListOf<TrackPointEntity>()
        for (i in 0..20) {
            val d = i * 50.0
            refPts.add(
                TrackPointEntity(
                    trackId = 42L,
                    timestampMs = t0 + (d * 200.0).toLong(), // 5 m/s
                    latitude = lat0 + d * degPerMLat,
                    longitude = lon0,
                    altitudeM = 10.0 + d * 0.02
                )
            )
        }
        for (i in 1..20) {
            val backFromTurn = i * 50.0
            val physNorthM = 1000.0 - backFromTurn
            val totalRouteM = 1000.0 + backFromTurn
            refPts.add(
                TrackPointEntity(
                    trackId = 42L,
                    timestampMs = t0 + (totalRouteM * 200.0).toLong(),
                    latitude = lat0 + physNorthM * degPerMLat,
                    longitude = lon0 + 3.0 * degPerMLon,
                    altitudeM = 10.0 + physNorthM * 0.02
                )
            )
        }

        // Outbound leg: user runs 2.5m East of outbound (only 0.5m from RETURN leg!).
        // Without continuity hint, global nearest would immediately jump to the return leg.
        var prevProgress: Double? = 0.0
        val outboundStepsM = listOf(50.0, 150.0, 350.0, 550.0, 800.0, 940.0, 975.0, 1000.0)
        for (stepM in outboundStepsM) {
            val status = GhostRouteEngine.evaluate(
                ghostTrackId = 42L,
                ghostTrackName = "Out & Back 2K",
                referencePoints = refPts,
                currentLat = lat0 + stepM * degPerMLat,
                currentLon = lon0 + 2.5 * degPerMLon,
                currentElapsedMs = (stepM * 200.0).toLong(),
                offRouteThresholdM = 35.0,
                previousProgressDistM = prevProgress
            )
            assertNotNull(status)
            assertFalse("Outbound at ${stepM}m must be on-route", status!!.isOffRoute)
            assertEquals(
                "Outbound at ${stepM}m must stay on outbound leg, not jump to return leg",
                stepM,
                status.progressDistanceM,
                10.0
            )
            assertTrue("Progress fraction (${status.progressFraction}) must stay <= 0.51 on outbound", status.progressFraction <= 0.51f)
            prevProgress = status.progressDistanceM
        }

        // Return leg: user runs 0.5m East of outbound (2.5m from return leg — closer to OUTBOUND!).
        // After turnaround (prevProgress ~ 1000m), engine must advance cleanly onto return leg.
        val returnPhysNorthStepsM = listOf(975.0, 940.0, 800.0, 500.0, 150.0, 0.0)
        for (physNorthM in returnPhysNorthStepsM) {
            val expectedRouteM = 2000.0 - physNorthM
            val status = GhostRouteEngine.evaluate(
                ghostTrackId = 42L,
                ghostTrackName = "Out & Back 2K",
                referencePoints = refPts,
                currentLat = lat0 + physNorthM * degPerMLat,
                currentLon = lon0 + 0.5 * degPerMLon,
                currentElapsedMs = (expectedRouteM * 200.0).toLong(),
                offRouteThresholdM = 35.0,
                previousProgressDistM = prevProgress
            )
            assertNotNull(status)
            assertFalse("Return at route ${expectedRouteM}m must be on-route", status!!.isOffRoute)
            assertEquals(
                "Return at physical ${physNorthM}m must stay on return leg (~${expectedRouteM}m)",
                expectedRouteM,
                status.progressDistanceM,
                10.0
            )
            assertTrue("Progress fraction (${status.progressFraction}) must advance past 0.5 on return", status.progressFraction > 0.5f)
            prevProgress = status.progressDistanceM
        }

        // Missing the exact turnaround vertex (e.g. coarse 15s sampling: 960m outbound -> 920m physical = 1080m return)
        val skippedTurnaround = GhostRouteEngine.evaluate(
            ghostTrackId = 42L,
            ghostTrackName = "Out & Back 2K",
            referencePoints = refPts,
            currentLat = lat0 + 920.0 * degPerMLat,
            currentLon = lon0 + 0.5 * degPerMLon,
            currentElapsedMs = 216_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 960.0
        )
        assertNotNull(skippedTurnaround)
        assertEquals("Coarse step past turnaround must transition onto return leg (~1080m)", 1080.0, skippedTurnaround!!.progressDistanceM, 10.0)

        // Temporary off-route detour (80m East near 400m outbound): return is 77m vs outbound 80m,
        // yet progress must remain anchored near 400m instead of flipping to 1600m.
        val detour = GhostRouteEngine.evaluate(
            ghostTrackId = 42L,
            ghostTrackName = "Out & Back 2K",
            referencePoints = refPts,
            currentLat = lat0 + 400.0 * degPerMLat,
            currentLon = lon0 + 80.0 * degPerMLon,
            currentElapsedMs = 90_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 400.0
        )
        assertNotNull(detour)
        assertTrue("80m lateral detour must flag off-route", detour!!.isOffRoute)
        assertEquals("Off-route detour near 400m must stay anchored to outbound leg", 400.0, detour.progressDistanceM, 15.0)

        // Global fallback after a long GPS dropout / shortcut (1100m -> 1500m on return leg, outside 350m window)
        val reacquired = GhostRouteEngine.evaluate(
            ghostTrackId = 42L,
            ghostTrackName = "Out & Back 2K",
            referencePoints = refPts,
            currentLat = lat0 + 500.0 * degPerMLat,
            currentLon = lon0 + 3.0 * degPerMLon,
            currentElapsedMs = 300_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 1100.0
        )
        assertNotNull(reacquired)
        assertFalse(reacquired!!.isOffRoute)
        assertEquals("Global fallback must re-acquire route at ~1500m", 1500.0, reacquired.progressDistanceM, 10.0)

        // Long 500m outbound GPS dropout (250m -> 750m) where return leg at 1250m is 2m closer laterally:
        // Continuity-scored global fallback must still pick outbound 750m over 1250m.
        val outboundDropout = GhostRouteEngine.evaluate(
            ghostTrackId = 42L,
            ghostTrackName = "Out & Back 2K",
            referencePoints = refPts,
            currentLat = lat0 + 750.0 * degPerMLat,
            currentLon = lon0 + 2.5 * degPerMLon,
            currentElapsedMs = 150_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 250.0
        )
        assertNotNull(outboundDropout)
        assertFalse(outboundDropout!!.isOffRoute)
        assertEquals("500m outbound GPS dropout must still lock onto 750m outbound", 750.0, outboundDropout.progressDistanceM, 10.0)

        // Non-finite continuity hint must safely fall back without NaN outputs
        val nanHint = GhostRouteEngine.evaluate(
            ghostTrackId = 42L,
            ghostTrackName = "Out & Back 2K",
            referencePoints = refPts,
            currentLat = lat0 + 500.0 * degPerMLat,
            currentLon = lon0,
            currentElapsedMs = 100_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = Double.NaN
        )
        assertNotNull(nanHint)
        assertTrue(nanHint!!.progressDistanceM.isFinite())
    }

    @Test
    fun ghostRouteEngine_figureEightIntersectionLocksActivePassAndDenseLineHasUnbiasedProjection() {
        val lat0 = 56.95
        val lon0 = 24.10
        val degPerMLat = 1.0 / 111_132.92
        val degPerMLon = 1.0 / (111_319.49 * cos(Math.toRadians(lat0)))
        val t0 = 1_700_000_000_000L

        // Figure-8 crossing at (0m N, 0m E):
        // Pass 1 goes West->East through (-200,0) -> (0,0) -> (+200,0) [crossing at 200m]
        // Upper loop: (+200,0) -> (+200,+300) -> (0,+300) [length 500m, cum 900m]
        // Pass 2 goes North->South through (0,+300) -> (0,0) -> (0,-200) [crossing at 1200m]
        val waypointsM = listOf(
            -200.0 to 0.0,
            -100.0 to 0.0,
            0.0 to 0.0,
            100.0 to 0.0,
            200.0 to 0.0,
            200.0 to 150.0,
            200.0 to 300.0,
            100.0 to 300.0,
            0.0 to 300.0,
            0.0 to 150.0,
            0.0 to 0.0,
            0.0 to -100.0,
            0.0 to -200.0
        )
        var cumM = 0.0
        val fig8Pts = waypointsM.mapIndexed { idx, (eastM, northM) ->
            if (idx > 0) {
                val (pe, pn) = waypointsM[idx - 1]
                cumM += kotlin.math.hypot(eastM - pe, northM - pn)
            }
            TrackPointEntity(
                trackId = 99L,
                timestampMs = t0 + (cumM * 200.0).toLong(),
                latitude = lat0 + northM * degPerMLat,
                longitude = lon0 + eastM * degPerMLon
            )
        }

        // Approaching intersection on Pass 1 (prevDist = 175m); GPS fix is (0m E, +4m N) which lies
        // ON Pass 2 (0m off-route) and 4m from Pass 1! Must stay locked on Pass 1 (~200m).
        val pass1 = GhostRouteEngine.evaluate(
            ghostTrackId = 99L,
            ghostTrackName = "Figure-8",
            referencePoints = fig8Pts,
            currentLat = lat0 + 4.0 * degPerMLat,
            currentLon = lon0,
            currentElapsedMs = 40_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 175.0
        )
        assertNotNull(pass1)
        assertFalse(pass1!!.isOffRoute)
        assertEquals("Pass 1 at figure-8 crossing must stay near 200m, not jump to 1200m", 200.0, pass1.progressDistanceM, 10.0)

        // Approaching same intersection on Pass 2 (prevDist = 1175m); GPS fix is (+4m E, 0m N) which lies
        // ON Pass 1 (0m off-route) and 4m from Pass 2! Must stay locked on Pass 2 (~1200m).
        val pass2 = GhostRouteEngine.evaluate(
            ghostTrackId = 99L,
            ghostTrackName = "Figure-8",
            referencePoints = fig8Pts,
            currentLat = lat0,
            currentLon = lon0 + 4.0 * degPerMLon,
            currentElapsedMs = 240_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 1175.0
        )
        assertNotNull(pass2)
        assertFalse(pass2!!.isOffRoute)
        assertEquals("Pass 2 at figure-8 crossing must stay near 1200m, not jump back to 200m", 1200.0, pass2.progressDistanceM, 10.0)

        // Dense 5m-spaced straight polyline: continuity scoring must NOT pull perpendicular projection backward
        val denseStraight = (0..120).map { i ->
            TrackPointEntity(
                trackId = 100L,
                timestampMs = t0 + i * 1_000L,
                latitude = lat0 + i * 5.0 * degPerMLat,
                longitude = lon0
            )
        }
        val lateral = GhostRouteEngine.evaluate(
            ghostTrackId = 100L,
            ghostTrackName = "Dense Straight",
            referencePoints = denseStraight,
            currentLat = lat0 + 520.0 * degPerMLat,
            currentLon = lon0 + 20.0 * degPerMLon,
            currentElapsedMs = 104_000L,
            offRouteThresholdM = 35.0,
            previousProgressDistM = 500.0
        )
        assertNotNull(lateral)
        assertEquals("Perpendicular projection must remain exact at 520m", 520.0, lateral!!.progressDistanceM, 1.5)
        assertEquals("Lateral distance must remain exact at 20m", 20.0, lateral.offRouteDistanceM, 1.0)
    }
}
