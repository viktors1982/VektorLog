package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import java.security.SecureRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

data class PrivacyExportOptions(
    val redactPrivacyZones: Boolean = true,
    /** Trims this many meters from BOTH start and end of the track to hide origin/destination addresses. */
    val endpointTrimMeters: Double = 0.0,
    /**
     * Planar Laplace Differential Privacy (Geo-Indistinguishability) mean noise radius in meters.
     * 0.0 = disabled. E.g. 50.0 adds epsilon-differentially-private 2D Laplace perturbation (~50m expected radius).
     */
    val geoIndistinguishabilityRadiusMeters: Double = 0.0,
    /**
     * Shifts all timestamps to a fixed neutral epoch (2000-01-01T00:00:00Z), preserving exact
     * relative durations/speeds while stripping date & time-of-day routine fingerprints.
     */
    val stripTimestamps: Boolean = false
)

data class ObfuscationResult(
    val points: List<TrackPointEntity>,
    val waypoints: List<WaypointEntity>,
    val privacyZoneRedactedPoints: Int,
    val privacyZoneRedactedWaypoints: Int,
    val endpointTrimmedPoints: Int,
    val perturbedPoints: Int,
    val timestampsAnonymized: Boolean,
    val endpointTrimmedWaypoints: Int = 0
) {
    val totalRemovedPoints: Int get() = privacyZoneRedactedPoints + endpointTrimmedPoints
    val totalRemovedWaypoints: Int get() = privacyZoneRedactedWaypoints + endpointTrimmedWaypoints
}

/**
 * Research-backed Trajectory Privacy Obfuscation Engine:
 * 1. Saved Privacy Zones Redaction (`PrivacyZoneRedactor`)
 * 2. Start & End Endpoint Crop Shield (strips first/last N meters by cumulative arc distance)
 * 3. Planar Laplace Differential Privacy / Geo-Indistinguishability (Andrés, Bordenabe, Palamidessi,
 *    Strugatzki — ACM CCS 2013): samples exact polar Laplace radius via Lambert W_{-1} branch
 *    `r = -(1/epsilon) * (W_{-1}((p - 1)/e) + 1)` and uniform angle `theta in [0, 2*pi)`.
 * 4. Timestamp Routine Scrubber (shifts track timeline to neutral epoch preserving relative deltas).
 */
object GeoPrivacyObfuscator {

    const val ANONYMIZED_EPOCH_MS = 946_684_800_000L // 2000-01-01T00:00:00Z
    private val secureRng = SecureRandom()

