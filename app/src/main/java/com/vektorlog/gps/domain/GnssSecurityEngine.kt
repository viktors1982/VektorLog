package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.GnssSnapshot
import kotlin.math.abs
import kotlin.math.sqrt

enum class SecurityThreatLevel {
    SECURE,
    ADVISORY,
    SUSPICIOUS,
    COMPROMISED
}

enum class GnssSecurityFlag {
    MOCK_LOCATION_PROVIDER,
    FLAT_CN0_SPOOF_SIGNATURE,
    LOW_ELEVATION_POWER_INVERSION,
    BROADBAND_JAMMING_DROP,
    CLOCK_DRIFT_ANOMALY,
    KINEMATIC_TELEPORT_SPIKE,
    SINGLE_CONSTELLATION_DROP,
    NON_MONOTONIC_TIME
}

data class LiveGnssSecurityStatus(
    val trustScore: Int = 100,
    val threatLevel: SecurityThreatLevel = SecurityThreatLevel.SECURE,
    val flags: Set<GnssSecurityFlag> = emptySet(),
    val cn0StdDevDbHz: Float? = null,
    val baselineCn0DbHz: Float? = null,
    val clockDeltaSec: Float = 0f,
    val isMockLocation: Boolean = false,
    val evaluatedAtMs: Long = 0L
)

data class TrackSecurityAudit(
    val trustScore: Int,
    val threatLevel: SecurityThreatLevel,
    val teleportCount: Int,
    val timeReversalCount: Int,
    val impossibleSpeedCount: Int,
    val accuracyZeroRatio: Float,
    val flags: Set<GnssSecurityFlag>
)

/**
 * Real-Time GNSS Anti-Spoofing, Anti-Jamming & Mock-Location Sentinel + Post-Track Forensic Security Audit.
 *
 * Implements smartphone GNSS security heuristics from Spens et al. (CU Boulder / GNSSAlarm)
 * and WVU NavLab interference classification studies:
 * 1. Android OS Mock-Location / Fake-GPS Provider detection
 * 2. C/N0 flatness/uniformity detector (single-antenna replay spoofers emit unnaturally tight C/N0 variance)
 * 3. Elevation-vs-C/N0 inversion detector (horizon satellites stronger than zenith satellites)
 * 4. Rolling baseline broadband RF jamming drop detector
 * 5. GNSS-vs-System wall-clock divergence detector
 * 6. Kinematic teleport / physically impossible velocity discontinuity detector
 * 7. Multi-constellation sudden collapse to single-constellation detector
 */
class GnssSecuritySentinel {

    private var baselineCn0: Float? = null
    private var baselineSatCount: Float? = null
    private var sawMultiConstellation: Boolean = false
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastTimeMs: Long = 0L
    private var lastLocationFlags: Set<GnssSecurityFlag> = emptySet()
    private var lastLocationPenalty: Int = 0
    private var lastLocationWasMock: Boolean = false
    private var lastLocationClockDeltaSec: Float = 0f
    private var lastLocationEvalMs: Long = 0L

    @Synchronized
    fun reset() {
        baselineCn0 = null
        baselineSatCount = null
        sawMultiConstellation = false
        lastLat = null
        lastLon = null
        lastTimeMs = 0L
        lastLocationFlags = emptySet()
        lastLocationPenalty = 0
        lastLocationWasMock = false
        lastLocationClockDeltaSec = 0f
        lastLocationEvalMs = 0L
    }

