package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity

data class RedactionResult(
    val points: List<TrackPointEntity>,
    val waypoints: List<WaypointEntity>,
    val redactedPointCount: Int,
    val redactedWaypointCount: Int
)

/**
 * Strips any track points or waypoints falling inside user-defined Privacy Zones
 * (e.g., Home / Work radius) prior to exporting GPX/KML/GeoJSON/CSV or generating
 * shareable Route Story Cards.
 */
object PrivacyZoneRedactor {

    fun isInsideAnyPrivacyZone(
        latitude: Double,
        longitude: Double,
        privacyZones: List<SavedPlaceEntity>
    ): Boolean {
        for (zone in privacyZones) {
            if (!zone.isPrivacyZone) continue
            val dist = GeoMath.distanceMeters(latitude, longitude, zone.latitude, zone.longitude)
            if (dist <= zone.radiusMeters.toDouble()) {
                return true
            }
        }
        return false
    }

    fun redact(
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        places: List<SavedPlaceEntity>,
        enabled: Boolean
    ): RedactionResult {
        if (!enabled) {
            return RedactionResult(points, waypoints, 0, 0)
        }
        val zones = places.filter { it.isPrivacyZone }
        if (zones.isEmpty()) {
            return RedactionResult(points, waypoints, 0, 0)
        }

        val safePoints = points.filterNot { isInsideAnyPrivacyZone(it.latitude, it.longitude, zones) }
        val safeWaypoints = waypoints.filterNot { isInsideAnyPrivacyZone(it.latitude, it.longitude, zones) }

        return RedactionResult(
            points = safePoints,
            waypoints = safeWaypoints,
            redactedPointCount = points.size - safePoints.size,
            redactedWaypointCount = waypoints.size - safeWaypoints.size
        )
    }
}
