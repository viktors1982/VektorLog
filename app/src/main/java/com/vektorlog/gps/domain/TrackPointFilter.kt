package com.vektorlog.gps.domain

import kotlin.math.max
import kotlin.math.pow

data class RawGpsFix(
    val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeM: Double,
    val speedMps: Float,
    val bearingDeg: Float,
    val accuracyM: Float,
    val verticalAccuracyM: Float? = null,
    val provider: String = "gps"
)

data class FilterConfig(
    val maxAccuracyMeters: Float = 50f,
    val maxPlausibleSpeedMps: Float = 320f, // ~1150 km/h (commercial jet headroom)
    val kalmanEnabled: Boolean = true,
    val antiDriftEnabled: Boolean = true,
    val stationarySpeedThresholdMps: Float = 0.55f,
    val minDistanceMeters: Float = 0f,
    val processNoiseMps: Float = 3.0f
)

sealed class FilterDecision {
    data class Accepted(
        val latitude: Double,
        val longitude: Double,
        val rawLatitude: Double,
        val rawLongitude: Double,
        val speedMps: Float,
        val distanceFromPreviousM: Double,
        val isStationaryLocked: Boolean
    ) : FilterDecision()

    data class Rejected(val reason: RejectionReason) : FilterDecision()
}

enum class RejectionReason {
    INVALID_COORDINATES,
    POOR_ACCURACY,
    NON_MONOTONIC_TIME,
    TELEPORT_SPIKE,
    STATIONARY_DRIFT,
    MIN_DISTANCE_NOT_MET
}

/**
 * Real-time anti-drift, teleport-rejection, and 2D Kalman smoothing filter for GPS fixes.
 * Solves indoor GPS spiderwebs and urban-canyon multipath jumps without introducing lag at speed.
 */
class TrackPointFilter {

    private var initialized = false
    private var estLat = 0.0
    private var estLon = 0.0
    private var varianceM2 = 1.0
    private var lastTimestampMs = 0L

    private var lastAcceptedLat = 0.0
    private var lastAcceptedLon = 0.0
    private var lastAcceptedTimeMs = 0L

    private var anchorLat: Double? = null
    private var anchorLon: Double? = null

    fun reset() {
        initialized = false
        estLat = 0.0
        estLon = 0.0
        varianceM2 = 1.0
        lastTimestampMs = 0L
        lastAcceptedLat = 0.0
        lastAcceptedLon = 0.0
        lastAcceptedTimeMs = 0L
        anchorLat = null
        anchorLon = null
    }

    fun seedFromLastPoint(latitude: Double, longitude: Double, timestampMs: Long, accuracyM: Float = 15f) {
        if (!latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0
        ) return
        val acc = if (accuracyM.isFinite() && accuracyM > 0f) accuracyM else 15f
        initialized = true
        estLat = latitude
        estLon = longitude
        varianceM2 = acc.toDouble().pow(2)
        lastTimestampMs = timestampMs
        lastAcceptedLat = latitude
        lastAcceptedLon = longitude
        lastAcceptedTimeMs = timestampMs
        anchorLat = latitude
        anchorLon = longitude
    }

