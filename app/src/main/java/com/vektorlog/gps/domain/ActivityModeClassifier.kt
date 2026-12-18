package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode

/**
 * Classifies instantaneous and multi-point track segments into semantic transport modes
 * (Stationary, Walking, Running, Cycling, Driving, Transit, Flight) using speed percentiles
 * and altitude cues. Zero Google Play Services dependency.
 */
object ActivityModeClassifier {

    fun classifyInstant(speedMps: Float, altitudeM: Double = 0.0): TransportMode {
        if (!speedMps.isFinite() || speedMps < 0f) return TransportMode.UNKNOWN
        return when {
            speedMps >= 55f || (speedMps >= 40f && altitudeM > 2500.0) -> TransportMode.FLIGHT
            speedMps >= 12.0f -> TransportMode.DRIVING
            speedMps >= 4.2f -> TransportMode.CYCLING
            speedMps >= 2.2f -> TransportMode.RUNNING
            speedMps >= 0.5f -> TransportMode.WALKING
            else -> TransportMode.STATIONARY
        }
    }

    fun classifyPoints(points: List<TrackPointEntity>): TransportMode {
        if (points.isEmpty()) return TransportMode.UNKNOWN
        val speeds = ArrayList<Float>(points.size)
        var maxAlt = Double.NEGATIVE_INFINITY

        for (i in points.indices) {
            val p = points[i]
            if (p.altitudeM > maxAlt) maxAlt = p.altitudeM
            val s = if (p.speedMps > 0f) {
                p.speedMps
            } else if (i > 0) {
                val prev = points[i - 1]
                val dt = (p.timestampMs - prev.timestampMs) / 1000.0
                if (dt > 0.2) {
                    (GeoMath.distanceMeters(prev.latitude, prev.longitude, p.latitude, p.longitude) / dt).toFloat()
                } else {
                    0f
                }
            } else {
                0f
            }
            if (s.isFinite() && s >= 0f && s < 400f) {
                speeds.add(s)
            }
        }

        if (speeds.isEmpty()) return TransportMode.UNKNOWN
        val movingSpeeds = speeds.filter { it >= 0.45f }.sorted()
        if (movingSpeeds.isEmpty()) return TransportMode.STATIONARY

        val p50 = percentile(movingSpeeds, 0.50)
        val p85 = percentile(movingSpeeds, 0.85)
        val p95 = percentile(movingSpeeds, 0.95)

        return when {
            p95 >= 58f || (p85 >= 45f && maxAlt > 2200.0) -> TransportMode.FLIGHT
            p85 >= 11.5f -> {
                // High steady speeds with very low stop ratio can indicate rail/transit vs urban car,
                // keep DRIVING as primary road vehicle unless very high steady rail speed > 38 m/s (~137 km/h)
                if (p85 >= 38f && p50 >= 30f) TransportMode.TRANSIT else TransportMode.DRIVING
            }
            p85 >= 4.4f && p50 >= 2.8f -> TransportMode.CYCLING
            p85 >= 2.3f && p50 >= 1.9f -> TransportMode.RUNNING
            p85 >= 0.5f -> TransportMode.WALKING
            else -> TransportMode.STATIONARY
        }
    }

    private fun percentile(sorted: List<Float>, q: Double): Float {
        if (sorted.isEmpty()) return 0f
        val idx = ((sorted.size - 1) * q.coerceIn(0.0, 1.0)).toInt()
        return sorted[idx]
    }
}
