package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.SatelliteInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SignalNavigationAndMatchingEnginesTest {

    @Test
    fun routeSimilarity_matchesForwardAndReversedRoutesAndRanksPersonalRecord() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L

        fun makeTrackPoints(trackId: Long, lonOffsetM: Double, durationSec: Long, reversed: Boolean = false): List<TrackPointEntity> {
            val n = 25
            val indices = if (reversed) (n - 1 downTo 0).toList() else (0 until n).toList()
            return indices.mapIndexed { step, i ->
                TrackPointEntity(
                    trackId = trackId,
                    timestampMs = t0 + step * (durationSec * 1_000L / (n - 1)),
                    latitude = 56.95 + i * 40.0 * degPerM,
                    longitude = 24.10 + lonOffsetM * (degPerM / cos(Math.toRadians(56.95))),
                    speedMps = (960.0 / durationSec).toFloat()
                )
            }
        }

        val ptsCurrent = makeTrackPoints(1L, lonOffsetM = 0.0, durationSec = 300L)
        val ptsPr = makeTrackPoints(2L, lonOffsetM = 12.0, durationSec = 260L) // Faster PR parallel by 12m!
        val ptsRev = makeTrackPoints(3L, lonOffsetM = 8.0, durationSec = 340L, reversed = true) // Out-and-back reverse!
        val ptsFar = makeTrackPoints(4L, lonOffsetM = 2000.0, durationSec = 250L) // 2km away -> must NOT match!

        val t1 = TrackEntity(id = 1L, name = "Today", startedAtMs = t0, distanceMeters = 960.0, movingDurationMs = 300_000L, totalDurationMs = 300_000L, avgSpeedMps = 3.2f, startLat = ptsCurrent.first().latitude, startLon = ptsCurrent.first().longitude, endLat = ptsCurrent.last().latitude, endLon = ptsCurrent.last().longitude)
        val t2 = TrackEntity(id = 2L, name = "Fast PR", startedAtMs = t0 - 86_400_000L, distanceMeters = 960.0, movingDurationMs = 260_000L, totalDurationMs = 260_000L, avgSpeedMps = 3.69f, startLat = ptsPr.first().latitude, startLon = ptsPr.first().longitude, endLat = ptsPr.last().latitude, endLon = ptsPr.last().longitude)
        val t3 = TrackEntity(id = 3L, name = "Reverse", startedAtMs = t0 - 172_800_000L, distanceMeters = 960.0, movingDurationMs = 340_000L, totalDurationMs = 340_000L, avgSpeedMps = 2.82f, startLat = ptsRev.first().latitude, startLon = ptsRev.first().longitude, endLat = ptsRev.last().latitude, endLon = ptsRev.last().longitude)
        val t4 = TrackEntity(id = 4L, name = "Different City", startedAtMs = t0 - 259_200_000L, distanceMeters = 960.0, movingDurationMs = 250_000L, totalDurationMs = 250_000L, avgSpeedMps = 3.84f, startLat = ptsFar.first().latitude, startLon = ptsFar.first().longitude, endLat = ptsFar.last().latitude, endLon = ptsFar.last().longitude)

        val coordsMap = listOf(ptsCurrent, ptsPr, ptsRev, ptsFar).associate { list ->
            list.first().trackId to list.map {
                PointCoordProjection(it.trackId, it.latitude, it.longitude, it.speedMps, it.altitudeM, it.timestampMs)
            }
        }

        val summary = RouteSimilarityEngine.findMatchedRoutes(t1, ptsCurrent, listOf(t1, t2, t3, t4), coordsMap)
        assertNotNull(summary)
        assertEquals(3, summary!!.totalMatchedEfforts)
        assertEquals(2, summary.currentTrackRank)
        assertFalse(summary.isPersonalBest)
        assertEquals(2L, summary.matchedEfforts.first().trackId)
        assertTrue("Reversed route must be detected as reversed", summary.matchedEfforts.any { it.trackId == 3L && it.isReversedDirection })
        assertFalse("Distant route must not match", summary.matchedEfforts.any { it.trackId == 4L })
    }

    @Test
    fun autoLapEngine_detectsMultiLapCircularCircuitAndFastestLap() {
        // 3 laps around a 120m radius circle (~754m per lap); lap 2 is 25% faster
        val centerLat = 56.95
        val centerLon = 24.10
        val radiusM = 120.0
        val degLat = radiusM / 111_132.92
        val degLon = radiusM / (111_319.49 * cos(Math.toRadians(centerLat)))
        val pts = mutableListOf<TrackPointEntity>()
        var ts = 1_700_000_000_000L
        val stepsPerLap = 40
        val lapStepMs = listOf(3_000L, 2_200L, 3_100L) // Lap 2 fastest!

        for (lap in 0 until 3) {
            for (s in 0 until stepsPerLap) {
                val angle = 2.0 * PI * s / stepsPerLap
                pts.add(
                    TrackPointEntity(
                        trackId = 1L,
                        timestampMs = ts,
                        latitude = centerLat + degLat * cos(angle),
                        longitude = centerLon + degLon * sin(angle),
                        altitudeM = 15.0,
                        speedMps = 6f
                    )
                )
                ts += lapStepMs[lap]
            }
        }
        // Close back at exact start gate
        pts.add(pts.first().copy(timestampMs = ts))

        val res = AutoLapEngine.detectLaps(pts)
        assertEquals(3, res.laps.size)
        assertEquals(2, res.fastestLapNumber)
        assertTrue(res.laps[1].isFastestLap)
        assertTrue(res.lapConsistencyPct in 30..100)
    }

    @Test
    fun rtsKalmanSmoother_reducesNoiseRmsAndSavitzkyGolayRemovesAltitudeSpike() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        // True straight northward path at 10 m/s, corrupted by alternating ±14m East-West multipath jitter
        val noisyPts = (0..40).map { i ->
            val trueLat = 56.95 + i * 10.0 * degPerM
            val jitterM = if (i == 0 || i == 40) 0.0 else if (i % 2 == 0) 14.0 else -14.0
            val noisyLon = 24.10 + jitterM * (degPerM / cos(Math.toRadians(56.95)))
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 1_000L,
                latitude = trueLat,
                longitude = noisyLon,
                altitudeM = if (i == 20) 180.0 else 100.0, // Huge +80m single-point GPS vertical spike at idx 20
                accuracyM = 12f
            )
        }

        val smoothed = TrackSmoothingEngine.smoothRtsKalman(noisyPts)
        assertEquals(noisyPts.size, smoothed.size)
        // Endpoints anchored identically
        assertEquals(noisyPts.first().longitude, smoothed.first().longitude, 1e-9)
        assertEquals(noisyPts.last().longitude, smoothed.last().longitude, 1e-9)

        val rawRms = sqrt(noisyPts.map { GeoMath.distanceMeters(it.latitude, 24.10, it.latitude, it.longitude).let { d -> d * d } }.average())
        val smoothRms = sqrt(smoothed.map { GeoMath.distanceMeters(it.latitude, 24.10, it.latitude, it.longitude).let { d -> d * d } }.average())
        assertTrue("RTS smoother RMS ($smoothRms m) must be far below raw noisy RMS ($rawRms m)", smoothRms < rawRms * 0.45)

        val elevCleaned = TrackSmoothingEngine.smoothTrackElevation(noisyPts)
        assertEquals("Savitzky-Golay + median must completely eliminate single-point +80m spike", 100.0, elevCleaned[20].altitudeM, 1.0)
    }

    @Test
    fun gnssGeometryEngine_computesValidDopAuditsQualityAndRepairsTunnelGaps() {
        // 6 well-distributed satellites across sky (1 zenith + 5 spaced every 72° at 30° elevation)
        val goodSats = listOf(
            SatelliteInfo(1, GnssConstellation.GPS, 0f, 82f, 38f, true),
            SatelliteInfo(2, GnssConstellation.GALILEO, 0f, 30f, 34f, true),
            SatelliteInfo(3, GnssConstellation.GLONASS, 72f, 30f, 33f, true),
            SatelliteInfo(4, GnssConstellation.BEIDOU, 144f, 32f, 31f, true),
            SatelliteInfo(5, GnssConstellation.GPS, 216f, 28f, 35f, true),
            SatelliteInfo(6, GnssConstellation.GALILEO, 288f, 35f, 36f, true)
        )
        val dop = GnssGeometryEngine.computeDop(goodSats)
        assertTrue("Well-spread constellation must yield valid DOP", dop.isValid)
        assertTrue("HDOP should be excellent (< 2.0), got ${dop.hdop}", dop.hdop in 0.5f..2.0f)
        assertTrue("PDOP >= HDOP", dop.pdop >= dop.hdop)
        assertTrue("GDOP >= PDOP", dop.gdop >= dop.pdop)

        // Fewer than 4 satellites -> invalid DOP
        val poorDop = GnssGeometryEngine.computeDop(goodSats.take(3))
        assertFalse(poorDop.isValid)

        // Track with a 3-minute, 1.2 km tunnel signal dropout gap
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        val gappedTrack = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 56.950, longitude = 24.10, altitudeM = 20.0, accuracyM = 5f, satellitesUsed = 12),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 10_000L, latitude = 56.951, longitude = 24.10, altitudeM = 22.0, accuracyM = 5f, satellitesUsed = 12),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 190_000L, latitude = 56.961, longitude = 24.10, altitudeM = 34.0, accuracyM = 6f, satellitesUsed = 11)
        )
        val audit = GnssGeometryEngine.auditTrack(gappedTrack)
        assertEquals(1, audit.signalGaps.size)
        assertTrue(audit.integrityScore in 50..100)

        val (repaired, inserted) = GnssGeometryEngine.repairSignalGaps(gappedTrack)
        assertTrue("Must insert interpolated points across tunnel gap", inserted >= 10)
        assertEquals(gappedTrack.size + inserted, repaired.size)
        assertEquals("interpolated_gap", repaired[2].provider)
    }

    @Test
    fun ghostRouteEngine_computesOffRouteDistanceProgressAndAheadBehindDelta() {
        val degPerM = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        // Reference track: 1 km straight North in 200s (5 m/s)
        val refPts = (0..10).map { i ->
            TrackPointEntity(
                trackId = 7L,
                timestampMs = t0 + i * 20_000L,
                latitude = 56.95 + i * 100.0 * degPerM,
                longitude = 24.10,
                altitudeM = 10.0 + i * 5.0
            )
        }

        // User is halfway (500m North), 5m East (ON ROUTE), at 85s elapsed (ghost took 100s -> +15s AHEAD!)
        val onRoute = GhostRouteEngine.evaluate(
            ghostTrackId = 7L,
            ghostTrackName = "PB 1K",
            referencePoints = refPts,
            currentLat = 56.95 + 500.0 * degPerM,
            currentLon = 24.10 + 5.0 * (degPerM / cos(Math.toRadians(56.95))),
            currentElapsedMs = 85_000L,
            offRouteThresholdM = 35.0
        )
        assertNotNull(onRoute)
        assertFalse(onRoute!!.isOffRoute)
        assertTrue("Off-route distance ~5m, got ${onRoute.offRouteDistanceM}", onRoute.offRouteDistanceM < 10.0)
        assertEquals(0.5f, onRoute.progressFraction, 0.03f)
        assertEquals(15.0, onRoute.ghostAheadOrBehindSec!!.toDouble(), 2.0)
        assertNotNull(onRoute.ghostPosition)

        // User wanders 80m East -> OFF ROUTE!
        val offRoute = GhostRouteEngine.evaluate(
            ghostTrackId = 7L,
            ghostTrackName = "PB 1K",
            referencePoints = refPts,
            currentLat = 56.95 + 500.0 * degPerM,
            currentLon = 24.10 + 80.0 * (degPerM / cos(Math.toRadians(56.95))),
            currentElapsedMs = 120_000L,
            offRouteThresholdM = 35.0
        )
        assertNotNull(offRoute)
        assertTrue(offRoute!!.isOffRoute)
        assertTrue("Off-route distance ~80m", offRoute.offRouteDistanceM in 70.0..90.0)
        assertTrue("User behind ghost by ~20s", offRoute.ghostAheadOrBehindSec!! <= -18L)
    }
}
