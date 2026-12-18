package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ExportPayload(
    val fileName: String,
    val mimeType: String,
    val content: String,
    val redactedPoints: Int = 0,
    val redactedWaypoints: Int = 0
)

/**
 * Multi-format streaming exporter supporting GPX 1.1, KML 2.2, GeoJSON (RFC 7946),
 * raw telemetry CSV, and VektorLog Full JSON Archive — all with integrated Privacy Zone redaction.
 */
object TrackExporter {

    private val isoFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun exportGpx(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, waypoints, places, effOpts)
        val redacted = RedactionResult(obf.points, obf.waypoints, obf.totalRemovedPoints, obf.totalRemovedWaypoints)
        val metaTimeMs = if (effOpts.stripTimestamps) GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS else track.startedAtMs
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        val sb = StringBuilder(redacted.points.size * 140 + 512)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine(
            """<gpx version="1.1" creator="VektorLog Android" xmlns="http://www.topografix.com/GPX/1/1" xmlns:vektor="https://vektorlog.app/ns/1">"""
        )
        sb.appendLine("  <metadata>")
        sb.appendLine("    <name>${escapeXml(exportName)}</name>")
        if (track.notes.isNotBlank()) {
            sb.appendLine("    <desc>${escapeXml(track.notes)}</desc>")
        }
        sb.appendLine("    <time>${formatIso(metaTimeMs)}</time>")
        sb.appendLine("  </metadata>")

