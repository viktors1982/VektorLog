package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class IntegrityStatus {
    VERIFIED,
    MODIFIED,
    UNSEALED
}

data class TrackIntegrityProof(
    val trackId: Long,
    val trackName: String,
    val pointCount: Int,
    val chainTipHashHex: String,
    val merkleRootHex: String,
    val sealFingerprintHex: String,
    val shortFingerprint: String,
    val monotonicTimestamps: Boolean,
    val computedAtMs: Long
)

data class IntegrityVerificationResult(
    val status: IntegrityStatus,
    val computedProof: TrackIntegrityProof,
    val expectedSealHex: String?
)

/**
 * Forensic Cryptographic Chain-of-Custody Engine for GPS trajectories.
 *
 * Builds a deterministic, zero-dependency SHA-256 Genesis-to-Tip Hash Chain AND Binary Merkle Root
 * over canonicalized track telemetry points:
 *   H_0 = SHA-256("VEKTORLOG_GENESIS_V1" || trackMeta)
 *   H_i = SHA-256(H_{i-1} || index || timestampMs || lat6 || lon6 || alt2 || speed3 || acc2 || sats || provider)
 *   Seal = SHA-256(H_N || MerkleRoot || pointCount)
 *
 * Any single-digit modification, deletion, insertion, or reordering of any GPS point invalidates
 * both the chain tip hash and the Merkle root immediately.
 */
object TrackIntegrityEngine {

    private const val GENESIS_TAG = "VEKTORLOG_FORENSIC_CHAIN_V1"
    private val isoFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun computeProof(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): TrackIntegrityProof {
        val metaHeader = buildCanonicalMeta(track, points.size)
        var chainHash = sha256Bytes("$GENESIS_TAG|$metaHeader")

        val leafHashes = ArrayList<ByteArray>(points.size)
        var monotonic = true
        var prevTs = Long.MIN_VALUE

        for (i in points.indices) {
            val pt = points[i]
            if (pt.timestampMs < prevTs) {
                monotonic = false
            }
            prevTs = pt.timestampMs

            val canonicalPt = buildCanonicalPoint(i, pt)
            val leaf = sha256Bytes(canonicalPt)
            leafHashes.add(leaf)

            val prevHex = toHex(chainHash)
            chainHash = sha256Bytes("$prevHex|$canonicalPt")
        }

        val chainTipHex = toHex(chainHash)
        val merkleRootHex = toHex(computeMerkleRoot(leafHashes))
        val sealHex = toHex(sha256Bytes("$chainTipHex|$merkleRootHex|${points.size}"))

        return TrackIntegrityProof(
            trackId = track.id,
            trackName = track.name,
            pointCount = points.size,
            chainTipHashHex = chainTipHex,
            merkleRootHex = merkleRootHex,
            sealFingerprintHex = sealHex,
            shortFingerprint = "${sealHex.take(8).uppercase(Locale.US)}-${sealHex.takeLast(8).uppercase(Locale.US)}",
            monotonicTimestamps = monotonic,
            computedAtMs = nowMs
        )
    }

    fun verifyAgainstSeal(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        expectedSealHex: String?
    ): IntegrityVerificationResult {
        val computed = computeProof(track, points)
        val status = when {
            expectedSealHex.isNullOrBlank() -> IntegrityStatus.UNSEALED
            constantTimeEquals(computed.sealFingerprintHex, expectedSealHex.trim().lowercase(Locale.US)) ->
                IntegrityStatus.VERIFIED
            else -> IntegrityStatus.MODIFIED
        }
        return IntegrityVerificationResult(
            status = status,
            computedProof = computed,
            expectedSealHex = expectedSealHex
        )
    }

