package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow

/**
 * Post-processing GNSS & Altimetry Signal-Smoothing Suite:
 *
 * 1. Rauch-Tung-Striebel (RTS) Optimal Forward-Backward Kalman Smoother (2D Constant-Velocity
 *    model in local tangent ENU meters): eliminates real-time causal Kalman lag, suppresses
 *    urban-canyon multipath jitter, and preserves true corners and start/end geometry.
 *
 * 2. Savitzky-Golay (5-point cubic) + 3-point Median Despike Elevation Denoiser: removes GPS
 *    vertical stair-stepping and barometric glitches without flattening genuine summits.
 */
object TrackSmoothingEngine {

    /**
     * Applies a 2-pass Rauch-Tung-Striebel (RTS) smoother independently to East (x) and North (y)
     * local tangent-plane meters using a 2-state [pos, vel] constant-velocity Kalman model.
     *
     * Measurement variance R_k is weighted dynamically by each point's horizontal GPS accuracy^2.
     */
    fun smoothRtsKalman(
        points: List<TrackPointEntity>,
        processAccelNoiseMps2: Double = 1.6
    ): List<TrackPointEntity> {
        if (points.size < 3) return points
        val sorted = points.sortedBy { it.timestampMs }
        val n = sorted.size

        val originLat = sorted[0].latitude
        val originLon = sorted[0].longitude
        val metersPerDegLat = 111_132.92
        val metersPerDegLon = (111_319.49 * cos(Math.toRadians(originLat.coerceIn(-85.0, 85.0))))
            .coerceAtLeast(1000.0)

        val eastObs = DoubleArray(n)
        val northObs = DoubleArray(n)
        val timesSec = DoubleArray(n)
        val measVar = DoubleArray(n)

        val t0 = sorted[0].timestampMs
        for (i in 0 until n) {
            val p = sorted[i]
            eastObs[i] = GeoMath.wrapDeltaLon(p.longitude - originLon) * metersPerDegLon
            northObs[i] = (p.latitude - originLat) * metersPerDegLat
            timesSec[i] = (p.timestampMs - t0) / 1000.0
            val acc = if (p.accuracyM.isFinite() && p.accuracyM > 1f) p.accuracyM.toDouble() else 8.0
            measVar[i] = (acc * acc).coerceIn(4.0, 4_000.0)
        }

        val smoothedEast = rts1D(eastObs, timesSec, measVar, processAccelNoiseMps2)
        val smoothedNorth = rts1D(northObs, timesSec, measVar, processAccelNoiseMps2)

        return sorted.mapIndexed { i, pt ->
            // Anchor exact first and last endpoints for route topology fidelity
            if (i == 0 || i == n - 1) {
                pt
            } else {
                val newLat = (originLat + smoothedNorth[i] / metersPerDegLat).coerceIn(-89.9999, 89.9999)
                val newLon = GeoMath.normalizeLon(originLon + smoothedEast[i] / metersPerDegLon)
                pt.copy(latitude = newLat, longitude = newLon)
            }
        }
    }

