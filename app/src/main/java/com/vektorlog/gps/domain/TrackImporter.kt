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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException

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

data class StreamImportSummary(
    val sourceFormat: String,
    val tracksCount: Int,
    val pointsCount: Int,
    val waypointsCount: Int,
    val placesCount: Int,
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

    private const val PEEK_LIMIT_BYTES = 64 * 1024
    private const val MAX_IN_MEMORY_FALLBACK_BYTES = 24 * 1024 * 1024
    private const val MAX_BUFFERED_WAYPOINTS = 2_000
    const val DEFAULT_STREAM_BATCH_POINTS = 20_000

    internal enum class JsonStreamMode {
        GOOGLE_TIMELINE_STREAM,
        IN_MEMORY_JSON
    }

    private class TimelineStreamAccumulator(
        private val maxBufferedPoints: Int
    ) {
        private val dayBuckets = LinkedHashMap<LocalDate, MutableList<TrackPointEntity>>()
        private val pendingWaypoints = mutableListOf<WaypointEntity>()
        private var bufferedCount = 0

        var totalTracks: Int = 0
            private set
        var totalPoints: Int = 0
            private set
        var totalWaypoints: Int = 0
            private set

        fun addPoint(point: TrackPointEntity): List<ImportedTrackBundle> {
            val day = Instant.ofEpochMilli(point.timestampMs).atZone(ZoneOffset.UTC).toLocalDate()
            dayBuckets.getOrPut(day) { mutableListOf() }.add(point)
            bufferedCount++
            return if (bufferedCount >= maxBufferedPoints) {
                drainDays(keepDay = day)
            } else {
                emptyList()
            }
        }

        fun addWaypoint(waypoint: WaypointEntity): List<WaypointEntity> {
            pendingWaypoints.add(waypoint)
            return if (pendingWaypoints.size >= MAX_BUFFERED_WAYPOINTS) {
                drainWaypoints()
            } else {
                emptyList()
            }
        }

        fun drainAllDays(): List<ImportedTrackBundle> = drainDays(keepDay = null)

        fun drainWaypoints(): List<WaypointEntity> {
            if (pendingWaypoints.isEmpty()) return emptyList()
            val batch = pendingWaypoints.toList()
            pendingWaypoints.clear()
            totalWaypoints += batch.size
            return batch
        }

        private fun drainDays(keepDay: LocalDate?): List<ImportedTrackBundle> {
            if (dayBuckets.isEmpty()) return emptyList()
            val candidates = dayBuckets.keys.filter { it != keepDay }.sorted()
            val targetDays = if (candidates.isEmpty()) dayBuckets.keys.sorted() else candidates
            val bundles = ArrayList<ImportedTrackBundle>(targetDays.size)
            for (day in targetDays) {
                val pts = dayBuckets.remove(day) ?: continue
                if (pts.isEmpty()) continue
                pts.sortBy { it.timestampMs }
                bufferedCount -= pts.size
                totalPoints += pts.size
                val base = TrackEntity(
                    name = "Timeline $day",
                    notes = "Imported from Google Maps Timeline",
                    startedAtMs = pts.first().timestampMs,
                    profileName = "GOOGLE_TIMELINE",
                    importedSource = "GOOGLE_TIMELINE"
                )
                bundles.add(
                    ImportedTrackBundle(
                        track = TrackEditorEngine.recomputeTrackMetadata(base, pts),
                        points = pts
                    )
                )
            }
            totalTracks += bundles.size
            return bundles
        }
    }

    /**
     * Streaming, OOM-safe import from an [InputStream].
     * Google Maps Timeline exports (`Records.json` `locations[]`, `semanticSegments[]`, `rawSignals[]`)
     * are parsed directly from the stream with O(1) parser memory (no full-file `String` or `JSONObject`).
     */
    fun importStream(
        inputStream: InputStream,
        fallbackName: String = "Imported Track"
    ): ImportResult {
        val allTracks = mutableListOf<ImportedTrackBundle>()
        val allWaypoints = mutableListOf<WaypointEntity>()
        val allPlaces = mutableListOf<SavedPlaceEntity>()
        val waypointTrackMap = HashMap<Int, Int>()

        val summary = importStreamBatchedSync(
            inputStream = inputStream,
            fallbackName = fallbackName,
            maxBufferedPoints = Int.MAX_VALUE,
            onTrackBatch = { batch -> allTracks.addAll(batch) },
            onWaypoints = { wpts, wptMap ->
                val baseIdx = allWaypoints.size
                allWaypoints.addAll(wpts)
                wptMap.forEach { (k, v) -> waypointTrackMap[baseIdx + k] = v }
            },
            onPlaces = { places -> allPlaces.addAll(places) }
        )
        return ImportResult(
            sourceFormat = summary.sourceFormat,
            tracks = allTracks,
            waypoints = allWaypoints,
            places = allPlaces,
            warnings = summary.warnings,
            waypointTrackIndexMap = waypointTrackMap
        )
    }

    /**
     * Suspend-capable, constant-memory batched stream importer for persisting 100 MB+ Google Takeout
     * `Records.json` archives directly into Room SQLite without holding all points in heap.
     */
    suspend fun importStreamBatched(
        inputStream: InputStream,
        fallbackName: String = "Imported Track",
        maxBufferedPoints: Int = DEFAULT_STREAM_BATCH_POINTS,
        onTrackBatch: suspend (List<ImportedTrackBundle>) -> Unit,
        onWaypoints: suspend (List<WaypointEntity>, Map<Int, Int>, String) -> Unit,
        onPlaces: suspend (List<SavedPlaceEntity>) -> Unit
    ): StreamImportSummary {
        val bis = BufferedInputStream(inputStream, PEEK_LIMIT_BYTES + 1024)
        val header = peekUtf8Header(bis)
        if (header.isEmpty()) {
            return StreamImportSummary("EMPTY", 0, 0, 0, 0, listOf("Empty file"))
        }

        return when {
            header.startsWith("{") -> {
                if (classifyJsonStreamMode(header) == JsonStreamMode.IN_MEMORY_JSON) {
                    val text = readBoundedUtf8(bis, MAX_IN_MEMORY_FALLBACK_BYTES)
                        ?: return StreamImportSummary(
                            "TOO_LARGE",
                            0, 0, 0, 0,
                            listOf("File exceeds 24 MB non-streaming limit")
                        )
                    emitImportResultSuspend(importJsonAuto(text, fallbackName), onTrackBatch, onWaypoints, onPlaces)
                } else {
                    streamGoogleTimeline(
                        reader = InputStreamReader(bis, Charsets.UTF_8),
                        maxBufferedPoints = maxBufferedPoints.coerceAtLeast(1),
                        onTrackBatch = { batch -> onTrackBatch(batch) },
                        onWaypoints = { wpts -> onWaypoints(wpts, emptyMap(), "GOOGLE_TIMELINE") }
                    )
                }
            }
            header.startsWith("<") || header.contains("<gpx", ignoreCase = true) ||
                header.contains("<kml", ignoreCase = true) ||
                header.contains("<TrainingCenterDatabase", ignoreCase = true) ||
                looksLikeNmea(header) -> {
                val text = readBoundedUtf8(bis, MAX_IN_MEMORY_FALLBACK_BYTES)
                    ?: return StreamImportSummary(
                        "TOO_LARGE",
                        0, 0, 0, 0,
                        listOf("File exceeds 24 MB limit")
                    )
                emitImportResultSuspend(importAuto(text, fallbackName), onTrackBatch, onWaypoints, onPlaces)
            }
            else -> StreamImportSummary("UNKNOWN", 0, 0, 0, 0, listOf("Unrecognized file format"))
        }
    }

    /**
     * Synchronous batched stream importer for JVM tests and non-coroutine callers.
     */
    fun importStreamBatchedSync(
        inputStream: InputStream,
        fallbackName: String = "Imported Track",
        maxBufferedPoints: Int = DEFAULT_STREAM_BATCH_POINTS,
        onTrackBatch: (List<ImportedTrackBundle>) -> Unit,
        onWaypoints: (List<WaypointEntity>, Map<Int, Int>) -> Unit = { _, _ -> },
        onPlaces: (List<SavedPlaceEntity>) -> Unit = {}
    ): StreamImportSummary {
        val bis = BufferedInputStream(inputStream, PEEK_LIMIT_BYTES + 1024)
        val header = peekUtf8Header(bis)
        if (header.isEmpty()) {
            return StreamImportSummary("EMPTY", 0, 0, 0, 0, listOf("Empty file"))
        }

        return when {
            header.startsWith("{") -> {
                if (classifyJsonStreamMode(header) == JsonStreamMode.IN_MEMORY_JSON) {
                    val text = readBoundedUtf8(bis, MAX_IN_MEMORY_FALLBACK_BYTES)
                        ?: return StreamImportSummary(
                            "TOO_LARGE",
                            0, 0, 0, 0,
                            listOf("File exceeds 24 MB non-streaming limit")
                        )
                    emitImportResultSync(importJsonAuto(text, fallbackName), onTrackBatch, onWaypoints, onPlaces)
                } else {
                    streamGoogleTimeline(
                        reader = InputStreamReader(bis, Charsets.UTF_8),
                        maxBufferedPoints = maxBufferedPoints.coerceAtLeast(1),
                        onTrackBatch = onTrackBatch,
                        onWaypoints = { wpts -> onWaypoints(wpts, emptyMap()) }
                    )
                }
            }
            header.startsWith("<") || header.contains("<gpx", ignoreCase = true) ||
                header.contains("<kml", ignoreCase = true) ||
                header.contains("<TrainingCenterDatabase", ignoreCase = true) ||
                looksLikeNmea(header) -> {
                val text = readBoundedUtf8(bis, MAX_IN_MEMORY_FALLBACK_BYTES)
                    ?: return StreamImportSummary(
                        "TOO_LARGE",
                        0, 0, 0, 0,
                        listOf("File exceeds 24 MB limit")
                    )
                emitImportResultSync(importAuto(text, fallbackName), onTrackBatch, onWaypoints, onPlaces)
            }
            else -> StreamImportSummary("UNKNOWN", 0, 0, 0, 0, listOf("Unrecognized file format"))
        }
    }

    private fun peekUtf8Header(bis: BufferedInputStream): String {
        bis.mark(PEEK_LIMIT_BYTES + 1)
        val buf = ByteArray(PEEK_LIMIT_BYTES)
        var total = 0
        while (total < buf.size) {
            val n = bis.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        bis.reset()
        if (total == 0) return ""
        return String(buf, 0, total, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
    }

    /**
     * Classifies JSON format by inspecting TOP-LEVEL object keys only within the peek window.
     * Avoids false positives from nested properties (e.g. GeoJSON property named "locations",
     * or Google Timeline metadata preamble containing `"type": "Point"`) and supports
     * arbitrary key ordering (e.g. `"tracks"` or `"features"` appearing before `"format"`/`"type"`).
     */
    internal fun classifyJsonStreamMode(header: String): JsonStreamMode {
        val scanner = StreamingJsonScanner(StringReader(header))
        var mode: JsonStreamMode? = null
        try {
            scanner.forEachObjectEntry { topKey ->
                when (topKey) {
                    "locations", "semanticSegments", "rawSignals" -> {
                        mode = JsonStreamMode.GOOGLE_TIMELINE_STREAM
                        return mode!!
                    }
                    "format" -> {
                        val v = scanner.nextPrimitiveRaw()
                        if (v == "vektorlog_backup") {
                            mode = JsonStreamMode.IN_MEMORY_JSON
                            return mode!!
                        }
                    }
                    "type" -> {
                        val v = scanner.nextPrimitiveRaw()
                        if (v.equals("FeatureCollection", ignoreCase = true) ||
                            v.equals("Feature", ignoreCase = true) ||
                            v.equals("LineString", ignoreCase = true) ||
                            v.equals("MultiLineString", ignoreCase = true) ||
                            v.equals("Point", ignoreCase = true)
                        ) {
                            mode = JsonStreamMode.IN_MEMORY_JSON
                            return mode!!
                        }
                    }
                    "tracks", "features", "coordinates" -> {
                        if (scanner.peekNonWhitespace() == '['.code) {
                            mode = JsonStreamMode.IN_MEMORY_JSON
                            return mode!!
                        }
                        scanner.skipValue()
                    }
                    "geometry" -> {
                        if (scanner.peekNonWhitespace() == '{'.code) {
                            mode = JsonStreamMode.IN_MEMORY_JSON
                            return mode!!
                        }
                        scanner.skipValue()
                    }
                    else -> scanner.skipValue()
                }
            }
        } catch (_: Exception) {
            // Reached end of peek buffer inside a large top-level value (e.g. >64 KB metadata preamble)
        }
        return mode ?: JsonStreamMode.GOOGLE_TIMELINE_STREAM
    }

    private fun readBoundedUtf8(bis: BufferedInputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(minOf(65_536, maxBytes))
        val chunk = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = bis.read(chunk)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(chunk, 0, n)
        }
        return out.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
    }

    private suspend fun emitImportResultSuspend(
        result: ImportResult,
        onTrackBatch: suspend (List<ImportedTrackBundle>) -> Unit,
        onWaypoints: suspend (List<WaypointEntity>, Map<Int, Int>, String) -> Unit,
        onPlaces: suspend (List<SavedPlaceEntity>) -> Unit
    ): StreamImportSummary {
        if (result.tracks.isNotEmpty()) onTrackBatch(result.tracks)
        if (result.waypoints.isNotEmpty()) onWaypoints(result.waypoints, result.waypointTrackIndexMap, result.sourceFormat)
        if (result.places.isNotEmpty()) onPlaces(result.places)
        return StreamImportSummary(
            sourceFormat = result.sourceFormat,
            tracksCount = result.tracks.size,
            pointsCount = result.tracks.sumOf { it.points.size },
            waypointsCount = result.waypoints.size,
            placesCount = result.places.size,
            warnings = result.warnings
        )
    }

    private fun emitImportResultSync(
        result: ImportResult,
        onTrackBatch: (List<ImportedTrackBundle>) -> Unit,
        onWaypoints: (List<WaypointEntity>, Map<Int, Int>) -> Unit,
        onPlaces: (List<SavedPlaceEntity>) -> Unit
    ): StreamImportSummary {
        if (result.tracks.isNotEmpty()) onTrackBatch(result.tracks)
        if (result.waypoints.isNotEmpty()) onWaypoints(result.waypoints, result.waypointTrackIndexMap)
        if (result.places.isNotEmpty()) onPlaces(result.places)
        return StreamImportSummary(
            sourceFormat = result.sourceFormat,
            tracksCount = result.tracks.size,
            pointsCount = result.tracks.sumOf { it.points.size },
            waypointsCount = result.waypoints.size,
            placesCount = result.places.size,
            warnings = result.warnings
        )
    }

    private inline fun streamGoogleTimeline(
        reader: Reader,
        maxBufferedPoints: Int,
        onTrackBatch: (List<ImportedTrackBundle>) -> Unit,
        onWaypoints: (List<WaypointEntity>) -> Unit
    ): StreamImportSummary {
        val scanner = StreamingJsonScanner(reader)
        val acc = TimelineStreamAccumulator(maxBufferedPoints)
        var sawTimelineKey = false

        val parseError: Exception? = try {
            scanner.forEachObjectEntry { topKey ->
                when (topKey) {
                    "locations" -> {
                        sawTimelineKey = true
                        if (scanner.peekNonWhitespace() != '['.code) {
                            scanner.skipValue()
                        } else {
                            scanner.forEachArrayElement {
                                val pt = readTakeoutLocationObject(scanner)
                                if (pt != null) {
                                    val batch = acc.addPoint(pt)
                                    if (batch.isNotEmpty()) onTrackBatch(batch)
                                }
                            }
                        }
                    }
                    "semanticSegments" -> {
                        sawTimelineKey = true
                        if (scanner.peekNonWhitespace() != '['.code) {
                            scanner.skipValue()
                        } else {
                            scanner.forEachArrayElement {
                                val (segPts, segWpt) = readSemanticSegmentObject(scanner)
                                for (pt in segPts) {
                                    val batch = acc.addPoint(pt)
                                    if (batch.isNotEmpty()) onTrackBatch(batch)
                                }
                                if (segWpt != null) {
                                    val wptBatch = acc.addWaypoint(segWpt)
                                    if (wptBatch.isNotEmpty()) onWaypoints(wptBatch)
                                }
                            }
                        }
                    }
                    "rawSignals" -> {
                        sawTimelineKey = true
                        if (scanner.peekNonWhitespace() != '['.code) {
                            scanner.skipValue()
                        } else {
                            scanner.forEachArrayElement {
                                val pt = readRawSignalObject(scanner)
                                if (pt != null) {
                                    val batch = acc.addPoint(pt)
                                    if (batch.isNotEmpty()) onTrackBatch(batch)
                                }
                            }
                        }
                    }
                    else -> scanner.skipValue()
                }
            }
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IllegalArgumentException) {
            e
        } catch (e: IOException) {
            e
        }

        if (parseError != null) {
            return StreamImportSummary(
                sourceFormat = "JSON_ERROR",
                tracksCount = acc.totalTracks,
                pointsCount = acc.totalPoints,
                waypointsCount = acc.totalWaypoints,
                placesCount = 0,
                warnings = listOf("Invalid JSON: ${parseError.message}")
            )
        }

        val remainingDays = acc.drainAllDays()
        if (remainingDays.isNotEmpty()) onTrackBatch(remainingDays)
        val remainingWpts = acc.drainWaypoints()
        if (remainingWpts.isNotEmpty()) onWaypoints(remainingWpts)

        if (!sawTimelineKey) {
            return StreamImportSummary(
                sourceFormat = "JSON_UNKNOWN",
                tracksCount = 0,
                pointsCount = 0,
                waypointsCount = 0,
                placesCount = 0,
                warnings = listOf("Unsupported JSON schema")
            )
        }
        val warnings = if (acc.totalPoints == 0) listOf("No location points found") else emptyList()
        return StreamImportSummary(
            sourceFormat = "GOOGLE_TIMELINE",
            tracksCount = acc.totalTracks,
            pointsCount = acc.totalPoints,
            waypointsCount = acc.totalWaypoints,
            placesCount = 0,
            warnings = warnings
        )
    }

    private fun readTakeoutLocationObject(scanner: StreamingJsonScanner): TrackPointEntity? {
        if (scanner.peekNonWhitespace() != '{'.code) {
            scanner.skipValue()
            return null
        }
        var latE7: Long? = null
        var lonE7: Long? = null
        var timestampRaw: String? = null
        var timestampMsVal: Long? = null
        var altitude = 0.0
        var accuracy = 20f
        var velocity = 0f

        scanner.forEachObjectEntry { field ->
            when (field) {
                "latitudeE7" -> latE7 = scanner.nextLongOrNull()
                "longitudeE7" -> lonE7 = scanner.nextLongOrNull()
                "timestamp" -> timestampRaw = scanner.nextPrimitiveRaw()
                "timestampMs" -> timestampMsVal = scanner.nextLongOrNull()
                "altitude" -> altitude = scanner.nextDoubleOrNull() ?: 0.0
                "accuracy" -> accuracy = (scanner.nextDoubleOrNull() ?: 20.0).toFloat().coerceAtLeast(0f)
                "velocity" -> velocity = (scanner.nextDoubleOrNull() ?: 0.0).toFloat().coerceAtLeast(0f)
                else -> scanner.skipValue()
            }
        }

        val rLat = latE7 ?: return null
        val rLon = lonE7 ?: return null
        val lat = rLat / 1e7
        val lon = rLon / 1e7
        if (!isValidLatLon(lat, lon)) return null
        val ts = parseIsoOrEpoch(timestampRaw) ?: timestampMsVal ?: return null
        return TrackPointEntity(
            trackId = 0L,
            timestampMs = ts,
            latitude = lat,
            longitude = lon,
            altitudeM = altitude,
            accuracyM = accuracy,
            speedMps = velocity,
            provider = "google_takeout"
        )
    }

    private fun readSemanticSegmentObject(
        scanner: StreamingJsonScanner
    ): Pair<List<TrackPointEntity>, WaypointEntity?> {
        if (scanner.peekNonWhitespace() != '{'.code) {
            scanner.skipValue()
            return emptyList<TrackPointEntity>() to null
        }
        var startTs: Long? = null
        var endTs: Long? = null
        val rawPathEntries = mutableListOf<Pair<Pair<Double, Double>, Long?>>()
        var actStart: Pair<Double, Double>? = null
        var actEnd: Pair<Double, Double>? = null
        var actMode: TransportMode = TransportMode.UNKNOWN
        var visitCoord: Pair<Double, Double>? = null
        var visitType: String? = null

        scanner.forEachObjectEntry { field ->
            when (field) {
                "startTime" -> startTs = parseIsoOrEpoch(scanner.nextPrimitiveRaw())
                "endTime" -> endTs = parseIsoOrEpoch(scanner.nextPrimitiveRaw())
                "timelinePath" -> {
                    if (scanner.peekNonWhitespace() != '['.code) {
                        scanner.skipValue()
                    } else {
                        scanner.forEachArrayElement {
                            if (scanner.peekNonWhitespace() != '{'.code) {
                                scanner.skipValue()
                            } else {
                                var ptCoord: Pair<Double, Double>? = null
                                var ptTime: Long? = null
                                scanner.forEachObjectEntry { pk ->
                                    when (pk) {
                                        "point" -> ptCoord = parseGooglePointString(scanner.nextPrimitiveRaw())
                                        "time" -> ptTime = parseIsoOrEpoch(scanner.nextPrimitiveRaw())
                                        else -> scanner.skipValue()
                                    }
                                }
                                ptCoord?.let { rawPathEntries.add(it to ptTime) }
                            }
                        }
                    }
                }
                "activity" -> {
                    if (scanner.peekNonWhitespace() != '{'.code) {
                        scanner.skipValue()
                    } else {
                        scanner.forEachObjectEntry { ak ->
                            when (ak) {
                                "start" -> actStart = readLatLngObject(scanner)
                                "end" -> actEnd = readLatLngObject(scanner)
                                "topCandidate" -> {
                                    if (scanner.peekNonWhitespace() != '{'.code) {
                                        scanner.skipValue()
                                    } else {
                                        scanner.forEachObjectEntry { tk ->
                                            if (tk == "type") {
                                                actMode = mapGoogleActivityMode(scanner.nextPrimitiveRaw())
                                            } else {
                                                scanner.skipValue()
                                            }
                                        }
                                    }
                                }
                                else -> scanner.skipValue()
                            }
                        }
                    }
                }
                "visit" -> {
                    if (scanner.peekNonWhitespace() != '{'.code) {
                        scanner.skipValue()
                    } else {
                        scanner.forEachObjectEntry { vk ->
                            if (vk == "topCandidate" && scanner.peekNonWhitespace() == '{'.code) {
                                scanner.forEachObjectEntry { tk ->
                                    when (tk) {
                                        "semanticType" -> visitType = scanner.nextPrimitiveRaw()
                                        "placeLocation" -> visitCoord = readLatLngObject(scanner)
                                        else -> scanner.skipValue()
                                    }
                                }
                            } else {
                                scanner.skipValue()
                            }
                        }
                    }
                }
                else -> scanner.skipValue()
            }
        }

        val pts = mutableListOf<TrackPointEntity>()
        if (rawPathEntries.isNotEmpty()) {
            for ((coord, ts) in rawPathEntries) {
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = ts ?: startTs ?: System.currentTimeMillis(),
                        latitude = coord.first,
                        longitude = coord.second,
                        provider = "google_timeline"
                    )
                )
            }
        } else {
            val s = actStart
            val sTs = startTs
            if (s != null && sTs != null) {
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = sTs,
                        latitude = s.first,
                        longitude = s.second,
                        transportMode = actMode,
                        provider = "google_timeline"
                    )
                )
            }
            val e = actEnd
            val eTs = endTs
            if (e != null && eTs != null) {
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = eTs,
                        latitude = e.first,
                        longitude = e.second,
                        transportMode = actMode,
                        provider = "google_timeline"
                    )
                )
            }
        }

        val wpt = visitCoord?.let { vc ->
            WaypointEntity(
                timestampMs = startTs ?: System.currentTimeMillis(),
                latitude = vc.first,
                longitude = vc.second,
                title = visitType.orEmpty().ifBlank { "Google Timeline Visit" },
                note = "Imported from Google Timeline",
                category = WaypointCategory.POI
            )
        }
        return pts to wpt
    }

    private fun readLatLngObject(scanner: StreamingJsonScanner): Pair<Double, Double>? {
        val next = scanner.peekNonWhitespace()
        if (next == '"'.code) {
            return parseGooglePointString(scanner.nextPrimitiveRaw())
        }
        if (next != '{'.code) {
            scanner.skipValue()
            return null
        }
        var coord: Pair<Double, Double>? = null
        scanner.forEachObjectEntry { k ->
            if (k.equals("latLng", ignoreCase = true)) {
                coord = parseGooglePointString(scanner.nextPrimitiveRaw())
            } else {
                scanner.skipValue()
            }
        }
        return coord
    }

    private fun readRawSignalObject(scanner: StreamingJsonScanner): TrackPointEntity? {
        if (scanner.peekNonWhitespace() != '{'.code) {
            scanner.skipValue()
            return null
        }
        var result: TrackPointEntity? = null
        scanner.forEachObjectEntry { key ->
            if (key == "position" && scanner.peekNonWhitespace() == '{'.code) {
                var coord: Pair<Double, Double>? = null
                var ts: Long? = null
                var alt = 0.0
                var acc = 20f
                var spd = 0f
                scanner.forEachObjectEntry { pk ->
                    when {
                        pk.equals("latLng", ignoreCase = true) -> coord = parseGooglePointString(scanner.nextPrimitiveRaw())
                        pk == "timestamp" -> ts = parseIsoOrEpoch(scanner.nextPrimitiveRaw())
                        pk == "altitudeMeters" -> alt = scanner.nextDoubleOrNull() ?: 0.0
                        pk == "accuracyMeters" -> acc = (scanner.nextDoubleOrNull() ?: 20.0).toFloat().coerceAtLeast(0f)
                        pk == "speedMetersPerSecond" -> spd = (scanner.nextDoubleOrNull() ?: 0.0).toFloat().coerceAtLeast(0f)
                        else -> scanner.skipValue()
                    }
                }
                val c = coord
                val t = ts
                if (c != null && t != null) {
                    result = TrackPointEntity(
                        trackId = 0L,
                        timestampMs = t,
                        latitude = c.first,
                        longitude = c.second,
                        altitudeM = alt,
                        accuracyM = acc,
                        speedMps = spd,
                        provider = "google_timeline_raw"
                    )
                }
            } else {
                scanner.skipValue()
            }
        }
        return result
    }

    fun importAuto(rawContent: String, fallbackName: String = "Imported Track"): ImportResult {
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) {
            return ImportResult("EMPTY", emptyList(), warnings = listOf("Empty file"))
        }
        return when {
            trimmed.startsWith("{") -> importJsonAuto(trimmed, fallbackName)
            trimmed.contains("<gpx", ignoreCase = true) -> importGpx(trimmed, fallbackName)
            trimmed.contains("<kml", ignoreCase = true) -> importKml(trimmed, fallbackName)
            trimmed.contains("<TrainingCenterDatabase", ignoreCase = true) -> importTcx(trimmed, fallbackName)
            looksLikeNmea(trimmed) -> importNmea0183(trimmed, fallbackName)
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
                if (!loc.has("latitudeE7") || !loc.has("longitudeE7") ||
                    loc.isNull("latitudeE7") || loc.isNull("longitudeE7")
                ) continue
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

    /**
     * Imports Garmin Training Center XML (TCX) activities into VektorLog tracks.
     */
    fun importTcx(raw: String, fallbackName: String): ImportResult {
        val activityRegex = Regex("""<Activity\b([^>]*)>(.*?)</Activity>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val tpRegex = Regex("""<Trackpoint\b[^>]*>(.*?)</Trackpoint>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val bundles = mutableListOf<ImportedTrackBundle>()
        val baseTime = System.currentTimeMillis()

        val activities = activityRegex.findAll(raw).toList()
        val blocks = if (activities.isNotEmpty()) {
            activities.map { it.groupValues[1] to it.groupValues[2] }
        } else {
            listOf("" to raw)
        }

        blocks.forEachIndexed { idx, (attrs, body) ->
            val sportAttr = Regex("""Sport\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1)
            val mode = when (sportAttr?.lowercase()) {
                "running" -> TransportMode.RUNNING
                "biking", "cycling" -> TransportMode.CYCLING
                else -> TransportMode.UNKNOWN
            }
            val notes = (extractTag(body, "Notes") ?: extractTag(body, "Name"))
                ?.let(::unescapeXml)?.takeIf { it.isNotBlank() }
            val trackName = notes ?: if (blocks.size == 1) fallbackName else "$fallbackName #${idx + 1}"

            val pts = mutableListOf<TrackPointEntity>()
            for ((pIdx, tpMatch) in tpRegex.findAll(body).withIndex()) {
                val tpBody = tpMatch.groupValues[1]
                val lat = extractTag(tpBody, "LatitudeDegrees")?.toDoubleOrNull() ?: continue
                val lon = extractTag(tpBody, "LongitudeDegrees")?.toDoubleOrNull() ?: continue
                if (!isValidLatLon(lat, lon)) continue
                val alt = extractTag(tpBody, "AltitudeMeters")?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                val ts = parseIsoOrEpoch(extractTag(tpBody, "Time")) ?: (baseTime + pIdx * 2_000L)
                pts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = ts,
                        latitude = lat,
                        longitude = lon,
                        altitudeM = alt,
                        transportMode = mode,
                        provider = "tcx"
                    )
                )
            }
            if (pts.isNotEmpty()) {
                pts.sortBy { it.timestampMs }
                val base = TrackEntity(
                    name = trackName,
                    startedAtMs = pts.first().timestampMs,
                    transportMode = mode,
                    importedSource = "TCX"
                )
                bundles.add(
                    ImportedTrackBundle(
                        TrackEditorEngine.recomputeTrackMetadata(base, pts, preserveManualMode = mode != TransportMode.UNKNOWN),
                        pts
                    )
                )
            }
        }
        return ImportResult("TCX", bundles)
    }

    /**
     * Imports NMEA 0183 logs ($GPRMC/$GNRMC/$GLRMC/$GARMC + $GPGGA/$GNGGA/$GLGGA/$GAGGA)
     * into a VektorLog track, validating XOR *CS checksums, preserving fractional seconds,
     * matching GGA altitude/satellites strictly by UTC epoch (supporting both GGA-before-RMC
     * and RMC-before-GGA ordering), and falling back cleanly to GGA-only captures.
     */
    fun importNmea0183(raw: String, fallbackName: String): ImportResult {
        val rmcPts = mutableListOf<TrackPointEntity>()
        val ggaFallbackPts = mutableListOf<TrackPointEntity>()
        var lastRmcTimeKey: String? = null
        var pendingGgaTimeKey: String? = null
        var pendingGgaAltM = 0.0
        var pendingGgaSats = 0
        var lastKnownAltM = 0.0
        var lastKnownSats = 0
        var fallbackDate = LocalDate.now(ZoneOffset.UTC)
        val baseTime = System.currentTimeMillis()

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("$")) continue
            val starIdx = line.indexOf('*')
            val body = if (starIdx > 1) {
                val expectedCs = line.substring(starIdx + 1).take(2).uppercase()
                val rawBody = line.substring(1, starIdx)
                if (expectedCs.length == 2 && TrackExporter.nmeaChecksum(rawBody) != expectedCs) {
                    continue // Skip corrupted NMEA sentence failing XOR checksum
                }
                rawBody
            } else {
                line.substring(1)
            }
            val fields = body.split(',')
            if (fields.size < 10) continue
            val sentence = fields[0].uppercase()

            if (sentence.endsWith("GGA")) {
                val fixQuality = fields.getOrNull(6)?.toIntOrNull() ?: 0
                val timeField = fields.getOrNull(1)?.trim().orEmpty()
                val timeKey = normalizeNmeaTimeKey(timeField)
                val alt = fields.getOrNull(9)?.toDoubleOrNull()?.takeIf { it.isFinite() }
                val sats = fields.getOrNull(7)?.toIntOrNull()?.takeIf { it >= 0 }
                if (alt != null) {
                    pendingGgaAltM = alt
                    lastKnownAltM = alt
                }
                if (sats != null) {
                    pendingGgaSats = sats
                    lastKnownSats = sats
                }
                pendingGgaTimeKey = timeKey

                // Only enrich the previous RMC point if this GGA belongs to the EXACT same UTC epoch
                if (rmcPts.isNotEmpty() && timeKey != null && timeKey == lastRmcTimeKey) {
                    val last = rmcPts.last()
                    rmcPts[rmcPts.lastIndex] = last.copy(
                        altitudeM = alt ?: last.altitudeM,
                        satellitesUsed = sats ?: last.satellitesUsed
                    )
                }

                // Also collect valid GGA fixes in case the log contains GGA sentences without RMC
                if (fixQuality > 0) {
                    val lat = parseNmeaDegMin(fields.getOrNull(2), fields.getOrNull(3))
                    val lon = parseNmeaDegMin(fields.getOrNull(4), fields.getOrNull(5))
                    if (lat != null && lon != null && isValidLatLon(lat, lon)) {
                        val ts = parseNmeaUtcMillis(fallbackDate, timeField) ?: (baseTime + ggaFallbackPts.size * 1_000L)
                        ggaFallbackPts.add(
                            TrackPointEntity(
                                trackId = 0L,
                                timestampMs = ts,
                                latitude = lat,
                                longitude = lon,
                                altitudeM = alt ?: lastKnownAltM,
                                satellitesUsed = sats ?: lastKnownSats,
                                provider = "nmea"
                            )
                        )
                    }
                }
            } else if (sentence.endsWith("RMC")) {
                if (fields.getOrNull(2)?.uppercase() != "A") continue
                val lat = parseNmeaDegMin(fields.getOrNull(3), fields.getOrNull(4)) ?: continue
                val lon = parseNmeaDegMin(fields.getOrNull(5), fields.getOrNull(6)) ?: continue
                if (!isValidLatLon(lat, lon)) continue

                val speedKnots = fields.getOrNull(7)?.toFloatOrNull() ?: 0f
                val course = fields.getOrNull(8)?.toFloatOrNull() ?: 0f
                val dateField = fields.getOrNull(9)
                if (dateField != null && dateField.length == 6) {
                    val dd = dateField.substring(0, 2).toIntOrNull()
                    val mm = dateField.substring(2, 4).toIntOrNull()
                    val yy = dateField.substring(4, 6).toIntOrNull()
                    if (dd != null && mm != null && yy != null && mm in 1..12 && dd in 1..31) {
                        runCatching { LocalDate.of(2000 + yy, mm, dd) }.getOrNull()?.let { fallbackDate = it }
                    }
                }
                val timeField = fields.getOrNull(1)?.trim().orEmpty()
                val timeKey = normalizeNmeaTimeKey(timeField)
                val ts = parseNmeaUtcMillis(fallbackDate, timeField) ?: (baseTime + rmcPts.size * 1_000L)
                val matchedGga = timeKey != null && timeKey == pendingGgaTimeKey
                val alt = if (matchedGga) pendingGgaAltM else lastKnownAltM
                val sats = if (matchedGga) pendingGgaSats else lastKnownSats
                lastRmcTimeKey = timeKey

                rmcPts.add(
                    TrackPointEntity(
                        trackId = 0L,
                        timestampMs = ts,
                        latitude = lat,
                        longitude = lon,
                        altitudeM = alt,
                        speedMps = (speedKnots / 1.943844f).coerceAtLeast(0f),
                        bearingDeg = course,
                        satellitesUsed = sats,
                        provider = "nmea"
                    )
                )
            }
        }

        val pts = if (rmcPts.isNotEmpty()) rmcPts else ggaFallbackPts
        if (pts.isEmpty()) {
            return ImportResult("NMEA", emptyList(), warnings = listOf("No valid NMEA RMC/GGA fixes found"))
        }
        pts.sortBy { it.timestampMs }
        val base = TrackEntity(
            name = fallbackName,
            startedAtMs = pts.first().timestampMs,
            importedSource = "NMEA"
        )
        return ImportResult(
            sourceFormat = "NMEA",
            tracks = listOf(ImportedTrackBundle(TrackEditorEngine.recomputeTrackMetadata(base, pts), pts))
        )
    }

    private fun looksLikeNmea(text: String): Boolean {
        val upper = text.uppercase()
        return upper.contains("\$GPRMC") || upper.contains("\$GNRMC") ||
            upper.contains("\$GLRMC") || upper.contains("\$GARMC") || upper.contains("\$GBRMC") ||
            upper.contains("\$GPGGA") || upper.contains("\$GNGGA") ||
            upper.contains("\$GLGGA") || upper.contains("\$GAGGA") || upper.contains("\$GBGGA")
    }

    private fun normalizeNmeaTimeKey(timeField: String): String? {
        if (timeField.length < 6) return null
        val hhmmss = timeField.substring(0, 6)
        if (!hhmmss.all { it.isDigit() }) return null
        val dot = timeField.indexOf('.')
        val frac = if (dot >= 6) timeField.substring(dot + 1).take(3).padEnd(3, '0') else "000"
        return "$hhmmss.$frac"
    }

    private fun parseNmeaUtcMillis(date: LocalDate, timeField: String): Long? {
        if (timeField.length < 6) return null
        val hh = timeField.substring(0, 2).toIntOrNull() ?: return null
        val mi = timeField.substring(2, 4).toIntOrNull() ?: return null
        val ss = timeField.substring(4, 6).toIntOrNull() ?: return null
        val dot = timeField.indexOf('.')
        val millis = if (dot >= 6) {
            val fracStr = timeField.substring(dot + 1).takeWhile { it.isDigit() }
            if (fracStr.isEmpty()) 0 else (("0.$fracStr").toDoubleOrNull()?.times(1000.0)?.toInt() ?: 0).coerceIn(0, 999)
        } else 0
        return runCatching {
            date.atTime(hh.coerceIn(0, 23), mi.coerceIn(0, 59), ss.coerceIn(0, 59), millis * 1_000_000)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()
    }

    private fun parseNmeaDegMin(raw: String?, hem: String?): Double? {
        if (raw.isNullOrBlank() || hem.isNullOrBlank()) return null
        val dot = raw.indexOf('.')
        val degLen = if (dot >= 4) dot - 2 else return null
        val deg = raw.substring(0, degLen).toDoubleOrNull() ?: return null
        val min = raw.substring(degLen).toDoubleOrNull() ?: return null
        val sign = if (hem.uppercase() == "S" || hem.uppercase() == "W") -1.0 else 1.0
        return sign * (deg + min / 60.0)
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
