package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class CriticalSpeedSummary(
    val criticalSpeedMps: Float,
    val dPrimeMeters: Double,
    val rSquared: Float,
    val minReservePercent: Int,
    val matchesBurnedCount: Int,
    val reserveCurvePercent: List<Float>,
    val isValid: Boolean
)

/**
 * Endurance Physiology Engine: Monod-Scherrer Critical Speed (CS) / D' Anaerobic Distance Reserve
 * & Skiba Differential W'_bal / D'_bal Anaerobic Battery Curve.
 *
 * 1. Linear Distance-Time Model: d(t) = D' + CS * t fit via Ordinary Least Squares across
 *    multi-duration peak effort windows (60s, 120s, 300s, 600s, 1200s, 1800s).
 * 2. Skiba Differential Balance Model:
 *    - When v > CS: depletes D'_bal at rate -(v - CS) * dt
 *    - When v <= CS: exponentially reconstitutes with tau = 546 * exp(-0.01 * (CS - v) * scale) + 316
 *      D'_bal(t+dt) = D' - (D' - D'_bal(t)) * exp(-dt / tau)
 * 3. Counts anaerobic "matches burned" (distinct excursions dropping >15% below reserve or <30%).
 */
object CriticalSpeedEngine {

    private val fitWindowSec = listOf(60, 120, 300, 600, 1200, 1800)

    fun analyzeTrack(points: List<TrackPointEntity>): CriticalSpeedSummary {
        if (points.size < 10) return emptySummary()
        val sorted = points.sortedBy { it.timestampMs }
        val totalSpanSec = (sorted.last().timestampMs - sorted.first().timestampMs) / 1000.0
        if (totalSpanSec < 180.0) return emptySummary()

        val bestEfforts = BestEffortsEngine.analyzeTrack(sorted, sorted.first().trackId, "")
        val samples = ArrayList<Pair<Double, Double>>() // (tSec, distanceMeters)
        for (p in bestEfforts.speedDurationCurve) {
            if (p.windowSeconds in fitWindowSec && p.peakAvgSpeedMps > 0.5f) {
                val t = p.windowSeconds.toDouble()
                val d = p.peakAvgSpeedMps.toDouble() * t
                samples.add(t to d)
            }
        }
        // Fallback: synthesize 2 windows if track duration only hits 2 windows (e.g., 3-5 min track)
        if (samples.size < 2) {
            val usable = bestEfforts.speedDurationCurve.filter { it.windowSeconds >= 30 && it.peakAvgSpeedMps > 0.5f }
            for (u in usable) {
                samples.add(u.windowSeconds.toDouble() to (u.peakAvgSpeedMps.toDouble() * u.windowSeconds))
            }
        }
        if (samples.size < 2) return emptySummary()

        // OLS regression of d = D' + CS * t
        val n = samples.size.toDouble()
        val meanT = samples.sumOf { it.first } / n
        val meanD = samples.sumOf { it.second } / n
        var sTT = 0.0
        var sTD = 0.0
        for ((t, d) in samples) {
            val dt = t - meanT
            sTT += dt * dt
            sTD += dt * (d - meanD)
        }
        if (sTT <= 1e-6) return emptySummary()

        val rawCs = sTD / sTT
        val rawDPrime = meanD - rawCs * meanT
        if (!rawCs.isFinite() || rawCs <= 0.4) return emptySummary()

        // Clamp D' into physiologically realistic bounds (40m..600m for foot/bike speed scale)
        val csMps = rawCs.toFloat().coerceIn(0.5f, 30f)
        val dPrimeM = if (rawDPrime.isFinite() && rawDPrime >= 30.0) {
            rawDPrime.coerceIn(30.0, 1_200.0)
        } else {
            // If pacing was ultra-even (intercept near 0), use canonical 150m anaerobic reserve baseline
            (csMps * 45.0).coerceIn(60.0, 400.0)
        }

        // Compute R^2 goodness of fit
        var ssTot = 0.0
        var ssRes = 0.0
        for ((t, d) in samples) {
            val pred = rawDPrime + rawCs * t
            ssTot += (d - meanD) * (d - meanD)
            ssRes += (d - pred) * (d - pred)
        }
        val r2 = if (ssTot > 1e-6) (1.0 - ssRes / ssTot).toFloat().coerceIn(0f, 1f) else 1f

        return simulateSkibaBalance(sorted, csMps, dPrimeM, r2)
    }

