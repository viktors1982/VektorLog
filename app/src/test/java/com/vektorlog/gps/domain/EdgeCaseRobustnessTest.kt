package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeCaseRobustnessTest {

    @Test
    fun importer_handlesEmptyGarbageAndMalformedInputsWithoutCrashing() {
        assertEquals("EMPTY", TrackImporter.importAuto("   ").sourceFormat)
        assertEquals("UNKNOWN", TrackImporter.importAuto("not xml or json at all").sourceFormat)
        assertEquals("JSON_ERROR", TrackImporter.importAuto("{broken json").sourceFormat)
        assertEquals("JSON_UNKNOWN", TrackImporter.importAuto("""{"hello":"world"}""").sourceFormat)
        assertTrue(TrackImporter.importAuto("<gpx></gpx>").tracks.isEmpty())
        assertTrue(TrackImporter.importAuto("<kml></kml>").tracks.isEmpty())
    }

    @Test
    fun singlePointAndEmptyTracks_areSafeAcrossAnalyticsEditorAndTimeline() {
        val single = listOf(
            TrackPointEntity(trackId = 1L, timestampMs = 1000L, latitude = 56.95, longitude = 24.10)
        )
        assertEquals(0.0, TrackAnalyticsEngine.analyzeTrack(null, emptyList()).distanceMeters, 1e-6)
        assertEquals(0.0, TrackAnalyticsEngine.analyzeTrack(null, single).distanceMeters, 1e-6)
        assertEquals(1, TrackEditorEngine.simplifyDouglasPeucker(single, 5.0).size)
        assertEquals(1, TrackEditorEngine.removeOutliers(single).size)
        assertNull(TrackEditorEngine.split(single, 0))
        assertEquals(1, TimelineSegmentationEngine.segment(single, emptyList()).size)
        assertTrue(TimelineSegmentationEngine.segment(emptyList(), emptyList()).isEmpty())

        val recomputed = TrackEditorEngine.recomputeTrackMetadata(
            TrackEntity(id = 1L, name = "Empty", startedAtMs = 1000L),
            emptyList()
        )
        assertEquals(0, recomputed.pointCount)
    }

    @Test
    fun polarAndAntimeridianClampingAndFormatEdgeCases() {
        val northPole = GeoMath.latLonToNormalized(90.0, 180.0)
        assertTrue(northPole.x in 0.0..1.0 && northPole.y in 0.0..1.0)
        val southPole = GeoMath.latLonToNormalized(-90.0, -180.0)
        assertTrue(southPole.x in 0.0..1.0 && southPole.y in 0.0..1.0)

        assertEquals("--:--", FormatUtils.formatPace(0f, UnitSystem.METRIC))
        assertEquals("--:--", FormatUtils.formatPace(Float.NaN, UnitSystem.IMPERIAL))
        assertEquals("0 m", FormatUtils.formatDistance(-5.0, UnitSystem.METRIC))
        assertEquals("—", FormatUtils.formatAltitude(Double.NaN, UnitSystem.METRIC))
        assertEquals("1.00 mi", FormatUtils.formatDistance(1609.344, UnitSystem.IMPERIAL))
        assertEquals("1.00 nm", FormatUtils.formatDistance(1852.0, UnitSystem.NAUTICAL))
    }
}
