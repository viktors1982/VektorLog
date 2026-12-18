package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.SatelliteInfo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class DopMetrics(
    val gdop: Float,
    val pdop: Float,
    val hdop: Float,
    val vdop: Float,
    val isValid: Boolean
)

data class SignalGapSegment(
    val beforeIndex: Int,
    val afterIndex: Int,
    val gapDurationMs: Long,
    val gapDistanceMeters: Double
)

data class TrackQualityAudit(
    val integrityScore: Int, // 0..100
    val grade: String,       // A+, A, B, C, D
    val meanAccuracyM: Float,
    val p95AccuracyM: Float,
    val avgSatellites: Float,
    val medianIntervalSec: Float,
    val suspectedMultipathSpikes: Int,
    val signalGaps: List<SignalGapSegment>
)

/**
 * GNSS Sky-Geometry DOP Estimator + Track Signal Quality Auditor + Tunnel/Signal-Gap Repairer:
 *
 * 1. Computes real GDOP / PDOP / HDOP / VDOP from live satellite azimuth & elevation unit vectors
 *    using exact 4x4 Gauss-Jordan inversion of (H^T * H), matching geodetic GNSS receiver theory.
 * 2. Audits any recorded/imported track for accuracy percentiles, satellite lock, sampling stability,
 *    suspected multipath spikes, and tunnel/signal dropouts (> 60s).
 * 3. Repairs signal dropout gaps via constant-velocity linear interpolation across tunnel segments.
 */
object GnssGeometryEngine {

    /**
     * Computes Dilution of Precision (GDOP, PDOP, HDOP, VDOP) from satellites used in the fix
     * (falling back to all visible satellites above 5° elevation if fewer than 4 are marked used).
     */
    fun computeDop(satellites: List<SatelliteInfo>): DopMetrics {
        val used = satellites.filter { it.usedInFix && it.elevationDeg >= 5f }
        val active = if (used.size >= 4) used else satellites.filter { it.elevationDeg >= 5f }
        if (active.size < 4) {
            return DopMetrics(99.9f, 99.9f, 99.9f, 99.9f, isValid = false)
        }

        // Build 4x4 normal matrix N = H^T * H where row_i = [cos(el)*sin(az), cos(el)*cos(az), sin(el), 1]
        val nMat = Array(4) { DoubleArray(4) }
        for (sat in active) {
            val elRad = Math.toRadians(sat.elevationDeg.toDouble().coerceIn(0.0, 90.0))
            val azRad = Math.toRadians(sat.azimuthDeg.toDouble())
            val cosEl = cos(elRad)
            val row = doubleArrayOf(
                cosEl * sin(azRad), // East
                cosEl * cos(azRad), // North
                sin(elRad),         // Up
                1.0                 // Clock bias
            )
            for (r in 0..3) {
                for (c in 0..3) {
                    nMat[r][c] += row[r] * row[c]
                }
            }
        }

        val inv = invert4x4(nMat) ?: return DopMetrics(99.9f, 99.9f, 99.9f, 99.9f, isValid = false)
        val qE = inv[0][0]
        val qN = inv[1][1]
        val qU = inv[2][2]
        val qT = inv[3][3]
        if (qE < 0.0 || qN < 0.0 || qU < 0.0 || qT < 0.0) {
            return DopMetrics(99.9f, 99.9f, 99.9f, 99.9f, isValid = false)
        }

        val hdop = sqrt(qE + qN).toFloat().coerceIn(0.5f, 50f)
        val vdop = sqrt(qU).toFloat().coerceIn(0.5f, 50f)
        val pdop = sqrt(qE + qN + qU).toFloat().coerceIn(0.5f, 50f)
        val gdop = sqrt(qE + qN + qU + qT).toFloat().coerceIn(0.5f, 50f)
        return DopMetrics(gdop = gdop, pdop = pdop, hdop = hdop, vdop = vdop, isValid = true)
    }

