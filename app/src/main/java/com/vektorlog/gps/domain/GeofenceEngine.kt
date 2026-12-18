package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.GeofenceEventEntity
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.model.GeofenceEventType

/**
 * Hysteresis-protected geofence evaluator preventing rapid ENTER/EXIT notification spam
 * when hovering near a place's perimeter.
 */
class GeofenceEngine(
    private val exitHysteresisMeters: Double = 25.0
) {
    private val insidePlaceIds = mutableSetOf<Long>()
    private var initialized = false

    fun reset() {
        insidePlaceIds.clear()
        initialized = false
    }

    fun evaluate(
        latitude: Double,
        longitude: Double,
        timestampMs: Long,
        places: List<SavedPlaceEntity>
    ): List<GeofenceEventEntity> {
        if (places.isEmpty()) return emptyList()
        val events = mutableListOf<GeofenceEventEntity>()

        // Prune deleted place IDs
        val activeIds = places.mapTo(HashSet()) { it.id }
        insidePlaceIds.retainAll(activeIds)

        if (!initialized) {
            // Seed current inside state silently on first fix so app startup inside Home doesn't spam ENTER
            for (place in places) {
                val dist = GeoMath.distanceMeters(latitude, longitude, place.latitude, place.longitude)
                if (dist <= place.radiusMeters.toDouble()) {
                    insidePlaceIds.add(place.id)
                }
            }
            initialized = true
            return emptyList()
        }

        for (place in places) {
            val dist = GeoMath.distanceMeters(latitude, longitude, place.latitude, place.longitude)
            val wasInside = place.id in insidePlaceIds
            if (!wasInside && dist <= place.radiusMeters.toDouble()) {
                insidePlaceIds.add(place.id)
                events.add(
                    GeofenceEventEntity(
                        placeId = place.id,
                        placeName = place.name,
                        eventType = GeofenceEventType.ENTER,
                        timestampMs = timestampMs,
                        latitude = latitude,
                        longitude = longitude
                    )
                )
            } else if (wasInside && dist > place.radiusMeters.toDouble() + exitHysteresisMeters) {
                insidePlaceIds.remove(place.id)
                events.add(
                    GeofenceEventEntity(
                        placeId = place.id,
                        placeName = place.name,
                        eventType = GeofenceEventType.EXIT,
                        timestampMs = timestampMs,
                        latitude = latitude,
                        longitude = longitude
                    )
                )
            }
        }
        return events
    }

    fun findNearestMatchingPlace(
        latitude: Double,
        longitude: Double,
        places: List<SavedPlaceEntity>
    ): SavedPlaceEntity? {
        var best: SavedPlaceEntity? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (place in places) {
            val d = GeoMath.distanceMeters(latitude, longitude, place.latitude, place.longitude)
            if (d <= place.radiusMeters.toDouble() && d < bestDist) {
                bestDist = d
                best = place
            }
        }
        return best
    }
}
