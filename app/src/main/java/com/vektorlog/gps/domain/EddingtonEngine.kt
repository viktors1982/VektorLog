package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.model.UnitSystem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class EddingtonMilestone(
    val targetE: Int,
    val qualifyingDays: Int,
    val daysNeeded: Int
)

data class EddingtonSummary(
    val eddingtonNumber: Int,
    val unitLabel: String,
    val qualifyingDaysForNext: Int,
    val daysNeededForNext: Int,
    val nextMilestones: List<EddingtonMilestone>
)

/**
 * Sir Arthur Eddington Number (E-number) calculator popularized by VeloViewer / StatsHunters:
 * E is the largest integer such that on at least E distinct calendar days, the user covered
 * at least E distance units (km in Metric, miles in Imperial, nautical miles in Nautical).
 */
object EddingtonEngine {

    fun compute(
        tracks: List<TrackEntity>,
        unitSystem: UnitSystem = UnitSystem.METRIC,
        activeModesOnly: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): EddingtonSummary {
        val unitMeters = when (unitSystem) {
            UnitSystem.METRIC -> 1_000.0
            UnitSystem.IMPERIAL -> 1_609.344
            UnitSystem.NAUTICAL -> 1_852.0
        }
        val unitLabel = when (unitSystem) {
            UnitSystem.METRIC -> "km"
            UnitSystem.IMPERIAL -> "mi"
            UnitSystem.NAUTICAL -> "nm"
        }

        val dailyTotals = HashMap<LocalDate, Double>()
        for (t in tracks) {
            if (activeModesOnly && !CarbonMobilityEngine.isActiveMode(t.transportMode)) continue
            if (!t.distanceMeters.isFinite() || t.distanceMeters <= 0.0) continue
            val d = Instant.ofEpochMilli(t.startedAtMs).atZone(zoneId).toLocalDate()
            dailyTotals[d] = (dailyTotals[d] ?: 0.0) + (t.distanceMeters / unitMeters)
        }

        if (dailyTotals.isEmpty()) {
            return EddingtonSummary(
                eddingtonNumber = 0,
                unitLabel = unitLabel,
                qualifyingDaysForNext = 0,
                daysNeededForNext = 1,
                nextMilestones = listOf(
                    EddingtonMilestone(1, 0, 1),
                    EddingtonMilestone(5, 0, 5),
                    EddingtonMilestone(10, 0, 10)
                )
            )
        }

        // Sort daily totals descending: E = max k (1-indexed) where sorted[k-1] >= k
        val sortedDesc = dailyTotals.values.sortedDescending()
        var e = 0
        for (i in sortedDesc.indices) {
            val candidate = i + 1
            if (sortedDesc[i] >= candidate.toDouble()) {
                e = candidate
            } else {
                break
            }
        }

        val nextTarget = e + 1
        val qualForNext = sortedDesc.count { it >= nextTarget.toDouble() }
        val neededForNext = (nextTarget - qualForNext).coerceAtLeast(1)

        val milestoneTargets = listOf(e + 1, e + 5, ((e / 10) + 1) * 10).distinct().sorted().take(3)
        val milestones = milestoneTargets.map { target ->
            val qual = sortedDesc.count { it >= target.toDouble() }
            EddingtonMilestone(
                targetE = target,
                qualifyingDays = qual,
                daysNeeded = (target - qual).coerceAtLeast(0)
            )
        }

        return EddingtonSummary(
            eddingtonNumber = e,
            unitLabel = unitLabel,
            qualifyingDaysForNext = qualForNext,
            daysNeededForNext = neededForNext,
            nextMilestones = milestones
        )
    }
}
