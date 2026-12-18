package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackEditorEngineTest {

    @Test
    fun douglasPeucker_reducesCollinearPointsWhilePreservingCorner() {
        // Straight East segment of 10 points, then sharp North corner of 10 points
        val pts = mutableListOf<TrackPointEntity>()
        var ts = 1000L
        for (i in 0..10) {
            pts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = 56.9500, longitude = 24.1000 + i * 0.001))
            ts += 1000L
        }
        for (j in 1..10) {
            pts.add(TrackPointEntity(trackId = 1, timestampMs = ts, latitude = 56.9500 + j * 0.001, longitude = 24.1100))
            ts += 1000L
        }

        val simplified = TrackEditorEngine.simplifyDouglasPeucker(pts, toleranceMeters = 5.0)
        // Only 3 vertices should remain: start, corner, end!
        assertEquals(3, simplified.size)
        assertEquals(56.9500, simplified[1].latitude, 1e-6)
        assertEquals(24.1100, simplified[1].longitude, 1e-6)
    }

    @Test
    fun removeOutliers_stripsTeleportSpikeAndPoorAccuracy() {
        val pts = listOf(
            TrackPointEntity(trackId = 1, timestampMs = 1000L, latitude = 56.9500, longitude = 24.1000, accuracyM = 5f),
            TrackPointEntity(trackId = 1, timestampMs = 2000L, latitude = 56.9501, longitude = 24.1000, accuracyM = 5f),
            TrackPointEntity(trackId = 1, timestampMs = 3000L, latitude = 58.5000, longitude = 24.1000, accuracyM = 5f), // teleport glitch!
            TrackPointEntity(trackId = 1, timestampMs = 4000L, latitude = 56.9502, longitude = 24.1000, accuracyM = 200f), // terrible accuracy!
            TrackPointEntity(trackId = 1, timestampMs = 5000L, latitude = 56.9503, longitude = 24.1000, accuracyM = 5f)
        )
        val cleaned = TrackEditorEngine.removeOutliers(pts, maxSpeedMps = 80f, maxAccuracyMeters = 50f)
        assertEquals(3, cleaned.size)
        assertTrue(cleaned.none { it.latitude > 57.0 })
    }

    @Test
    fun splitAndMerge_preserveAllTrackPointsChronologically() {
        val pts = (0..9).map { i ->
            TrackPointEntity(trackId = 1, timestampMs = (i + 1) * 1000L, latitude = 56.95 + i * 0.0005, longitude = 24.10)
        }
        val split = TrackEditorEngine.split(pts, 5)
        assertNotNull(split)
        val (first, second) = split!!
        assertEquals(6, first.size)
        assertEquals(5, second.size)

        val merged = TrackEditorEngine.mergePoints(listOf(second, first), targetTrackId = 99L)
        assertTrue(merged.all { it.trackId == 99L })
        assertEquals(1000L, merged.first().timestampMs)
        assertEquals(10000L, merged.last().timestampMs)
    }
}
