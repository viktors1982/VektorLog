package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.UnitSystem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

data class DistanceSplit(
    val splitIndex: Int,
    val distanceMeters: Double,
    val durationMs: Long,
    val avgSpeedMps: Float,
    val elevationDeltaM: Double
)

data class GradeDistribution(
    val steepDescentPct: Float, // < -5%
    val descentPct: Float,      // -5% .. -1.5%
    val flatPct: Float,         // -1.5% .. +1.5%
    val climbPct: Float,        // +1.5% .. +5%
    val steepClimbPct: Float    // > +5%
)

data class TrackDetailedAnalytics(
    val distanceMeters: Double,
    val totalDurationMs: Long,
    val movingDurationMs: Long,
    val stoppedDurationMs: Long,
    val avgSpeedMovingMps: Float,
    val avgSpeedTotalMps: Float,
    val maxSpeedMps: Float,
    val minAltitudeM: Double,
    val maxAltitudeM: Double,
    val elevationGainM: Double,
    val elevationLossM: Double,
    val batteryDrainedPct: Int?,
    val batteryDrainPerHourPct: Float?,
    val splits: List<DistanceSplit>,
    val gradeDistribution: GradeDistribution
)

data class DailyDistanceBar(
    val date: LocalDate,
    val distanceMeters: Double,
    val durationMs: Long,
    val trackCount: Int
)

data class ModeBreakdown(
    val mode: TransportMode,
    val distanceMeters: Double,
    val durationMs: Long,
    val trackCount: Int,
    val shareFraction: Float
)

data class LifetimeSummary(
    val totalTracks: Int,
    val totalDistanceMeters: Double,
    val totalMovingMs: Long,
    val totalElevationGainM: Double,
    val longestTrackMeters: Double,
    val longestTrackName: String?,
    val maxSpeedMps: Float,
    val highestAltitudeM: Double?,
    val biggestClimbMeters: Double,
    val currentStreakDays: Int,
    val longestStreakDays: Int,
    val last7Days: List<DailyDistanceBar>,
    val modeBreakdown: List<ModeBreakdown>
)

object TrackAnalyticsEngine {