    /**
     * Audits a track's GNSS fix quality, sampling stability, multipath spikes, and tunnel/signal gaps.
     */
    fun auditTrack(
        points: List<TrackPointEntity>,
        gapThresholdMs: Long = 60_000L
    ): TrackQualityAudit {
        if (points.size < 2) {
            return TrackQualityAudit(
                integrityScore = 0,
                grade = "—",
                meanAccuracyM = 0f,
                p95AccuracyM = 0f,
                avgSatellites = 0f,
                medianIntervalSec = 0f,
                suspectedMultipathSpikes = 0,
                signalGaps = emptyList()
            )
        }
        val sorted = points.sortedBy { it.timestampMs }
        val accList = sorted.mapNotNull { it.accuracyM.takeIf { a -> a.isFinite() && a > 0f } }.sorted()
        val meanAcc = if (accList.isNotEmpty()) accList.average().toFloat() else 0f
        val p95Acc = if (accList.isNotEmpty()) {
            accList[((accList.size - 1) * 0.95).toInt().coerceIn(0, accList.lastIndex)]
        } else 0f

        val satList = sorted.mapNotNull { it.satellitesUsed.takeIf { s -> s > 0 } }
        val avgSats = if (satList.isNotEmpty()) satList.average().toFloat() else 0f

        val intervalsSec = ArrayList<Float>(sorted.size - 1)
        val gaps = mutableListOf<SignalGapSegment>()
        var multipathSpikes = 0

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dtMs = (cur.timestampMs - prev.timestampMs).coerceAtLeast(0L)
            if (dtMs > 0L) intervalsSec.add(dtMs / 1000f)

            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            if (dtMs >= gapThresholdMs && dist >= 40.0) {
                gaps.add(
                    SignalGapSegment(
                        beforeIndex = i - 1,
                        afterIndex = i,
                        gapDurationMs = dtMs,
                        gapDistanceMeters = dist
                    )
                )
            }
            val dtSec = max(0.5, dtMs / 1000.0)
            val impliedSpd = dist / dtSec
            if ((impliedSpd > 95.0 && dist > 80.0) || (cur.accuracyM > 45f && dist > 50.0)) {
                multipathSpikes++
            }
        }

        intervalsSec.sort()
        val medianInterval = if (intervalsSec.isNotEmpty()) intervalsSec[intervalsSec.size / 2] else 0f

        // Compute 0..100 Signal Integrity Score
        var score = 100.0
        if (meanAcc > 0f) {
            score -= ((meanAcc - 4.0).coerceAtLeast(0.0) * 1.4).coerceAtMost(40.0)
            score -= ((p95Acc - 10.0).coerceAtLeast(0.0) * 0.6).coerceAtMost(20.0)
        }
        val spikeRate = multipathSpikes.toDouble() / sorted.size.toDouble()
        score -= (spikeRate * 250.0).coerceAtMost(25.0)
        score -= (gaps.size * 5.0).coerceAtMost(15.0)
        if (avgSats in 0.1f..5.0f) {
            score -= (6.0 - avgSats) * 3.0
        }

        val finalScore = score.toInt().coerceIn(0, 100)
        val grade = when {
            finalScore >= 92 -> "A+"
            finalScore >= 82 -> "A"
            finalScore >= 68 -> "B"
            finalScore >= 50 -> "C"
            else -> "D"
        }

