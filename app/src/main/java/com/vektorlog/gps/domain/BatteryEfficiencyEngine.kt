package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity

data class ProfileBatteryBenchmark(
    val profileName: String,
    val sampleTracks: Int,
    val avgDrainPctPerHour: Float,
    val estimatedFullChargeHours: Float
)

data class LiveBatteryForecast(
    val burnRatePctPerHour: Float?,
    val estimatedRemainingHours: Float?
)

/**
 * Battery & GPS Sensor Efficiency Intelligence:
 * - Predicts remaining recording runtime during active sessions before hitting the low-battery stop threshold
 * - Benchmarks actual historical %/hr battery burn across Tracking Profiles (Ultra 1s vs Smart 5s vs Saver 15s)
 */
object BatteryEfficiencyEngine {

    /**
     * Estimates live battery burn rate (%/hr) and remaining recording hours before [stopThresholdPct].
     * Uses observed session burn when >= 10 minutes elapsed and >= 2% battery consumed; otherwise
     * falls back to realistic profile baseline burn rates so outdoor users always get a forecast.
     */
    fun forecastLive(
        batteryStartPct: Int?,
        batteryCurrentPct: Int,
        elapsedMs: Long,
        profileName: String,
        stopThresholdPct: Int = 10
    ): LiveBatteryForecast {
        val usablePct = (batteryCurrentPct - stopThresholdPct).coerceAtLeast(0)
        val hoursElapsed = elapsedMs / 3_600_000.0
        val observedDrained = if (batteryStartPct != null && batteryStartPct > batteryCurrentPct) {
            batteryStartPct - batteryCurrentPct
        } else {
            0
        }

        val ratePctPerHour: Float = if (hoursElapsed >= 0.16 && observedDrained >= 2) {
            (observedDrained / hoursElapsed).toFloat().coerceIn(0.8f, 45f)
        } else {
            baselineBurnPctPerHour(profileName)
        }

        val remHours = if (ratePctPerHour > 0.1f) {
            (usablePct.toFloat() / ratePctPerHour).coerceIn(0f, 120f)
        } else {
            null
        }

        return LiveBatteryForecast(
            burnRatePctPerHour = ratePctPerHour,
            estimatedRemainingHours = remHours
        )
    }

    fun benchmarkProfiles(tracks: List<TrackEntity>): List<ProfileBatteryBenchmark> {
        val byProfile = HashMap<String, MutableList<Double>>()
        for (t in tracks) {
            val s = t.batteryStartPct ?: continue
            val e = t.batteryEndPct ?: continue
            val drained = s - e
            val durHrs = t.totalDurationMs / 3_600_000.0
            if (drained >= 1 && durHrs >= 0.15) {
                val rate = (drained / durHrs).coerceIn(0.5, 50.0)
                byProfile.getOrPut(t.profileName) { mutableListOf() }.add(rate)
            }
        }
        return byProfile.entries.map { (name, rates) ->
            val avg = rates.average().toFloat()
            ProfileBatteryBenchmark(
                profileName = name,
                sampleTracks = rates.size,
                avgDrainPctPerHour = avg,
                estimatedFullChargeHours = if (avg > 0.1f) (90f / avg).coerceAtMost(120f) else 0f
            )
        }.sortedBy { it.avgDrainPctPerHour }
    }

    fun baselineBurnPctPerHour(profileName: String): Float = when (profileName.uppercase()) {
        "ULTRA_PRECISION" -> 9.5f
        "SPORT" -> 7.2f
        "BALANCED_SMART" -> 4.8f
        "BATTERY_SAVER" -> 2.6f
        "TIMELINE_PASSIVE" -> 1.6f
        else -> 5.0f
    }
}
