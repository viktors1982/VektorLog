package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity

data class DiscoveredHotspot(
    val latitude: Double,
    val longitude: Double,
    val visitCount: Int,
    val sampleCount: Int,
    val radiusMeters: Float
)

/**
 * DBSCAN spatial clustering engine (Ester et al. 1996) that mines historical track endpoints
 * and low-speed dwell points to automatically discover unnamed frequent places (Home, Work,
 * Gym, Coffee shop, Trailhead) for one-tap promotion to Saved Places / Privacy Zones.
 */
object SpatialDiscoveryEngine {

    private data class CandidateStop(
        val lat: Double,
        val lon: Double,
        val trackId: Long
    )

    fun discoverUnnamedHotspots(
        tracks: List<TrackEntity>,
        pointCoords: List<PointCoordProjection>,
        existingPlaces: List<SavedPlaceEntity>,
        epsMeters: Double = 85.0,
        minVisits: Int = 2,
        maxResults: Int = 6
    ): List<DiscoveredHotspot> {
        val candidates = ArrayList<CandidateStop>(tracks.size * 2 + 128)

        // 1. Track start & end anchors are the highest-signal stay locations
        for (t in tracks) {
            val sLat = t.startLat
            val sLon = t.startLon
            if (sLat != null && sLon != null && sLat.isFinite() && sLon.isFinite()) {
                candidates.add(CandidateStop(sLat, sLon, t.id))
            }
            val eLat = t.endLat
            val eLon = t.endLon
            if (eLat != null && eLon != null && eLat.isFinite() && eLon.isFinite()) {
                candidates.add(CandidateStop(eLat, eLon, t.id))
            }
        }

        // 2. Also include low-speed dwell points (subsampled per track to keep O(N) fast on huge DBs)
        val slowByTrack = HashMap<Long, Int>()
        for (p in pointCoords) {
            if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
            if (p.speedMps <= 0.45f) {
                val count = slowByTrack[p.trackId] ?: 0
                if (count < 12) {
                    candidates.add(CandidateStop(p.latitude, p.longitude, p.trackId))
                    slowByTrack[p.trackId] = count + 1
                }
            }
        }

        if (candidates.size < minVisits) return emptyList()

        // Cap candidates for deterministic sub-10ms execution even with 5,000+ tracks
        val capped = if (candidates.size > 1_200) {
            val step = candidates.size / 1_200.0
            (0 until 1_200).map { candidates[(it * step).toInt()] }
        } else {
            candidates
        }

        // Grid-accelerated DBSCAN
        val visited = BooleanArray(capped.size)
        val clusterId = IntArray(capped.size) { -1 }
        var nextCluster = 0

        // Spatial bucket (~110m grid cells) for fast neighbor queries
        val buckets = HashMap<Long, MutableList<Int>>(capped.size)
        for (i in capped.indices) {
            val key = cellKey(capped[i].lat, capped[i].lon)
            buckets.getOrPut(key) { mutableListOf() }.add(i)
        }

        fun regionQuery(idx: Int): List<Int> {
            val c = capped[idx]
            val latBucket = kotlin.math.floor(c.lat * 1000.0).toLong()
            val lonBucket = kotlin.math.floor(c.lon * 1000.0).toLong()
            val neighbors = mutableListOf<Int>()
            for (dLat in -1L..1L) {
                for (dLon in -2L..2L) {
                    val key = ((latBucket + dLat) shl 32) xor ((lonBucket + dLon) and 0xFFFFFFFFL)
                    val list = buckets[key] ?: continue
                    for (other in list) {
                        val o = capped[other]
                        if (GeoMath.distanceMeters(c.lat, c.lon, o.lat, o.lon) <= epsMeters) {
                            neighbors.add(other)
                        }
                    }
                }
            }
            return neighbors
        }

        for (i in capped.indices) {
            if (visited[i]) continue
            visited[i] = true
            val neighbors = regionQuery(i)
            if (neighbors.size < minVisits) continue

            val cid = nextCluster++
            clusterId[i] = cid
            val queue = ArrayDeque<Int>()
            for (n in neighbors) {
                if (n != i) queue.addLast(n)
            }
            while (queue.isNotEmpty()) {
                val curr = queue.removeFirst()
                if (!visited[curr]) {
                    visited[curr] = true
                    val currNeighbors = regionQuery(curr)
                    if (currNeighbors.size >= minVisits) {
                        for (cn in currNeighbors) {
                            if (clusterId[cn] == -1) queue.addLast(cn)
                        }
                    }
                }
                if (clusterId[curr] == -1) {
                    clusterId[curr] = cid
                }
            }
        }

        if (nextCluster == 0) return emptyList()

        val clusters = Array(nextCluster) { mutableListOf<CandidateStop>() }
        for (i in capped.indices) {
            val cid = clusterId[i]
            if (cid >= 0) clusters[cid].add(capped[i])
        }

        val hotspots = mutableListOf<DiscoveredHotspot>()
        for (members in clusters) {
            if (members.isEmpty()) continue
            val distinctTracks = members.mapTo(HashSet()) { it.trackId }.size
            if (distinctTracks < minVisits && members.size < minVisits * 2) continue

            val centroidLat = members.map { it.lat }.average()
            val centroidLon = members.map { it.lon }.average()

            // Exclude clusters already covered by any existing Saved Place
            val alreadySaved = existingPlaces.any { place ->
                GeoMath.distanceMeters(centroidLat, centroidLon, place.latitude, place.longitude) <=
                    maxOf(place.radiusMeters.toDouble(), epsMeters)
            }
            if (alreadySaved) continue

            val maxSpread = members.maxOf { GeoMath.distanceMeters(centroidLat, centroidLon, it.lat, it.lon) }
            val suggestedRadius = (maxSpread + 35.0).toFloat().coerceIn(60f, 300f)

            hotspots.add(
                DiscoveredHotspot(
                    latitude = centroidLat,
                    longitude = centroidLon,
                    visitCount = maxOf(distinctTracks, 1),
                    sampleCount = members.size,
                    radiusMeters = suggestedRadius
                )
            )
        }

        return hotspots
            .sortedWith(compareByDescending<DiscoveredHotspot> { it.visitCount }.thenByDescending { it.sampleCount })
            .take(maxResults)
    }

    private fun cellKey(lat: Double, lon: Double): Long {
        val latB = kotlin.math.floor(lat * 1000.0).toLong()
        val lonB = kotlin.math.floor(lon * 1000.0).toLong()
        return (latB shl 32) xor (lonB and 0xFFFFFFFFL)
    }
}