    @Synchronized
    fun evaluateLive(
        gnss: GnssSnapshot,
        latitude: Double,
        longitude: Double,
        fixTimestampMs: Long,
        systemWallTimeMs: Long,
        isMockProvider: Boolean,
        speedMps: Float,
        accuracyM: Float
    ): LiveGnssSecurityStatus {
        val locFlags = LinkedHashSet<GnssSecurityFlag>()
        var locPenalty = 0

        // 1. OS Mock Location Flag (hard signal)
        if (isMockProvider) {
            locFlags.add(GnssSecurityFlag.MOCK_LOCATION_PROVIDER)
            locPenalty += 75
        }

        // 2. GNSS timestamp vs device system clock divergence (> 15 seconds)
        val clockDeltaSec = if (fixTimestampMs > 0L && systemWallTimeMs > 0L) {
            abs(fixTimestampMs - systemWallTimeMs) / 1000f
        } else {
            0f
        }
        if (clockDeltaSec > 15f) {
            locFlags.add(GnssSecurityFlag.CLOCK_DRIFT_ANOMALY)
            locPenalty += if (clockDeltaSec > 120f) 35 else 18
        }

        // 3. Kinematic Teleport Spike check (skip coarse cell/network jumps with accuracy > 150m)
        val prevLat = lastLat
        val prevLon = lastLon
        val prevTs = lastTimeMs
        val accurateFix = !accuracyM.isFinite() || accuracyM <= 150f
        if (prevLat != null && prevLon != null && prevTs > 0L && latitude.isFinite() && longitude.isFinite()) {
            val dtSec = (fixTimestampMs - prevTs) / 1000.0
            if (dtSec < -1.0) {
                locFlags.add(GnssSecurityFlag.NON_MONOTONIC_TIME)
                locPenalty += 25
            } else if (accurateFix && dtSec >= 0.25 && dtSec <= 300.0) {
                val distM = GeoMath.distanceMeters(prevLat, prevLon, latitude, longitude)
                val impliedSpeed = distM / dtSec
                if (distM > 250.0 && impliedSpeed > 340.0) { // > Mach 1 teleport
                    locFlags.add(GnssSecurityFlag.KINEMATIC_TELEPORT_SPIKE)
                    locPenalty += 40
                }
            }
        }
        if (latitude.isFinite() && longitude.isFinite() && fixTimestampMs > 0L && accurateFix) {
            lastLat = latitude
            lastLon = longitude
            lastTimeMs = fixTimestampMs
        }

        val evalNowMs = if (systemWallTimeMs > 0L) systemWallTimeMs else fixTimestampMs
        lastLocationFlags = locFlags
        lastLocationPenalty = locPenalty
        lastLocationWasMock = isMockProvider
        lastLocationClockDeltaSec = clockDeltaSec
        lastLocationEvalMs = evalNowMs

        // 4. Satellite RF & Sky-Geometry C/N0 Analysis
        val (rfFlags, rfPenalty, cn0StdDev) = evaluateSatelliteSignalsLocked(gnss)
        val allFlags = LinkedHashSet<GnssSecurityFlag>(locFlags.size + rfFlags.size).apply {
            addAll(locFlags)
            addAll(rfFlags)
        }
        val score = (100 - (locPenalty + rfPenalty)).coerceIn(0, 100)
        val level = classifyThreatLevel(score, isMockProvider)

        return LiveGnssSecurityStatus(
            trustScore = score,
            threatLevel = level,
            flags = allFlags,
            cn0StdDevDbHz = cn0StdDev,
            baselineCn0DbHz = baselineCn0,
            clockDeltaSec = clockDeltaSec,
            isMockLocation = isMockProvider,
            evaluatedAtMs = evalNowMs
        )
    }

    /**
     * Evaluates satellite RF signals directly from `GnssStatus.Callback.onSatelliteStatusChanged`
     * so broadband RF jamming wipeouts (where `onLocationChanged` stops firing completely!)
     * and C/N0 spoofing signatures still raise immediate alerts at 1 Hz.
     */
    @Synchronized
    fun evaluateSatelliteOnly(gnss: GnssSnapshot, nowMs: Long): LiveGnssSecurityStatus {
        val (rfFlags, rfPenalty, cn0StdDev) = evaluateSatelliteSignalsLocked(gnss)
        val keepRecentLoc = lastLocationEvalMs > 0L && (nowMs - lastLocationEvalMs) in 0L..15_000L
        val locFlags = if (keepRecentLoc) lastLocationFlags else emptySet()
        val locPenalty = if (keepRecentLoc) lastLocationPenalty else 0
        val isMock = keepRecentLoc && lastLocationWasMock
        val clockDelta = if (keepRecentLoc) lastLocationClockDeltaSec else 0f

        val allFlags = LinkedHashSet<GnssSecurityFlag>(locFlags.size + rfFlags.size).apply {
            addAll(locFlags)
            addAll(rfFlags)
        }
        val score = (100 - (locPenalty + rfPenalty)).coerceIn(0, 100)
        val level = classifyThreatLevel(score, isMock)

        return LiveGnssSecurityStatus(
            trustScore = score,
            threatLevel = level,
            flags = allFlags,
            cn0StdDevDbHz = cn0StdDev,
            baselineCn0DbHz = baselineCn0,
            clockDeltaSec = clockDelta,
            isMockLocation = isMock,
            evaluatedAtMs = nowMs
        )
    }

