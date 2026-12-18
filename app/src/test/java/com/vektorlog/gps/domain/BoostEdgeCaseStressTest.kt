package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adversarial edge-case & degenerate-input test suite across all v2.0 boost engines:
 * empty tracks, single points, NaN/Infinity values, identical timestamps, and zero-distance tracks.
 */
class BoostEdgeCaseStressTest {

    @Test
    fun allBoostEngines_handleEmptyAndSinglePointTracksWithoutCrashing() {
        val single = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = 1_700_000_000_000L, latitude = 56.95, longitude = 24.10)
        )
        val dummyTrack = TrackEntity(id = 1L, name = "Empty", startedAtMs = 1_700_000_000_000L)

        // Biomechanics & Tobler
        assertEquals(0, BiomechanicsAnalyticsEngine.analyze(emptyList(), TransportMode.RUNNING).estimatedCaloriesKcal)
        assertEquals(0, BiomechanicsAnalyticsEngine.analyze(single, TransportMode.WALKING).estimatedCaloriesKcal)
        assertEquals(3.6, BiomechanicsAnalyticsEngine.minettiEnergyCostJPerKgM(Double.NaN), 0.01)
        assertEquals(0f, BiomechanicsAnalyticsEngine.gradeAdjustedSpeedMps(Float.NaN, Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(0L, BiomechanicsAnalyticsEngine.toblerEtaSeconds(Double.NaN, Double.NaN))

        // Climbs & Fiets
        assertTrue(ClimbDetectionEngine.detectClimbs(emptyList()).climbs.isEmpty())
        assertTrue(ClimbDetectionEngine.detectClimbs(single).climbs.isEmpty())
        assertEquals(0.0, ClimbDetectionEngine.computeFietsIndex(Double.NaN, 0.0, Double.NaN), 0.001)
        assertEquals(0.0, ClimbDetectionEngine.computeVam(Double.NaN, 0L), 0.001)

        // Best efforts
        assertTrue(BestEffortsEngine.analyzeTrack(emptyList()).distanceEfforts.isEmpty())
        assertTrue(BestEffortsEngine.analyzeTrack(single).speedDurationCurve.isEmpty())

        // Pacing & Zones
        assertEquals(PacingStrategy.INSUFFICIENT_DATA, PacingAndZonesEngine.analyze(emptyList(), TransportMode.CYCLING).strategy)
        assertEquals(5, PacingAndZonesEngine.analyze(single, TransportMode.DRIVING).zones.size)

        // Training Load
        val load = TrainingLoadEngine.summarize(emptyList())
        assertEquals(0f, load.currentCtlFitness, 0.001f)
        assertEquals(ReadinessZone.DETRAINING_LOW, load.readiness)

        // Kinematics
        assertEquals(100, KinematicDynamicsEngine.analyze(emptyList()).ecoSmoothnessScore)
        assertEquals(100, KinematicDynamicsEngine.analyze(single).ecoSmoothnessScore)

        // Carbon
        assertEquals(0.0, CarbonMobilityEngine.computeTrack(Double.NaN, TransportMode.DRIVING).emittedCo2Kg, 0.001)
        assertEquals(0f, CarbonMobilityEngine.summarizeLifetime(emptyList()).activeMobilitySharePct, 0.001f)

        // DBSCAN Hotspots
        assertTrue(SpatialDiscoveryEngine.discoverUnnamedHotspots(emptyList(), emptyList(), emptyList()).isEmpty())

        // Explorer Tiles
        val tiles = ExplorerTileEngine.compute(
            listOf(PointCoordProjection(1L, Double.NaN, Double.POSITIVE_INFINITY, 0f, 0.0, 1L))
        )
        assertEquals(0, tiles.totalTilesZ14)
        assertEquals(0, tiles.maxSquareSize)

        // Eddington
        assertEquals(0, EddingtonEngine.compute(emptyList(), UnitSystem.METRIC).eddingtonNumber)

        // Route similarity & AutoLap
        assertNull(RouteSimilarityEngine.findMatchedRoutes(dummyTrack, single, listOf(dummyTrack), emptyMap()))
        assertTrue(AutoLapEngine.detectLaps(emptyList()).laps.isEmpty())
        assertTrue(AutoLapEngine.detectLaps(single).laps.isEmpty())

        // RTS & Savitzky-Golay smoothing
        assertEquals(1, TrackSmoothingEngine.smoothRtsKalman(single).size)
        assertEquals(1, TrackSmoothingEngine.smoothTrackElevation(single).size)

        // GNSS Geometry, Audit & Gap repair
        assertFalse(GnssGeometryEngine.computeDop(emptyList()).isValid)
        assertEquals(0, GnssGeometryEngine.auditTrack(single).integrityScore)
        assertEquals(0, GnssGeometryEngine.repairSignalGaps(single).second)

        // Ghost route
        assertNull(GhostRouteEngine.evaluate(1L, "Empty", single, 56.95, 24.10, 0L))
        assertNull(GhostRouteEngine.evaluate(1L, "NaN", single + single, Double.NaN, 24.10, 0L))

        // Solar
        assertFalse(SolarCalculator.compute(Double.NaN, Double.NaN).isDaylight)

        // Temporal & Battery
        assertEquals(91, TemporalPatternEngine.analyze(emptyList()).calendar91Days.size)
        assertTrue(BatteryEfficiencyEngine.benchmarkProfiles(emptyList()).isEmpty())
    }

    @Test
    fun zeroDurationIdenticalPoints_doNotProduceNaNOrDivideByZero() {
        val ts = 1_700_000_000_000L
        val identical = List(10) {
            TrackPointEntity(
                trackId = 1L,
                timestampMs = ts,
                latitude = 56.95,
                longitude = 24.10,
                altitudeM = 20.0,
                speedMps = 0f,
                accuracyM = 0f
            )
        }
        val bio = BiomechanicsAnalyticsEngine.analyze(identical, TransportMode.RUNNING)
        assertTrue(bio.avgGradeAdjustedSpeedMps.isFinite())
        assertTrue(bio.metabolicEffortMultiplier.isFinite())

        val climbs = ClimbDetectionEngine.detectClimbs(identical)
        assertTrue(climbs.climbs.isEmpty())

        val efforts = BestEffortsEngine.analyzeTrack(identical)
        assertTrue(efforts.distanceEfforts.isEmpty())

        val kin = KinematicDynamicsEngine.analyze(identical)
        assertTrue(kin.positiveKineticEnergyMps2.isFinite())

        val rts = TrackSmoothingEngine.smoothRtsKalman(identical)
        assertEquals(10, rts.size)
        assertTrue(rts.all { it.latitude.isFinite() && it.longitude.isFinite() })

        val audit = GnssGeometryEngine.auditTrack(identical)
        assertTrue(audit.meanAccuracyM.isFinite() && audit.medianIntervalSec.isFinite())
    }
}
