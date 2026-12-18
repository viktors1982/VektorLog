package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset

class SolarTemporalBatteryAndExportV2Test {

    @Test
    fun solarCalculator_computesAccurateDaylightForRigaSummerVsWinterAndPolarRegion() {
        // Riga (56.95°N, 24.11°E) Summer Solstice noon UTC
        val summerNoon = LocalDate.of(2026, 6, 21).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val summer = SolarCalculator.compute(56.9496, 24.1052, summerNoon, ZoneOffset.UTC)
        assertTrue(summer.isDaylight)
        assertNotNull(summer.sunriseEpochMs)
        assertNotNull(summer.sunsetEpochMs)
        val summerDaylightHours = (summer.sunsetEpochMs!! - summer.sunriseEpochMs!!) / 3_600_000.0
        assertTrue("Riga summer solstice daylight ~17-18h, got $summerDaylightHours", summerDaylightHours in 16.5..18.5)

        // Riga Winter Solstice noon UTC
        val winterNoon = LocalDate.of(2026, 12, 21).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val winter = SolarCalculator.compute(56.9496, 24.1052, winterNoon, ZoneOffset.UTC)
        val winterDaylightHours = (winter.sunsetEpochMs!! - winter.sunriseEpochMs!!) / 3_600_000.0
        assertTrue("Riga winter solstice daylight ~6-7h, got $winterDaylightHours", winterDaylightHours in 5.5..7.5)

        // Svalbard (78.22°N) in mid-June -> Polar Day (Midnight Sun)
        val polarSummer = SolarCalculator.compute(78.22, 15.63, summerNoon, ZoneOffset.UTC)
        assertTrue(polarSummer.isPolarDay)
        assertTrue(polarSummer.isDaylight)

        // Svalbard in mid-December -> Polar Night
        val polarWinter = SolarCalculator.compute(78.22, 15.63, winterNoon, ZoneOffset.UTC)
        assertTrue(polarWinter.isPolarNight)
        assertFalse(polarWinter.isDaylight)
    }

    @Test
    fun temporalPatternEngine_builds91DayCalendarAndPeakHourHistogram() {
        val today = LocalDate.of(2026, 7, 10)
        val zone = ZoneOffset.UTC
        val tracks = listOf(
            TrackEntity(id = 1, name = "M1", startedAtMs = today.atTime(7, 30).toInstant(zone).toEpochMilli(), distanceMeters = 10_000.0),
            TrackEntity(id = 2, name = "M2", startedAtMs = today.minusDays(1).atTime(7, 15).toInstant(zone).toEpochMilli(), distanceMeters = 5_000.0),
            TrackEntity(id = 3, name = "M3", startedAtMs = today.minusDays(7).atTime(18, 0).toInstant(zone).toEpochMilli(), distanceMeters = 2_000.0)
        )
        val res = TemporalPatternEngine.analyze(tracks, today = today, zoneId = zone)
        assertEquals(91, res.calendar91Days.size)
        assertEquals(3, res.activeDaysIn91)
        assertEquals(7, res.peakHourOfDay)
        assertEquals(24, res.hourlyActivityCounts.size)
        assertEquals(2, res.hourlyActivityCounts[7])
        assertEquals(today.dayOfWeek, res.mostActiveWeekday)
    }

    @Test
    fun batteryEfficiencyEngine_forecastsRemainingRuntimeAndBenchmarksProfiles() {
        // Observed 10% burn in 2 hours -> 5%/h; at 60% battery with 10% stop guard -> 50 / 5 = 10h left
        val live = BatteryEfficiencyEngine.forecastLive(
            batteryStartPct = 70,
            batteryCurrentPct = 60,
            elapsedMs = 2 * 3_600_000L,
            profileName = "BALANCED_SMART",
            stopThresholdPct = 10
        )
        assertEquals(5.0f, live.burnRatePctPerHour!!, 0.05f)
        assertEquals(10.0f, live.estimatedRemainingHours!!, 0.1f)

        val tracks = listOf(
            TrackEntity(id = 1, name = "Ultra", startedAtMs = 1L, profileName = "ULTRA_PRECISION", totalDurationMs = 3_600_000L, batteryStartPct = 90, batteryEndPct = 80),
            TrackEntity(id = 2, name = "Saver", startedAtMs = 2L, profileName = "BATTERY_SAVER", totalDurationMs = 3_600_000L, batteryStartPct = 90, batteryEndPct = 87)
        )
        val bench = BatteryEfficiencyEngine.benchmarkProfiles(tracks)
        assertEquals(2, bench.size)
        assertEquals("BATTERY_SAVER", bench.first().profileName) // Most efficient first
        assertEquals(3.0f, bench.first().avgDrainPctPerHour, 0.1f)
    }