    private fun evaluateSatelliteSignalsLocked(gnss: GnssSnapshot): Triple<Set<GnssSecurityFlag>, Int, Float?> {
        val flags = LinkedHashSet<GnssSecurityFlag>()
        var penalty = 0
        val validSats = gnss.satellites.filter { it.cn0DbHz > 0f && it.cn0DbHz.isFinite() }
        var cn0StdDev: Float? = null
        if (validSats.size >= 5) {
            val meanCn0 = validSats.map { it.cn0DbHz.toDouble() }.average()
            val variance = validSats.map { (it.cn0DbHz - meanCn0) * (it.cn0DbHz - meanCn0) }.average()
            val std = sqrt(variance).toFloat()
            cn0StdDev = std

            // 4a. Flat high-power C/N0 uniformity (classic single-emitter SDR spoofer signature)
            if (meanCn0 >= 36.0 && std < 1.35f) {
                flags.add(GnssSecurityFlag.FLAT_CN0_SPOOF_SIGNATURE)
                penalty += 40
            }

            // 4b. Low-elevation vs zenith power inversion
            val lowElev = validSats.filter { it.elevationDeg in 1f..18f }
            val highElev = validSats.filter { it.elevationDeg >= 55f }
            if (lowElev.size >= 2 && highElev.size >= 2) {
                val lowAvg = lowElev.map { it.cn0DbHz.toDouble() }.average()
                val highAvg = highElev.map { it.cn0DbHz.toDouble() }.average()
                if (lowAvg - highAvg >= 6.0) {
                    flags.add(GnssSecurityFlag.LOW_ELEVATION_POWER_INVERSION)
                    penalty += 25
                }
            }

            // 4c. Multi-constellation sudden collapse (e.g., GPS+Galileo+GLONASS suddenly drops to GPS-only while high power)
            val constellations = validSats.map { it.constellation }
                .filter { it != GnssConstellation.UNKNOWN && it != GnssConstellation.SBAS }
                .toSet()
            if (constellations.size >= 3) {
                sawMultiConstellation = true
            } else if (sawMultiConstellation && constellations.size == 1 && meanCn0 >= 34.0 && validSats.size >= 6) {
                flags.add(GnssSecurityFlag.SINGLE_CONSTELLATION_DROP)
                penalty += 22
            }

            // 4d. Broadband RF Jamming Detector: sharp drop from rolling healthy C/N0 & satellite lock baseline
            val baseC = baselineCn0
            val baseS = baselineSatCount
            if (baseC != null && baseS != null && baseC >= 24f && baseS >= 6f) {
                val cn0Drop = baseC - meanCn0.toFloat()
                val satDropRatio = if (baseS > 0f) (baseS - gnss.usedInFix) / baseS else 0f
                if (cn0Drop >= 10f && (satDropRatio >= 0.45f || gnss.usedInFix <= 3)) {
                    flags.add(GnssSecurityFlag.BROADBAND_JAMMING_DROP)
                    penalty += 35
                }
            }

            // Update slow EWMA baseline only when signal looks clean
            if (GnssSecurityFlag.BROADBAND_JAMMING_DROP !in flags &&
                GnssSecurityFlag.FLAT_CN0_SPOOF_SIGNATURE !in flags
            ) {
                baselineCn0 = if (baseC == null) meanCn0.toFloat() else baseC * 0.92f + meanCn0.toFloat() * 0.08f
                baselineSatCount = if (baseS == null) gnss.usedInFix.toFloat() else baseS * 0.92f + gnss.usedInFix * 0.08f
            }
        } else if (baselineCn0 != null && baselineCn0!! >= 24f && (baselineSatCount ?: 0f) >= 7f && gnss.usedInFix == 0 && gnss.totalVisible <= 2) {
            // Sudden total wipeout of lock from strong baseline
            flags.add(GnssSecurityFlag.BROADBAND_JAMMING_DROP)
            penalty += 35
        }

        return Triple(flags, penalty, cn0StdDev)
    }