        return TrackQualityAudit(
            integrityScore = finalScore,
            grade = grade,
            meanAccuracyM = meanAcc,
            p95AccuracyM = p95Acc,
            avgSatellites = avgSats,
            medianIntervalSec = medianInterval,
            suspectedMultipathSpikes = multipathSpikes,
            signalGaps = gaps
        )
    }

    /**
     * Repairs tunnel / GNSS-dropout gaps (> [gapThresholdMs] up to 6 hours with movement between 40m..15km)
     * by linearly interpolating intermediate points (antimeridian-safe) ensuring every repaired sub-interval
     * is strictly below [gapThresholdMs] so re-auditing reports 0 remaining gaps and repair is idempotent.
     * Returns `(repairedPoints, insertedCount)`.
     */
    fun repairSignalGaps(
        points: List<TrackPointEntity>,
        gapThresholdMs: Long = 60_000L,
        targetStepSec: Long = 10L
    ): Pair<List<TrackPointEntity>, Int> {
        if (points.size < 2) return points to 0
        val sorted = points.sortedBy { it.timestampMs }
        val safeThresholdMs = gapThresholdMs.coerceAtLeast(10_000L)
        val stepMs = (targetStepSec * 1_000L).coerceIn(2_000L, (safeThresholdMs / 2L).coerceAtLeast(2_000L))
        val maxSubIntervalMs = (safeThresholdMs * 0.8).toLong().coerceAtLeast(5_000L)
        val maxRepairableGapMs = 6L * 3_600_000L
        val out = ArrayList<TrackPointEntity>(sorted.size + 32)
        var inserted = 0

        out.add(sorted[0])
        for (i in 1 until sorted.size) {
            val a = sorted[i - 1]
            val b = sorted[i]
            val dtMs = b.timestampMs - a.timestampMs
            val dist = GeoMath.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            if (dtMs in safeThresholdMs..maxRepairableGapMs && dist in 40.0..15_000.0) {
                val minStepsToClearGap = ((dtMs + maxSubIntervalMs - 1L) / maxSubIntervalMs).toInt().coerceAtLeast(2)
                val cadenceSteps = (dtMs / stepMs).toInt().coerceIn(2, 40)
                val steps = max(minStepsToClearGap, cadenceSteps).coerceAtMost(450)
                val avgSpd = (dist / (dtMs / 1000.0)).toFloat().coerceAtMost(90f)
                val brg = GeoMath.bearingDegrees(a.latitude, a.longitude, b.latitude, b.longitude)
                val grade = (((b.altitudeM - a.altitudeM) / dist) * 100.0).toFloat().coerceIn(-35f, 35f)
                val dLon = GeoMath.wrapDeltaLon(b.longitude - a.longitude)
                val cleanAcc = minOf(
                    a.accuracyM.takeIf { it.isFinite() && it > 0f } ?: 12f,
                    b.accuracyM.takeIf { it.isFinite() && it > 0f } ?: 12f,
                    15f
                )
                for (s in 1 until steps) {
                    val f = s.toDouble() / steps.toDouble()
                    val iLat = a.latitude + (b.latitude - a.latitude) * f
                    val iLon = GeoMath.normalizeLon(a.longitude + dLon * f)
                    out.add(
                        a.copy(
                            id = 0L,
                            timestampMs = a.timestampMs + (dtMs * f).toLong(),
                            latitude = iLat,
                            longitude = iLon,
                            rawLatitude = iLat,
                            rawLongitude = iLon,
                            altitudeM = a.altitudeM + (b.altitudeM - a.altitudeM) * f,
                            barometricAltitudeM = null,
                            speedMps = avgSpd,
                            bearingDeg = brg,
                            accuracyM = cleanAcc,
                            verticalAccuracyM = null,
                            satellitesUsed = 0,
                            gradePercent = grade,
                            provider = "interpolated_gap"
                        )
                    )
                    inserted++
                }
            }
            out.add(b)
        }
        return out to inserted
    }

    private fun invert4x4(matrix: Array<DoubleArray>): Array<DoubleArray>? {
        val aug = Array(4) { r ->
            DoubleArray(8) { c ->
                if (c < 4) matrix[r][c] else if (c - 4 == r) 1.0 else 0.0
            }
        }
        for (col in 0..3) {
            // Partial pivoting
            var pivotRow = col
            var maxVal = abs(aug[col][col])
            for (r in (col + 1)..3) {
                val v = abs(aug[r][col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = r
                }
            }
            if (maxVal < 1e-9) return null
            if (pivotRow != col) {
                val tmp = aug[col]
                aug[col] = aug[pivotRow]
                aug[pivotRow] = tmp
            }
            val pivot = aug[col][col]
            for (c in 0..7) aug[col][c] /= pivot
            for (r in 0..3) {
                if (r == col) continue
                val factor = aug[r][col]
                if (abs(factor) > 1e-12) {
                    for (c in 0..7) aug[r][c] -= factor * aug[col][c]
                }
            }
        }
        return Array(4) { r -> DoubleArray(4) { c -> aug[r][c + 4] } }
    }
}
