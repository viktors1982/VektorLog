package com.vektorlog.gps.domain

data class BacktrackGuidance(
    val targetName: String,
    val targetLat: Double,
    val targetLon: Double,
    val distanceMeters: Double,
    val trueBearingDeg: Float,
    val relativeTurnDeg: Float,
    val cardinalDirection: String,
    val estimatedEtaSeconds: Long?,
    val elevationDeltaMeters: Double?
)

/**
 * Offline straight-line compass radar guiding the user back to Track Start,
 * Parked Car waypoint, or any Saved Place.
 */
object BacktrackCalculator {

    fun calculate(
        currentLat: Double,
        currentLon: Double,
        currentAltM: Double?,
        currentHeadingDeg: Float,
        currentSpeedMps: Float,
        targetName: String,
        targetLat: Double,
        targetLon: Double,
        targetAltM: Double? = null
    ): BacktrackGuidance {
        val distance = GeoMath.distanceMeters(currentLat, currentLon, targetLat, targetLon)
        val bearing = GeoMath.bearingDegrees(currentLat, currentLon, targetLat, targetLon)
        val relativeTurn = GeoMath.relativeTurnDegrees(currentHeadingDeg, bearing)
        val cardinal = GeoMath.cardinalDirection(bearing)

        // Use current speed if actively moving, otherwise fallback to standard 1.35 m/s (~4.9 km/h) walking speed
        val refSpeed = if (currentSpeedMps >= 0.8f) currentSpeedMps.toDouble() else 1.35
        val etaSec = if (distance < 5.0) 0L else (distance / refSpeed).toLong()
        val elevDelta = if (currentAltM != null && targetAltM != null) targetAltM - currentAltM else null

        return BacktrackGuidance(
            targetName = targetName,
            targetLat = targetLat,
            targetLon = targetLon,
            distanceMeters = distance,
            trueBearingDeg = bearing,
            relativeTurnDeg = relativeTurn,
            cardinalDirection = cardinal,
            estimatedEtaSeconds = etaSec,
            elevationDeltaMeters = elevDelta
        )
    }
}
