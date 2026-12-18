package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.TransportMode

data class DelayHotspot(
    val pointIndex: Int,
    val latitude: Double,
    val longitude: Double,
    val startedAtMs: Long,
    val durationMs: Long
)

data class StopDelaySummary(
    val cruisingDurationMs: Long,
    val slowCrawlDurationMs: Long,
    val stoppedDurationMs: Long,
    val stopCount: Int,
    val stopsPerKm: Float,
    val longestStopMs: Long,
    val movingEfficiencyPct: Int,
    val delayHotspots: List<DelayHotspot>,
    val isValid: Boolean
)

/**
 * Stop-Delay, Congestion & Bottleneck Efficiency Analyzer:
 * Segments trajectories into Cruising, Slow-Crawl/Traffic-Congestion, and Full-Stop states,
 * computes stops/km and moving efficiency %, and isolates top delay hotspots (red lights,
 * bottlenecks, rest breaks) with tap-to-jump coordinates and point indices.
 */
object StopDelayAnalyticsEngine {

    fun analyze(
        points: List<TrackPointEntity>,
        mode: TransportMode = TransportMode.UNKNOWN
    ): StopDelaySummary {
        if (points.size < 3) return emptySummary()
        val sorted = points.sortedBy { it.timestampMs }

        val stopThresholdMps = when (mode) {
            TransportMode.DRIVING, TransportMode.TRANSIT -> 0.85f
            TransportMode.CYCLING -> 0.65f
            else -> 0.40f
        }
        val crawlThresholdMps = when (mode) {
            TransportMode.DRIVING, TransportMode.TRANSIT -> 5.0f   // < 18 km/h traffic crawl
            TransportMode.CYCLING -> 2.8f                           // < 10 km/h slow crawl
            TransportMode.RUNNING -> 1.8f
            else -> 0.9f
        }

        var cruiseMs = 0L
        var crawlMs = 0L
        var stoppedMs = 0L
        var totalDistM = 0.0

        val hotspots = ArrayList<DelayHotspot>()
        var inStop = false
        var stopStartIdx = 0
        var stopStartMs = 0L
        var stopAccumMs = 0L

        fun closeStopIfSignificant() {
            if (inStop && stopAccumMs >= 8_000L) {
                val anchor = sorted[stopStartIdx]
                hotspots.add(
                    DelayHotspot(
                        pointIndex = stopStartIdx,
                        latitude = anchor.latitude,
                        longitude = anchor.longitude,
                        startedAtMs = stopStartMs,
                        durationMs = stopAccumMs
                    )
                )
            }
            inStop = false
            stopAccumMs = 0L
        }

        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val cur = sorted[i]
            val dtMs = (cur.timestampMs - prev.timestampMs).coerceIn(0L, 180_000L)
            if (dtMs <= 0L) continue
            val dist = GeoMath.distanceMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            totalDistM += dist
            val speed = when {
                cur.speedMps.isFinite() && cur.speedMps > 0.01f -> cur.speedMps
                else -> (dist / (dtMs / 1000.0)).toFloat().coerceIn(0f, 100f)
            }

            when {
                speed < stopThresholdMps -> {
                    stoppedMs += dtMs
                    if (!inStop) {
                        inStop = true
                        stopStartIdx = i
                        stopStartMs = prev.timestampMs
                        stopAccumMs = dtMs
                    } else {
                        stopAccumMs += dtMs
                    }
                }
                speed < crawlThresholdMps -> {
                    closeStopIfSignificant()
                    crawlMs += dtMs
                }
                else -> {
                    closeStopIfSignificant()
                    cruiseMs += dtMs
                }
            }
        }
        closeStopIfSignificant()

        val totalMs = (cruiseMs + crawlMs + stoppedMs).coerceAtLeast(1L)
        val efficiencyPct = (((cruiseMs + crawlMs).toDouble() / totalMs.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        val sortedHotspots = hotspots.sortedByDescending { it.durationMs }.take(5)
        val km = (totalDistM / 1000.0).coerceAtLeast(0.1)
        val stopsPerKm = (hotspots.size / km).toFloat()
        val longestStop = sortedHotspots.firstOrNull()?.durationMs ?: 0L

        return StopDelaySummary(
            cruisingDurationMs = cruiseMs,
            slowCrawlDurationMs = crawlMs,
            stoppedDurationMs = stoppedMs,
            stopCount = hotspots.size,
            stopsPerKm = stopsPerKm,
            longestStopMs = longestStop,
            movingEfficiencyPct = efficiencyPct,
            delayHotspots = sortedHotspots,
            isValid = totalMs >= 5_000L
        )
    }

    private fun emptySummary() = StopDelaySummary(
        cruisingDurationMs = 0L,
        slowCrawlDurationMs = 0L,
        stoppedDurationMs = 0L,
        stopCount = 0,
        stopsPerKm = 0f,
        longestStopMs = 0L,
        movingEfficiencyPct = 100,
        delayHotspots = emptyList(),
        isValid = false
    )
}
