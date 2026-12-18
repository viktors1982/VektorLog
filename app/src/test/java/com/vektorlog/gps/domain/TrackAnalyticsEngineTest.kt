package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class TrackAnalyticsEngineTest {

    @Test
    fun analyzeTrack_computesSplitsMovingTimeAndBatteryDrain() {
        // Build ~2.2 km straight north track (~0.02 deg latitude) over 10 minutes
        val t0 = 1_700_000_000_000L
        val pts = (0..20).map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 30_000L,
                latitude = 56.9500 + i * 0.001, // ~111m per step -> 2220m total
                longitude = 24.1052,
                altitudeM = 10.0 + i * 2.0,     // steady climb +40m
                speedMps = 3.7f,
                batteryPercent = 90 - (i / 5)
            )
        }
        val track = TrackEntity(
            id = 1L,
            name = "Morning Run",
            startedAtMs = t0,
            batteryStartPct = 90,
            batteryEndPct = 86
        )

        val stats = TrackAnalyticsEngine.analyzeTrack(track, pts, UnitSystem.METRIC)
        assertTrue("Expected ~2.2km, got ${stats.distanceMeters}", stats.distanceMeters in 2100.0..2350.0)
        assertEquals(3, stats.splits.size) // 2 full 1km splits + 1 partial (>100m)
        assertEquals(4, stats.batteryDrainedPct)
        assertTrue(stats.elevationGainM > 35.0)
        assertEquals(600_000L, stats.totalDurationMs)
    }

    @Test
    fun summarizeLifetime_calculatesStreaks7DayBarsAndModes() {
        val today = LocalDate.of(2026, 12, 18)
        fun epoch(d: LocalDate): Long = d.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val tracks = listOf(
            TrackEntity(id = 1, name = "A", startedAtMs = epoch(today), distanceMeters = 5000.0, maxSpeedMps = 5f, transportMode = TransportMode.WALKING),
            TrackEntity(id = 2, name = "B", startedAtMs = epoch(today.minusDays(1)), distanceMeters = 25000.0, maxSpeedMps = 22f, transportMode = TransportMode.DRIVING),
            TrackEntity(id = 3, name = "C", startedAtMs = epoch(today.minusDays(2)), distanceMeters = 10000.0, maxSpeedMps = 8f, transportMode = TransportMode.CYCLING)
        )

        val summary = TrackAnalyticsEngine.summarizeLifetime(tracks, today = today, zoneId = ZoneOffset.UTC)
        assertEquals(3, summary.totalTracks)
        assertEquals(40_000.0, summary.totalDistanceMeters, 1e-3)
        assertEquals(3, summary.currentStreakDays)
        assertEquals(3, summary.longestStreakDays)
        assertEquals(7, summary.last7Days.size)
        assertEquals("B", summary.longestTrackName)
        assertEquals(TransportMode.DRIVING, summary.modeBreakdown.first().mode)
    }
}
