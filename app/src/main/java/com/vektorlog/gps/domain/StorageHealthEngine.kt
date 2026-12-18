package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.TrackEntity
import kotlin.math.abs

data class DuplicateTrackGroup(
    val keepTrackId: Long,
    val duplicateTrackIds: List<Long>,
    val representativeName: String
)

data class StorageHealthReport(
    val totalTracks: Int,
    val totalPoints: Long,
    val emptyOrCorruptTrackIds: List<Long>,
    val duplicateGroups: List<DuplicateTrackGroup>,
    val duplicateTrackIds: List<Long>,
    val estimatedDbBytes: Long,
    val healthScore: Int
)

/**
 * Local Database Health, Duplicate-Import Detector & Cleanup Engine.
 * Identifies:
 *  - Empty / zombie non-active tracks (< 2 points)
 *  - Duplicate imported or re-imported tracks (same start timestamp within ±60s,
 *    distance within ±5% or ±30m, and matching start coordinates within 150m if present)
 *  - Always preserves the richest track in each duplicate group (most points / user notes / earliest id).
 */
object StorageHealthEngine {

    private const val ESTIMATED_BYTES_PER_POINT = 185L
    private const val ESTIMATED_BYTES_PER_TRACK = 512L

    fun analyze(tracks: List<TrackEntity>): StorageHealthReport {
        val finished = tracks.filter { !it.isActive }
        val totalPoints = tracks.sumOf { it.pointCount.toLong().coerceAtLeast(0L) }
        val emptyIds = finished.filter { it.pointCount < 2 }.map { it.id }

        val validFinished = finished.filter { it.pointCount >= 2 }.sortedBy { it.startedAtMs }
        val visited = HashSet<Long>()
        val groups = ArrayList<DuplicateTrackGroup>()

        for (i in validFinished.indices) {
            val anchor = validFinished[i]
            if (anchor.id in visited) continue
            val cluster = mutableListOf(anchor)
            for (j in (i + 1) until validFinished.size) {
                val other = validFinished[j]
                if (other.id in visited) continue
                // Sorted by startedAtMs: stop scanning once >60s away
                if (other.startedAtMs - anchor.startedAtMs > 60_000L) break
                if (areProbableDuplicates(anchor, other)) {
                    cluster.add(other)
                }
            }
            if (cluster.size >= 2) {
                cluster.forEach { visited.add(it.id) }
                val keeper = cluster.sortedWith(
                    compareByDescending<TrackEntity> { it.notes.isNotBlank() || it.tags.isNotBlank() }
                        .thenByDescending { it.pointCount }
                        .thenBy { it.id }
                ).first()
                val dupIds = cluster.filter { it.id != keeper.id }.map { it.id }
                groups.add(
                    DuplicateTrackGroup(
                        keepTrackId = keeper.id,
                        duplicateTrackIds = dupIds,
                        representativeName = keeper.name
                    )
                )
            }
        }

        val allDupIds = groups.flatMap { it.duplicateTrackIds }
        val estBytes = tracks.size * ESTIMATED_BYTES_PER_TRACK + totalPoints * ESTIMATED_BYTES_PER_POINT
        val penalty = (emptyIds.size * 5 + allDupIds.size * 8).coerceAtMost(60)
        val health = (100 - penalty).coerceIn(40, 100)

        return StorageHealthReport(
            totalTracks = tracks.size,
            totalPoints = totalPoints,
            emptyOrCorruptTrackIds = emptyIds,
            duplicateGroups = groups,
            duplicateTrackIds = allDupIds,
            estimatedDbBytes = estBytes,
            healthScore = health
        )
    }

    private fun areProbableDuplicates(a: TrackEntity, b: TrackEntity): Boolean {
        // Never treat an intentionally reversed Ghost return copy as a duplicate of its forward original
        if ((a.profileName == "REVERSED") != (b.profileName == "REVERSED")) return false
        if (abs(a.startedAtMs - b.startedAtMs) > 60_000L) return false
        val maxDist = maxOf(a.distanceMeters, b.distanceMeters, 1.0)
        val distDiff = abs(a.distanceMeters - b.distanceMeters)
        if (distDiff > maxOf(30.0, maxDist * 0.05)) return false

        val aLat = a.startLat
        val aLon = a.startLon
        val bLat = b.startLat
        val bLon = b.startLon
        val hasStartCoords = aLat != null && aLon != null && bLat != null && bLon != null
        if (hasStartCoords) {
            if (GeoMath.distanceMeters(aLat!!, aLon!!, bLat!!, bLon!!) > 150.0) return false
        } else if (a.startedAtMs == GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS &&
            b.startedAtMs == GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS
        ) {
            // Two timestamp-anonymized tracks lacking start coordinates cannot be safely proven duplicate
            return false
        }

        val aEndLat = a.endLat
        val aEndLon = a.endLon
        val bEndLat = b.endLat
        val bEndLon = b.endLon
        if (aEndLat != null && aEndLon != null && bEndLat != null && bEndLon != null) {
            if (GeoMath.distanceMeters(aEndLat, aEndLon, bEndLat, bEndLon) > 150.0) return false
        }
        return true
    }
}
