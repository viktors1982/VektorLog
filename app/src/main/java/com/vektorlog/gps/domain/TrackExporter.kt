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
        redactPrivacyZones: Boolean = true
    ): ExportPayload {
        val redacted = PrivacyZoneRedactor.redact(points, waypoints, places, redactPrivacyZones)
        val sb = StringBuilder(redacted.points.size * 140 + 512)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine(
            """<gpx version="1.1" creator="VektorLog Android" xmlns="http://www.topografix.com/GPX/1/1" xmlns:vektor="https://vektorlog.app/ns/1">"""
        )
        sb.appendLine("  <metadata>")
        sb.appendLine("    <name>${escapeXml(track.name)}</name>")
        if (track.notes.isNotBlank()) {
            sb.appendLine("    <desc>${escapeXml(track.notes)}</desc>")
        }
        sb.appendLine("    <time>${formatIso(track.startedAtMs)}</time>")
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
        sb.appendLine("    <name>${escapeXml(track.name)}</name>")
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
            fileName = "${sanitizeFilename(track.name)}.gpx",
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
        redactPrivacyZones: Boolean = true
    ): ExportPayload {
        val redacted = PrivacyZoneRedactor.redact(points, waypoints, places, redactPrivacyZones)
        val sb = StringBuilder(redacted.points.size * 40 + 1024)
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<kml xmlns="http://www.opengis.net/kml/2.2">""")
        sb.appendLine("  <Document>")
        sb.appendLine("    <name>${escapeXml(track.name)}</name>")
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
        sb.appendLine("      <name>${escapeXml(track.name)}</name>")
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
            fileName = "${sanitizeFilename(track.name)}.kml",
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
        redactPrivacyZones: Boolean = true
    ): ExportPayload {
        val redacted = PrivacyZoneRedactor.redact(points, waypoints, places, redactPrivacyZones)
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
                    .put("name", track.name)
                    .put("notes", track.notes)
                    .put("transportMode", track.transportMode.name)
                    .put("distanceMeters", track.distanceMeters)
                    .put("startedAt", formatIso(track.startedAtMs))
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
            fileName = "${sanitizeFilename(track.name)}.geojson",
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
        redactPrivacyZones: Boolean = true
    ): ExportPayload {
        val redacted = PrivacyZoneRedactor.redact(points, emptyList(), places, redactPrivacyZones)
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
        return ExportPayload(
            fileName = "${sanitizeFilename(track.name)}.csv",
            mimeType = "text/csv",
            content = sb.toString(),
            redactedPoints = redacted.redactedPointCount
        )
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
