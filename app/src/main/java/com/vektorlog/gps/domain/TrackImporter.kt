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
    val warnings: List<String> = emptyList(),
    /** Maps index in [waypoints] -> index in [tracks] for multi-track backups. */
    val waypointTrackIndexMap: Map<Int, Int> = emptyMap()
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
        val geoType = obj.optString("type")
        return when {
            obj.optString("format") == "vektorlog_backup" -> importVektorBackup(obj)
            obj.has("semanticSegments") || obj.has("locations") || obj.has("rawSignals") -> importGoogleTimelineJson(obj)
            geoType.equals("FeatureCollection", ignoreCase = true) ||
                geoType.equals("Feature", ignoreCase = true) ||
                geoType.equals("LineString", ignoreCase = true) ||
                geoType.equals("MultiLineString", ignoreCase = true) ||
                geoType.equals("Point", ignoreCase = true) -> importGeoJson(obj, fallbackName)
            else -> ImportResult("JSON_UNKNOWN", emptyList(), warnings = listOf("Unsupported JSON schema"))
        }
    }

    fun importVektorBackup(root: JSONObject): ImportResult {
        val bundles = mutableListOf<ImportedTrackBundle>()
        val origIndexToBundleIndex = HashMap<Int, Int>()
        val tracksArr = root.optJSONArray("tracks") ?: JSONArray()
        for (i in 0 until tracksArr.length()) {
            val tObj = tracksArr.optJSONObject(i) ?: continue
            val ptsArr = tObj.optJSONArray("points") ?: JSONArray()
            val pts = mutableListOf<TrackPointEntity>()
            for (j in 0 until ptsArr.length()) {
                val pObj = ptsArr.optJSONObject(j) ?: continue
                val lat = pObj.optDouble("lat", Double.NaN)
                val lon = pObj.optDouble("lon", Double.NaN)
                if (!isValidLatLon(lat, lon)) continue
                val baroAlt = if (pObj.has("baroAlt") && !pObj.isNull("baroAlt")) {
                    pObj.optDouble("baroAlt", Double.NaN).takeIf { it.isFinite() }
                } else null
                val vAcc = if (pObj.has("vAcc") && !pObj.isNull("vAcc")) {
                    pObj.optDouble("vAcc", Double.NaN).takeIf { it.isFinite() }?.toFloat()
                } else null
                val batt = if (pObj.has("batt") && !pObj.isNull("batt")) pObj.optInt("batt") else null
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = pObj.optLong("ts", System.currentTimeMillis() + j * 1000L),
                        latitude = lat,
                        longitude = lon,
                        altitudeM = pObj.optDouble("alt", 0.0),
                        barometricAltitudeM = baroAlt,
                        speedMps = pObj.optDouble("spd", 0.0).toFloat(),
                        bearingDeg = pObj.optDouble("brg", 0.0).toFloat(),
                        accuracyM = pObj.optDouble("acc", 10.0).toFloat(),
                        verticalAccuracyM = vAcc,
                        satellitesUsed = pObj.optInt("sat", 0),
                        gradePercent = pObj.optDouble("grd", 0.0).toFloat(),
                        transportMode = safeEnum(pObj.optString("mode"), TransportMode.UNKNOWN),
                        provider = pObj.optString("provider", "gps").ifBlank { "gps" },
                        batteryPercent = batt
                    )
                )
            }
            if (pts.isEmpty()) continue
            val battStart = if (tObj.has("batteryStartPct") && !tObj.isNull("batteryStartPct")) tObj.optInt("batteryStartPct") else null
            val battEnd = if (tObj.has("batteryEndPct") && !tObj.isNull("batteryEndPct")) tObj.optInt("batteryEndPct") else null
            val base = TrackEntity(
                name = tObj.optString("name", "Backup Track #${i + 1}"),
                notes = tObj.optString("notes", ""),
                tags = tObj.optString("tags", ""),
                startedAtMs = tObj.optLong("startedAtMs", pts.first().timestampMs),
                transportMode = safeEnum(tObj.optString("transportMode"), TransportMode.UNKNOWN),
                profileName = tObj.optString("profileName", "IMPORTED"),
                batteryStartPct = battStart,
                batteryEndPct = battEnd,
                importedSource = "VEKTORLOG_JSON"
            )
            origIndexToBundleIndex[i] = bundles.size
            bundles.add(
                ImportedTrackBundle(
                    track = TrackEditorEngine.recomputeTrackMetadata(base, pts, preserveManualMode = true),
                    points = pts
                )
            )
        }

        val waypoints = mutableListOf<WaypointEntity>()
        val waypointTrackMap = HashMap<Int, Int>()
        val wptArr = root.optJSONArray("waypoints") ?: JSONArray()
        for (i in 0 until wptArr.length()) {
            val w = wptArr.optJSONObject(i) ?: continue
            val lat = w.optDouble("latitude", Double.NaN)
            val lon = w.optDouble("longitude", Double.NaN)
            if (!isValidLatLon(lat, lon)) continue
            val wptIdx = waypoints.size
            if (w.has("trackIndex") && !w.isNull("trackIndex")) {
                val origTrackIdx = w.optInt("trackIndex", -1)
                origIndexToBundleIndex[origTrackIdx]?.let { mapped ->
                    waypointTrackMap[wptIdx] = mapped
                }
            }
            waypoints.add(
                WaypointEntity(
                    trackId = null,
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
            if (!isValidLatLon(lat, lon)) continue
            val lastVisited = if (p.has("lastVisitedMs") && !p.isNull("lastVisitedMs")) p.optLong("lastVisitedMs") else null
            places.add(
                SavedPlaceEntity(
                    name = p.optString("name", "Place"),
                    category = safeEnum(p.optString("category"), PlaceCategory.FAVORITE),
                    latitude = lat,
                    longitude = lon,
                    radiusMeters = p.optDouble("radiusMeters", 150.0).toFloat().coerceIn(30f, 5000f),
                    isPrivacyZone = p.optBoolean("isPrivacyZone", false),
                    notifyOnEnter = p.optBoolean("notifyOnEnter", false),
                    notifyOnExit = p.optBoolean("notifyOnExit", false),
                    createdAtMs = p.optLong("createdAtMs", System.currentTimeMillis()),
                    visitCount = p.optInt("visitCount", 0).coerceAtLeast(0),
                    lastVisitedMs = lastVisited
                )
            )
        }

        return ImportResult(
            sourceFormat = "VEKTORLOG_JSON",
            tracks = bundles,
            waypoints = waypoints,
            places = places,
            waypointTrackIndexMap = waypointTrackMap
        )
    }

    /**
     * Imports Google Maps Timeline exports (both modern on-device `semanticSegments` / `rawSignals` JSON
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
                var addedFromPath = false
                if (path != null && path.length() > 0) {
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
                        addedFromPath = true
                    }
                }
                // Fallback for modern `activity` segments when `timelinePath` is omitted
                val activity = seg.optJSONObject("activity")
                if (!addedFromPath && activity != null) {
                    val startCoord = parseGooglePointString(activity.optJSONObject("start")?.optString("latLng"))
                    val endCoord = parseGooglePointString(activity.optJSONObject("end")?.optString("latLng"))
                    val mode = mapGoogleActivityMode(activity.optJSONObject("topCandidate")?.optString("type"))
                    val startTs = parseIsoOrEpoch(seg.optString("startTime"))
                    val endTs = parseIsoOrEpoch(seg.optString("endTime"))
                    if (startCoord != null && startTs != null) {
                        points.add(
                            TrackPointEntity(
                                trackId = 0L,
                                timestampMs = startTs,
                                latitude = startCoord.first,
                                longitude = startCoord.second,
                                transportMode = mode,
                                provider = "google_timeline"
                            )
                        )
                    }
                    if (endCoord != null && endTs != null) {
                        points.add(
                            TrackPointEntity(
                                trackId = 0L,
                                timestampMs = endTs,
                                latitude = endCoord.first,
                                longitude = endCoord.second,
                                transportMode = mode,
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

        // Format A2: Modern Android On-Device `rawSignals[].position`
        val rawSignals = root.optJSONArray("rawSignals")
        if (rawSignals != null) {
            for (i in 0 until rawSignals.length()) {
                val sig = rawSignals.optJSONObject(i) ?: continue
                val pos = sig.optJSONObject("position") ?: continue
                val coord = parseGooglePointString(pos.optString("LatLng").ifBlank { pos.optString("latLng") })
                    ?: continue
                val ts = parseIsoOrEpoch(pos.optString("timestamp")) ?: continue
                points.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = ts,
                        latitude = coord.first,
                        longitude = coord.second,
                        altitudeM = pos.optDouble("altitudeMeters", 0.0),
                        accuracyM = pos.optDouble("accuracyMeters", 20.0).toFloat(),
                        speedMps = pos.optDouble("speedMetersPerSecond", 0.0).toFloat().coerceAtLeast(0f),
                        provider = "google_timeline_raw"
                    )
                )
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
                if (!isValidLatLon(lat, lon)) continue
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
                        speedMps = loc.optDouble("velocity", 0.0).toFloat().coerceAtLeast(0f),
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
            "LineString", "MultiLineString", "Point" -> JSONArray().put(
                JSONObject().put("type", "Feature").put("properties", JSONObject()).put("geometry", root)
            )
            else -> JSONArray()
        }
        val bundles = mutableListOf<ImportedTrackBundle>()
        val waypoints = mutableListOf<WaypointEntity>()

        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i) ?: continue
            val props = f.optJSONObject("properties") ?: JSONObject()
            val geom = f.optJSONObject("geometry") ?: continue
            val baseTime = parseIsoOrEpoch(props.optString("startedAt")) ?: System.currentTimeMillis()
            when (geom.optString("type")) {
                "LineString" -> {
                    val coords = geom.optJSONArray("coordinates") ?: continue
                    val times = props.optJSONArray("timestampsMs")
                    val speeds = props.optJSONArray("speedsMps")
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
                "MultiLineString" -> {
                    val lines = geom.optJSONArray("coordinates") ?: continue
                    val baseName = props.optString("name").ifBlank { fallbackName }
                    for (lineIdx in 0 until lines.length()) {
                        val lineCoords = lines.optJSONArray(lineIdx) ?: continue
                        val pts = parseCoordArrayToPoints(lineCoords, null, null, baseTime + lineIdx * 60_000L)
                        if (pts.isNotEmpty()) {
                            val name = if (lines.length() == 1) baseName else "$baseName #${lineIdx + 1}"
                            val base = TrackEntity(
                                name = name,
                                notes = props.optString("notes", ""),
                                startedAtMs = pts.first().timestampMs,
                                importedSource = "GEOJSON"
                            )
                            bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
                        }
                    }
                }
                "Point" -> {
                    val c = geom.optJSONArray("coordinates") ?: continue
                    if (c.length() >= 2) {
                        val lon = c.optDouble(0, Double.NaN)
                        val lat = c.optDouble(1, Double.NaN)
                        if (!isValidLatLon(lat, lon)) continue
                        waypoints.add(
                            WaypointEntity(
                                timestampMs = parseIsoOrEpoch(props.optString("timestamp")) ?: System.currentTimeMillis(),
                                longitude = lon,
                                latitude = lat,
                                altitudeM = if (c.length() >= 3) c.optDouble(2, 0.0).takeIf { it.isFinite() } ?: 0.0 else 0.0,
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
        val latAttr = Regex("""lat\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val lonAttr = Regex("""lon\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        // Matches both <trkpt ...>...</trkpt> and self-closing <trkpt .../>
        val trkptRegex = Regex(
            """<trkpt\b([^>]*?)(?:/>|>(.*?)</trkpt>)""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val rteptRegex = Regex(
            """<rtept\b([^>]*?)(?:/>|>(.*?)</rtept>)""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val trkBlockRegex = Regex(
            """<trk\b[^>]*>(.*?)</trk>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val fallbackStart = System.currentTimeMillis()
        val metadataName = extractTag(raw, "metadata")?.let { extractTag(it, "name") }
            ?.let { unescapeXml(it) }?.ifBlank { null }

        fun parsePointsFromMatches(matches: Sequence<MatchResult>, startTimeOffset: Long): List<TrackPointEntity> {
            val pts = mutableListOf<TrackPointEntity>()
            var seq = 0
            for (match in matches) {
                val attrs = match.groupValues[1]
                val body = match.groupValues.getOrNull(2).orEmpty()
                val lat = latAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
                val lon = lonAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
                if (!isValidLatLon(lat, lon)) continue
                val ele = extractTag(body, "ele")?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                val ts = extractTag(body, "time")?.let { parseIsoOrEpoch(it) } ?: (startTimeOffset + seq * 1_000L)
                val spd = extractTag(body, "vektor:speed")?.toFloatOrNull()
                    ?: extractTag(body, "speed")?.toFloatOrNull()
                    ?: 0f
                val brg = extractTag(body, "vektor:bearing")?.toFloatOrNull() ?: 0f
                val acc = extractTag(body, "vektor:accuracy")?.toFloatOrNull() ?: 10f
                val grade = extractTag(body, "vektor:grade")?.toFloatOrNull() ?: 0f
                val mode = safeEnum(extractTag(body, "vektor:mode"), TransportMode.UNKNOWN)
                pts.add(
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
                        transportMode = mode,
                        provider = "gpx"
                    )
                )
                seq++
            }
            return pts
        }

        val bundles = mutableListOf<ImportedTrackBundle>()
        val trkBlocks = trkBlockRegex.findAll(raw).toList()
        if (trkBlocks.isNotEmpty()) {
            trkBlocks.forEachIndexed { idx, block ->
                val trkBody = block.groupValues[1]
                // Extract <name> and <type> before <trkseg> so we never grab a point's child <name>
                val trkSegPos = trkBody.indexOf("<trkseg", ignoreCase = true)
                val trkHeader = if (trkSegPos >= 0) trkBody.substring(0, trkSegPos) else trkBody
                val trkName = extractTag(trkHeader, "name")?.let { unescapeXml(it) }?.ifBlank { null }
                    ?: if (idx == 0) (metadataName ?: fallbackName) else "$fallbackName #${idx + 1}"
                val trkType = safeEnum(extractTag(trkHeader, "type"), TransportMode.UNKNOWN)
                val pts = parsePointsFromMatches(trkptRegex.findAll(trkBody), fallbackStart + idx * 60_000L)
                if (pts.isNotEmpty()) {
                    val base = TrackEntity(
                        name = trkName,
                        startedAtMs = pts.first().timestampMs,
                        transportMode = trkType,
                        importedSource = "GPX"
                    )
                    bundles.add(
                        ImportedTrackBundle(
                            TrackEditorEngine.recomputeTrackMetadata(base, pts, preserveManualMode = trkType != TransportMode.UNKNOWN),
                            pts
                        )
                    )
                }
            }
        } else {
            // Fallback for bare <trkpt> or <rtept> outside <trk>
            val pts = parsePointsFromMatches(trkptRegex.findAll(raw), fallbackStart)
                .ifEmpty { parsePointsFromMatches(rteptRegex.findAll(raw), fallbackStart) }
            if (pts.isNotEmpty()) {
                val base = TrackEntity(
                    name = metadataName ?: fallbackName,
                    startedAtMs = pts.first().timestampMs,
                    importedSource = "GPX"
                )
                bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
            }
        }

        val wptRegex = Regex(
            """<wpt\b([^>]*?)(?:/>|>(.*?)</wpt>)""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val waypoints = mutableListOf<WaypointEntity>()
        for (match in wptRegex.findAll(raw)) {
            val attrs = match.groupValues[1]
            val body = match.groupValues.getOrNull(2).orEmpty()
            val lat = latAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lon = lonAttr.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            if (!isValidLatLon(lat, lon)) continue
            waypoints.add(
                WaypointEntity(
                    timestampMs = extractTag(body, "time")?.let { parseIsoOrEpoch(it) } ?: fallbackStart,
                    latitude = lat,
                    longitude = lon,
                    altitudeM = extractTag(body, "ele")?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0,
                    title = unescapeXml(extractTag(body, "name").orEmpty()).ifBlank { "Waypoint" },
                    note = unescapeXml(extractTag(body, "desc").orEmpty()),
                    category = safeEnum(extractTag(body, "type"), WaypointCategory.POI)
                )
            )
        }

        return ImportResult("GPX", bundles, waypoints)
    }

    fun importKml(raw: String, fallbackName: String): ImportResult {
        val placemarkPos = raw.indexOf("<Placemark", ignoreCase = true)
        val docHeader = if (placemarkPos >= 0) raw.substring(0, placemarkPos) else raw
        val docName = unescapeXml(extractTag(docHeader, "name").orEmpty()).ifBlank { fallbackName }
        val placemarkRegex = Regex(
            """<Placemark\b[^>]*>(.*?)</Placemark>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val lineRegex = Regex(
            """<LineString\b[^>]*>.*?<coordinates>(.*?)</coordinates>.*?</LineString>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val pointRegex = Regex(
            """<Point\b[^>]*>.*?<coordinates>(.*?)</coordinates>.*?</Point>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val gxTrackRegex = Regex(
            """<gx:Track\b[^>]*>(.*?)</gx:Track>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val whenRegex = Regex("""<when>(.*?)</when>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val gxCoordRegex = Regex("""<gx:coord>(.*?)</gx:coord>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        val bundles = mutableListOf<ImportedTrackBundle>()
        val waypoints = mutableListOf<WaypointEntity>()
        val baseTime = System.currentTimeMillis()

        fun parseLineCoords(coordText: String, startTs: Long): List<TrackPointEntity> {
            val tokens = coordText.trim().split(Regex("\\s+"))
            val pts = mutableListOf<TrackPointEntity>()
            for ((j, tok) in tokens.withIndex()) {
                val parts = tok.split(',')
                if (parts.size < 2) continue
                val lon = parts[0].toDoubleOrNull() ?: continue
                val lat = parts[1].toDoubleOrNull() ?: continue
                if (!isValidLatLon(lat, lon)) continue
                val alt = parts.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = startTs + j * 2_000L,
                        latitude = lat,
                        longitude = lon,
                        altitudeM = alt,
                        provider = "kml"
                    )
                )
            }
            return pts
        }

        val placemarks = placemarkRegex.findAll(raw).toList()
        if (placemarks.isNotEmpty()) {
            placemarks.forEachIndexed { pIdx, pm ->
                val body = pm.groupValues[1]
                val pmName = unescapeXml(extractTag(body, "name").orEmpty()).ifBlank { docName }
                val pmDesc = unescapeXml(extractTag(body, "description").orEmpty())

                // 1. LineString tracks inside Placemark
                for (lm in lineRegex.findAll(body)) {
                    val pts = parseLineCoords(lm.groupValues[1], baseTime + pIdx * 60_000L)
                    if (pts.isNotEmpty()) {
                        val base = TrackEntity(
                            name = pmName,
                            notes = pmDesc,
                            startedAtMs = pts.first().timestampMs,
                            importedSource = "KML"
                        )
                        bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
                    }
                }

                // 2. Google Earth <gx:Track> inside Placemark
                for (gx in gxTrackRegex.findAll(body)) {
                    val gxBody = gx.groupValues[1]
                    val whenList = whenRegex.findAll(gxBody).map { parseIsoOrEpoch(it.groupValues[1]) }.toList()
                    val coordMatches = gxCoordRegex.findAll(gxBody).toList()
                    val pts = mutableListOf<TrackPointEntity>()
                    coordMatches.forEachIndexed { j, cm ->
                        val parts = cm.groupValues[1].trim().split(Regex("\\s+"))
                        if (parts.size < 2) return@forEachIndexed
                        val lon = parts[0].toDoubleOrNull() ?: return@forEachIndexed
                        val lat = parts[1].toDoubleOrNull() ?: return@forEachIndexed
                        if (!isValidLatLon(lat, lon)) return@forEachIndexed
                        val alt = parts.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                        val ts = whenList.getOrNull(j) ?: (baseTime + j * 2_000L)
                        pts.add(
                            TrackPointEntity(
                                trackId = 0L,
                                timestampMs = ts,
                                latitude = lat,
                                longitude = lon,
                                altitudeM = alt,
                                provider = "kml_gx"
                            )
                        )
                    }
                    if (pts.isNotEmpty()) {
                        val base = TrackEntity(
                            name = pmName,
                            notes = pmDesc,
                            startedAtMs = pts.first().timestampMs,
                            importedSource = "KML"
                        )
                        bundles.add(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
                    }
                }

                // 3. Point placemarks -> Waypoints
                for (ptm in pointRegex.findAll(body)) {
                    val tok = ptm.groupValues[1].trim().split(Regex("\\s+")).firstOrNull() ?: continue
                    val parts = tok.split(',')
                    if (parts.size < 2) continue
                    val lon = parts[0].toDoubleOrNull() ?: continue
                    val lat = parts[1].toDoubleOrNull() ?: continue
                    if (!isValidLatLon(lat, lon)) continue
                    val alt = parts.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                    waypoints.add(
                        WaypointEntity(
                            timestampMs = baseTime + pIdx * 1_000L,
                            latitude = lat,
                            longitude = lon,
                            altitudeM = alt,
                            title = pmName.ifBlank { "Waypoint" },
                            note = pmDesc,
                            category = WaypointCategory.POI
                        )
                    )
                }
            }
        } else {
            // Bare <LineString> outside <Placemark>
            for ((idx, m) in lineRegex.findAll(raw).withIndex()) {
                val pts = parseLineCoords(m.groupValues[1], baseTime + idx * 60_000L)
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
        }

        return ImportResult("KML", bundles, waypoints)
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
            if (!isValidLatLon(lat, lon)) continue
            val alt = if (c.length() >= 3) c.optDouble(2, 0.0).takeIf { it.isFinite() } ?: 0.0 else 0.0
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

    private fun isValidLatLon(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun mapGoogleActivityMode(rawType: String?): TransportMode = when (rawType?.uppercase()) {
        "WALKING", "ON_FOOT" -> TransportMode.WALKING
        "RUNNING" -> TransportMode.RUNNING
        "CYCLING" -> TransportMode.CYCLING
        "IN_PASSENGER_VEHICLE", "MOTORCYCLING", "IN_TAXI" -> TransportMode.DRIVING
        "IN_BUS", "IN_TRAIN", "IN_SUBWAY", "IN_TRAM", "IN_FERRY" -> TransportMode.TRANSIT
        "FLYING" -> TransportMode.FLIGHT
        else -> TransportMode.UNKNOWN
    }

    private fun unescapeXml(s: String): String {
        val stripped = s.trim().let {
            if (it.startsWith("<![CDATA[") && it.endsWith("]]>")) {
                it.removePrefix("<![CDATA[").removeSuffix("]]>")
            } else {
                it
            }
        }
        return stripped
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    private inline fun <reified T : Enum<T>> safeEnum(name: String?, fallback: T): T {
        if (name.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(name.trim().uppercase()) }.getOrDefault(fallback)
    }
}