    fun analyzeTrack(
        track: TrackEntity?,
        points: List<TrackPointEntity>,
        unitSystem: UnitSystem = UnitSystem.METRIC,
        movingSpeedThresholdMps: Float = 0.45f
    ): TrackDetailedAnalytics {
        if (points.size < 2) {
            return TrackDetailedAnalytics(
                distanceMeters = track?.distanceMeters ?: 0.0,
                totalDurationMs = track?.totalDurationMs ?: 0L,
                movingDurationMs = track?.movingDurationMs ?: 0L,
                stoppedDurationMs = 0L,
                avgSpeedMovingMps = track?.avgSpeedMps ?: 0f,
                avgSpeedTotalMps = track?.avgSpeedMps ?: 0f,
                maxSpeedMps = track?.maxSpeedMps ?: 0f,
                minAltitudeM = points.firstOrNull()?.altitudeM ?: (track?.minAltitudeM ?: 0.0),
                maxAltitudeM = points.firstOrNull()?.altitudeM ?: (track?.maxAltitudeM ?: 0.0),
                elevationGainM = track?.elevationGainM ?: 0.0,
                elevationLossM = track?.elevationLossM ?: 0.0,
                batteryDrainedPct = null,
                batteryDrainPerHourPct = null,
                splits = emptyList(),
                gradeDistribution = GradeDistribution(0f, 0f, 100f, 0f, 0f)
            )
        }

        val splitLengthM = when (unitSystem) {
            UnitSystem.METRIC -> 1_000.0
            UnitSystem.IMPERIAL -> 1_609.344
            UnitSystem.NAUTICAL -> 1_852.0
        }

        var totalDist = 0.0
        var movingMs = 0L
        var maxSpeed = 0f
        var minAlt = Double.POSITIVE_INFINITY
        var maxAlt = Double.NEGATIVE_INFINITY

        var steepDownD = 0.0
        var downD = 0.0
        var flatD = 0.0
        var upD = 0.0
        var steepUpD = 0.0

        val splits = mutableListOf<DistanceSplit>()
        var splitAccumDist = 0.0
        var splitStartTimeMs = points.first().timestampMs
        var splitStartAlt = points.first().altitudeM
        var splitIndex = 1

        for (i in points.indices) {
            val p = points[i]
            if (p.altitudeM < minAlt) minAlt = p.altitudeM
            if (p.altitudeM > maxAlt) maxAlt = p.altitudeM
            if (p.speedMps > maxSpeed && p.speedMps < 350f) maxSpeed = p.speedMps

            if (i == 0) continue
            val prev = points[i - 1]
            val segDist = GeoMath.distanceMeters(prev.latitude, prev.longitude, p.latitude, p.longitude)
            val dtMs = (p.timestampMs - prev.timestampMs).coerceAtLeast(0L)
            totalDist += segDist

            val segSpeed = if (p.speedMps > 0f) {
                p.speedMps
            } else if (dtMs > 200L) {
                (segDist / (dtMs / 1000.0)).toFloat()
            } else {
                0f
            }
            if (segSpeed > maxSpeed && segSpeed < 350f) maxSpeed = segSpeed
            if (segSpeed >= movingSpeedThresholdMps && dtMs < 5 * 60_000L) {
                movingMs += dtMs
            }

            if (segDist >= 5.0) {
                val grade = ((p.altitudeM - prev.altitudeM) / segDist) * 100.0
                when {
                    grade < -5.0 -> steepDownD += segDist
                    grade < -1.5 -> downD += segDist
                    grade <= 1.5 -> flatD += segDist
                    grade <= 5.0 -> upD += segDist
                    else -> steepUpD += segDist
                }
            }

            splitAccumDist += segDist
            if (splitAccumDist >= splitLengthM) {
                val splitDur = (p.timestampMs - splitStartTimeMs).coerceAtLeast(1_000L)
                val avgS = (splitAccumDist / (splitDur / 1000.0)).toFloat()
                splits.add(
                    DistanceSplit(
                        splitIndex = splitIndex++,
                        distanceMeters = splitAccumDist,
                        durationMs = splitDur,
                        avgSpeedMps = avgS,
                        elevationDeltaM = p.altitudeM - splitStartAlt
                    )
                )
                splitAccumDist = 0.0
                splitStartTimeMs = p.timestampMs
                splitStartAlt = p.altitudeM
            }
        }

        // Partial final split if >= 10% of split length
        if (splitAccumDist >= splitLengthM * 0.1) {
            val last = points.last()
            val splitDur = (last.timestampMs - splitStartTimeMs).coerceAtLeast(1_000L)
            splits.add(
                DistanceSplit(
                    splitIndex = splitIndex,
                    distanceMeters = splitAccumDist,
                    durationMs = splitDur,
                    avgSpeedMps = (splitAccumDist / (splitDur / 1000.0)).toFloat(),
                    elevationDeltaM = last.altitudeM - splitStartAlt
                )
            )
        }

        val totalDur = (points.last().timestampMs - points.first().timestampMs).coerceAtLeast(1_000L)
        val stoppedDur = (totalDur - movingMs).coerceAtLeast(0L)
        val avgMoving = if (movingMs > 0L) (totalDist / (movingMs / 1000.0)).toFloat() else 0f
        val avgTotal = (totalDist / (totalDur / 1000.0)).toFloat()
        val (gain, loss) = BarometerAltitudeEngine.computeGainLoss(points.map { it.altitudeM })

        val battStart = track?.batteryStartPct ?: points.firstNotNullOfOrNull { it.batteryPercent }
        val battEnd = track?.batteryEndPct ?: points.lastOrNull { it.batteryPercent != null }?.batteryPercent
        val battDrained = if (battStart != null && battEnd != null && battStart >= battEnd) {
            battStart - battEnd
        } else {
            null
        }
        val drainPerHr = if (battDrained != null && totalDur >= 60_000L) {
            (battDrained.toDouble() / (totalDur / 3_600_000.0)).toFloat()
        } else {
            null
        }

        val gradeTotal = (steepDownD + downD + flatD + upD + steepUpD).coerceAtLeast(1e-6)
        val gradeDist = if (steepDownD + downD + flatD + upD + steepUpD < 1.0) {
            GradeDistribution(0f, 0f, 100f, 0f, 0f)
        } else {
            GradeDistribution(
                steepDescentPct = ((steepDownD / gradeTotal) * 100.0).toFloat(),
                descentPct = ((downD / gradeTotal) * 100.0).toFloat(),
                flatPct = ((flatD / gradeTotal) * 100.0).toFloat(),
                climbPct = ((upD / gradeTotal) * 100.0).toFloat(),
                steepClimbPct = ((steepUpD / gradeTotal) * 100.0).toFloat()
            )
        }

        return TrackDetailedAnalytics(
            distanceMeters = totalDist,
            totalDurationMs = totalDur,
            movingDurationMs = movingMs,
            stoppedDurationMs = stoppedDur,
            avgSpeedMovingMps = avgMoving,
            avgSpeedTotalMps = avgTotal,
            maxSpeedMps = maxOf(maxSpeed, avgMoving),
            minAltitudeM = if (minAlt.isFinite()) minAlt else 0.0,
            maxAltitudeM = if (maxAlt.isFinite()) maxAlt else 0.0,
            elevationGainM = gain,
            elevationLossM = loss,
            batteryDrainedPct = battDrained,
            batteryDrainPerHourPct = drainPerHr,
            splits = splits,
            gradeDistribution = gradeDist
        )
    }

