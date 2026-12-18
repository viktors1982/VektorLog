package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class KinematicsAndExplorationEnginesTest {

    @Test
    fun kinematicDynamics_scoresSmoothCruiseHighAndAggressiveDrivingLow() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L

        // Smooth 15 m/s cruise
        val smoothPts = (0..30).map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 1_000L,
                latitude = 56.95 + i * 15.0 * degPerM,
                longitude = 24.10,
                speedMps = 15f,
                bearingDeg = 0f
            )
        }
        val smooth = KinematicDynamicsEngine.analyze(smoothPts)
        assertEquals(100, smooth.ecoSmoothnessScore)
        assertEquals(0, smooth.harshBrakeCount)
        assertEquals(0, smooth.harshAccelCount)
        assertEquals(0, smooth.sharpCornerCount)

        // Aggressive stop-go + hard cornering (alternating 22 m/s -> 4 m/s in 2s -> hard 90 deg turn)
        val wildPts = mutableListOf<TrackPointEntity>()
        var lat = 56.95
        var lon = 24.10
        for (i in 0..30) {
            val phase = i % 6
            val spd = when (phase) {
                0 -> 4f
                1 -> 12f
                2 -> 20f
                3 -> 16f
                4 -> 8f
                else -> 3f
            }
            val brg = if (phase == 3) 70f else 0f
            wildPts.add(
                TrackPointEntity(
                    trackId = 2L,
                    timestampMs = t0 + i * 2_000L,
                    latitude = lat,
                    longitude = lon,
                    speedMps = spd,
                    bearingDeg = brg
                )
            )
            lat += spd * 2.0 * degPerM
            if (phase == 3) lon += 0.0001
        }
        val wild = KinematicDynamicsEngine.analyze(wildPts)
        assertTrue("Aggressive driving must score much lower than smooth (${wild.ecoSmoothnessScore})", wild.ecoSmoothnessScore < 65)
        assertTrue("Must detect harsh braking events", wild.harshBrakeCount >= 2)
        assertTrue("Must detect harsh acceleration events", wild.harshAccelCount >= 2)
        assertTrue("Must detect sharp cornering lateral G", wild.peakLateralG > 0.35f)
        assertTrue("G-G friction samples populated", wild.ggSamples.isNotEmpty())
    }

    @Test
    fun carbonMobility_computesEmissionsAndActiveOffsetsAccurately() {
        val bike = CarbonMobilityEngine.computeTrack(10_000.0, TransportMode.CYCLING)
        assertEquals(0.0, bike.emittedCo2Kg, 1e-6)
        assertEquals(1.71, bike.savedVsCarCo2Kg, 0.01)
        assertTrue(bike.isActiveMobility)

        val drive = CarbonMobilityEngine.computeTrack(100_000.0, TransportMode.DRIVING)
        assertEquals(17.1, drive.emittedCo2Kg, 0.05)
        assertEquals(0.0, drive.savedVsCarCo2Kg, 1e-6)

        val summary = CarbonMobilityEngine.summarizeLifetime(
            listOf(
                TrackEntity(id = 1, name = "Bike", startedAtMs = 1L, transportMode = TransportMode.CYCLING, distanceMeters = 50_000.0),
                TrackEntity(id = 2, name = "Drive", startedAtMs = 2L, transportMode = TransportMode.DRIVING, distanceMeters = 50_000.0)
            )
        )
        assertEquals(50f, summary.activeMobilitySharePct, 0.1f)
        assertEquals(8.55, summary.totalSavedCo2Kg, 0.05)
        assertTrue(summary.equivalentTreesPerYear > 0.3)
    }

    @Test
    fun spatialDiscoveryDbscan_findsFrequentUnnamedClusterAndExcludesSavedPlaces() {
        // Cluster A (unnamed coffee spot): 4 tracks ending around (56.9500, 24.1000)
        // Cluster B (saved home): 4 tracks ending around (56.9600, 24.1200) -> must be excluded
        val tracks = listOf(
            TrackEntity(id = 1, name = "T1", startedAtMs = 1L, startLat = 56.95000, startLon = 24.10000, endLat = 56.96000, endLon = 24.12000),
            TrackEntity(id = 2, name = "T2", startedAtMs = 2L, startLat = 56.95010, startLon = 24.10005, endLat = 56.96005, endLon = 24.12002),
            TrackEntity(id = 3, name = "T3", startedAtMs = 3L, startLat = 56.94995, startLon = 24.09998, endLat = 56.95998, endLon = 24.11999),
            TrackEntity(id = 4, name = "T4", startedAtMs = 4L, startLat = 56.95005, startLon = 24.10002, endLat = 56.96001, endLon = 24.12001)
        )
        val home = SavedPlaceEntity(
            id = 10,
            name = "Home",
            category = PlaceCategory.HOME,
            latitude = 56.96000,
            longitude = 24.12000,
            radiusMeters = 120f,
            isPrivacyZone = true,
            createdAtMs = 1_700_000_000_000L
        )

        val hotspots = SpatialDiscoveryEngine.discoverUnnamedHotspots(tracks, emptyList(), listOf(home))
        assertEquals("Exactly 1 unnamed hotspot should be found", 1, hotspots.size)
        assertEquals(56.950, hotspots.first().latitude, 0.001)
        assertEquals(24.100, hotspots.first().longitude, 0.001)
        assertEquals(4, hotspots.first().visitCount)
    }

    @Test
    fun explorerTileEngine_solvesExactMaxSquareMaxClusterAndExpansionHint() {
        // Construct a 3x3 block of Z14 tiles + 2 extra tiles touching it + 1 disconnected diagonal island
        val dim14 = 1 shl ExplorerTileEngine.EXPLORER_ZOOM
        val baseX = 9280
        val baseY = 5020

        fun tileCenterPoint(tx: Int, ty: Int, trackId: Long): PointCoordProjection {
            val geo = GeoMath.normalizedToLatLon((tx + 0.5) / dim14.toDouble(), (ty + 0.5) / dim14.toDouble())
            return PointCoordProjection(trackId, geo.latitude, geo.longitude, 3f, 10.0, 1_700_000_000_000L + trackId)
        }

        val pts = mutableListOf<PointCoordProjection>()
        var tid = 1L
        // 3x3 solid square
        for (dx in 0..2) {
            for (dy in 0..2) {
                pts.add(tileCenterPoint(baseX + dx, baseY + dy, tid++))
            }
        }
        // 2 extra adjacent tiles attached to east edge -> cluster becomes 11 tiles, Max Square still 3x3!
        pts.add(tileCenterPoint(baseX + 3, baseY, tid++))
        pts.add(tileCenterPoint(baseX + 3, baseY + 1, tid++))
        // Disconnected island 5 tiles away -> total = 12 tiles, max cluster stays 11
        pts.add(tileCenterPoint(baseX + 8, baseY + 8, tid++))

        val res = ExplorerTileEngine.compute(pts)
        assertEquals(12, res.totalTilesZ14)
        assertEquals(3, res.maxSquareSize)
        assertEquals(baseX, res.maxSquareOriginX)
        assertEquals(baseY, res.maxSquareOriginY)
        assertEquals(11, res.maxClusterSize)
        assertEquals(9, res.tiles.count { it.inMaxSquare })
        assertNotNull("Next expansion hint must exist", res.nextExpansionHint)
        assertTrue(res.squadratinhosZ17 >= 12)
    }

    @Test
    fun eddingtonEngine_solvesTextbookDailyTotalsAndSameDayAggregation() {
        val zone = ZoneOffset.UTC
        val d0 = LocalDate.of(2026, 5, 1)
        // Daily distances (km): Day1=10 (split across two 5km tracks!), Day2=8, Day3=5, Day4=4, Day5=2
        // Sorted desc: [10, 8, 5, 4, 2] => E = 4 (4 days >= 4km; only 3 days >= 5km -> need 2 more days of >=5km)
        val tracks = listOf(
            TrackEntity(id = 1, name = "D1a", startedAtMs = d0.atTime(8, 0).toInstant(zone).toEpochMilli(), distanceMeters = 5_000.0),
            TrackEntity(id = 2, name = "D1b", startedAtMs = d0.atTime(18, 0).toInstant(zone).toEpochMilli(), distanceMeters = 5_000.0),
            TrackEntity(id = 3, name = "D2", startedAtMs = d0.plusDays(1).atTime(9, 0).toInstant(zone).toEpochMilli(), distanceMeters = 8_000.0),
            TrackEntity(id = 4, name = "D3", startedAtMs = d0.plusDays(2).atTime(9, 0).toInstant(zone).toEpochMilli(), distanceMeters = 5_000.0),
            TrackEntity(id = 5, name = "D4", startedAtMs = d0.plusDays(3).atTime(9, 0).toInstant(zone).toEpochMilli(), distanceMeters = 4_000.0),
            TrackEntity(id = 6, name = "D5", startedAtMs = d0.plusDays(4).atTime(9, 0).toInstant(zone).toEpochMilli(), distanceMeters = 2_000.0)
        )

        val metric = EddingtonEngine.compute(tracks, UnitSystem.METRIC, zoneId = zone)
        assertEquals(4, metric.eddingtonNumber)
        assertEquals("km", metric.unitLabel)
        assertEquals(3, metric.qualifyingDaysForNext)
        assertEquals(2, metric.daysNeededForNext)

        val imperial = EddingtonEngine.compute(tracks, UnitSystem.IMPERIAL, zoneId = zone)
        // In miles: [6.21, 4.97, 3.11, 2.49, 1.24] => E = 3 (3 days >= 3 mi)
        assertEquals(3, imperial.eddingtonNumber)
        assertEquals("mi", imperial.unitLabel)
    }
}
