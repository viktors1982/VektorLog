package com.vektorlog.gps.domain

import kotlin.math.abs
import kotlin.math.sqrt

enum class CrashSensitivity(
    val impactThresholdG: Float,
    val freeFallThresholdG: Float,
    val immobilityDurationMs: Long
) {
    LOW(impactThresholdG = 4.2f, freeFallThresholdG = 0.45f, immobilityDurationMs = 12_000L),
    BALANCED(impactThresholdG = 3.2f, freeFallThresholdG = 0.55f, immobilityDurationMs = 10_000L),
    HIGH(impactThresholdG = 2.5f, freeFallThresholdG = 0.65f, immobilityDurationMs = 8_000L)
}

enum class CrashDetectorPhase {
    MONITORING,
    IMPACT_VERIFYING_IMMOBILITY,
    ALERT_COUNTDOWN,
    SOS_TRIGGERED
}

data class CrashAlertState(
    val phase: CrashDetectorPhase = CrashDetectorPhase.MONITORING,
    val peakImpactG: Float = 0f,
    val detectedAtMs: Long = 0L,
    val countdownRemainingSec: Int = 0,
    val hadFreeFallBeforeImpact: Boolean = false
)

/**
 * Tri-Axial Accelerometer Fall & Crash Impact Detection Finite State Machine.
 *
 * Implements the 3-phase threshold & post-impact immobility architecture validated in
 * Fudickar, Lindemann & Schnor (*Threshold-based Fall Detection on Smart Phones*) and
 * wearable incident detection research:
 *  Phase 1 (Optional): Free-fall weightlessness dip (SVM < 0.55g within 1.5s prior to shock)
 *  Phase 2 (Shock): High-G impact spike (SVM >= sensitivity threshold, e.g., 3.2g)
 *  Phase 3 (Immobility Verification): Sustained stillness (~8-12s near 1.0g with low variance)
 *           If the user resumes active walking/phone handling, the candidate auto-cancels!
 *  Phase 4 (Cancelable Countdown): 30-second countdown before SOS alert escalation.
 */
