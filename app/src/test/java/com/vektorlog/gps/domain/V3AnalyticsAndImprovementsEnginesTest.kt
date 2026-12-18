package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class V3AnalyticsAndImprovementsEnginesTest {

    private fun buildSteadyRun(
        durationSec: Int,
        speedMps: Float,
        altM: Double = 20.0,
        startMs: Long = 1_730_000_000_000L,
        surgeEverySec: Int = 0
    ): List<TrackPointEntity> {
        val pts = ArrayList<TrackPointEntity>(durationSec + 1)
        var lat = 56.95
        for (s in 0..durationSec step 2) {
            val v = if (surgeEverySec > 0 && (s % surgeEverySec) < 30) speedMps * 1.35f else speedMps
            if (s > 0) {
                lat += (v * 2.0) / 111_132.92
            }
            pts.add(
                TrackPointEntity(
                    trackId = 10L,
                    timestampMs = startMs + s * 1_000L,
                    latitude = lat,
                    longitude = 24.105,
                    altitudeM = altM,
                    speedMps = v,
                    bearingDeg = 0f,
                    accuracyM = 4f
                )
            )
        }
        return pts
    }

    @Test
    fun criticalSpeedEngine_computesCsDPrimeAndSkibaAnaerobicDepletion() {
        val pts = buildSteadyRun(durationSec = 900, speedMps = 3.6f, surgeEverySec = 240)
        val summary = CriticalSpeedEngine.analyzeTrack(pts)
        assertTrue(summary.isValid)
        assertTrue("CS should be realistic (~3.4-4.5 m/s), got ${summary.criticalSpeedMps}", summary.criticalSpeedMps in 2.8f..5.0f)
        assertTrue("D' should be positive", summary.dPrimeMeters >= 30.0)
        assertTrue("Surges above CS should deplete anaerobic battery below 100%", summary.minReservePercent < 98)
        assertTrue(summary.reserveCurvePercent.size >= 10)
    }

    @Test
    fun racePredictorEngine_vdotAltitudeAdjustmentAndRiegelPredictions() {
        // 5K in 20:00 (1200s) -> Daniels VDOT is ~49.8
        val vdot20m = RacePredictorEngine.computeVdot(5_000.0, 1_200_000L)
        assertTrue("20-min 5K VDOT expected ~48-51, got $vdot20m", vdot20m in 47.5f..52.0f)

        // Altitude adjustment at 2500m raises effective sea-level VDOT
        val altAdj = RacePredictorEngine.adjustVdotForAltitude(vdot20m, 2_500.0)
        assertTrue("High-altitude VDOT must exceed raw VDOT", altAdj > vdot20m + 3f)

        // Riegel 10K prediction from 20:00 5K is ~41:42 (2502s)
        val pred10kMs = RacePredictorEngine.riegelPredictMs(5_000.0, 1_200_000L, 10_000.0)
        assertTrue("10K prediction expected ~41-42.5 min, got ${pred10kMs / 1000}s", pred10kMs in 2_450_000L..2_550_000L)

        // Full track prediction
        val runPts = buildSteadyRun(durationSec = 1_300, speedMps = 4.16f) // ~5.4 km at 4:00/km
        val pred = RacePredictorEngine.analyzeTrack(runPts, TransportMode.RUNNING)
        assertTrue(pred.isValid)
        assertEquals(4, pred.predictions.size)
        assertTrue(pred.trainingPaces.thresholdSpeedMps > pred.trainingPaces.easySpeedMps)
    }

    @Test
    fun powerPhysicsEngine_cyclingHillPowerExceedsFlatAndComputesNp() {
        val flatW = PowerPhysicsEngine.instantaneousPowerWatts(8.33, 0.0, 0.0, 50.0, TransportMode.CYCLING, 75.0)
        val climbW = PowerPhysicsEngine.instantaneousPowerWatts(5.0, 0.08, 0.0, 500.0, TransportMode.CYCLING, 75.0)
        assertTrue("30 km/h flat cycling should be ~140-230W, got $flatW", flatW in 120.0..260.0)
        assertTrue("8% climb @ 18 km/h should exceed 300W, got $climbW", climbW > 300.0)

        val ridePts = buildSteadyRun(durationSec = 400, speedMps = 8.0f, surgeEverySec = 120)
        val summary = PowerPhysicsEngine.analyzeTrack(ridePts, TransportMode.CYCLING, 75.0)
        assertTrue(summary.isValid)
        assertTrue(summary.avgPowerWatts > 100)
        assertTrue("NP >= AvgP for variable efforts", summary.normalizedPowerWatts >= summary.avgPowerWatts)
        assertTrue(summary.variabilityIndex >= 1.0f)
        assertTrue(summary.totalWorkKj > 20)
    }

    @Test
    fun routeGeometryEngine_detectsStraightVsSwitchbackHairpins() {
        // Straight North path -> straightness ~1.0, 0 switchbacks, dominant N
        val straight = buildSteadyRun(durationSec = 300, speedMps = 3.0f)
        val gStraight = RouteGeometryEngine.analyze(straight)
        assertTrue(gStraight.isValid)
        assertTrue(gStraight.straightnessIndex > 0.98f)
        assertEquals(0, gStraight.switchbacks.size)
        assertEquals("N", gStraight.dominantDirection)

        // Zig-zag mountain pass with 2 tight 180° switchback hairpins
        val zigzag = ArrayList<TrackPointEntity>()
        var ts = 1_730_000_000_000L
        var lat = 46.5000
        var lon = 10.4500
        // Leg 1: East 150m
        for (i in 0..15) {
            lon += 10.0 / (111_319.49 * cos(Math.toRadians(lat)))
            zigzag.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = lon, altitudeM = 2000.0 + i))
            ts += 2_000L
        }
        // Tight hairpin turn North + West 150m
        lat += 18.0 / 111_132.92
        zigzag.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = lon, altitudeM = 2020.0))
        ts += 2_000L
        for (i in 0..15) {
            lon -= 10.0 / (111_319.49 * cos(Math.toRadians(lat)))
            zigzag.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = lon, altitudeM = 2025.0 + i))
            ts += 2_000L
        }
        // Tight hairpin #2 North + East 150m
        lat += 18.0 / 111_132.92
        zigzag.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = lon, altitudeM = 2045.0))
        ts += 2_000L
        for (i in 0..15) {
            lon += 10.0 / (111_319.49 * cos(Math.toRadians(lat)))
            zigzag.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = lon, altitudeM = 2050.0 + i))
            ts += 2_000L
        }
        val gZig = RouteGeometryEngine.analyze(zigzag)
        assertTrue(gZig.isValid)
        assertTrue("Expected >= 2 hairpins detected, got ${gZig.switchbacks.size}", gZig.switchbacks.size >= 2)
        assertTrue("Tortuosity should be > 2.0", gZig.tortuosityRatio > 2.0f)
    }

    @Test
    fun stopDelayAltitudePhysiologyComparisonAndStorageHealth() {
        // 1. Stop-Delay Engine: 60s cruise + 30s full stop + 60s cruise
        val drivePts = ArrayList<TrackPointEntity>()
        var ts = 1_730_000_000_000L
        var lat = 56.95
        for (s in 0..150 step 5) {
            val stopped = s in 60..90
            val v = if (stopped) 0.0f else 12.0f
            if (!stopped && s > 0) lat += (v * 5.0) / 111_132.92
            drivePts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = lat, longitude = 24.10, speedMps = v))
            ts += 5_000L
        }
        val stops = StopDelayAnalyticsEngine.analyze(drivePts, TransportMode.DRIVING)
        assertTrue(stops.isValid)
        assertEquals(1, stops.stopCount)
        assertTrue(stops.stoppedDurationMs >= 25_000L)
        assertTrue(stops.movingEfficiencyPct in 65..88)

        // 2. Altitude Physiology: Sea level vs 4000m Alpine peak
        val sea = AltitudePhysiologyEngine.evaluate(0.0)
        assertEquals(HypoxiaRiskTier.SEA_LEVEL, sea.riskTier)
        assertEquals(100.0f, sea.waterBoilingPointC, 0.3f)
        val peak4k = AltitudePhysiologyEngine.evaluate(4_000.0)
        assertEquals(HypoxiaRiskTier.VERY_HIGH_ALTITUDE, peak4k.riskTier)
        assertTrue("Effective O2 at 4000m should be ~12-13.5%, got ${peak4k.effectiveOxygenPct}", peak4k.effectiveOxygenPct in 11.5f..14.0f)
        assertTrue("Water boils < 88°C at 4000m, got ${peak4k.waterBoilingPointC}", peak4k.waterBoilingPointC < 88.5f)
        assertTrue(peak4k.aerobicVo2PenaltyPct > 20f)

        // 3. Track Comparison Engine: faster effort has negative finalTimeDeltaSec (ahead)
        val fastRun = buildSteadyRun(durationSec = 300, speedMps = 4.0f) // 1200m in 300s
        val slowRun = buildSteadyRun(durationSec = 400, speedMps = 3.0f) // 1200m in 400s
        val cmp = TrackComparisonEngine.compareByDistance(fastRun, slowRun, "Slow PR", stationCount = 20)
        assertTrue(cmp.isValid)
        assertTrue("Fast run should finish ~100s ahead (-100s), got ${cmp.finalTimeDeltaSec}", cmp.finalTimeDeltaSec < -85f)
        assertTrue(cmp.maxAheadSec > 85f)

        // 4. Storage Health Engine: catches empty tracks & duplicate imports while keeping richest copy
        val tracks = listOf(
            TrackEntity(id = 1, name = "Empty", startedAtMs = 1000L, pointCount = 0),
            TrackEntity(id = 2, name = "Run A", startedAtMs = 500_000L, distanceMeters = 5_000.0, pointCount = 200, startLat = 56.95, startLon = 24.10),
            TrackEntity(id = 3, name = "Run A (dup)", startedAtMs = 510_000L, distanceMeters = 5_040.0, pointCount = 195, startLat = 56.9501, startLon = 24.1001),
            TrackEntity(id = 4, name = "Distinct Ride", startedAtMs = 900_000L, distanceMeters = 12_000.0, pointCount = 400, startLat = 57.0, startLon = 24.2)
        )
        val health = StorageHealthEngine.analyze(tracks)
        assertEquals(listOf(1L), health.emptyOrCorruptTrackIds)
        assertEquals(1, health.duplicateGroups.size)
        assertEquals(2L, health.duplicateGroups.first().keepTrackId) // keeps 200-pt richer track
        assertEquals(listOf(3L), health.duplicateTrackIds)
        assertFalse(health.healthScore == 100)
    }

    @Test
    fun v3Engines_handleEmptySinglePointAndNanSafely() {
        val empty = emptyList<TrackPointEntity>()
        val nanPt = listOf(
            TrackPointEntity(
                trackId = 1,
                timestampMs = 1_730_000_000_000L,
                latitude = Double.NaN,
                longitude = Double.POSITIVE_INFINITY,
                altitudeM = Double.NaN,
                speedMps = Float.NaN,
                accuracyM = Float.NaN
            )
        )
        assertFalse(CriticalSpeedEngine.analyzeTrack(empty).isValid)
        assertFalse(CriticalSpeedEngine.analyzeTrack(nanPt).isValid)
        assertFalse(RacePredictorEngine.analyzeTrack(empty, TransportMode.RUNNING).isValid)
        assertFalse(RacePredictorEngine.analyzeCareer(emptyList()).isValid)
        assertFalse(PowerPhysicsEngine.analyzeTrack(empty, TransportMode.CYCLING).isValid)
        assertFalse(PowerPhysicsEngine.analyzeTrack(nanPt, TransportMode.RUNNING).isValid)
        assertFalse(RouteGeometryEngine.analyze(empty).isValid)
        assertFalse(RouteGeometryEngine.analyze(nanPt).isValid)
        assertFalse(StopDelayAnalyticsEngine.analyze(empty).isValid)
        assertFalse(TrackComparisonEngine.compareByDistance(empty, nanPt, "Ref").isValid)
        assertEquals("—", TacticalGridEngine.toMgrs(Double.NaN, 0.0))
        assertEquals("—", TacticalGridEngine.encodePlusCode(Double.NaN, 0.0))
        assertEquals(null, TacticalGridEngine.decodePlusCode("INVALID"))
        assertEquals(HypoxiaRiskTier.SEA_LEVEL, AltitudePhysiologyEngine.evaluate(Double.NaN).riskTier)
        assertEquals(100, GnssSecuritySentinel.auditTrackSecurity(empty).trustScore)
        assertEquals(0, StorageHealthEngine.analyze(emptyList()).totalTracks)
        assertTrue(EncryptedVaultEngine.decryptBackup("{bad", "pass".toCharArray()) is VaultDecryptResult.Failure)
        assertTrue(EncryptedVaultEngine.decryptBackup("{}", CharArray(0)) is VaultDecryptResult.Failure)
        assertFalse(TrackIntegrityEngine.verifyProofCertificateJson("not json"))
    }
}