    /**
     * Runs the differential Skiba D'_bal simulation across chronologically sorted track points
     * for a given [csMps] and [dPrimeM].
     */
    fun simulateSkibaBalance(
        sortedPoints: List<TrackPointEntity>,
        csMps: Float,
        dPrimeM: Double,
        rSquared: Float = 1f
    ): CriticalSpeedSummary {
        if (sortedPoints.size < 2 || csMps <= 0.2f || dPrimeM <= 10.0) return emptySummary()

        var dBal = dPrimeM
        var minReservePct = 100.0
        var matchesBurned = 0
        var inMatch = false
        var peakBeforeSurge = dPrimeM

        val rawCurve = ArrayList<Float>(sortedPoints.size)
        rawCurve.add(100f)

        for (i in 1 until sortedPoints.size) {
            val prev = sortedPoints[i - 1]
            val cur = sortedPoints[i]
            val dtSec = ((cur.timestampMs - prev.timestampMs) / 1000.0).coerceIn(0.0, 60.0)
            if (dtSec <= 0.0) {
                rawCurve.add(((dBal / dPrimeM) * 100.0).toFloat().coerceIn(0f, 100f))
                continue
            }
            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            val v = when {
                cur.speedMps.isFinite() && cur.speedMps > 0.05f -> cur.speedMps.toDouble()
                else -> (dist / dtSec).coerceIn(0.0, 40.0)
            }

            if (v > csMps) {
                // Deplete anaerobic reserve above CS (keep peakBeforeSurge as the pre-surge high-water mark)
                val expended = (v - csMps) * dtSec
                dBal = max(0.0, dBal - expended)
                val dropFraction = (peakBeforeSurge - dBal) / dPrimeM
                if (!inMatch && (dropFraction >= 0.15 || dBal / dPrimeM <= 0.30)) {
                    inMatch = true
                    matchesBurned++
                }
            } else {
                // Skiba exponential reconstitution below CS
                // Convert speed deficit to comparable Watt-equivalent scaling (~55 W per m/s for running/cycling)
                val deltaWattsEquiv = ((csMps - v) * 55.0).coerceIn(0.0, 350.0)
                val tauSec = 546.0 * exp(-0.01 * deltaWattsEquiv) + 316.0
                dBal = dPrimeM - (dPrimeM - dBal) * exp(-dtSec / tauSec)
                dBal = min(dPrimeM, max(0.0, dBal))
                if (inMatch && dBal / dPrimeM >= 0.60) {
                    inMatch = false
                    peakBeforeSurge = dBal
                } else if (!inMatch && dBal > peakBeforeSurge) {
                    peakBeforeSurge = dBal
                }
            }

            val pct = ((dBal / dPrimeM) * 100.0).coerceIn(0.0, 100.0)
            if (pct < minReservePct) minReservePct = pct
            rawCurve.add(pct.toFloat())
        }

        // Downsample curve cleanly to <= 180 points for smooth Canvas rendering
        val step = (rawCurve.size / 180).coerceAtLeast(1)
        val sampled = ArrayList<Float>(185)
        var idx = 0
        while (idx < rawCurve.size) {
            sampled.add(rawCurve[idx])
            idx += step
        }
        if (sampled.lastOrNull() != rawCurve.last()) {
            sampled.add(rawCurve.last())
        }

        return CriticalSpeedSummary(
            criticalSpeedMps = csMps,
            dPrimeMeters = dPrimeM,
            rSquared = rSquared,
            minReservePercent = minReservePct.toInt().coerceIn(0, 100),
            matchesBurnedCount = matchesBurned,
            reserveCurvePercent = sampled,
            isValid = true
        )
    }

    private fun emptySummary() = CriticalSpeedSummary(
        criticalSpeedMps = 0f,
        dPrimeMeters = 0.0,
        rSquared = 0f,
        minReservePercent = 100,
        matchesBurnedCount = 0,
        reserveCurvePercent = emptyList(),
        isValid = false
    )
}