        for (wpt in redacted.waypoints) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    """  <wpt lat="%.7f" lon="%.7f">""",
                    wpt.latitude, wpt.longitude
                )
            )
            sb.appendLine(String.format(Locale.US, "    <ele>%.2f</ele>", wpt.altitudeM))
            sb.appendLine("    <time>${formatIso(wpt.timestampMs)}</time>")
            sb.appendLine("    <name>${escapeXml(wpt.title)}</name>")
            if (wpt.note.isNotBlank()) {
                sb.appendLine("    <desc>${escapeXml(wpt.note)}</desc>")
            }
            sb.appendLine("    <type>${escapeXml(wpt.category.name)}</type>")
            sb.appendLine("  </wpt>")
        }

        sb.appendLine("  <trk>")
        sb.appendLine("    <name>${escapeXml(exportName)}</name>")
        sb.appendLine("    <type>${escapeXml(track.transportMode.name)}</type>")
        sb.appendLine("    <trkseg>")
        for (pt in redacted.points) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    """      <trkpt lat="%.7f" lon="%.7f">""",
                    pt.latitude, pt.longitude
                )
            )
            sb.appendLine(String.format(Locale.US, "        <ele>%.2f</ele>", pt.altitudeM))
            sb.appendLine("        <time>${formatIso(pt.timestampMs)}</time>")
            sb.appendLine("        <extensions>")
            sb.appendLine(String.format(Locale.US, "          <vektor:speed>%.3f</vektor:speed>", pt.speedMps))
            sb.appendLine(String.format(Locale.US, "          <vektor:bearing>%.1f</vektor:bearing>", pt.bearingDeg))
            sb.appendLine(String.format(Locale.US, "          <vektor:accuracy>%.2f</vektor:accuracy>", pt.accuracyM))
            sb.appendLine(String.format(Locale.US, "          <vektor:grade>%.2f</vektor:grade>", pt.gradePercent))
            sb.appendLine("          <vektor:mode>${pt.transportMode.name}</vektor:mode>")
            sb.appendLine("        </extensions>")
            sb.appendLine("      </trkpt>")
        }
        sb.appendLine("    </trkseg>")
        sb.appendLine("  </trk>")
        sb.appendLine("</gpx>")

        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.gpx",
            mimeType = "application/gpx+xml",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount,
            redactedWaypoints = redacted.redactedWaypointCount
        )
    }

    fun exportKml(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, waypoints, places, effOpts)
        val redacted = RedactionResult(obf.points, obf.waypoints, obf.totalRemovedPoints, obf.totalRemovedWaypoints)
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        val sb = StringBuilder(redacted.points.size * 40 + 1024)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<kml xmlns="http://www.opengis.net/kml/2.2">""")
        sb.appendLine("  <Document>")
        sb.appendLine("    <name>${escapeXml(exportName)}</name>")
        sb.appendLine("    <description>${escapeXml(track.notes)}</description>")
        sb.appendLine("""    <Style id="vektorLine"><LineStyle><color>ffffe500</color><width>4</width></LineStyle></Style>""")

        for (wpt in redacted.waypoints) {
            sb.appendLine("    <Placemark>")
            sb.appendLine("      <name>${escapeXml(wpt.title)}</name>")
            if (wpt.note.isNotBlank()) {
                sb.appendLine("      <description>${escapeXml(wpt.note)}</description>")
            }
            sb.appendLine(
                String.format(
                    Locale.US,
                    "      <Point><coordinates>%.7f,%.7f,%.2f</coordinates></Point>",
                    wpt.longitude, wpt.latitude, wpt.altitudeM
                )
            )
            sb.appendLine("    </Placemark>")
        }

        sb.appendLine("    <Placemark>")
        sb.appendLine("      <name>${escapeXml(exportName)}</name>")
        sb.appendLine("      <styleUrl>#vektorLine</styleUrl>")
        sb.appendLine("      <LineString>")
        sb.appendLine("        <tessellate>1</tessellate>")
        sb.appendLine("        <altitudeMode>clampToGround</altitudeMode>")
        sb.append("        <coordinates>")
        for (i in redacted.points.indices) {
            val pt = redacted.points[i]
            if (i > 0) sb.append(' ')
            sb.append(String.format(Locale.US, "%.7f,%.7f,%.2f", pt.longitude, pt.latitude, pt.altitudeM))
        }
        sb.appendLine("</coordinates>")
        sb.appendLine("      </LineString>")
        sb.appendLine("    </Placemark>")
        sb.appendLine("  </Document>")
        sb.appendLine("</kml>")

        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.kml",
            mimeType = "application/vnd.google-earth.kml+xml",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount,
            redactedWaypoints = redacted.redactedWaypointCount
        )
    }

    fun exportGeoJson(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, waypoints, places, effOpts)
        val redacted = RedactionResult(obf.points, obf.waypoints, obf.totalRemovedPoints, obf.totalRemovedWaypoints)
        val metaTimeMs = if (effOpts.stripTimestamps) GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS else track.startedAtMs
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        val exportedDistanceM = if (obf.totalRemovedPoints > 0) {
            var sum = 0.0
            for (i in 1 until redacted.points.size) {
                sum += GeoMath.distanceMeters(
                    redacted.points[i - 1].latitude, redacted.points[i - 1].longitude,
                    redacted.points[i].latitude, redacted.points[i].longitude
                )
            }
            sum
        } else {
            track.distanceMeters
        }
        val features = JSONArray()

        val coords = JSONArray()
        val times = JSONArray()
        val speeds = JSONArray()
        for (pt in redacted.points) {
            coords.put(
                JSONArray()
                    .put(pt.longitude)
                    .put(pt.latitude)
                    .put(pt.altitudeM)
            )
            times.put(pt.timestampMs)
            speeds.put(pt.speedMps.toDouble())
        }
        val trackFeature = JSONObject()
            .put("type", "Feature")
            .put(
                "properties",
                JSONObject()
                    .put("name", exportName)
                    .put("notes", track.notes)
                    .put("transportMode", track.transportMode.name)
                    .put("distanceMeters", exportedDistanceM)
                    .put("startedAt", formatIso(metaTimeMs))
                    .put("timestampsMs", times)
                    .put("speedsMps", speeds)
            )
            .put(
                "geometry",
                JSONObject()
                    .put("type", "LineString")
                    .put("coordinates", coords)
            )
        features.put(trackFeature)

        for (wpt in redacted.waypoints) {
            features.put(
                JSONObject()
                    .put("type", "Feature")
                    .put(
                        "properties",
                        JSONObject()
                            .put("title", wpt.title)
                            .put("note", wpt.note)
                            .put("category", wpt.category.name)
                            .put("timestamp", formatIso(wpt.timestampMs))
                    )
                    .put(
                        "geometry",
                        JSONObject()
                            .put("type", "Point")
                            .put(
                                "coordinates",
                                JSONArray().put(wpt.longitude).put(wpt.latitude).put(wpt.altitudeM)
                            )
                    )
            )
        }

        val root = JSONObject()
            .put("type", "FeatureCollection")
            .put("features", features)

        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.geojson",
            mimeType = "application/geo+json",
            content = root.toString(2),
            redactedPoints = redacted.redactedPointCount,
            redactedWaypoints = redacted.redactedWaypointCount
        )
    }

    fun exportCsv(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, emptyList(), places, effOpts)
        val redacted = RedactionResult(obf.points, emptyList(), obf.totalRemovedPoints, 0)
        val sb = StringBuilder(redacted.points.size * 90 + 160)
        sb.appendLine("timestamp_ms,iso_utc,latitude,longitude,altitude_m,baro_altitude_m,speed_mps,bearing_deg,accuracy_m,satellites,grade_pct,mode,battery_pct")
        for (pt in redacted.points) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    "%d,%s,%.7f,%.7f,%.2f,%s,%.3f,%.1f,%.2f,%d,%.2f,%s,%s",
                    pt.timestampMs,
                    formatIso(pt.timestampMs),
                    pt.latitude,
                    pt.longitude,
                    pt.altitudeM,
                    pt.barometricAltitudeM?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    pt.speedMps,
                    pt.bearingDeg,
                    pt.accuracyM,
                    pt.satellitesUsed,
                    pt.gradePercent,
                    pt.transportMode.name,
                    pt.batteryPercent?.toString() ?: ""
                )
            )
        }
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.csv",
            mimeType = "text/csv",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount
        )
    }

    /**
     * Exports a Garmin Training Center XML (TCX) file compatible with Garmin Connect,
     * Runalyze, Intervals.icu, and Strava — respecting Privacy Zone redaction.
     */
    fun exportTcx(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, emptyList(), places, effOpts)
        val redacted = RedactionResult(obf.points, emptyList(), obf.totalRemovedPoints, 0)
        val sport = when (track.transportMode) {
            com.vektorlog.gps.data.model.TransportMode.RUNNING -> "Running"
            com.vektorlog.gps.data.model.TransportMode.CYCLING -> "Biking"
            else -> "Other"
        }
        val pts = redacted.points
        val cumDists = DoubleArray(pts.size)
        var lapMaxSpeed = 0f
        for (i in pts.indices) {
            val sp = pts[i].speedMps
            if (sp.isFinite() && sp > lapMaxSpeed) lapMaxSpeed = sp
            if (i > 0) {
                cumDists[i] = cumDists[i - 1] + GeoMath.distanceMeters(
                    pts[i - 1].latitude, pts[i - 1].longitude, pts[i].latitude, pts[i].longitude
                )
            }
        }
        val lapDistM = if (pts.isNotEmpty()) cumDists.last() else 0.0
        val lapTotalSec = if (pts.size >= 2) {
            ((pts.last().timestampMs - pts.first().timestampMs) / 1000.0).coerceAtLeast(1.0)
        } else if (pts.isEmpty()) {
            0.0
        } else {
            1.0
        }
        val bio = BiomechanicsAnalyticsEngine.analyze(pts, track.transportMode)
        val startIso = formatIso(
            if (effOpts.stripTimestamps) GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS
            else (pts.firstOrNull()?.timestampMs ?: track.startedAtMs)
        )

        val sb = StringBuilder(pts.size * 160 + 768)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine(
            """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2">"""
        )
        sb.appendLine("  <Activities>")
        sb.appendLine("""    <Activity Sport="$sport">""")
        sb.appendLine("      <Id>$startIso</Id>")
        sb.appendLine("""      <Lap StartTime="$startIso">""")
        sb.appendLine(String.format(Locale.US, "        <TotalTimeSeconds>%.1f</TotalTimeSeconds>", lapTotalSec))
        sb.appendLine(String.format(Locale.US, "        <DistanceMeters>%.2f</DistanceMeters>", lapDistM))
        sb.appendLine(String.format(Locale.US, "        <MaximumSpeed>%.3f</MaximumSpeed>", lapMaxSpeed))
        sb.appendLine("        <Calories>${bio.estimatedCaloriesKcal}</Calories>")
        sb.appendLine("        <Intensity>Active</Intensity>")
        sb.appendLine("        <TriggerMethod>Manual</TriggerMethod>")
        sb.appendLine("        <Track>")

        for (i in pts.indices) {
            val pt = pts[i]
            val cumDist = cumDists[i]
            sb.appendLine("          <Trackpoint>")
            sb.appendLine("            <Time>${formatIso(pt.timestampMs)}</Time>")
            sb.appendLine("            <Position>")
            sb.appendLine(String.format(Locale.US, "              <LatitudeDegrees>%.7f</LatitudeDegrees>", pt.latitude))
            sb.appendLine(String.format(Locale.US, "              <LongitudeDegrees>%.7f</LongitudeDegrees>", pt.longitude))
            sb.appendLine("            </Position>")
            sb.appendLine(String.format(Locale.US, "            <AltitudeMeters>%.2f</AltitudeMeters>", pt.altitudeM))
            sb.appendLine(String.format(Locale.US, "            <DistanceMeters>%.2f</DistanceMeters>", cumDist))
            sb.appendLine("          </Trackpoint>")
        }

        sb.appendLine("        </Track>")
        sb.appendLine("      </Lap>")
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        sb.appendLine("      <Notes>${escapeXml(exportName)}</Notes>")
        sb.appendLine("    </Activity>")
        sb.appendLine("  </Activities>")
        sb.appendLine("</TrainingCenterDatabase>")

        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.tcx",
            mimeType = "application/vnd.garmin.tcx+xml",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount
        )
    }

    /**
     * Exports standard NMEA 0183 sentences ($GPRMC + $GPGGA) with valid XOR *CS checksums
     * for marine plotters, GIS software, dashcams, and GNSS replay tools.
     */
    fun exportNmea0183(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, emptyList(), places, effOpts)
        val redacted = RedactionResult(obf.points, emptyList(), obf.totalRemovedPoints, 0)
        val sb = StringBuilder(redacted.points.size * 150 + 128)
        for (pt in redacted.points) {
            val zdt = Instant.ofEpochMilli(pt.timestampMs).atZone(ZoneOffset.UTC)
            val centis = (zdt.nano / 10_000_000).coerceIn(0, 99)
            val timeStr = String.format(Locale.US, "%02d%02d%02d.%02d", zdt.hour, zdt.minute, zdt.second, centis)
            val dateStr = String.format(Locale.US, "%02d%02d%02d", zdt.dayOfMonth, zdt.monthValue, zdt.year % 100)
            val (latDmm, latHem) = toNmeaCoord(pt.latitude, isLat = true)
            val (lonDmm, lonHem) = toNmeaCoord(pt.longitude, isLat = false)
            val speedKnots = (pt.speedMps * 1.943844f).coerceAtLeast(0f)
            val course = ((pt.bearingDeg % 360f) + 360f) % 360f
            val sats = pt.satellitesUsed.coerceIn(0, 99)
            val hdopApprox = (pt.accuracyM / 4.5f).coerceIn(0.6f, 25f)

            val rmcBody = String.format(
                Locale.US,
                "GPRMC,%s,A,%s,%s,%s,%s,%.2f,%.1f,%s,,,A",
                timeStr, latDmm, latHem, lonDmm, lonHem, speedKnots, course, dateStr
            )
            sb.appendLine("$${rmcBody}*${nmeaChecksum(rmcBody)}")

            val ggaBody = String.format(
                Locale.US,
                "GPGGA,%s,%s,%s,%s,%s,1,%02d,%.1f,%.1f,M,0.0,M,,",
                timeStr, latDmm, latHem, lonDmm, lonHem, sats, hdopApprox, pt.altitudeM
            )
            sb.appendLine("$${ggaBody}*${nmeaChecksum(ggaBody)}")
        }
        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}.nmea",
            mimeType = "text/plain",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount
        )
    }

    /**
     * Generates a comprehensive Markdown Super-Analytics Report covering biomechanics (GAP/kcal),
     * Fiets climbs & VAM, Best Efforts, Pacing zones, Kinematics/Eco-Score, CO2e, and GNSS Audit.
     */
    fun exportAnalyticsReport(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = true,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacyZones)
        val obf = GeoPrivacyObfuscator.obfuscate(points, emptyList(), places, effOpts)
        val redacted = RedactionResult(obf.points, emptyList(), obf.totalRemovedPoints, 0)
        val pts = redacted.points
        val metaTimeMs = if (effOpts.stripTimestamps) GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS else track.startedAtMs
        val basic = TrackAnalyticsEngine.analyzeTrack(track, pts)
        val bio = BiomechanicsAnalyticsEngine.analyze(pts, track.transportMode)
        val climbs = ClimbDetectionEngine.detectClimbs(pts)
        val efforts = BestEffortsEngine.analyzeTrack(pts, track.id, track.name)
        val pacing = PacingAndZonesEngine.analyze(pts, track.transportMode, basic.splits)
        val dyn = KinematicDynamicsEngine.analyze(pts)
        val carbon = CarbonMobilityEngine.computeTrack(basic.distanceMeters, track.transportMode)
        val audit = GnssGeometryEngine.auditTrack(pts)
        val secAudit = GnssSecuritySentinel.auditTrackSecurity(pts)
        val proof = TrackIntegrityEngine.computeProof(track, pts)
        val power = PowerPhysicsEngine.analyzeTrack(pts, track.transportMode)
        val geom = RouteGeometryEngine.analyze(pts)
        val stops = StopDelayAnalyticsEngine.analyze(pts, track.transportMode)
        val cs = CriticalSpeedEngine.analyzeTrack(pts)
        val racePred = RacePredictorEngine.analyzeTrack(pts, track.transportMode)
        val altPhys = AltitudePhysiologyEngine.evaluate(basic.maxAltitudeM)

        val exportName = GeoPrivacyObfuscator.sanitizeTrackTitle(track.name, effOpts.stripTimestamps)
        val sb = StringBuilder(2048)
        sb.appendLine("# VektorLog Super-Analytics Report: $exportName")
        sb.appendLine()
        sb.appendLine("- **Date (UTC)**: ${formatIso(metaTimeMs)}")
        sb.appendLine("- **Transport Mode**: ${track.transportMode.name}")
        sb.appendLine(String.format(Locale.US, "- **Distance**: %.2f km (Flat-Equivalent: %.2f km)", basic.distanceMeters / 1000.0, bio.flatEquivalentDistanceM / 1000.0))
        sb.appendLine("- **Duration**: Total ${basic.totalDurationMs / 1000}s | Moving ${basic.movingDurationMs / 1000}s")
        sb.appendLine(String.format(Locale.US, "- **Speed**: Avg %.1f km/h | Max %.1f km/h | GAP Avg %.1f km/h", basic.avgSpeedMovingMps * 3.6f, basic.maxSpeedMps * 3.6f, bio.avgGradeAdjustedSpeedMps * 3.6f))
        sb.appendLine(String.format(Locale.US, "- **Elevation**: +%.0f m / -%.0f m (Min %.0f m, Max %.0f m)", basic.elevationGainM, basic.elevationLossM, basic.minAltitudeM, basic.maxAltitudeM))
        sb.appendLine("- **Estimated Energy**: ${bio.estimatedCaloriesKcal} kcal (Effort Multiplier ×${String.format(Locale.US, "%.2f", bio.metabolicEffortMultiplier)})")
        sb.appendLine("- **Trail Difficulty**: ${bio.trailDifficulty.name} (Tobler ETA: ${bio.toblerExpectedDurationMs / 60_000L} min)")
        sb.appendLine(String.format(Locale.US, "- **Carbon Footprint**: Emitted %.2f kg CO₂e | Saved vs Car %.2f kg CO₂e", carbon.emittedCo2Kg, carbon.savedVsCarCo2Kg))
        sb.appendLine("- **Eco-Driving / Kinematics**: Score ${dyn.ecoSmoothnessScore}/100 | Peak Accel ${String.format(Locale.US, "%.2f", dyn.peakAccelerationG)}G | Peak Brake ${String.format(Locale.US, "%.2f", dyn.peakBrakingG)}G | Peak Lat ${String.format(Locale.US, "%.2f", dyn.peakLateralG)}G | PKE ${String.format(Locale.US, "%.2f", dyn.positiveKineticEnergyMps2)}")
        sb.appendLine("- **Pacing Strategy**: ${pacing.strategy.name} (2nd-Half Delta ${String.format(Locale.US, "%+.1f%%", pacing.fadePercent)}, Consistency ${pacing.pacingConsistencyScore}/100)")
        sb.appendLine("- **GNSS Integrity Audit**: Grade ${audit.grade} (${audit.integrityScore}/100) | Mean Acc ±${String.format(Locale.US, "%.1f", audit.meanAccuracyM)}m | P95 ±${String.format(Locale.US, "%.1f", audit.p95AccuracyM)}m | Gaps: ${audit.signalGaps.size}")
        sb.appendLine("- **Security & Forensic Proof**: GNSS Trust ${secAudit.trustScore}/100 (${secAudit.threatLevel.name}) | SHA-256 Seal `${proof.shortFingerprint}`")
        if (power.isValid) {
            sb.appendLine("- **Mechanical Power**: Avg ${power.avgPowerWatts}W | NP ${power.normalizedPowerWatts}W | ${String.format(Locale.US, "%.2f", power.wattsPerKg)} W/kg | Peak 5s ${power.peak5sWatts}W | Work ${power.totalWorkKj} kJ")
        }
        if (cs.isValid) {
            sb.appendLine("- **Critical Speed & Reserve**: CS ${String.format(Locale.US, "%.2f", cs.criticalSpeedMps)} m/s | D' ${cs.dPrimeMeters.toInt()}m | Min Anaerobic Battery ${cs.minReservePercent}% | Matches Burned ${cs.matchesBurnedCount}")
        }
        if (racePred.isValid) {
            sb.appendLine("- **VDOT Effective VO₂max**: ${String.format(Locale.US, "%.1f", racePred.altitudeAdjustedVdot)} (5K ${racePred.predictions.firstOrNull()?.let { "${it.predictedTimeMs / 60000}m${(it.predictedTimeMs / 1000) % 60}s" } ?: "—"})")
        }
        if (geom.isValid) {
            sb.appendLine("- **Route Geometry**: Straightness ${String.format(Locale.US, "%.2f", geom.straightnessIndex)} | Fractal D ${String.format(Locale.US, "%.2f", geom.fractalDimension)} | Switchbacks ${geom.switchbacks.size} | Dominant Dir ${geom.dominantDirection}")
        }
        if (stops.isValid) {
            sb.appendLine("- **Stop & Delay Efficiency**: Moving Efficiency ${stops.movingEfficiencyPct}% | Stops ${stops.stopCount} (${String.format(Locale.US, "%.1f", stops.stopsPerKm)}/km) | Stopped ${stops.stoppedDurationMs / 1000}s")
        }
        if (basic.maxAltitudeM >= 500.0) {
            sb.appendLine("- **Peak Altitude Physiology**: Effective O₂ ${String.format(Locale.US, "%.1f%%", altPhys.effectiveOxygenPct)} | Air Density ${String.format(Locale.US, "%.2f", altPhys.airDensityKgM3)} kg/m³ | Boiling Point ${String.format(Locale.US, "%.1f°C", altPhys.waterBoilingPointC)} | Risk ${altPhys.riskTier.name}")
        }
        if (climbs.climbs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("## Categorized Climbs (Fiets Index & VAM)")
            for (c in climbs.climbs) {
                sb.appendLine(
                    String.format(
                        Locale.US,
                        "- **%s** #%d: %.2f km, +%.0f m @ %.1f%% (max %.1f%%) | VAM %.0f m/h | FI %.2f",
                        c.category.badge, c.index, c.distanceMeters / 1000.0, c.elevationGainM, c.avgGradePercent, c.maxGradePercent, c.vamMetersPerHour, c.fietsIndex
                    )
                )
            }
        }
        if (efforts.distanceEfforts.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("## Best Efforts")
            for (e in efforts.distanceEfforts) {
                sb.appendLine(String.format(Locale.US, "- **%s**: %ds (Avg %.1f km/h)", e.label, e.elapsedMs / 1000L, e.avgSpeedMps * 3.6f))
            }
        }
        if (redacted.redactedPointCount > 0) {
            sb.appendLine()
            sb.appendLine("_Privacy Zones Protected: ${redacted.redactedPointCount} points redacted._")
        }

        return ExportPayload(
            fileName = "${sanitizeFilename(exportName)}_report.md",
            mimeType = "text/markdown",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount
        )
    }

    internal fun toNmeaCoord(decimalDeg: Double, isLat: Boolean): Pair<String, String> {
        val hem = if (isLat) (if (decimalDeg >= 0.0) "N" else "S") else (if (decimalDeg >= 0.0) "E" else "W")
        val absVal = kotlin.math.abs(decimalDeg)
        // Use exact integer carry in 1/10000th-minute units so 59.99999' carries cleanly into +1° 00.0000'
        val totalTenThousandthMin = kotlin.math.round(absVal * 600_000.0).toLong()
        val deg = (totalTenThousandthMin / 600_000L).toInt()
        val mins = (totalTenThousandthMin % 600_000L) / 10_000.0
        val fmt = if (isLat) "%02d%07.4f" else "%03d%07.4f"
        return String.format(Locale.US, fmt, deg, mins) to hem
    }

    internal fun nmeaChecksum(sentenceBody: String): String {
        var xor = 0
        for (ch in sentenceBody) {
            xor = xor xor ch.code
        }
        return String.format(Locale.US, "%02X", xor and 0xFF)
    }

    fun exportFullBackupJson(
        tracks: List<TrackEntity>,
        pointsByTrack: Map<Long, List<TrackPointEntity>>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity>
    ): ExportPayload {
        val trackIndexById = HashMap<Long, Int>(tracks.size)
        val tracksArr = JSONArray()
        tracks.forEachIndexed { idx, t ->
            trackIndexById[t.id] = idx
            val ptsArr = JSONArray()
            for (p in pointsByTrack[t.id].orEmpty()) {
                val pObj = JSONObject()
                    .put("ts", p.timestampMs)
                    .put("lat", p.latitude)
                    .put("lon", p.longitude)
                    .put("alt", p.altitudeM)
                    .put("spd", p.speedMps.toDouble())
                    .put("brg", p.bearingDeg.toDouble())
                    .put("acc", p.accuracyM.toDouble())
                    .put("sat", p.satellitesUsed)
                    .put("grd", p.gradePercent.toDouble())
                    .put("mode", p.transportMode.name)
                    .put("provider", p.provider)
                if (p.barometricAltitudeM != null) pObj.put("baroAlt", p.barometricAltitudeM)
                if (p.verticalAccuracyM != null) pObj.put("vAcc", p.verticalAccuracyM.toDouble())
                if (p.batteryPercent != null) pObj.put("batt", p.batteryPercent)
                ptsArr.put(pObj)
            }
            val tObj = JSONObject()
                .put("name", t.name)
                .put("notes", t.notes)
                .put("tags", t.tags)
                .put("startedAtMs", t.startedAtMs)
                .put("endedAtMs", t.endedAtMs ?: JSONObject.NULL)
                .put("transportMode", t.transportMode.name)
                .put("profileName", t.profileName)
                .put("points", ptsArr)
            if (t.batteryStartPct != null) tObj.put("batteryStartPct", t.batteryStartPct)
            if (t.batteryEndPct != null) tObj.put("batteryEndPct", t.batteryEndPct)
            tracksArr.put(tObj)
        }

        val wptArr = JSONArray()
        for (w in waypoints) {
            val mappedTrackIdx = w.trackId?.let { trackIndexById[it] }
            wptArr.put(
                JSONObject()
                    .put("trackIndex", mappedTrackIdx ?: JSONObject.NULL)
                    .put("timestampMs", w.timestampMs)
                    .put("latitude", w.latitude)
                    .put("longitude", w.longitude)
                    .put("altitudeM", w.altitudeM)
                    .put("title", w.title)
                    .put("note", w.note)
                    .put("category", w.category.name)
                    .put("isFavorite", w.isFavorite)
            )
        }

        val placeArr = JSONArray()
        for (pl in places) {
            val plObj = JSONObject()
                .put("name", pl.name)
                .put("category", pl.category.name)
                .put("latitude", pl.latitude)
                .put("longitude", pl.longitude)
                .put("radiusMeters", pl.radiusMeters.toDouble())
                .put("isPrivacyZone", pl.isPrivacyZone)
                .put("notifyOnEnter", pl.notifyOnEnter)
                .put("notifyOnExit", pl.notifyOnExit)
                .put("createdAtMs", pl.createdAtMs)
                .put("visitCount", pl.visitCount)
            if (pl.lastVisitedMs != null) plObj.put("lastVisitedMs", pl.lastVisitedMs)
            placeArr.put(plObj)
        }

        val root = JSONObject()
            .put("format", "vektorlog_backup")
            .put("version", 1)
            .put("exportedAtMs", System.currentTimeMillis())
            .put("tracks", tracksArr)
            .put("waypoints", wptArr)
            .put("places", placeArr)

        return ExportPayload(
            fileName = "vektorlog_backup_${System.currentTimeMillis() / 1000}.json",
            mimeType = "application/json",
            content = root.toString(2)
        )
    }

    private fun formatIso(epochMs: Long): String = isoFormatter.format(Instant.ofEpochMilli(epochMs))

    private fun sanitizeFilename(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9._-]+"), "_").trim('_', '.')
        return if (cleaned.isBlank()) "vektorlog_track" else cleaned.take(64)
    }

    private fun escapeXml(input: String): String = buildString(input.length) {
        for (c in input) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }
}