    companion object {
        fun classifyThreatLevel(trustScore: Int, isMock: Boolean = false): SecurityThreatLevel = when {
            isMock || trustScore < 45 -> SecurityThreatLevel.COMPROMISED
            trustScore < 70 -> SecurityThreatLevel.SUSPICIOUS
            trustScore < 90 -> SecurityThreatLevel.ADVISORY
            else -> SecurityThreatLevel.SECURE
        }

        /**
         * Post-track forensic security audit scanning recorded trajectory points for
         * synthetic/mock indicators, teleport discontinuities, timestamp reversals,
         * and impossible kinematics.
         */
        fun auditTrackSecurity(points: List<TrackPointEntity>): TrackSecurityAudit {
            if (points.size < 2) {
                return TrackSecurityAudit(
                    trustScore = 100,
                    threatLevel = SecurityThreatLevel.SECURE,
                    teleportCount = 0,
                    timeReversalCount = 0,
                    impossibleSpeedCount = 0,
                    accuracyZeroRatio = 0f,
                    flags = emptySet()
                )
            }

            var teleports = 0
            var timeReversals = 0
            var impossibleSpeeds = 0
            var liveGnssZeroAccCount = 0
            var liveGnssCount = 0
            var mockProviders = 0

            for (i in points.indices) {
                val p = points[i]
                val isLiveGnssProvider = p.provider.equals("gps", ignoreCase = true) ||
                    p.provider.equals("fused", ignoreCase = true)
                if (isLiveGnssProvider) {
                    liveGnssCount++
                    if (p.accuracyM <= 0.05f) liveGnssZeroAccCount++
                }
                if (p.provider.contains("mock", ignoreCase = true) || p.provider.contains("fake", ignoreCase = true)) {
                    mockProviders++
                }
                if (i > 0) {
                    val prev = points[i - 1]
                    val dtMs = p.timestampMs - prev.timestampMs
                    if (dtMs < 0L) {
                        timeReversals++
                        continue
                    }
                    val dtSec = dtMs / 1000.0
                    val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, p.latitude, p.longitude)
                    if (dtSec >= 0.2 && dist > 200.0) {
                        val v = dist / dtSec
                        if (v > 340.0) {
                            teleports++
                        } else if (v > 140.0 && p.transportMode != com.vektorlog.gps.data.model.TransportMode.FLIGHT) {
                            impossibleSpeeds++
                        }
                    }
                }
            }

            val zeroAccRatio = if (liveGnssCount > 0) {
                liveGnssZeroAccCount.toFloat() / liveGnssCount.toFloat()
            } else {
                0f
            }
            val flags = LinkedHashSet<GnssSecurityFlag>()
            var penalty = 0

            if (mockProviders > 0) {
                flags.add(GnssSecurityFlag.MOCK_LOCATION_PROVIDER)
                penalty += 60
            }
            if (teleports > 0) {
                flags.add(GnssSecurityFlag.KINEMATIC_TELEPORT_SPIKE)
                penalty += (teleports * 15).coerceAtMost(45)
            }
            if (timeReversals > 0) {
                flags.add(GnssSecurityFlag.NON_MONOTONIC_TIME)
                penalty += (timeReversals * 12).coerceAtMost(30)
            }
            if (impossibleSpeeds >= 2) {
                flags.add(GnssSecurityFlag.KINEMATIC_TELEPORT_SPIKE)
                penalty += (impossibleSpeeds * 6).coerceAtMost(20)
            }
            // Genuine live GNSS receivers report non-zero horizontal accuracy; 90%+ zero accuracy on claimed
            // live GPS/Fused points (ignoring imported GPX/KML/Timeline tracks) indicates synthetic injection
            if (liveGnssCount >= 10 && zeroAccRatio >= 0.90f) {
                flags.add(GnssSecurityFlag.FLAT_CN0_SPOOF_SIGNATURE)
                penalty += 15
            }

            val score = (100 - penalty).coerceIn(0, 100)
            return TrackSecurityAudit(
                trustScore = score,
                threatLevel = classifyThreatLevel(score, mockProviders > 0),
                teleportCount = teleports,
                timeReversalCount = timeReversals,
                impossibleSpeedCount = impossibleSpeeds,
                accuracyZeroRatio = zeroAccRatio,
                flags = flags
            )
        }
    }
}
