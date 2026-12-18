package com.vektorlog.gps.util

import com.vektorlog.gps.data.model.UnitSystem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object FormatUtils {

    fun formatDistance(meters: Double, unitSystem: UnitSystem): String {
        if (!meters.isFinite() || meters < 0.0) return "0 m"
        return when (unitSystem) {
            UnitSystem.METRIC -> {
                if (meters < 1_000.0) {
                    String.format(Locale.US, "%d m", meters.roundToInt())
                } else {
                    String.format(Locale.US, "%.2f km", meters / 1_000.0)
                }
            }
            UnitSystem.IMPERIAL -> {
                val feet = meters * 3.28084
                if (feet < 1_000.0) {
                    String.format(Locale.US, "%d ft", feet.roundToInt())
                } else {
                    String.format(Locale.US, "%.2f mi", meters / 1_609.344)
                }
            }
            UnitSystem.NAUTICAL -> {
                if (meters < 500.0) {
                    String.format(Locale.US, "%d m", meters.roundToInt())
                } else {
                    String.format(Locale.US, "%.2f nm", meters / 1_852.0)
                }
            }
        }
    }

    fun formatSpeed(speedMps: Float, unitSystem: UnitSystem): String {
        val s = if (speedMps.isFinite() && speedMps > 0f) speedMps else 0f
        return when (unitSystem) {
            UnitSystem.METRIC -> String.format(Locale.US, "%.1f km/h", s * 3.6f)
            UnitSystem.IMPERIAL -> String.format(Locale.US, "%.1f mph", s * 2.236936f)
            UnitSystem.NAUTICAL -> String.format(Locale.US, "%.1f kn", s * 1.943844f)
        }
    }

    fun formatSpeedNumber(speedMps: Float, unitSystem: UnitSystem): String {
        val s = if (speedMps.isFinite() && speedMps > 0f) speedMps else 0f
        return when (unitSystem) {
            UnitSystem.METRIC -> String.format(Locale.US, "%.1f", s * 3.6f)
            UnitSystem.IMPERIAL -> String.format(Locale.US, "%.1f", s * 2.236936f)
            UnitSystem.NAUTICAL -> String.format(Locale.US, "%.1f", s * 1.943844f)
        }
    }

    fun speedUnitLabel(unitSystem: UnitSystem): String = when (unitSystem) {
        UnitSystem.METRIC -> "km/h"
        UnitSystem.IMPERIAL -> "mph"
        UnitSystem.NAUTICAL -> "kn"
    }

    fun formatPace(speedMps: Float, unitSystem: UnitSystem): String {
        if (!speedMps.isFinite() || speedMps < 0.25f) return "--:--"
        val unitMeters = when (unitSystem) {
            UnitSystem.METRIC -> 1_000.0
            UnitSystem.IMPERIAL -> 1_609.344
            UnitSystem.NAUTICAL -> 1_852.0
        }
        val secPerUnit = (unitMeters / speedMps).roundToInt().coerceAtMost(5999)
        val mins = secPerUnit / 60
        val secs = secPerUnit % 60
        val suffix = when (unitSystem) {
            UnitSystem.METRIC -> "/km"
            UnitSystem.IMPERIAL -> "/mi"
            UnitSystem.NAUTICAL -> "/nm"
        }
        return String.format(Locale.US, "%d:%02d%s", mins, secs, suffix)
    }

    fun formatAltitude(meters: Double, unitSystem: UnitSystem): String {
        if (!meters.isFinite()) return "—"
        return when (unitSystem) {
            UnitSystem.IMPERIAL -> String.format(Locale.US, "%d ft", (meters * 3.28084).roundToInt())
            UnitSystem.METRIC, UnitSystem.NAUTICAL -> String.format(Locale.US, "%d m", meters.roundToInt())
        }
    }

    fun formatAccuracy(meters: Float, unitSystem: UnitSystem): String {
        if (!meters.isFinite() || meters <= 0f) return "—"
        return when (unitSystem) {
            UnitSystem.IMPERIAL -> String.format(Locale.US, "±%d ft", (meters * 3.28084f).roundToInt())
            else -> String.format(Locale.US, "±%.1f m", meters)
        }
    }

    fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatDurationCompact(durationMs: Long): String {
        val totalMin = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMin / 60
        val mins = totalMin % 60
        return when {
            hours > 0 -> "${hours}h ${mins}m"
            totalMin > 0 -> "${totalMin}m"
            else -> "${(durationMs / 1000L).coerceAtLeast(0L)}s"
        }
    }

    fun formatGrade(gradePct: Float): String {
        if (!gradePct.isFinite()) return "0.0%"
        val sign = if (gradePct > 0.05f) "+" else if (gradePct < -0.05f) "-" else ""
        return String.format(Locale.US, "%s%.1f%%", sign, abs(gradePct))
    }

    fun formatTime(epochMs: Long): String {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        return fmt.format(Date(epochMs))
    }

    fun formatDateTime(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return fmt.format(Date(epochMs))
    }

    fun formatAreaKm2(areaKm2: Double): String {
        return when {
            areaKm2 < 0.1 -> String.format(Locale.US, "%.3f km²", areaKm2)
            areaKm2 < 10.0 -> String.format(Locale.US, "%.2f km²", areaKm2)
            else -> String.format(Locale.US, "%.1f km²", areaKm2)
        }
    }
}
