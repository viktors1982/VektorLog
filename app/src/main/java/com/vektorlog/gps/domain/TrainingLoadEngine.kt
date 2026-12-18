package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.model.TransportMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.exp

enum class ReadinessZone {
    FRESH_PEAK,       // TSB > +10 or optimal ramp
    OPTIMAL_BUILDING, // ACWR 0.8..1.3
    HIGH_LOAD_CAUTION,// ACWR 1.3..1.5
    OVERREACHING_RISK,// ACWR > 1.5
    DETRAINING_LOW    // ACWR < 0.8 or very low CTL
}

data class DailyLoadPoint(
    val date: LocalDate,
    val dailyLoad: Float,
    val ctlFitness: Float,
    val atlFatigue: Float,
    val tsbForm: Float
)

data class TrainingLoadSummary(
    val currentCtlFitness: Float,
    val currentAtlFatigue: Float,
    val currentTsbForm: Float,
    val acwrRatio: Float,
    val last7DaysLoad: Float,
    val readiness: ReadinessZone,
    val history28Days: List<DailyLoadPoint>
)

/**
 * Banister Impulse-Response Training Load engine (Intervals.icu / TrainingPeaks / Gabbett ACWR):
 * - Computes GPS-only Effort Score (VL-Load) from active-mode duration, speed intensity, and climb work
 * - Maintains 42-day Exponentially Weighted Moving Average for Fitness (CTL)
 * - Maintains 7-day EWMA for Fatigue (ATL)
 * - Form (TSB) = CTL - ATL; Acute:Chronic Workload Ratio (ACWR) = ATL / CTL
 */
object TrainingLoadEngine {

    private const val CTL_TAU_DAYS = 42.0
    private const val ATL_TAU_DAYS = 7.0

    /**
     * Computes GPS Effort Score (similar scale to TSS: ~100 = 1h threshold run/ride).
     * Motorized tracks (Driving, Transit, Flight) contribute 0 training stress so commutes
     * don't distort athletic load.
     */
    fun computeTrackEffortLoad(track: TrackEntity): Float {
        val activeModeFactor = when (track.transportMode) {
            TransportMode.RUNNING -> 1.15
            TransportMode.CYCLING -> 0.85
            TransportMode.WALKING -> 0.55
            else -> return 0f
        }
        val movingHours = ((if (track.movingDurationMs > 0L) track.movingDurationMs else track.totalDurationMs) / 3_600_000.0)
            .coerceIn(0.0, 24.0)
        if (movingHours <= 0.001) return 0f

        val refSpeedMps = when (track.transportMode) {
            TransportMode.RUNNING -> 3.33 // 5:00/km reference
            TransportMode.CYCLING -> 7.5  // 27 km/h reference
            TransportMode.WALKING -> 1.4  // 5 km/h reference
            else -> 1.5
        }
        val avgSpd = if (track.avgSpeedMps.isFinite() && track.avgSpeedMps > 0.2f) {
            track.avgSpeedMps.toDouble()
        } else {
            (track.distanceMeters / (movingHours * 3600.0)).coerceAtLeast(0.3)
        }
        val intensityFactor = (avgSpd / refSpeedMps).coerceIn(0.45, 1.45)
        val climbBonus = (track.elevationGainM / 100.0) * 6.5 // ~6.5 load per 100m climbed
        val baseLoad = movingHours * intensityFactor * intensityFactor * 85.0 * activeModeFactor
        return (baseLoad + climbBonus).toFloat().coerceIn(0f, 600f)
    }

    fun summarize(
        tracks: List<TrackEntity>,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TrainingLoadSummary {
        val dailyLoads = HashMap<LocalDate, Float>()
        var earliestDate = today.minusDays(89)
        for (t in tracks) {
            val load = computeTrackEffortLoad(t)
            if (load <= 0f) continue
            val d = Instant.ofEpochMilli(t.startedAtMs).atZone(zoneId).toLocalDate()
            if (d.isAfter(today)) continue
            dailyLoads[d] = (dailyLoads[d] ?: 0f) + load
            if (d.isBefore(earliestDate)) earliestDate = d
        }

        // Start simulation at least 90 days before today so CTL stabilizes properly
        val startDate = if (earliestDate.isBefore(today.minusDays(180))) today.minusDays(180) else earliestDate
        val alphaCtl = 1.0 - exp(-1.0 / CTL_TAU_DAYS)
        val alphaAtl = 1.0 - exp(-1.0 / ATL_TAU_DAYS)

        var ctl = 0.0
        var atl = 0.0
        val history = mutableListOf<DailyLoadPoint>()
        var cursor = startDate
        val cutoff28 = today.minusDays(27)

        while (!cursor.isAfter(today)) {
            val load = (dailyLoads[cursor] ?: 0f).toDouble()
            ctl += (load - ctl) * alphaCtl
            atl += (load - atl) * alphaAtl
            val tsb = ctl - atl
            if (!cursor.isBefore(cutoff28)) {
                history.add(
                    DailyLoadPoint(
                        date = cursor,
                        dailyLoad = load.toFloat(),
                        ctlFitness = ctl.toFloat(),
                        atlFatigue = atl.toFloat(),
                        tsbForm = tsb.toFloat()
                    )
                )
            }
            cursor = cursor.plusDays(1)
        }

        val last7Load = (0L..6L).sumOf { offset ->
            (dailyLoads[today.minusDays(offset)] ?: 0f).toDouble()
        }.toFloat()

        val acwr = if (ctl >= 2.0) (atl / ctl).toFloat() else if (atl > 0.5) 1.0f else 0f
        val tsb = (ctl - atl).toFloat()

        val readiness = when {
            ctl < 3.0 && atl < 3.0 -> ReadinessZone.DETRAINING_LOW
            acwr > 1.50f -> ReadinessZone.OVERREACHING_RISK
            acwr > 1.30f -> ReadinessZone.HIGH_LOAD_CAUTION
            acwr in 0.80f..1.30f -> ReadinessZone.OPTIMAL_BUILDING
            tsb > 8f -> ReadinessZone.FRESH_PEAK
            else -> ReadinessZone.DETRAINING_LOW
        }

        return TrainingLoadSummary(
            currentCtlFitness = ctl.toFloat(),
            currentAtlFatigue = atl.toFloat(),
            currentTsbForm = tsb,
            acwrRatio = acwr,
            last7DaysLoad = last7Load,
            readiness = readiness,
            history28Days = history
        )
    }
}