class CrashFallDetectionEngine(
    private val countdownDurationSec: Int = 30
) {
    companion object {
        const val GRAVITY_MPS2 = 9.80665f
        private const val FREE_FALL_WINDOW_MS = 1_500L
        private const val RECOVERY_MOTION_THRESHOLD_G = 0.48f // |SVM - 1.0g| sustained recovery cancels false positive
        private const val RECENT_RECOVERY_WINDOW_MS = 2_000L
    }

    private var phase: CrashDetectorPhase = CrashDetectorPhase.MONITORING
    private var lastFreeFallMs: Long = 0L
    private var impactTimestampMs: Long = 0L
    private var peakImpactG: Float = 0f
    private var hadFreeFall: Boolean = false
    private var alertStartMs: Long = 0L
    private var motionSamplesAfterImpact: Int = 0
    private var totalSamplesAfterImpact: Int = 0
    private val recentPostSettleSamples = ArrayDeque<Pair<Long, Boolean>>()

    @Synchronized
    fun reset() {
        phase = CrashDetectorPhase.MONITORING
        lastFreeFallMs = 0L
        impactTimestampMs = 0L
        peakImpactG = 0f
        hadFreeFall = false
        alertStartMs = 0L
        motionSamplesAfterImpact = 0
        totalSamplesAfterImpact = 0
        recentPostSettleSamples.clear()
    }

    @Synchronized
    fun cancelAlert(): CrashAlertState {
        reset()
        return currentState(0L)
    }

    @Synchronized
    fun triggerManualSos(nowMs: Long): CrashAlertState {
        phase = CrashDetectorPhase.SOS_TRIGGERED
        impactTimestampMs = nowMs
        alertStartMs = 0L
        return currentState(nowMs)
    }

    /**
     * Ingests a raw Android `Sensor.TYPE_ACCELEROMETER` sample `(ax, ay, az)` in m/s² at [timestampMs].
     */
    @Synchronized
    fun onAccelerometerSample(
        axMps2: Float,
        ayMps2: Float,
        azMps2: Float,
        timestampMs: Long,
        sensitivity: CrashSensitivity = CrashSensitivity.BALANCED
    ): CrashAlertState {
        if (!axMps2.isFinite() || !ayMps2.isFinite() || !azMps2.isFinite() || timestampMs <= 0L) {
            return currentState(timestampMs)
        }
        val svmG = sqrt(axMps2 * axMps2 + ayMps2 * ayMps2 + azMps2 * azMps2) / GRAVITY_MPS2

        when (phase) {
            CrashDetectorPhase.MONITORING -> {
                if (svmG <= sensitivity.freeFallThresholdG) {
                    lastFreeFallMs = timestampMs
                }
                // Slight sensitivity boost (12% lower threshold) if preceded by genuine free-fall weightlessness
                val recentlyFreeFell = lastFreeFallMs > 0L && (timestampMs - lastFreeFallMs) in 0L..FREE_FALL_WINDOW_MS
                val effectiveThreshold = if (recentlyFreeFell) {
                    sensitivity.impactThresholdG * 0.88f
                } else {
                    sensitivity.impactThresholdG
                }
                if (svmG >= effectiveThreshold) {
                    phase = CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY
                    impactTimestampMs = timestampMs
                    peakImpactG = svmG
                    hadFreeFall = recentlyFreeFell
                    motionSamplesAfterImpact = 0
                    totalSamplesAfterImpact = 0
                    recentPostSettleSamples.clear()
                }
            }

            CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY -> {
                if (svmG > peakImpactG) peakImpactG = svmG
                val elapsedSinceImpact = timestampMs - impactTimestampMs
                // Ignore the first 1.5s immediately after shock while device settles/bounces
                if (elapsedSinceImpact > 1_500L) {
                    totalSamplesAfterImpact++
                    val devFrom1G = abs(svmG - 1.0f)
                    val isVigorous = devFrom1G >= RECOVERY_MOTION_THRESHOLD_G
                    if (isVigorous) {
                        motionSamplesAfterImpact++
                    }
                    recentPostSettleSamples.addLast(timestampMs to isVigorous)
                    val cutoffMs = timestampMs - RECENT_RECOVERY_WINDOW_MS
                    while (recentPostSettleSamples.size > 3 && recentPostSettleSamples.first().first < cutoffMs) {
                        recentPostSettleSamples.removeFirst()
                    }
                    val recentVigorous = recentPostSettleSamples.count { it.second }
                    val cumulativeCancel = totalSamplesAfterImpact >= 3 &&
                        motionSamplesAfterImpact.toFloat() / totalSamplesAfterImpact.toFloat() >= 0.30f
                    val recentCancel = recentPostSettleSamples.size >= 3 &&
                        recentVigorous >= 3 &&
                        recentVigorous.toFloat() / recentPostSettleSamples.size.toFloat() >= 0.30f
                    // Cancel false alarm if user resumes moving either immediately OR late inside the stillness window
                    if (cumulativeCancel || recentCancel) {
                        reset()
                        return currentState(timestampMs)
                    }
                }
                if (elapsedSinceImpact >= sensitivity.immobilityDurationMs) {
                    phase = CrashDetectorPhase.ALERT_COUNTDOWN
                    alertStartMs = timestampMs
                }
            }

            CrashDetectorPhase.ALERT_COUNTDOWN -> {
                val elapsedSec = ((timestampMs - alertStartMs) / 1000L).toInt().coerceAtLeast(0)
                if (elapsedSec >= countdownDurationSec) {
                    phase = CrashDetectorPhase.SOS_TRIGGERED
                }
            }

            CrashDetectorPhase.SOS_TRIGGERED -> Unit
        }

        return currentState(timestampMs)
    }

    /**
     * Periodic 1 Hz ticker update so countdown advances even if accelerometer events slow down.
     */
    @Synchronized
    fun onTick(nowMs: Long, sensitivity: CrashSensitivity = CrashSensitivity.BALANCED): CrashAlertState {
        when (phase) {
            CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY -> {
                if (nowMs - impactTimestampMs >= sensitivity.immobilityDurationMs) {
                    phase = CrashDetectorPhase.ALERT_COUNTDOWN
                    alertStartMs = nowMs
                }
            }
            CrashDetectorPhase.ALERT_COUNTDOWN -> {
                val elapsedSec = ((nowMs - alertStartMs) / 1000L).toInt().coerceAtLeast(0)
                if (elapsedSec >= countdownDurationSec) {
                    phase = CrashDetectorPhase.SOS_TRIGGERED
                }
            }
            else -> Unit
        }
        return currentState(nowMs)
    }

    @Synchronized
    fun currentState(nowMs: Long): CrashAlertState {
        val remSec = if (phase == CrashDetectorPhase.ALERT_COUNTDOWN && alertStartMs > 0L && nowMs >= alertStartMs) {
            (countdownDurationSec - ((nowMs - alertStartMs) / 1000L).toInt()).coerceAtLeast(0)
        } else {
            0
        }
        return CrashAlertState(
            phase = phase,
            peakImpactG = peakImpactG,
            detectedAtMs = impactTimestampMs,
            countdownRemainingSec = remSec,
            hadFreeFallBeforeImpact = hadFreeFall
        )
    }
}
