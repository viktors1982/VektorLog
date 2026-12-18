package com.vektorlog.gps.domain

import com.vektorlog.gps.data.model.CoordinateFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class DeadManSwitchState(
    val enabled: Boolean = false,
    val intervalMinutes: Int = 0,
    val deadlineEpochMs: Long = 0L,
    val remainingSeconds: Long = 0L,
    val isWarningWindow: Boolean = false,
    val isOverdue: Boolean = false,
    val overdueAlertFired: Boolean = false
)

data class MorseStep(
    val lightOn: Boolean,
    val durationMs: Long
)

/**
 * Backcountry Safety Beacon, Dead-Man Switch (Overdue Check-In Timer),
 * International Morse SOS Strobe Cadence, and Standardized Offline SAR Rescue Payload Builder.
 */
object SafetyBeaconEngine {

    private val utcFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

    /**
     * Evaluates Dead-Man Switch countdown state.
     * Warning window triggers when <= 5 minutes remain; overdue triggers when remaining == 0.
     */
    fun evaluateDeadManSwitch(
        intervalMinutes: Int,
        deadlineEpochMs: Long,
        nowMs: Long,
        alreadyFired: Boolean
    ): DeadManSwitchState {
        if (intervalMinutes <= 0 || deadlineEpochMs <= 0L) {
            return DeadManSwitchState(enabled = false)
        }
        val remainingMs = deadlineEpochMs - nowMs
        val remSec = if (remainingMs > 0L) (remainingMs + 999L) / 1000L else 0L
        val overdue = remainingMs <= 0L
        val warning = !overdue && remSec <= 300L
        return DeadManSwitchState(
            enabled = true,
            intervalMinutes = intervalMinutes,
            deadlineEpochMs = deadlineEpochMs,
            remainingSeconds = remSec,
            isWarningWindow = warning,
            isOverdue = overdue,
            overdueAlertFired = alreadyFired || overdue
        )
    }

    /**
     * Builds a concise, human- & SAR-dispatcher-readable offline emergency message
     * containing Decimal Degrees, DMS, MGRS Grid, Open Location Code (Plus Code),
     * elevation, accuracy, speed/heading vector, battery %, and Google/OSM map URI.
     * Works over bare 2G SMS (`ACTION_SENDTO smsto:`) with zero internet required!
     */
    fun buildSosDispatchMessage(
        latitude: Double,
        longitude: Double,
        altitudeM: Double,
        accuracyM: Float,
        speedMps: Float,
        bearingDeg: Float,
        batteryPercent: Int,
        timestampMs: Long,
        reasonLabel: String,
        contactName: String = ""
    ): String {
        val validCoords = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0
        val dd = if (validCoords) String.format(Locale.US, "%.6f, %.6f", latitude, longitude) else "NO GPS FIX"
        val dms = if (validCoords) GeoMath.formatCoordinate(latitude, longitude, CoordinateFormat.DMS) else "—"
        val mgrs = if (validCoords) TacticalGridEngine.toMgrs(latitude, longitude, 5) else "—"
        val plusCode = if (validCoords) TacticalGridEngine.encodePlusCode(latitude, longitude, 11) else "—"
        val speedKmh = if (speedMps.isFinite() && speedMps >= 0f) speedMps * 3.6f else 0f
        val heading = if (bearingDeg.isFinite()) "${bearingDeg.toInt()}° ${GeoMath.cardinalDirection(bearingDeg)}" else "—"
        val tsStr = if (timestampMs > 0L) utcFmt.format(Instant.ofEpochMilli(timestampMs)) else "—"

        val sb = StringBuilder(380)
        sb.appendLine("SOS — VEKTORLOG EMERGENCY BEACON")
        if (reasonLabel.isNotBlank()) sb.appendLine("Trigger: $reasonLabel")
        if (contactName.isNotBlank()) sb.appendLine("Attn: $contactName")
        val accPart = if (accuracyM.isFinite() && accuracyM > 0f) " (±${accuracyM.toInt()}m)" else ""
        sb.appendLine("GPS: $dd$accPart")
        sb.appendLine("DMS: $dms")
        sb.appendLine("MGRS: $mgrs")
        sb.appendLine("Plus Code: $plusCode")
        sb.appendLine(
            String.format(
                Locale.US,
                "Alt: %dm | Vector: %.1f km/h %s | Batt: %d%%",
                if (altitudeM.isFinite()) altitudeM.toInt() else 0,
                speedKmh,
                heading,
                batteryPercent.coerceIn(0, 100)
            )
        )
        sb.appendLine("Time: $tsStr")
        if (validCoords) {
            sb.append(String.format(Locale.US, "Map: https://maps.google.com/?q=%.6f,%.6f", latitude, longitude))
        }
        return sb.toString()
    }

    /**
     * Generates the exact ITU International Morse Code SOS (`··· --- ···`) timing sequence.
     * Standard timing: dot = 1 unit, dash = 3 units, intra-char gap = 1 unit, inter-char gap = 3 units,
     * inter-word repeat pause = 7 units.
     */
    fun morseSosPattern(unitMs: Long = 200L): List<MorseStep> {
        val u = unitMs.coerceIn(80L, 600L)
        return listOf(
            // S: dot - dot - dot
            MorseStep(true, u), MorseStep(false, u),
            MorseStep(true, u), MorseStep(false, u),
            MorseStep(true, u), MorseStep(false, u * 3),
            // O: dash - dash - dash
            MorseStep(true, u * 3), MorseStep(false, u),
            MorseStep(true, u * 3), MorseStep(false, u),
            MorseStep(true, u * 3), MorseStep(false, u * 3),
            // S: dot - dot - dot
            MorseStep(true, u), MorseStep(false, u),
            MorseStep(true, u), MorseStep(false, u),
            MorseStep(true, u), MorseStep(false, u * 7)
        )
    }
}
