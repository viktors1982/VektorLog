package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.TrackingProfile

data class GuardEvaluation(
    val shouldAutoPause: Boolean,
    val shouldAutoSplit: Boolean,
    val shouldDowngradeToBatterySaver: Boolean,
    val shouldStopForCriticalBattery: Boolean,
    val recommendedIntervalMs: Long
)

/**
 * Coordinates Auto-Pause, Auto-Split idle gap detection, Low-Battery Protection Guard,
 * and motion-adaptive GPS sampling intervals.
 */
class TrackingGuardEngine {

    private var stationarySinceMs: Long? = null
    private var lastMovingPointMs: Long? = null
    private var currentlyAutoPaused = false

    fun reset() {
        stationarySinceMs = null
        lastMovingPointMs = null
        currentlyAutoPaused = false
    }

    fun evaluate(
        timestampMs: Long,
        speedMps: Float,
        batteryPercent: Int,
        isCharging: Boolean,
        profile: TrackingProfile,
        baseIntervalMs: Long,
        autoPauseEnabled: Boolean,
        autoPauseSpeedMps: Float,
        autoPauseDelaySec: Int,
        autoSplitGapMinutes: Int,
        lowBatteryGuardEnabled: Boolean,
        lowBatterySaverPct: Int,
        lowBatteryStopPct: Int
    ): GuardEvaluation {
        val moving = speedMps > autoPauseSpeedMps
        var shouldSplit = false

        if (moving) {
            val prevMoving = lastMovingPointMs
            if (autoSplitGapMinutes > 0 && prevMoving != null) {
                val gapMs = timestampMs - prevMoving
                if (gapMs >= autoSplitGapMinutes * 60_000L) {
                    shouldSplit = true
                }
            }
            stationarySinceMs = null
            lastMovingPointMs = timestampMs
            currentlyAutoPaused = false
        } else {
            if (!autoPauseEnabled) {
                currentlyAutoPaused = false
            } else {
                if (stationarySinceMs == null) {
                    stationarySinceMs = timestampMs
                }
                val stillDurationMs = timestampMs - (stationarySinceMs ?: timestampMs)
                if (stillDurationMs >= autoPauseDelaySec * 1_000L) {
                    currentlyAutoPaused = true
                }
            }
        }

        val criticalStop = lowBatteryGuardEnabled && !isCharging && batteryPercent in 1..lowBatteryStopPct
        val downgradeSaver = lowBatteryGuardEnabled && !isCharging && batteryPercent in (lowBatteryStopPct + 1)..lowBatterySaverPct

        val recommendedInterval = computeAdaptiveIntervalMs(
            profile = profile,
            baseIntervalMs = baseIntervalMs,
            speedMps = speedMps,
            isAutoPaused = currentlyAutoPaused,
            lowBatteryDowngraded = downgradeSaver
        )

        return GuardEvaluation(
            shouldAutoPause = currentlyAutoPaused,
            shouldAutoSplit = shouldSplit,
            shouldDowngradeToBatterySaver = downgradeSaver,
            shouldStopForCriticalBattery = criticalStop,
            recommendedIntervalMs = recommendedInterval
        )
    }

    companion object {
        fun computeAdaptiveIntervalMs(
            profile: TrackingProfile,
            baseIntervalMs: Long,
            speedMps: Float,
            isAutoPaused: Boolean,
            lowBatteryDowngraded: Boolean
        ): Long {
            if (lowBatteryDowngraded) {
                return maxOf(baseIntervalMs, 20_000L)
            }
            if (profile == TrackingProfile.ULTRA_PRECISION) {
                return if (isAutoPaused) 5_000L else baseIntervalMs
            }
            if (isAutoPaused) {
                return maxOf(baseIntervalMs * 3L, 15_000L).coerceAtMost(60_000L)
            }
            return when {
                speedMps >= 20f -> (baseIntervalMs / 2L).coerceAtLeast(1_000L) // Fast highway / rail
                speedMps >= 5f -> baseIntervalMs                               // Cycling / urban drive
                speedMps >= 0.8f -> baseIntervalMs                             // Walking / running
                else -> (baseIntervalMs * 2L).coerceAtMost(30_000L)            // Almost stationary
            }
        }
    }
}
