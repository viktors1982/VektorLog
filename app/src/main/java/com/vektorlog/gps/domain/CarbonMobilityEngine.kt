package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.model.TransportMode

data class TrackCarbonMetrics(
    val emittedCo2Kg: Double,
    val savedVsCarCo2Kg: Double,
    val isActiveMobility: Boolean
)

data class LifetimeCarbonSummary(
    val totalEmittedCo2Kg: Double,
    val totalSavedCo2Kg: Double,
    val activeDistanceMeters: Double,
    val motorizedDistanceMeters: Double,
    val activeMobilitySharePct: Float,
    val equivalentTreesPerYear: Double
)

/**
 * Sustainable mobility & Carbon Footprint (CO2e) ledger using EEA/DEFRA transport emission factors:
 * - Driving (avg passenger car): 171 g CO2e / km
 * - Public Transit (bus/rail blend): 68 g CO2e / km
 * - Commercial Flight: 255 g CO2e / km
 * - Active modes (Walking / Running / Cycling): 0 g emitted; credited 171 g/km saved vs car
 * - One mature tree absorbs ~21 kg CO2 / year
 */
object CarbonMobilityEngine {

    const val CAR_KG_PER_KM = 0.171
    const val TRANSIT_KG_PER_KM = 0.068
    const val FLIGHT_KG_PER_KM = 0.255
    private const val TREE_ABSORPTION_KG_PER_YEAR = 21.0

    fun computeTrack(distanceMeters: Double, mode: TransportMode): TrackCarbonMetrics {
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) {
            return TrackCarbonMetrics(0.0, 0.0, isActiveMode(mode))
        }
        val km = distanceMeters / 1000.0
        return when (mode) {
            TransportMode.WALKING, TransportMode.RUNNING, TransportMode.CYCLING -> TrackCarbonMetrics(
                emittedCo2Kg = 0.0,
                savedVsCarCo2Kg = km * CAR_KG_PER_KM,
                isActiveMobility = true
            )
            TransportMode.DRIVING -> TrackCarbonMetrics(
                emittedCo2Kg = km * CAR_KG_PER_KM,
                savedVsCarCo2Kg = 0.0,
                isActiveMobility = false
            )
            TransportMode.TRANSIT -> TrackCarbonMetrics(
                emittedCo2Kg = km * TRANSIT_KG_PER_KM,
                savedVsCarCo2Kg = km * (CAR_KG_PER_KM - TRANSIT_KG_PER_KM),
                isActiveMobility = false
            )
            TransportMode.FLIGHT -> TrackCarbonMetrics(
                emittedCo2Kg = km * FLIGHT_KG_PER_KM,
                savedVsCarCo2Kg = 0.0,
                isActiveMobility = false
            )
            else -> TrackCarbonMetrics(0.0, 0.0, false)
        }
    }

    fun summarizeLifetime(tracks: List<TrackEntity>): LifetimeCarbonSummary {
        var emitted = 0.0
        var saved = 0.0
        var activeDist = 0.0
        var motorDist = 0.0

        for (t in tracks) {
            val m = computeTrack(t.distanceMeters, t.transportMode)
            emitted += m.emittedCo2Kg
            saved += m.savedVsCarCo2Kg
            if (m.isActiveMobility) {
                activeDist += t.distanceMeters
            } else if (t.transportMode == TransportMode.DRIVING ||
                t.transportMode == TransportMode.TRANSIT ||
                t.transportMode == TransportMode.FLIGHT
            ) {
                motorDist += t.distanceMeters
            }
        }

        val totalClassified = activeDist + motorDist
        val activePct = if (totalClassified > 1.0) {
            ((activeDist / totalClassified) * 100.0).toFloat().coerceIn(0f, 100f)
        } else {
            0f
        }

        return LifetimeCarbonSummary(
            totalEmittedCo2Kg = emitted,
            totalSavedCo2Kg = saved,
            activeDistanceMeters = activeDist,
            motorizedDistanceMeters = motorDist,
            activeMobilitySharePct = activePct,
            equivalentTreesPerYear = saved / TREE_ABSORPTION_KG_PER_YEAR
        )
    }

    fun isActiveMode(mode: TransportMode): Boolean =
        mode == TransportMode.WALKING || mode == TransportMode.RUNNING || mode == TransportMode.CYCLING
}