    /**
     * Exports a standalone, externally verifiable JSON Forensic Proof Certificate (`.proof.json`).
     * Includes canonical genesis metadata, chain tip SHA-256, Merkle root, security audit,
     * and sampled/full point digest chain checkpoints so any auditor can verify integrity offline.
     */
    fun exportForensicProofJson(
        track: TrackEntity,
        points: List<TrackPointEntity>,
        places: List<SavedPlaceEntity> = emptyList(),
        redactPrivacyZones: Boolean = false
    ): ExportPayload {
        val redacted = PrivacyZoneRedactor.redact(points, emptyList(), places, redactPrivacyZones)
        val effectivePoints = redacted.points
        val proof = computeProof(track, effectivePoints)
        val secAudit = GnssSecuritySentinel.auditTrackSecurity(effectivePoints)

        // Include every point's canonical record + chain hash for smaller tracks (<= 2500 pts)
        // or deterministic checkpoints every N points for huge tracks to keep proof compact.
        val step = (effectivePoints.size / 2500).coerceAtLeast(1)
        val chainArray = JSONArray()
        var running = sha256Bytes("$GENESIS_TAG|${buildCanonicalMeta(track, effectivePoints.size)}")
        for (i in effectivePoints.indices) {
            val canonical = buildCanonicalPoint(i, effectivePoints[i])
            running = sha256Bytes("${toHex(running)}|$canonical")
            if (i % step == 0 || i == effectivePoints.lastIndex) {
                val pt = effectivePoints[i]
                chainArray.put(
                    JSONObject()
                        .put("index", i)
                        .put("timestampMs", pt.timestampMs)
                        .put("lat", formatFixed(pt.latitude, 6))
                        .put("lon", formatFixed(pt.longitude, 6))
                        .put("altM", formatFixed(pt.altitudeM, 2))
                        .put("speedMps", formatFixed(pt.speedMps.toDouble(), 3))
                        .put("accuracyM", formatFixed(pt.accuracyM.toDouble(), 2))
                        .put("satellitesUsed", pt.satellitesUsed)
                        .put("provider", pt.provider.trim().lowercase(Locale.US))
                        .put("chainHash", toHex(running))
                )
            }
        }

        val root = JSONObject()
            .put("format", "VEKTORLOG_FORENSIC_PROOF_V1")
            .put("algorithm", "SHA-256-HASH-CHAIN+MERKLE")
            .put("genesisTag", GENESIS_TAG)
            .put("checkpointStep", step)
            .put("generatedAtUtc", isoFormatter.format(Instant.ofEpochMilli(proof.computedAtMs)))
            .put("privacyRedacted", redactPrivacyZones && redacted.redactedPointCount > 0)
            .put("redactedPointCount", redacted.redactedPointCount)
            .put(
                "track",
                JSONObject()
                    .put("name", track.name)
                    .put("startedAtMs", track.startedAtMs)
                    .put("transportMode", track.transportMode.name)
                    .put("pointCount", effectivePoints.size)
                    .put("distanceMeters", formatFixed(track.distanceMeters, 2))
            )
            .put(
                "integrity",
                JSONObject()
                    .put("sealFingerprintSha256", proof.sealFingerprintHex)
                    .put("shortFingerprint", proof.shortFingerprint)
                    .put("chainTipSha256", proof.chainTipHashHex)
                    .put("merkleRootSha256", proof.merkleRootHex)
                    .put("monotonicTimestamps", proof.monotonicTimestamps)
            )
            .put(
                "gnssSecurityAudit",
                JSONObject()
                    .put("trustScore", secAudit.trustScore)
                    .put("threatLevel", secAudit.threatLevel.name)
                    .put("teleportCount", secAudit.teleportCount)
                    .put("timeReversalCount", secAudit.timeReversalCount)
                    .put("flags", JSONArray(secAudit.flags.map { it.name }))
            )
            .put("checkpoints", chainArray)

        val safeName = track.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48).ifBlank { "vektorlog_track" }
        return ExportPayload(
            fileName = "${safeName}.proof.json",
            mimeType = "application/json",
            content = root.toString(2),
            redactedPoints = redacted.redactedPointCount
        )
    }

    /**
     * Verifies a JSON Forensic Proof certificate's mathematical integrity:
     * 1. Validates seal identity `SHA-256(chainTip || merkleRoot || pointCount) == sealFingerprint`
     * 2. Validates checkpoint ordering, bounds, and terminal chainHash == chainTipSha256
     * 3. For complete certificates (`checkpoints.size == pointCount`, i.e. <=2500 pts), replays
     *    the ENTIRE SHA-256 Genesis-to-Tip hash chain AND Binary Merkle Root from checkpoint telemetry
     *    so mutating any single coordinate, timestamp, or hash invalidates verification immediately.
     */
    fun verifyProofCertificateJson(proofJson: String): Boolean {
        return runCatching {
            val root = JSONObject(proofJson)
            if (root.optString("format") != "VEKTORLOG_FORENSIC_PROOF_V1") return false
            val track = root.getJSONObject("track")
            val integrity = root.getJSONObject("integrity")
            val count = track.getInt("pointCount")
            if (count < 0) return false
            val startedAtMs = track.getLong("startedAtMs")
            val tip = integrity.getString("chainTipSha256").lowercase(Locale.US)
            val merkle = integrity.getString("merkleRootSha256").lowercase(Locale.US)
            val seal = integrity.getString("sealFingerprintSha256").lowercase(Locale.US)
            if (!isSha256Hex(tip) || !isSha256Hex(merkle) || !isSha256Hex(seal)) return false
            val expectedSeal = toHex(sha256Bytes("$tip|$merkle|$count"))
            if (!constantTimeEquals(expectedSeal, seal)) return false

            val checkpoints = root.optJSONArray("checkpoints") ?: return false
            if (count == 0) {
                if (checkpoints.length() != 0) return false
                val emptyGenesis = toHex(sha256Bytes("$GENESIS_TAG|$startedAtMs|0"))
                val emptyMerkle = toHex(sha256Bytes("EMPTY_MERKLE_TREE"))
                return constantTimeEquals(tip, emptyGenesis) && constantTimeEquals(merkle, emptyMerkle)
            }

            if (checkpoints.length() == 0) return false
            var prevIdx = -1
            for (k in 0 until checkpoints.length()) {
                val cp = checkpoints.getJSONObject(k)
                val idx = cp.getInt("index")
                val cpHash = cp.getString("chainHash").lowercase(Locale.US)
                if (idx <= prevIdx || idx >= count || !isSha256Hex(cpHash)) return false
                prevIdx = idx
            }
            if (prevIdx != count - 1) return false
            val lastHash = checkpoints.getJSONObject(checkpoints.length() - 1).getString("chainHash").lowercase(Locale.US)
            if (!constantTimeEquals(lastHash, tip)) return false

            // Full cryptographic replay when every point is present in checkpoints (step == 1)
            if (checkpoints.length() == count) {
                var running = sha256Bytes("$GENESIS_TAG|$startedAtMs|$count")
                val leaves = ArrayList<ByteArray>(count)
                for (i in 0 until count) {
                    val cp = checkpoints.getJSONObject(i)
                    if (cp.getInt("index") != i) return false
                    if (!cp.has("speedMps") || !cp.has("satellitesUsed") || !cp.has("provider")) {
                        return false
                    }
                    val canonical = buildCanonicalPointRaw(
                        index = i,
                        timestampMs = cp.getLong("timestampMs"),
                        latitude = cp.getDouble("lat"),
                        longitude = cp.getDouble("lon"),
                        altitudeM = cp.getDouble("altM"),
                        speedMps = cp.getDouble("speedMps").toFloat(),
                        accuracyM = cp.getDouble("accuracyM").toFloat(),
                        satellitesUsed = cp.getInt("satellitesUsed"),
                        provider = cp.getString("provider")
                    )
                    leaves.add(sha256Bytes(canonical))
                    running = sha256Bytes("${toHex(running)}|$canonical")
                    val expectedCpHash = cp.getString("chainHash").lowercase(Locale.US)
                    if (!constantTimeEquals(toHex(running), expectedCpHash)) return false
                }
                val replayedTip = toHex(running)
                val replayedMerkle = toHex(computeMerkleRoot(leaves))
                if (!constantTimeEquals(replayedTip, tip) || !constantTimeEquals(replayedMerkle, merkle)) {
                    return false
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun isSha256Hex(s: String): Boolean =
        s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    private fun buildCanonicalMeta(track: TrackEntity, pointCount: Int): String =
        "${track.startedAtMs}|$pointCount"

    private fun buildCanonicalPoint(index: Int, pt: TrackPointEntity): String =
        buildCanonicalPointRaw(
            index = index,
            timestampMs = pt.timestampMs,
            latitude = pt.latitude,
            longitude = pt.longitude,
            altitudeM = pt.altitudeM,
            speedMps = pt.speedMps,
            accuracyM = pt.accuracyM,
            satellitesUsed = pt.satellitesUsed,
            provider = pt.provider
        )

    private fun buildCanonicalPointRaw(
        index: Int,
        timestampMs: Long,
        latitude: Double,
        longitude: Double,
        altitudeM: Double,
        speedMps: Float,
        accuracyM: Float,
        satellitesUsed: Int,
        provider: String
    ): String {
        val lat = normalizeZero(if (latitude.isFinite()) latitude else 0.0)
        val lon = normalizeZero(if (longitude.isFinite()) longitude else 0.0)
        val alt = normalizeZero(if (altitudeM.isFinite()) altitudeM else 0.0)
        val spd = normalizeZero(if (speedMps.isFinite()) speedMps.toDouble() else 0.0)
        val acc = normalizeZero(if (accuracyM.isFinite()) accuracyM.toDouble() else 0.0)
        return String.format(
            Locale.US,
            "%d|%d|%.6f|%.6f|%.2f|%.3f|%.2f|%d|%s",
            index,
            timestampMs,
            lat,
            lon,
            alt,
            spd,
            acc,
            satellitesUsed,
            provider.trim().lowercase(Locale.US)
        )
    }

    private fun normalizeZero(v: Double): Double = if (kotlin.math.abs(v) < 1e-12) 0.0 else v

    private fun computeMerkleRoot(leaves: List<ByteArray>): ByteArray {
        if (leaves.isEmpty()) return sha256Bytes("EMPTY_MERKLE_TREE")
        var level = leaves
        while (level.size > 1) {
            val next = ArrayList<ByteArray>((level.size + 1) / 2)
            var i = 0
            while (i < level.size) {
                val left = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left
                val combined = ByteArray(left.size + right.size)
                System.arraycopy(left, 0, combined, 0, left.size)
                System.arraycopy(right, 0, combined, left.size, right.size)
                next.add(sha256Raw(combined))
                i += 2
            }
            level = next
        }
        return level.first()
    }

    private fun sha256Bytes(text: String): ByteArray =
        sha256Raw(text.toByteArray(StandardCharsets.UTF_8))

    private fun sha256Raw(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun toHex(bytes: ByteArray): String {
        val hex = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }

    private fun formatFixed(v: Double, decimals: Int): Double {
        if (!v.isFinite()) return 0.0
        val rounded = String.format(Locale.US, "%.${decimals}f", normalizeZero(v)).toDouble()
        return normalizeZero(rounded)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8)
        )
    }
}
