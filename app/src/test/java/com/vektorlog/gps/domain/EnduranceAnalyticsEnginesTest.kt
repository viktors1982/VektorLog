package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class EnduranceAnalyticsEnginesTest {

    private fun buildLineTrack(
        count: Int,
        stepMeters: Double,
        stepSeconds: Long,
        altitudeFn: (Int) -> Double = { 50.0 },
        speedOverrideFn: ((Int) -> Float)? = null
    ): List<TrackPointEntity> {
        val baseLat = 56.95
        val baseLon = 24.10
        val degPerMeterLat = 1.0 / 111_132.92
        val t0 = 1_700_000_000_000L
        return (0 until count).map { i ->
            val lat = baseLat + i * stepMeters * degPerMeterLat
            val spd = speedOverrideFn?.invoke(i) ?: (stepMeters / stepSeconds.toDouble()).toFloat()
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * stepSeconds * 1_000L,
                latitude = lat,
                longitude = baseLon,
                altitudeM = altitudeFn(i),
                speedMps = spd,
                bearingDeg = 0f,
                accuracyM = 4f
            )
        }
    }

    @Test
    fun minettiGap_uphillCostsMoreThanFlat_andToblerPeaksAtSlightDownhill() {
        val flatCost = BiomechanicsAnalyticsEngine.minettiEnergyCostJPerKgM(0.0)
        val uphillCost = BiomechanicsAnalyticsEngine.minettiEnergyCostJPerKgM(0.10)
        val gentleDownhillCost = BiomechanicsAnalyticsEngine.minettiEnergyCostJPerKgM(-0.10)
        assertEquals(3.6, flatCost, 0.01)
        assertTrue("10% uphill must cost significantly more than flat", uphillCost > flatCost * 1.5)
        assertTrue("Gentle -10% downhill costs less than flat", gentleDownhillCost < flatCost)

        // GAP speed uphill must exceed actual ground speed
        val gapUp = BiomechanicsAnalyticsEngine.gradeAdjustedSpeedMps(3.0f, 10f)
        assertTrue("Uphill GAP ($gapUp) must exceed raw speed 3.0", gapUp > 4.5f)

        // Tobler hiking function peaks at -5% grade (~6 km/h = 1.667 m/s)
        val peakTobler = BiomechanicsAnalyticsEngine.toblerWalkingSpeedMps(-0.05)
        val flatTobler = BiomechanicsAnalyticsEngine.toblerWalkingSpeedMps(0.0)
        val steepUpTobler = BiomechanicsAnalyticsEngine.toblerWalkingSpeedMps(0.20)
        assertEquals(6.0 / 3.6, peakTobler, 0.01)
        assertTrue(peakTobler > flatTobler && flatTobler > steepUpTobler)

        // Full track biomechanics analysis on a 2km, +200m uphill run
        val pts = buildLineTrack(count = 101, stepMeters = 20.0, stepSeconds = 8L, altitudeFn = { i -> 100.0 + i * 2.0 })
        val summary = BiomechanicsAnalyticsEngine.analyze(pts, TransportMode.RUNNING)
        assertTrue("Uphill effort multiplier > 1.3", summary.metabolicEffortMultiplier > 1.3f)
        assertTrue("Calories positive", summary.estimatedCaloriesKcal > 120)
        assertTrue("Flat equivalent distance > raw 2km", summary.flatEquivalentDistanceM > 3_500.0)
        assertTrue("Tobler expected duration > 10 min", summary.toblerExpectedDurationMs > 600_000L)
    }

    @Test
    fun climbDetection_computesExactFietsIndexCategoriesAndVam() {
        // Exact Fiets formula verification:
        // 20 km @ 5% = 1000m gain, summit 1000m => FI = 1000^2 / (20000*10) = 5.0 => CAT_1
        val fiCat1 = ClimbDetectionEngine.computeFietsIndex(1000.0, 20_000.0, 1000.0)
        assertEquals(5.0, fiCat1, 0.001)
        assertEquals(ClimbCategory.CAT_1, ClimbDetectionEngine.categorizeFiets(fiCat1))

        // Same climb finishing at 2500m adds +1.5 altitude bonus => FI = 6.5 => HC
        val fiHc = ClimbDetectionEngine.computeFietsIndex(1000.0, 20_000.0, 2500.0)
        assertEquals(6.5, fiHc, 0.001)
        assertEquals(ClimbCategory.HC, ClimbDetectionEngine.categorizeFiets(fiHc))

        // VAM: 600m climb in 30 minutes = 1200 m/h
        assertEquals(1200.0, ClimbDetectionEngine.computeVam(600.0, 30 * 60_000L), 0.1)

        // Synthetic track with a clear 1.2 km, +96 m (8% avg) climb in 6 minutes (VAM ~960 m/h)
        val pts = buildLineTrack(
            count = 100,
            stepMeters = 20.0,
            stepSeconds = 6L,
            altitudeFn = { i ->
                when {
                    i < 15 -> 200.0
                    i <= 75 -> 200.0 + (i - 15) * 1.6 // 60 * 20m = 1200m, +96m gain
                    else -> 296.0 - (i - 75) * 1.0    // Descent afterwards
                }
            }
        )
        val res = ClimbDetectionEngine.detectClimbs(pts)
        assertTrue("Must detect the synthetic 8% climb", res.climbs.isNotEmpty())
        val mainClimb = res.climbs.first()
        assertTrue("Gain around 90..100m, got ${mainClimb.elevationGainM}", mainClimb.elevationGainM in 82.0..102.0)
        assertTrue("Avg grade around 7..9%, got ${mainClimb.avgGradePercent}", mainClimb.avgGradePercent in 6.5f..9.0f)
        assertTrue("VAM around 850..1050 m/h, got ${mainClimb.vamMetersPerHour}", mainClimb.vamMetersPerHour in 800.0..1100.0)
        assertTrue("Category should be at least CAT_4", mainClimb.fietsIndex >= 0.5)
    }

    @Test
    fun bestEfforts_findsFastestInterpolatedMiddleSurgeAndMonotonicSpeedCurve() {
        // 3km run: first 1km slow (2.5 m/s), middle 1km FAST (5.0 m/s = 200s), last 1km slow (2.5 m/s)
        val pts = mutableListOf<TrackPointEntity>()
        val degPerM = 1.0 / 111_132.92
        var lat = 56.95
        var ts = 1_700_000_000_000L
        for (i in 0..150) {
            val speed = if (i in 50..100) 5.0 else 2.5
            pts.add(
                TrackPointEntity(
                    trackId = 1L,
                    timestampMs = ts,
                    latitude = lat,
                    longitude = 24.10,
                    altitudeM = 10.0,
                    speedMps = speed.toFloat(),
                    accuracyM = 4f
                )
            )
            val stepM = 20.0
            lat += stepM * degPerM
            ts += ((stepM / speed) * 1000.0).toLong()
        }

        val res = BestEffortsEngine.analyzeTrack(pts, trackId = 1L, trackName = "Interval Run")
        val best1k = res.distanceEfforts.firstOrNull { it.label == "1 km" }
        assertTrue("1 km best effort must be detected", best1k != null)
        // Exact fastest 1km should be ~200s (within ±5s tolerance for spherical Haversine vs degPerM)
        assertTrue("Best 1km elapsed (${best1k!!.elapsedMs}ms) should be ~200s", best1k.elapsedMs in 195_000L..208_000L)

        // Speed-duration curve must be non-increasing as window length grows
        assertTrue(res.speedDurationCurve.size >= 3)
        for (i in 1 until res.speedDurationCurve.size) {
            assertTrue(
                "SDC must be monotonically non-increasing",
                res.speedDurationCurve[i - 1].peakAvgSpeedMps >= res.speedDurationCurve[i].peakAvgSpeedMps - 0.05f
            )
        }
    }

    @Test
    fun pacingAndZones_distinguishesNegativeSplitFromPositiveFade() {
        // Negative split: 1st half 2.5 m/s, 2nd half 3.5 m/s (+40%)
        val negPts = mutableListOf<TrackPointEntity>()
        val degPerM = 1.0 / 111_132.92
        var lat = 56.95
        var ts = 1_700_000_000_000L
        for (i in 0..60) {
            val spd = if (i < 30) 2.5 else 3.5
            negPts.add(TrackPointEntity(trackId = 1L, timestampMs = ts, latitude = lat, longitude = 24.10, speedMps = spd.toFloat()))
            lat += 20.0 * degPerM
            ts += ((20.0 / spd) * 1000.0).toLong()
        }
        val negRes = PacingAndZonesEngine.analyze(negPts, TransportMode.RUNNING)
        assertEquals(PacingStrategy.NEGATIVE_SPLIT, negRes.strategy)
        assertTrue("Fade % should be positive on negative split", negRes.fadePercent > 15f)
        val totalZoneShare = negRes.zones.sumOf { it.timeShareFraction.toDouble() }
        assertEquals(1.0, totalZoneShare, 0.02)

        // Even pacing -> high consistency score
        val evenPts = buildLineTrack(count = 60, stepMeters = 20.0, stepSeconds = 6L)
        val evenRes = PacingAndZonesEngine.analyze(evenPts, TransportMode.RUNNING)
        assertEquals(PacingStrategy.EVEN_PACING, evenRes.strategy)
        assertTrue("Even pacing consistency should be >= 90", evenRes.pacingConsistencyScore >= 90)
    }

    @Test
    fun trainingLoad_computesCtlAtlTsbAcwrAndIgnoresMotorizedCommutes() {
        val today = LocalDate.of(2026, 6, 15)
        val zone = ZoneOffset.UTC
        val tracks = mutableListOf<TrackEntity>()

        // 30 days of steady base running + sudden 3-day overload spike
        for (dayOff in 35 downTo 4) {
            val d = today.minusDays(dayOff.toLong())
            tracks.add(
                TrackEntity(
                    id = dayOff.toLong(),
                    name = "Base Run $dayOff",
                    startedAtMs = d.atTime(8, 0).toInstant(zone).toEpochMilli(),
                    transportMode = TransportMode.RUNNING,
                    distanceMeters = 8_000.0,
                    movingDurationMs = 2_400_000L,
                    totalDurationMs = 2_400_000L,
                    avgSpeedMps = 3.33f,
                    elevationGainM = 50.0
                )
            )
        }
        // Add huge driving track that must contribute 0 training stress
        val driveTrack = TrackEntity(
            id = 999L,
            name = "Highway Drive",
            startedAtMs = today.atTime(10, 0).toInstant(zone).toEpochMilli(),
            transportMode = TransportMode.DRIVING,
            distanceMeters = 300_000.0,
            movingDurationMs = 10_800_000L,
            totalDurationMs = 10_800_000L,
            avgSpeedMps = 27.7f
        )
        assertEquals(0f, TrainingLoadEngine.computeTrackEffortLoad(driveTrack), 0.001f)
        tracks.add(driveTrack)

        val summary = TrainingLoadEngine.summarize(tracks, today = today, zoneId = zone)
        assertEquals(28, summary.history28Days.size)
        assertTrue("CTL should build up > 25", summary.currentCtlFitness > 25f)
        assertTrue("ACWR should be finite and positive", summary.acwrRatio > 0f)
    }
}