    fun summarizeLifetime(
        tracks: List<TrackEntity>,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): LifetimeSummary {
        if (tracks.isEmpty()) {
            val empty7 = (6 downTo 0).map { offset ->
                DailyDistanceBar(today.minusDays(offset.toLong()), 0.0, 0L, 0)
            }
            return LifetimeSummary(
                totalTracks = 0,
                totalDistanceMeters = 0.0,
                totalMovingMs = 0L,
                totalElevationGainM = 0.0,
                longestTrackMeters = 0.0,
                longestTrackName = null,
                maxSpeedMps = 0f,
                highestAltitudeM = null,
                biggestClimbMeters = 0.0,
                currentStreakDays = 0,
                longestStreakDays = 0,
                last7Days = empty7,
                modeBreakdown = emptyList()
            )
        }

        var totalDist = 0.0
        var totalMoving = 0L
        var totalClimb = 0.0
        var longestTrack: TrackEntity? = null
        var maxSpeed = 0f
        var highestAlt: Double? = null
        var biggestClimb = 0.0

        val activeDates = HashSet<LocalDate>()
        val dayBuckets = HashMap<LocalDate, Triple<Double, Long, Int>>()
        val modeBuckets = HashMap<TransportMode, Triple<Double, Long, Int>>()

        for (t in tracks) {
            totalDist += t.distanceMeters
            totalMoving += if (t.movingDurationMs > 0) t.movingDurationMs else t.totalDurationMs
            totalClimb += t.elevationGainM
            if (longestTrack == null || t.distanceMeters > longestTrack.distanceMeters) {
                longestTrack = t
            }
            if (t.maxSpeedMps > maxSpeed) maxSpeed = t.maxSpeedMps
            if (t.maxAltitudeM != null && (highestAlt == null || t.maxAltitudeM > highestAlt)) {
                highestAlt = t.maxAltitudeM
            }
            if (t.elevationGainM > biggestClimb) biggestClimb = t.elevationGainM

            val date = Instant.ofEpochMilli(t.startedAtMs).atZone(zoneId).toLocalDate()
            activeDates.add(date)
            val prevDay = dayBuckets[date] ?: Triple(0.0, 0L, 0)
            dayBuckets[date] = Triple(
                prevDay.first + t.distanceMeters,
                prevDay.second + t.totalDurationMs,
                prevDay.third + 1
            )

            val prevMode = modeBuckets[t.transportMode] ?: Triple(0.0, 0L, 0)
            modeBuckets[t.transportMode] = Triple(
                prevMode.first + t.distanceMeters,
                prevMode.second + t.totalDurationMs,
                prevMode.third + 1
            )
        }

        val last7 = (6 downTo 0).map { offset ->
            val d = today.minusDays(offset.toLong())
            val b = dayBuckets[d] ?: Triple(0.0, 0L, 0)
            DailyDistanceBar(d, b.first, b.second, b.third)
        }

        // Compute current & longest active-day streaks
        var currentStreak = 0
        var checkDate = if (today in activeDates) today else today.minusDays(1)
        while (checkDate in activeDates) {
            currentStreak++
            checkDate = checkDate.minusDays(1)
        }

        val sortedDates = activeDates.sorted()
        var longestStreak = 0
        var runStreak = 0
        var prevDate: LocalDate? = null
        for (d in sortedDates) {
            runStreak = if (prevDate != null && prevDate.plusDays(1) == d) runStreak + 1 else 1
            if (runStreak > longestStreak) longestStreak = runStreak
            prevDate = d
        }

        val denomDist = totalDist.coerceAtLeast(1.0)
        val modes = modeBuckets.entries
            .map { (mode, data) ->
                ModeBreakdown(
                    mode = mode,
                    distanceMeters = data.first,
                    durationMs = data.second,
                    trackCount = data.third,
                    shareFraction = (data.first / denomDist).toFloat().coerceIn(0f, 1f)
                )
            }
            .sortedByDescending { it.distanceMeters }

        return LifetimeSummary(
            totalTracks = tracks.size,
            totalDistanceMeters = totalDist,
            totalMovingMs = totalMoving,
            totalElevationGainM = totalClimb,
            longestTrackMeters = longestTrack?.distanceMeters ?: 0.0,
            longestTrackName = longestTrack?.name,
            maxSpeedMps = maxSpeed,
            highestAltitudeM = highestAlt,
            biggestClimbMeters = biggestClimb,
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            last7Days = last7,
            modeBreakdown = modes
        )
    }
}
