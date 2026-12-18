package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

data class ImportedTrackBundle(
    val track: TrackEntity,
    val points: List<TrackPointEntity>
)

data class ImportResult(
    val sourceFormat: String,
    val tracks: List<ImportedTrackBundle>,
    val waypoints: List<WaypointEntity> = emptyList(),
    val places: List<SavedPlaceEntity> = emptyList(),
    val warnings: List<String> = emptyList()
)

/**
 * Universal importer supporting:
 * 1. GPX 1.1 (tracks + waypoints)
 * 2. KML 2.2 (LineString tracks + Point placemarks)
 * 3. GeoJSON FeatureCollection / LineString / MultiLineString
 * 4. VektorLog Native JSON Archive
 * 5. Google Maps Timeline JSON:
 *    - Legacy Takeout `Records.json` (`locations[]` with `latitudeE7`, `longitudeE7`, `timestamp`)
 *    - Modern Android On-Device Export (`semanticSegments[]` with `timelinePath[].point` in `"56.9496°, 24.1052°"` or `"geo:56.9496,24.1052"`)
 */
object TrackImporter {

    fun importAuto(rawContent: String, fallbackName: String = "Imported Track"): ImportResult {
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) {
            return ImportResult("EMPTY", emptyList(), warnings = listOf("Empty file"))
        }
        return when {
            trimmed.startsWith("{") -> importJsonAuto(trimmed, fallbackName)
            trimmed.contains("<gpx", ignoreCase = true) -> importGpx(trimmed, fallbackName)
            trimmed.contains("<kml", ignoreCase = true) -> importKml(trimmed, fallbackName)
            else -> ImportResult("UNKNOWN", emptyList(), warnings = listOf("Unrecognized file format"))
        }
    }

    private fun importJsonAuto(raw: String, fallbackName: String): ImportResult {
        val obj = runCatching { JSONObject(raw) }.getOrElse {
            return ImportResult("JSON_ERROR", emptyList(), warnings = listOf("Invalid JSON: ${it.message}"))
        }
        return when {
            obj.optString("format") == "vektorlog_backup" -> importVektorBackup(obj)
            obj.has("semanticSegments") || obj.has("locations") -> importGoogleTimelineJson(obj)
            obj.optString("type").equals("FeatureCollection", ignoreCase = true) ||
                obj.optString("type").equals("Feature", ignoreCase = true) -> importGeoJson(obj, fallbackName)
            else -> ImportResult("JSON_UNKNOWN", emptyList(), warnings = listOf("Unsupported JSON schema"))
        }
    }

    fun importVektorBackup(root: JSONObject): ImportResult {
        val bundles = mutableListOf<ImportedTrackBundle>()
        val tracksArr = root.optJSONArray("tracks") ?: JSONArray()
        for (i in 0 until tracksArr.length()) {
            val tObj = tracksArr.optJSONObject(i) ?: continue
            val ptsArr = tObj.optJSONArray("points") ?: JSONArray()
            val pts = mutableListOf<TrackPointEntity>()
            for (j in 0 until ptsArr.length()) {
                val pObj = ptsArr.optJSONObject(j) ?: continue
                val lat = pObj.optDouble("lat", Double.NaN)
                val lon = pObj.optDouble("lon", Double.NaN)
                if (!lat.isFinite() || !lon.isFinite()) continue
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = pObj.optLong("ts", System.currentTimeMillis() + j * 1000L),
                        latitude = lat,
                        longitude = lon,
                        altitudeM = pObj.optDouble("alt", 0.0),
                        speedMps = pObj.optDouble("spd", 0.0).toFloat(),
                        bearingDeg = pObj.optDouble("brg", 0.0).toFloat(),
                        accuracyM = pObj.optDouble("acc", 10.0).toFloat(),
                        satellitesUsed = pObj.optInt("sat", 0),
                        gradePercent = pObj.optDouble("grd", 0.0).toFloat(),
                        transportMode = safeEnum(pObj.optString("mode"), TransportMode.UNKNOWN)
                    )
                )
            }
            if (pts.isEmpty()) continue
            val base = TrackEntity(
                name = tObj.optString("name", "Backup Track #${i + 1}"),
                notes = tObj.optString("notes", ""),
                tags = tObj.optString("tags", ""),
                startedAtMs = tObj.optLong("startedAtMs", pts.first().timestampMs),
                transportMode = safeEnum(tObj.optString("transportMode"), TransportMode.UNKNOWN),
                profileName = tObj.optString("profileName", "IMPORTED"),
                importedSource = "VEKTORLOG_JSON"
            )
            bundles.add(
                ImportedTrackBundle(
                    track = TrackEditorEngine.recomputeTrackMetadata(base, pts, preserveManualMode = true),
                    points = pts
                )
            )
        }

        val waypoints = mutableListOf<WaypointEntity>()
        val wptArr = root.optJSONArray("waypoints") ?: JSONArray()
        for (i in 0 until wptArr.length()) {
            val w = wptArr.optJSONObject(i) ?: continue
            val lat = w.optDouble("latitude", Double.NaN)
            val lon = w.optDouble("longitude", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) continue
            waypoints.add(
                WaypointEntity(
                    timestampMs = w.optLong("timestampMs", System.currentTimeMillis()),
                    latitude = lat,
                    longitude = lon,
                    altitudeM = w.optDouble("altitudeM", 0.0),
                    title = w.optString("title", "Waypoint"),
                    note = w.optString("note", ""),
                    category = safeEnum(w.optString("category"), WaypointCategory.POI),
                    isFavorite = w.optBoolean("isFavorite", false)
                )
            )
        }

        val places = mutableListOf<SavedPlaceEntity>()
        val placeArr = root.optJSONArray("places") ?: JSONArray()
        for (i in 0 until placeArr.length()) {
            val p = placeArr.optJSONObject(i) ?: continue
            val lat = p.optDouble("latitude", Double.NaN)
            val lon = p.optDouble("longitude", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) continue
            places.add(
                SavedPlaceEntity(
                    name = p.optString("name", "Place"),
                    category = safeEnum(p.optString("category"), PlaceCategory.FAVORITE),
                    latitude = lat,
                    longitude = lon,
                    radiusMeters = p.optDouble("radiusMeters", 150.0).toFloat(),
                    isPrivacyZone = p.optBoolean("isPrivacyZone", false),
                    notifyOnEnter = p.optBoolean("notifyOnEnter", false),
                    notifyOnExit = p.optBoolean("notifyOnExit", false),
                    createdAtMs = p.optLong("createdAtMs", System.currentTimeMillis())
                )
            )
        }

        return ImportResult("VEKTORLOG_JSON", bundles, waypoints, places)
    }

    /**
     * Imports Google Maps Timeline exports (both modern on-device `semanticSegments` JSON
     * and legacy Takeout `Records.json` E7 coordinates), grouping raw records by UTC date into tracks.
     */
    fun importGoogleTimelineJson(root: JSONObject): ImportResult {
        val points = mutableListOf<TrackPointEntity>()
        val waypoints = mutableListOf<WaypointEntity>()

        // Format A: Modern Android On-Device Export (`semanticSegments`)
        val segments = root.optJSONArray("semanticSegments")
        if (segments != null) {
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONObject(i) ?: continue
                val path = seg.optJSONArray("timelinePath")
                if (path != null) {
                    for (j in 0 until path.length()) {
                        val entry = path.optJSONObject(j) ?: continue
                        val coord = parseGooglePointString(entry.optString("point")) ?: continue
                        val ts = parseIsoOrEpoch(entry.optString("time"))
                            ?: parseIsoOrEpoch(seg.optString("startTime"))
                            ?: System.currentTimeMillis()
                        points.add(
                            TrackPointEntity(
                                trackId = 0L,
                                timestampMs = ts,
                                latitude = coord.first,
                                longitude = coord.second,
                                provider = "google_timeline"
                            )
                        )
                    }
                }
                val visit = seg.optJSONObject("visit")
                val topCandidate = visit?.optJSONObject("topCandidate")
                val placeLoc = topCandidate?.optJSONObject("placeLocation")
                val visitCoord = parseGooglePointString(placeLoc?.optString("latLng"))
                if (visitCoord != null) {
                    val ts = parseIsoOrEpoch(seg.optString("startTime")) ?: System.currentTimeMillis()
                    waypoints.add(
                        WaypointEntity(
                            timestampMs = ts,
                            latitude = visitCoord.first,
                            longitude = visitCoord.second,
                            title = topCandidate?.optString("semanticType").orEmpty().ifBlank { "Google Timeline Visit" },
                            note = "Imported from Google Timeline",
                            category = WaypointCategory.POI
                        )
                    )
                }
            }
        }

        // Format B: Legacy Takeout `Records.json` (`locations[]` with latitudeE7 / longitudeE7)
        val locations = root.optJSONArray("locations")
        if (locations != null) {
            for (i in 0 until locations.length()) {
                val loc = locations.optJSONObject(i) ?: continue
                if (!loc.has("latitudeE7") || !loc.has("longitudeE7")) continue
                val lat = loc.optLong("latitudeE7") / 1e7
                val lon = loc.optLong("longitudeE7") / 1e7
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                val ts = parseIsoOrEpoch(loc.optString("timestamp"))
                    ?: loc.optString("timestampMs").toLongOrNull()
                    ?: continue
                points.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = ts,
                        latitude = lat,
                        longitude = lon,
                        altitudeM = loc.optDouble("altitude", 0.0),
                        accuracyM = loc.optDouble("accuracy", 20.0).toFloat(),
                        speedMps = loc.optDouble("velocity", 0.0).toFloat(),
                        provider = "google_takeout"
                    )
                )
            }
        }

        if (points.isEmpty()) {
            return ImportResult("GOOGLE_TIMELINE", emptyList(), waypoints, warnings = listOf("No location points found"))
        }

        // Group imported timeline points by UTC day into clean daily tracks
        val byDay = points.sortedBy { it.timestampMs }.groupBy {
            Instant.ofEpochMilli(it.timestampMs).atZone(ZoneOffset.UTC).toLocalDate()
        }

        val bundles = byDay.entries.sortedBy { it.key }.map { (date: LocalDate, dayPts) ->
            val base = TrackEntity(
                name = "Timeline $date",
                notes = "Imported from Google Maps Timeline",
                startedAtMs = dayPts.first().timestampMs,
                profileName = "GOOGLE_TIMELINE",
                importedSource = "GOOGLE_TIMELINE"
            )
            ImportedTrackBundle(
                track = TrackEditorEngine.recomputeTrackMetadata(base, dayPts),
                points = dayPts
            )
        }

        return ImportResult("GOOGLE_TIMELINE", bundles, waypoints)
    }

    fun importGeoJson(root: JSONObject, fallbackName: String): ImportResult {
        val features = when (root.optString("type")) {
            "FeatureCollection" -> root.optJSONArray("features") ?: JSONArray()
            "Feature" -> JSONArray().put(root)
            else -> JSONArray()
        }
        val bundles = mutableListOf<ImportedTrackBundle>()
        val waypoints = mutableListOf<WaypointEntity>()

        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i) ?: continue
            val props = f.optJSONObject("properties") ?: JSONObject()
            val geom = f.optJSONObject("geometry") ?: continue
            when (geom.optString("type")) {
                "LineString" -> {
                    val coords = geom.optJSONArray("coordinates") ?: continue
                    val times = props.optJSONArray("timestampsMs")
                    val speeds = props.optJSONArray("speedsMps")
                    val baseTime = parseIsoOrEpoch(props.optString("startedAt")) ?: System.currentTimeMillis()
                    val pts = parseCoordArrayToPoints(coords, times, speeds, baseTime)
                    if (pts.isNotEmpty()) {
                        val name = props.optString("name").ifBlank { "$fallbackName #${bundles.size + 1}" }
                        val base = TrackEntity(
                            name = name,
                            notes = props.optString("notes", ""),
                            startedAtMs = pts.first().timestampMs,
                            importedSource = "GEOJSON"
                        )
                        bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
                    }
                }
                "Point" -> {
                    val c = geom.optJSONArray("coordinates") ?: continue
                    if (c.length() >= 2) {
                        waypoints.add(
                            WaypointEntity(
                                timestampMs = parseIsoOrEpoch(props.optString("timestamp")) ?: System.currentTimeMillis(),
                                longitude = c.optDouble(0),
                                latitude = c.optDouble(1),
                                altitudeM = if (c.length() >= 3) c.optDouble(2, 0.0) else 0.0,
                                title = props.optString("title").ifBlank { props.optString("name", "Waypoint") },
                                note = props.optString("note", ""),
                                category = safeEnum(props.optString("category"), WaypointCategory.POI)
                            )
                        )
                    }
                }
            }
        }
        return ImportResult("GEOJSON", bundles, waypoints)
    }

    fun importGpx(raw: String, fallbackName: String): ImportResult {
        val nameMatch = Regex("<trk>.*?<name>(.*?)</name>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(raw)
        val trackName = unescapeXml(nameMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()).ifBlank { fallbackName }

        val trkptRegex = Regex(
            """<trkpt\b([^>]*)>(.*?)</trkpt>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val latAttr = Regex("""lat\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val lonAttr = Regex("""lon\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        val points = mutableListOf<TrackPointEntity>()
        val fallbackStart = System.currentTimeMillis()
        var seq = 0

        for (match in trkptRegex.findAll(raw)) {
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            val lat = latAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lon = lonAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val ele = extractTag(body, "ele")?.toDoubleOrNull() ?: 0.0
            val ts = extractTag(body, "time")?.let { parseIsoOrEpoch(it) } ?: (fallbackStart + seq * 1_000L)
            val spd = extractTag(body, "vektor:speed")?.toFloatOrNull()
                ?: extractTag(body, "speed")?.toFloatOrNull()
                ?: 0f
            val brg = extractTag(body, "vektor:bearing")?.toFloatOrNull() ?: 0f
            val acc = extractTag(body, "vektor:accuracy")?.toFloatOrNull() ?: 10f
            val grade = extractTag(body, "vektor:grade")?.toFloatOrNull() ?: 0f
            points.add(
                TrackPointEntity(
                    trackId = 0L,
                    timestampMs = ts,
                    latitude = lat,
                    longitude = lon,
                    altitudeM = ele,
                    speedMps = spd,
                    bearingDeg = brg,
                    accuracyM = acc,
                    gradePercent = grade,
                    provider = "gpx"
                )
            )
            seq++
        }

        val wptRegex = Regex(
            """<wpt\b([^>]*)>(.*?)</wpt>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val waypoints = mutableListOf<WaypointEntity>()
        for (match in wptRegex.findAll(raw)) {
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            val lat = latAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lon = lonAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            waypoints.add(
                WaypointEntity(
                    timestampMs = extractTag(body, "time")?.let { parseIsoOrEpoch(it) } ?: fallbackStart,
                    latitude = lat,
                    longitude = lon,
                    altitudeM = extractTag(body, "ele")?.toDoubleOrNull() ?: 0.0,
                    title = unescapeXml(extractTag(body, "name").orEmpty()).ifBlank { "Waypoint" },
                    note = unescapeXml(extractTag(body, "desc").orEmpty()),
                    category = safeEnum(extractTag(body, "type"), WaypointCategory.POI)
                )
            )
        }

        val bundles = if (points.isNotEmpty()) {
            val base = TrackEntity(
                name = trackName,
                startedAtMs = points.first().timestampMs,
                importedSource = "GPX"
            )
            listOf(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, points), points))
        } else {
            emptyList()
        }

        return ImportResult("GPX", bundles, waypoints)
    }

    fun importKml(raw: String, fallbackName: String): ImportResult {
        val docName = unescapeXml(extractTag(raw, "name").orEmpty()).ifBlank { fallbackName }
        val lineRegex = Regex(
            """<LineString\b[^>]*>.*?<coordinates>(.*?)</coordinates>.*?</LineString>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val bundles = mutableListOf<ImportedTrackBundle>()
        val baseTime = System.currentTimeMillis()

        for ((idx, m) in lineRegex.findAll(raw).withIndex()) {
            val tokens = m.groupValues[1].trim().split(Regex("\\s+"))
            val pts = mutableListOf<TrackPointEntity>()
            for ((j, tok) in tokens.withIndex()) {
                val parts = tok.split(',')
                if (parts.size < 2) continue
                val lon = parts[0].toDoubleOrNull() ?: continue
                val lat = parts[1].toDoubleOrNull() ?: continue
                val alt = parts.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = baseTime + j * 2_000L,
                        latitude = lat,
                        longitude = lon,
                        altitudeM = alt,
                        provider = "kml"
                    )
                )
            }
            if (pts.isNotEmpty()) {
                val title = if (idx == 0) docName else "$docName #${idx + 1}"
                val base = TrackEntity(
                    name = title,
                    startedAtMs = pts.first().timestampMs,
                    importedSource = "KML"
                )
                bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
            }
        }

        return ImportResult("KML", bundles)
    }

    private fun parseCoordArrayToPoints(
        coords: JSONArray,
        times: JSONArray?,
        speeds: JSONArray?,
        baseTimeMs: Long
    ): List<TrackPointEntity> {
        val pts = ArrayList<TrackPointEntity>(coords.length())
        for (i in 0 until coords.length()) {
            val c = coords.optJSONArray(i) ?: continue
            if (c.length() < 2) continue
            val lon = c.optDouble(0, Double.NaN)
            val lat = c.optDouble(1, Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) continue
            val alt = if (c.length() >= 3) c.optDouble(2, 0.0) else 0.0
            val ts = times?.optLong(i, baseTimeMs + i * 2_000L) ?: (baseTimeMs + i * 2_000L)
            val spd = speeds?.optDouble(i, 0.0)?.toFloat() ?: 0f
            pts.add(
                TrackPointEntity(
                    trackId = 0L,
                    timestampMs = ts,
                    latitude = lat,
                    longitude = lon,
                    altitudeM = alt,
                    speedMps = spd,
                    provider = "geojson"
                )
            )
        }
        return pts
    }

    internal fun parseGooglePointString(raw: String?): Pair<Double, Double>? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("geo:")
            .replace("°", "")
            .trim()
        val parts = cleaned.split(',')
        if (parts.size < 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return lat to lon
    }

    private fun parseIsoOrEpoch(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        raw.toLongOrNull()?.let { return it }
        return runCatching { Instant.parse(raw.trim()).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(raw.trim()).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun extractTag(xml: String, tagName: String): String? {
        val r = Regex("""<$tagName\b[^>]*>(.*?)</$tagName>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        return r.find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private inline fun <reified T : Enum<T>> safeEnum(name: String?, fallback: T): T {
        if (name.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(name.trim().uppercase()) }.getOrDefault(fallback)
    }
}