    private val AUTO_DEFAULT_TRACK_REGEX = Regex(
        """(?iu)^\s*(?:track|maršruts)\s+[^•\n]{1,32}•\s*\d{1,2}:\d{2}(?:\s*\([^)]*\))?\s*$"""
    )
    private val AUTO_TIMELINE_TRACK_REGEX = Regex(
        """(?iu)^\s*timeline\s+\d{4}-\d{2}-\d{2}(?:\s*\([^)]*\))?\s*$"""
    )
    private val ISO_DATETIME_REGEX = Regex(
        """\b\d{4}-\d{2}-\d{2}(?:[T\s]\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?\b"""
    )
    private val NUMERIC_DATE_REGEX = Regex(
        """\b(?:\d{4}[./]\d{1,2}[./]\d{1,2}|\d{1,2}[./]\d{1,2}[./]\d{2,4})\b"""
    )
    private val CLOCK_TIME_REGEX = Regex(
        """(?i)\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*(?:AM|PM))?\b(?!\s*/\s*(?:km|mi|nm)\b)"""
    )
    private val EMPTY_PARENS_REGEX = Regex("""\s*\(\s*\)""")
    private val STRAY_SEPARATORS_REGEX = Regex("""(?:\s*[•|—–-]\s*){2,}""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")
    private val GENERIC_STUB_REGEX = Regex("""(?iu)^(?:track|maršruts|timeline)(?:\s*\([^)]*\))?$""")

    /**
     * When [stripTimestamps] is enabled, scrubs auto-generated recording date/time patterns
     * (e.g. `"Track Oct 27 • 08:15"`, `"Maršruts okt. 27 • 08:15"`, `"Timeline 2026-05-01"`)
     * and embedded calendar dates / wall-clock times from a track title so timestamps are not
     * leaked via track names or filenames while preserving custom non-temporal titles & pace strings.
     */
    fun sanitizeTrackTitle(
        rawName: String,
        stripTimestamps: Boolean,
        fallbackTitle: String = "VektorLog Track"
    ): String {
        if (!stripTimestamps) return rawName
        val trimmed = rawName.trim()
        val safeFallback = fallbackTitle.trim().ifBlank { "VektorLog Track" }
        if (trimmed.isEmpty()) return safeFallback
        if (AUTO_DEFAULT_TRACK_REGEX.matches(trimmed) || AUTO_TIMELINE_TRACK_REGEX.matches(trimmed)) {
            return safeFallback
        }
        val stripped = trimmed
            .replace(ISO_DATETIME_REGEX, " ")
            .replace(NUMERIC_DATE_REGEX, " ")
            .replace(CLOCK_TIME_REGEX, " ")
            .replace(EMPTY_PARENS_REGEX, "")
            .replace(STRAY_SEPARATORS_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim { it.isWhitespace() || it in "•|-–—:,/" }
        if (stripped.isEmpty() || GENERIC_STUB_REGEX.matches(stripped)) {
            return safeFallback
        }
        return stripped
    }

    fun obfuscate(
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity>,
        options: PrivacyExportOptions,
        randomDouble: () -> Double = { secureRng.nextDouble() }
    ): ObfuscationResult {
        // Step 1: Privacy Zone redaction
        val zoneRedacted = PrivacyZoneRedactor.redact(points, waypoints, places, options.redactPrivacyZones)
        var currentPoints = zoneRedacted.points
        var currentWaypoints = zoneRedacted.waypoints

        // Step 2: Endpoint Crop Shield (trim first & last N meters of track AND waypoints inside endpoint zones)
        var endpointTrimmed = 0
        var endpointTrimmedWpts = 0
        if (options.endpointTrimMeters > 0.0 && currentPoints.isNotEmpty()) {
            val origStart = currentPoints.first()
            val origEnd = currentPoints.last()
            val beforePts = currentPoints.size
            currentPoints = trimEndpointsByDistance(currentPoints, options.endpointTrimMeters)
            endpointTrimmed = beforePts - currentPoints.size

            val beforeWpts = currentWaypoints.size
            currentWaypoints = if (currentPoints.isEmpty()) {
                // Entire track fell inside start/end crop radius — never leak origin/destination waypoints
                emptyList()
            } else {
                currentWaypoints.filter { wpt ->
                    val dStart = GeoMath.distanceMeters(origStart.latitude, origStart.longitude, wpt.latitude, wpt.longitude)
                    val dEnd = GeoMath.distanceMeters(origEnd.latitude, origEnd.longitude, wpt.latitude, wpt.longitude)
                    dStart >= options.endpointTrimMeters && dEnd >= options.endpointTrimMeters
                }
            }
            endpointTrimmedWpts = beforeWpts - currentWaypoints.size
        }

        // Step 3: Planar Laplace Differential Privacy (Geo-Indistinguishability)
        var perturbed = 0
        if (options.geoIndistinguishabilityRadiusMeters > 0.0 && currentPoints.isNotEmpty()) {
            // Expected radius of Planar Laplace is E[r] = 2 / epsilon  =>  epsilon = 2 / meanRadiusMeters
            val epsilon = 2.0 / options.geoIndistinguishabilityRadiusMeters.coerceIn(5.0, 5_000.0)
            // Apply correlated velocity-aware smoothing (30% anchor carryover) to preserve route readability
            // while maintaining differential privacy scatter across independent points
            var prevDxM = 0.0
            var prevDyM = 0.0
            currentPoints = currentPoints.mapIndexed { idx, pt ->
                val (dx, dy) = samplePlanarLaplaceOffsetMeters(epsilon, randomDouble)
                val smoothDx = if (idx == 0) dx else prevDxM * 0.30 + dx * 0.70
                val smoothDy = if (idx == 0) dy else prevDyM * 0.30 + dy * 0.70
                prevDxM = smoothDx
                prevDyM = smoothDy
                val shifted = offsetLatLonMeters(pt.latitude, pt.longitude, smoothDx, smoothDy)
                perturbed++
                pt.copy(
                    latitude = shifted.latitude,
                    longitude = shifted.longitude,
                    rawLatitude = shifted.latitude,
                    rawLongitude = shifted.longitude
                )
            }
            currentWaypoints = currentWaypoints.map { wpt ->
                val (dx, dy) = samplePlanarLaplaceOffsetMeters(epsilon, randomDouble)
                val shifted = offsetLatLonMeters(wpt.latitude, wpt.longitude, dx, dy)
                wpt.copy(latitude = shifted.latitude, longitude = shifted.longitude)
            }
        }

        // Step 4: Timestamp Routine Anonymizer
        var timestampsAnonymized = false
        if (options.stripTimestamps && (currentPoints.isNotEmpty() || currentWaypoints.isNotEmpty())) {
            val baseTs = currentPoints.minOfOrNull { it.timestampMs }
                ?: currentWaypoints.minOfOrNull { it.timestampMs }
                ?: ANONYMIZED_EPOCH_MS
            currentPoints = currentPoints.map { pt ->
                val delta = (pt.timestampMs - baseTs).coerceAtLeast(0L)
                pt.copy(timestampMs = ANONYMIZED_EPOCH_MS + delta)
            }
            currentWaypoints = currentWaypoints.map { wpt ->
                val delta = (wpt.timestampMs - baseTs).coerceAtLeast(0L)
                wpt.copy(timestampMs = ANONYMIZED_EPOCH_MS + delta)
            }
            timestampsAnonymized = true
        }

        return ObfuscationResult(
            points = currentPoints,
            waypoints = currentWaypoints,
            privacyZoneRedactedPoints = zoneRedacted.redactedPointCount,
            privacyZoneRedactedWaypoints = zoneRedacted.redactedWaypointCount,
            endpointTrimmedPoints = endpointTrimmed,
            perturbedPoints = perturbed,
            timestampsAnonymized = timestampsAnonymized,
            endpointTrimmedWaypoints = endpointTrimmedWpts
        )
    }

    /**
     * Convenience overload with deterministic seed for reproducible tests.
     */
    fun obfuscateDeterministic(
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity>,
        options: PrivacyExportOptions,
        seed: Long
    ): ObfuscationResult {
        val rng = Random(seed)
        return obfuscate(points, waypoints, places, options) { rng.nextDouble() }
    }

    /**
     * Applies full [PrivacyExportOptions] (Privacy Zones, Endpoint Crop Shield,
     * Planar Laplace Differential Privacy, and Timestamp Routine Scrubbing) while
     * preserving polyline segment breaks across redacted Privacy Zones so map and
     * route-card renderers never draw straight bridges across private areas.
     */
    fun obfuscateSegmented(
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity>,
        options: PrivacyExportOptions,
        randomDouble: () -> Double = { secureRng.nextDouble() }
    ): List<List<TrackPointEntity>> {
        if (points.isEmpty()) return emptyList()

        // Step 1: Privacy Zone redaction preserving segment splits across private areas
        val activeZones = if (options.redactPrivacyZones) {
            places.filter { it.isPrivacyZone }
        } else {
            emptyList()
        }
        val zoneSegments: List<List<TrackPointEntity>> = if (activeZones.isEmpty()) {
            listOf(points)
        } else {
            val segments = mutableListOf<List<TrackPointEntity>>()
            var current = mutableListOf<TrackPointEntity>()
            for (pt in points) {
                if (PrivacyZoneRedactor.isInsideAnyPrivacyZone(pt.latitude, pt.longitude, activeZones)) {
                    if (current.isNotEmpty()) {
                        segments.add(current)
                        current = mutableListOf()
                    }
                } else {
                    current.add(pt)
                }
            }
            if (current.isNotEmpty()) {
                segments.add(current)
            }
            segments
        }
        if (zoneSegments.isEmpty()) return emptyList()

        // Step 2: Endpoint Crop Shield across surviving route while retaining privacy-zone splits
        val trimmedSegments: List<List<TrackPointEntity>> = if (options.endpointTrimMeters > 0.0) {
            val flatPoints = ArrayList<TrackPointEntity>(points.size)
            val flatSegIds = ArrayList<Int>(points.size)
            zoneSegments.forEachIndexed { segIdx, seg ->
                for (pt in seg) {
                    flatPoints.add(pt)
                    flatSegIds.add(segIdx)
                }
            }
            val keepRange = survivingEndpointRange(flatPoints, options.endpointTrimMeters)
                ?: return emptyList()
            val rebuilt = mutableListOf<List<TrackPointEntity>>()
            var curSegId = -1
            var curList = mutableListOf<TrackPointEntity>()
            for (i in keepRange) {
                val segId = flatSegIds[i]
                if (segId != curSegId) {
                    if (curList.isNotEmpty()) {
                        rebuilt.add(curList)
                        curList = mutableListOf()
                    }
                    curSegId = segId
                }
                curList.add(flatPoints[i])
            }
            if (curList.isNotEmpty()) {
                rebuilt.add(curList)
            }
            rebuilt
        } else {
            zoneSegments
        }
        if (trimmedSegments.isEmpty()) return emptyList()

        // Step 3: Planar Laplace Differential Privacy per segment (no carryover across redacted gaps)
        val perturbedSegments: List<List<TrackPointEntity>> = if (options.geoIndistinguishabilityRadiusMeters > 0.0) {
            val dpOnlyOpts = PrivacyExportOptions(
                redactPrivacyZones = false,
                endpointTrimMeters = 0.0,
                geoIndistinguishabilityRadiusMeters = options.geoIndistinguishabilityRadiusMeters,
                stripTimestamps = false
            )
            trimmedSegments.map { seg ->
                obfuscate(seg, emptyList(), emptyList(), dpOnlyOpts, randomDouble).points
            }
        } else {
            trimmedSegments
        }

        // Step 4: Timestamp Routine Anonymizer (single track-wide base across surviving segments)
        return if (options.stripTimestamps) {
            val baseTs = perturbedSegments.minOfOrNull { seg ->
                seg.minOfOrNull { it.timestampMs } ?: Long.MAX_VALUE
            }?.takeIf { it != Long.MAX_VALUE } ?: ANONYMIZED_EPOCH_MS
            perturbedSegments.map { seg ->
                seg.map { pt ->
                    val delta = (pt.timestampMs - baseTs).coerceAtLeast(0L)
                    pt.copy(timestampMs = ANONYMIZED_EPOCH_MS + delta)
                }
            }
        } else {
            perturbedSegments
        }
    }

    /**
     * Removes points within [trimMeters] cumulative distance from the start AND from the end.
     */
    fun trimEndpointsByDistance(
        points: List<TrackPointEntity>,
        trimMeters: Double
    ): List<TrackPointEntity> {
        val range = survivingEndpointRange(points, trimMeters) ?: return emptyList()
        return points.subList(range.first, range.last + 1).toList()
    }

    internal fun survivingEndpointRange(
        points: List<TrackPointEntity>,
        trimMeters: Double
    ): IntRange? {
        if (points.isEmpty()) return null
        if (!trimMeters.isFinite()) {
            return if (trimMeters == Double.POSITIVE_INFINITY) null else 0..points.lastIndex
        }
        if (trimMeters <= 0.0) return 0..points.lastIndex
        if (points.size == 1) return null
        val cumDist = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cumDist[i] = cumDist[i - 1] + GeoMath.distanceMeters(
                points[i - 1].latitude,
                points[i - 1].longitude,
                points[i].latitude,
                points[i].longitude
            )
        }
        val total = cumDist.last()
        if (total <= trimMeters * 2.0) return null

        var firstKept = -1
        var lastKept = -1
        for (i in points.indices) {
            val fromStart = cumDist[i]
            val fromEnd = total - cumDist[i]
            if (fromStart >= trimMeters && fromEnd >= trimMeters) {
                if (firstKept == -1) firstKept = i
                lastKept = i
            }
        }
        return if (firstKept in 0..lastKept) firstKept..lastKept else null
    }

    /**
     * Samples a 2D Planar Laplace offset (dxMeters east, dyMeters north) for privacy budget [epsilon] (1/m)
     * per Andrés et al. (ACM CCS 2013):
     *   theta ~ Uniform(0, 2*pi)
     *   p ~ Uniform(0, 1)
     *   r = -(1 / epsilon) * (W_{-1}((p - 1) / e) + 1)
     */
    fun samplePlanarLaplaceOffsetMeters(
        epsilon: Double,
        randomDouble: () -> Double = { secureRng.nextDouble() }
    ): Pair<Double, Double> {
        if (!epsilon.isFinite() || epsilon <= 0.0) return 0.0 to 0.0
        val theta = randomDouble().coerceIn(0.0, 1.0) * 2.0 * PI
        val p = randomDouble().coerceIn(1e-9, 1.0 - 1e-9)
        val x = (p - 1.0) / Math.E
        val w = lambertWMinus1(x)
        val r = (-(w + 1.0) / epsilon).coerceIn(0.0, 20_000.0)
        return (r * cos(theta)) to (r * sin(theta))
    }

    /**
     * High-accuracy Halley's method solver for the negative-1 branch of the Lambert W function
     * W_{-1}(x) for x in (-1/e, 0). Converges to < 1e-12 in 4-6 iterations.
     */
    internal fun lambertWMinus1(x: Double): Double {
        val negInvE = -1.0 / Math.E
        if (x <= negInvE) return -1.0
        if (x >= -1e-15) return -36.0
        // Initial asymptotic estimate near 0-
        val l1 = ln(-x)
        val l2 = ln(-l1)
        var w = l1 - l2 + l2 / l1
        if (!w.isFinite() || w > -1.0) w = -2.0
        for (iter in 0 until 20) {
            if (abs(w + 1.0) < 1e-12) return -1.0
            val ew = exp(w)
            val wew = w * ew
            val f = wew - x
            val denom = ew * (w + 1.0) - (w + 2.0) * f / (2.0 * w + 2.0)
            if (!denom.isFinite() || abs(denom) < 1e-18) break
            val delta = f / denom
            if (!delta.isFinite()) break
            w -= delta
            if (abs(delta) < 1e-12) break
        }
        return if (w.isFinite()) w.coerceAtMost(-1.0) else -1.0
    }

    fun offsetLatLonMeters(lat: Double, lon: Double, dxEastMeters: Double, dyNorthMeters: Double): GeoPoint {
        if (!lat.isFinite() || !lon.isFinite()) return GeoPoint(0.0, 0.0)
        val safeDx = if (dxEastMeters.isFinite()) dxEastMeters else 0.0
        val safeDy = if (dyNorthMeters.isFinite()) dyNorthMeters else 0.0
        val dLat = safeDy / 111_132.92
        val cosLat = cos(Math.toRadians(lat.coerceIn(-89.0, 89.0))).coerceAtLeast(0.01)
        val dLon = safeDx / (111_319.49 * cosLat)
        return GeoPoint(
            latitude = (lat + dLat).coerceIn(-89.9999, 89.9999),
            longitude = GeoMath.normalizeLon(lon + dLon)
        )
    }
}