    fun process(fix: RawGpsFix, config: FilterConfig): FilterDecision {
        if (!fix.latitude.isFinite() || !fix.longitude.isFinite() ||
            fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0 ||
            (fix.latitude == 0.0 && fix.longitude == 0.0)
        ) {
            return FilterDecision.Rejected(RejectionReason.INVALID_COORDINATES)
        }

        val safeSpeedMps = if (fix.speedMps.isFinite() && fix.speedMps >= 0f) fix.speedMps else 0f
        val accuracy = if (fix.accuracyM.isFinite() && fix.accuracyM > 0f) fix.accuracyM else 15f
        if (accuracy > config.maxAccuracyMeters) {
            return FilterDecision.Rejected(RejectionReason.POOR_ACCURACY)
        }

        if (!initialized) {
            initialized = true
            estLat = fix.latitude
            estLon = fix.longitude
            varianceM2 = accuracy.toDouble().pow(2)
            lastTimestampMs = fix.timestampMs
            lastAcceptedLat = fix.latitude
            lastAcceptedLon = fix.longitude
            lastAcceptedTimeMs = fix.timestampMs
            anchorLat = fix.latitude
            anchorLon = fix.longitude
            return FilterDecision.Accepted(
                latitude = estLat,
                longitude = estLon,
                rawLatitude = fix.latitude,
                rawLongitude = fix.longitude,
                speedMps = safeSpeedMps,
                distanceFromPreviousM = 0.0,
                isStationaryLocked = false
            )
        }

        val dtMs = fix.timestampMs - lastTimestampMs
        if (dtMs <= 0L) {
            return FilterDecision.Rejected(RejectionReason.NON_MONOTONIC_TIME)
        }
        val dtSec = dtMs / 1000.0

        // Check teleportation spike against last accepted coordinate
        val rawJumpMeters = GeoMath.distanceMeters(lastAcceptedLat, lastAcceptedLon, fix.latitude, fix.longitude)
        val dtFromAcceptedSec = max(0.5, (fix.timestampMs - lastAcceptedTimeMs) / 1000.0)
        val impliedSpeedMps = rawJumpMeters / dtFromAcceptedSec
        // Allow accuracy cushion so a single accurate fix after coarse fix isn't rejected
        val effectiveJumpM = max(0.0, rawJumpMeters - accuracy * 1.5)
        if (effectiveJumpM / dtFromAcceptedSec > config.maxPlausibleSpeedMps && rawJumpMeters > 100.0) {
            return FilterDecision.Rejected(RejectionReason.TELEPORT_SPIKE)
        }

        // Anti-drift indoor stationary lock:
        // If reported speed is near zero and jump is smaller than accuracy jitter radius, lock to anchor.
        val speedForDrift = if (safeSpeedMps > 0f) safeSpeedMps else impliedSpeedMps.toFloat()
        if (config.antiDriftEnabled) {
            val aLat = anchorLat ?: lastAcceptedLat
            val aLon = anchorLon ?: lastAcceptedLon
            val distFromAnchor = GeoMath.distanceMeters(aLat, aLon, fix.latitude, fix.longitude)
            val driftRadiusM = max(8.0, accuracy.toDouble() * 0.9)
            if (safeSpeedMps <= config.stationarySpeedThresholdMps && distFromAnchor < driftRadiusM) {
                lastTimestampMs = fix.timestampMs
                return FilterDecision.Rejected(RejectionReason.STATIONARY_DRIFT)
            }
        }

        // 2D Kalman position update (time-scaled process noise, antimeridian-safe longitude delta)
        val filteredLat: Double
        val filteredLon: Double
        if (config.kalmanEnabled) {
            val dynamicQ = max(config.processNoiseMps.toDouble(), speedForDrift.toDouble().coerceAtMost(40.0))
            varianceM2 += dtSec * dynamicQ * dynamicQ
            val measurementVar = max(1.0, accuracy.toDouble().pow(2))
            val k = varianceM2 / (varianceM2 + measurementVar)
            estLat += k * (fix.latitude - estLat)
            var dLon = fix.longitude - estLon
            if (dLon > 180.0) dLon -= 360.0
            if (dLon < -180.0) dLon += 360.0
            estLon += k * dLon
            if (estLon > 180.0) estLon -= 360.0
            if (estLon < -180.0) estLon += 360.0
            varianceM2 *= (1.0 - k)
            filteredLat = estLat
            filteredLon = estLon
        } else {
            estLat = fix.latitude
            estLon = fix.longitude
            filteredLat = fix.latitude
            filteredLon = fix.longitude
        }
        lastTimestampMs = fix.timestampMs

        val movedMeters = GeoMath.distanceMeters(lastAcceptedLat, lastAcceptedLon, filteredLat, filteredLon)
        if (config.minDistanceMeters > 0f && movedMeters < config.minDistanceMeters.toDouble()) {
            return FilterDecision.Rejected(RejectionReason.MIN_DISTANCE_NOT_MET)
        }

        val computedSpeed = if (safeSpeedMps > 0.05f) {
            safeSpeedMps
        } else {
            (movedMeters / dtFromAcceptedSec).toFloat().coerceAtMost(config.maxPlausibleSpeedMps)
        }

        lastAcceptedLat = filteredLat
        lastAcceptedLon = filteredLon
        lastAcceptedTimeMs = fix.timestampMs
        anchorLat = filteredLat
        anchorLon = filteredLon

        return FilterDecision.Accepted(
            latitude = filteredLat,
            longitude = filteredLon,
            rawLatitude = fix.latitude,
            rawLongitude = fix.longitude,
            speedMps = computedSpeed,
            distanceFromPreviousM = movedMeters,
            isStationaryLocked = false
        )
    }
}