    /**
     * Exact 1D Constant-Velocity [position, velocity] Forward Kalman Filter + Backward RTS Smoother.
     */
    internal fun rts1D(
        z: DoubleArray,
        tSec: DoubleArray,
        rVar: DoubleArray,
        sigmaAccel: Double
    ): DoubleArray {
        val n = z.size
        if (n < 3) return z.copyOf()

        // Forward filtered states & covariances: state = [x, v], P = [[p00, p01], [p01, p11]]
        val xf0 = DoubleArray(n)
        val xf1 = DoubleArray(n)
        val pf00 = DoubleArray(n)
        val pf01 = DoubleArray(n)
        val pf11 = DoubleArray(n)

        // Predicted states & covariances (for RTS gain computation)
        val xp0 = DoubleArray(n)
        val xp1 = DoubleArray(n)
        val pp00 = DoubleArray(n)
        val pp01 = DoubleArray(n)
        val pp11 = DoubleArray(n)

        val qScale = max(0.05, sigmaAccel * sigmaAccel)

        // Initialize at k = 0
        xf0[0] = z[0]
        val initDt = (tSec[1] - tSec[0]).coerceAtLeast(0.5)
        xf1[0] = ((z[1] - z[0]) / initDt).coerceIn(-100.0, 100.0)
        pf00[0] = rVar[0]
        pf01[0] = 0.0
        pf11[0] = 25.0

        // Forward Kalman pass
        for (k in 1 until n) {
            val dt = (tSec[k] - tSec[k - 1]).coerceIn(0.1, 60.0)
            val dt2 = dt * dt
            val dt3 = dt2 * dt
            val dt4 = dt3 * dt

            // Predict: x_pred = F * x_prev, P_pred = F * P_prev * F^T + Q
            val x0p = xf0[k - 1] + dt * xf1[k - 1]
            val x1p = xf1[k - 1]
            val p00p = pf00[k - 1] + 2.0 * dt * pf01[k - 1] + dt2 * pf11[k - 1] + 0.25 * dt4 * qScale
            val p01p = pf01[k - 1] + dt * pf11[k - 1] + 0.5 * dt3 * qScale
            val p11p = pf11[k - 1] + dt2 * qScale

            xp0[k] = x0p
            xp1[k] = x1p
            pp00[k] = p00p
            pp01[k] = p01p
            pp11[k] = p11p

            // Measurement update: H = [1, 0]
            val s = (p00p + rVar[k]).coerceAtLeast(1e-6)
            val k0 = p00p / s
            val k1 = p01p / s
            val innov = z[k] - x0p

            xf0[k] = x0p + k0 * innov
            xf1[k] = x1p + k1 * innov
            pf00[k] = ((1.0 - k0) * p00p).coerceAtLeast(1e-6)
            pf01[k] = (1.0 - k0) * p01p
            pf11[k] = (p11p - k1 * p01p).coerceAtLeast(1e-6)
        }

        // Backward Rauch-Tung-Striebel pass
        val xs0 = DoubleArray(n)
        val xs1 = DoubleArray(n)
        xs0[n - 1] = xf0[n - 1]
        xs1[n - 1] = xf1[n - 1]

        for (k in (n - 2) downTo 0) {
            val dt = (tSec[k + 1] - tSec[k]).coerceIn(0.1, 60.0)
            // C_k = P_{k|k} * F^T * P_{k+1|k}^{-1}
            val a = pp00[k + 1]
            val b = pp01[k + 1]
            val d = pp11[k + 1]
            val det = a * d - b * b
            if (det <= 1e-12) {
                xs0[k] = xf0[k]
                xs1[k] = xf1[k]
                continue
            }
            val inv00 = d / det
            val inv01 = -b / det
            val inv11 = a / det

            // M = P_{k|k} * F^T = [[pf00 + dt*pf01, pf01], [pf01 + dt*pf11, pf11]]
            val m00 = pf00[k] + dt * pf01[k]
            val m01 = pf01[k]
            val m10 = pf01[k] + dt * pf11[k]
            val m11 = pf11[k]

            val c00 = m00 * inv00 + m01 * inv01
            val c01 = m00 * inv01 + m01 * inv11
            val c10 = m10 * inv00 + m11 * inv01
            val c11 = m10 * inv01 + m11 * inv11

            val diff0 = xs0[k + 1] - xp0[k + 1]
            val diff1 = xs1[k + 1] - xp1[k + 1]

            xs0[k] = xf0[k] + c00 * diff0 + c01 * diff1
            xs1[k] = xf1[k] + c10 * diff0 + c11 * diff1
        }
        return xs0
    }

    /**
     * 3-point median despike + 5-point Savitzky-Golay cubic polynomial smoothing for altitude arrays.
     * Coefficients: [-3, 12, 17, 12, -3] / 35.
     */
    fun smoothAltitudeValues(altitudes: List<Double>): List<Double> {
        val n = altitudes.size
        if (n < 5) return altitudes

        // Sanitize any non-finite values by carrying forward the last valid altitude
        val clean = DoubleArray(n)
        var lastValid = altitudes.firstOrNull { it.isFinite() } ?: 0.0
        for (i in 0 until n) {
            val v = altitudes[i]
            if (v.isFinite()) {
                lastValid = v
                clean[i] = v
            } else {
                clean[i] = lastValid
            }
        }

        // Step 1: 3-point median despike removes single-point GPS altitude glitches
        val median = DoubleArray(n)
        median[0] = clean[0]
        median[n - 1] = clean[n - 1]
        for (i in 1 until n - 1) {
            val a = clean[i - 1]
            val b = clean[i]
            val c = clean[i + 1]
            median[i] = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
        }

        // Step 2: 5-point Savitzky-Golay quadratic/cubic smoothing preserves true hills & peaks
        val sg = DoubleArray(n)
        sg[0] = median[0]
        sg[1] = (median[0] + 2.0 * median[1] + median[2]) / 4.0
        for (i in 2 until n - 2) {
            sg[i] = (-3.0 * median[i - 2] + 12.0 * median[i - 1] + 17.0 * median[i] +
                12.0 * median[i + 1] - 3.0 * median[i + 2]) / 35.0
        }
        sg[n - 2] = (median[n - 3] + 2.0 * median[n - 2] + median[n - 1]) / 4.0
        sg[n - 1] = median[n - 1]

        return sg.toList()
    }

    /**
     * Applies Savitzky-Golay elevation denoising to a full track and recomputes clean point-wise grades.
     */
    fun smoothTrackElevation(points: List<TrackPointEntity>): List<TrackPointEntity> {
        if (points.size < 5) return points
        val sorted = points.sortedBy { it.timestampMs }
        val smoothAlts = smoothAltitudeValues(sorted.map { it.altitudeM })
        return sorted.mapIndexed { i, pt ->
            val grade = if (i == 0) {
                0f
            } else {
                val prev = sorted[i - 1]
                val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, pt.latitude, pt.longitude)
                if (dist >= 4.0) {
                    (((smoothAlts[i] - smoothAlts[i - 1]) / dist) * 100.0).toFloat().coerceIn(-45f, 45f)
                } else {
                    0f
                }
            }
            pt.copy(altitudeM = smoothAlts[i], gradePercent = grade)
        }
    }
}
