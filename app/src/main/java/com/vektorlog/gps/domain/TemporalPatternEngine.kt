package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class CalendarHeatmapDay(
    val date: LocalDate,
    val distanceMeters: Double,
    val trackCount: Int,
    val intensityLevel: Int // 0..4 (GitHub-style contribution levels)
)

data class TemporalPatternSummary(
    val calendar91Days: List<CalendarHeatmapDay>,
    val activeDaysIn91: Int,
    val hourlyActivityCounts: List<Int>,     // size 24 (0..23h)
    val peakHourOfDay: Int?,                 // 0..23
    val weekdayDistancesM: Map<DayOfWeek, Double>,
    val mostActiveWeekday: DayOfWeek?
)

/**
 * Longitudinal habit & circadian rhythm analyzer:
 * - 13-week (91-day) GitHub-style activity consistency calendar heatmap
 * - 24-hour circadian start-hour distribution & peak activity hour
 * - Day-of-week mileage distribution
 */
object TemporalPatternEngine {

    fun analyze(
        tracks: List<TrackEntity>,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TemporalPatternSummary {
        val dayDist = HashMap<LocalDate, Double>()
        val dayCount = HashMap<LocalDate, Int>()
        val hourly = IntArray(24)
        val weekdayDist = HashMap<DayOfWeek, Double>()

        for (t in tracks) {
            val zdt = Instant.ofEpochMilli(t.startedAtMs).atZone(zoneId)
            val d = zdt.toLocalDate()
            val dist = t.distanceMeters.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            dayDist[d] = (dayDist[d] ?: 0.0) + dist
            dayCount[d] = (dayCount[d] ?: 0) + 1
            hourly[zdt.hour.coerceIn(0, 23)]++
            weekdayDist[d.dayOfWeek] = (weekdayDist[d.dayOfWeek] ?: 0.0) + dist
        }

        val windowDates = (90L downTo 0L).map { today.minusDays(it) }
        val nonZeroDists = windowDates.mapNotNull { dayDist[it]?.takeIf { d -> d > 0.0 } }.sorted()
        val p25 = percentile(nonZeroDists, 0.25)
        val p50 = percentile(nonZeroDists, 0.50)
        val p75 = percentile(nonZeroDists, 0.75)

        val cal = windowDates.map { date ->
            val d = dayDist[date] ?: 0.0
            val c = dayCount[date] ?: 0
            val level = when {
                c == 0 && d <= 0.0 -> 0
                d >= p75 && p75 > 0.0 -> 4
                d >= p50 && p50 > 0.0 -> 3
                d >= p25 && p25 > 0.0 -> 2
                else -> 1
            }
            CalendarHeatmapDay(date = date, distanceMeters = d, trackCount = c, intensityLevel = level)
        }

        val activeDays = cal.count { it.intensityLevel > 0 }
        val maxHourVal = hourly.maxOrNull() ?: 0
        val peakHour = if (maxHourVal > 0) hourly.indexOfFirst { it == maxHourVal } else null
        val mostActiveDay = weekdayDist.maxByOrNull { it.value }?.takeIf { it.value > 0.0 }?.key

        return TemporalPatternSummary(
            calendar91Days = cal,
            activeDaysIn91 = activeDays,
            hourlyActivityCounts = hourly.toList(),
            peakHourOfDay = peakHour,
            weekdayDistancesM = DayOfWeek.entries.associateWith { weekdayDist[it] ?: 0.0 },
            mostActiveWeekday = mostActiveDay
        )
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