    @Test
    fun tcxNmeaAndAnalyticsReport_exportRedactsPrivacyZonesAndRoundTripsCleanly() {
        val homeZone = SavedPlaceEntity(
            id = 1L,
            name = "Home",
            category = PlaceCategory.HOME,
            latitude = 56.9500,
            longitude = 24.1000,
            radiusMeters = 150f,
            isPrivacyZone = true,
            createdAtMs = 1_700_000_000_000L
        )
        val t0 = 1_700_000_000_000L
        val pts = listOf(
            // Inside Home Privacy Zone -> MUST BE REDACTED!
            TrackPointEntity(trackId = 1L, timestampMs = t0, latitude = 56.9500, longitude = 24.1000, altitudeM = 12.0, speedMps = 3.0f, satellitesUsed = 12),
            // Outside Privacy Zone -> MUST BE KEPT!
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 60_000L, latitude = 56.9550, longitude = 24.1100, altitudeM = 18.0, speedMps = 3.5f, satellitesUsed = 14),
            TrackPointEntity(trackId = 1L, timestampMs = t0 + 120_000L, latitude = 56.9600, longitude = 24.1200, altitudeM = 24.0, speedMps = 3.8f, satellitesUsed = 13)
        )
        val track = TrackEntity(
            id = 1L,
            name = "Morning Run",
            startedAtMs = t0,
            endedAtMs = t0 + 120_000L,
            transportMode = TransportMode.RUNNING,
            distanceMeters = 1_500.0,
            totalDurationMs = 120_000L,
            movingDurationMs = 120_000L,
            avgSpeedMps = 3.5f,
            maxSpeedMps = 3.8f
        )

        // 1. TCX Export + Privacy Redaction + Import Round-Trip
        val tcx = TrackExporter.exportTcx(track, pts, listOf(homeZone), redactPrivacyZones = true)
        assertEquals(1, tcx.redactedPoints)
        assertTrue(tcx.fileName.endsWith(".tcx"))
        assertFalse("Private home coordinate must not appear in TCX", tcx.content.contains("56.9500000"))
        val tcxImported = TrackImporter.importAuto(tcx.content, "Fallback")
        assertEquals("TCX", tcxImported.sourceFormat)
        assertEquals(1, tcxImported.tracks.size)
        assertEquals(2, tcxImported.tracks.first().points.size)
        assertEquals(TransportMode.RUNNING, tcxImported.tracks.first().track.transportMode)

        // 2. NMEA 0183 Export + Checksum Verification + Privacy Redaction + Import Round-Trip
        val nmea = TrackExporter.exportNmea0183(track, pts, listOf(homeZone), redactPrivacyZones = true)
        assertEquals(1, nmea.redactedPoints)
        val lines = nmea.content.lines().filter { it.startsWith("$") }
        assertEquals("2 kept points x 2 sentences (RMC + GGA)", 4, lines.size)
        for (line in lines) {
            val body = line.substring(1).substringBefore('*')
            val checksum = line.substringAfter('*')
            assertEquals("NMEA XOR checksum must match for $line", TrackExporter.nmeaChecksum(body), checksum)
        }
        val nmeaImported = TrackImporter.importAuto(nmea.content, "NMEA Track")
        assertEquals("NMEA", nmeaImported.sourceFormat)
        assertEquals(1, nmeaImported.tracks.size)
        assertEquals(2, nmeaImported.tracks.first().points.size)
        assertEquals(56.9550, nmeaImported.tracks.first().points.first().latitude, 0.0005)

        // 3. Markdown Analytics Report Export
        val report = TrackExporter.exportAnalyticsReport(track, pts, listOf(homeZone), redactPrivacyZones = true)
        assertEquals(1, report.redactedPoints)
        assertTrue(report.content.contains("# VektorLog Super-Analytics Report: Morning Run"))
        assertTrue(report.content.contains("GNSS Integrity Audit"))
        assertTrue(report.content.contains("Privacy Zones Protected"))
    }
}
