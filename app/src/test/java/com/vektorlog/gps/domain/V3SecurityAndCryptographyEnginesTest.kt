package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.GnssSnapshot
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.SatelliteInfo
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp

class V3SecurityAndCryptographyEnginesTest {

    private fun sampleTrack(): TrackEntity = TrackEntity(
        id = 77L,
        name = "Forensic Riga Run",
        startedAtMs = 1_730_000_000_000L,
        endedAtMs = 1_730_000_600_000L,
        transportMode = TransportMode.RUNNING,
        distanceMeters = 2_000.0,
        pointCount = 30
    )

    private fun samplePoints(count: Int = 30, startMs: Long = 1_730_000_000_000L): List<TrackPointEntity> {
        return (0 until count).map { i ->
            TrackPointEntity(
                id = (i + 1).toLong(),
                trackId = 77L,
                timestampMs = startMs + i * 10_000L,
                latitude = 56.9496 + i * 0.0005,
                longitude = 24.1052 + i * 0.0003,
                altitudeM = 12.0 + i * 0.4,
                speedMps = 3.5f,
                bearingDeg = 35f,
                accuracyM = 4.5f,
                satellitesUsed = 12,
                provider = "gps"
            )
        }
    }

    @Test
    fun gnssSecuritySentinel_detectsMockLocationFlatCn0AndJamming() {
        val sentinel = GnssSecuritySentinel()
        val now = 1_730_000_000_000L

        // 1. Healthy multi-constellation sky with realistic C/N0 dispersion
        val healthySats = listOf(
            SatelliteInfo(1, GnssConstellation.GPS, 20f, 75f, 38f, true),
            SatelliteInfo(2, GnssConstellation.GALILEO, 110f, 62f, 35f, true),
            SatelliteInfo(3, GnssConstellation.GLONASS, 210f, 45f, 31f, true),
            SatelliteInfo(4, GnssConstellation.BEIDOU, 300f, 25f, 24f, true),
            SatelliteInfo(5, GnssConstellation.GPS, 60f, 15f, 20f, true),
            SatelliteInfo(6, GnssConstellation.GALILEO, 150f, 50f, 33f, true),
            SatelliteInfo(7, GnssConstellation.GLONASS, 250f, 35f, 28f, true)
        )
        val healthyGnss = GnssSnapshot(healthySats, totalVisible = 7, usedInFix = 7, avgCn0DbHz = 29.8f)
        val ok = sentinel.evaluateLive(healthyGnss, 56.95, 24.10, now, now, isMockProvider = false, speedMps = 2f, accuracyM = 4f)
        assertEquals(SecurityThreatLevel.SECURE, ok.threatLevel)
        assertEquals(100, ok.trustScore)

        // 2. Mock provider immediately compromises trust score
        val mockRes = sentinel.evaluateLive(healthyGnss, 56.9501, 24.1001, now + 5_000L, now + 5_000L, isMockProvider = true, speedMps = 2f, accuracyM = 4f)
        assertEquals(SecurityThreatLevel.COMPROMISED, mockRes.threatLevel)
        assertTrue(GnssSecurityFlag.MOCK_LOCATION_PROVIDER in mockRes.flags)

        // 3. Flat high-power SDR spoofer signature (all 7 satellites at ~42.0 dB-Hz, stdDev < 0.5)
        val spoofSats = (1..7).map { sv ->
            SatelliteInfo(sv, GnssConstellation.GPS, sv * 45f, 10f + sv * 10f, 42.0f + (sv % 2) * 0.2f, true)
        }
        val spoofGnss = GnssSnapshot(spoofSats, totalVisible = 7, usedInFix = 7, avgCn0DbHz = 42.1f)
        val spoofRes = sentinel.evaluateLive(spoofGnss, 56.9502, 24.1002, now + 10_000L, now + 10_000L, isMockProvider = false, speedMps = 2f, accuracyM = 4f)
        assertTrue(GnssSecurityFlag.FLAT_CN0_SPOOF_SIGNATURE in spoofRes.flags)
        assertTrue(spoofRes.trustScore <= 60)

        // 4. Broadband RF jamming drop (mean C/N0 collapses >12 dB-Hz and used satellites plummet)
        val jamSats = (1..5).map { sv ->
            SatelliteInfo(sv, GnssConstellation.GPS, sv * 60f, 30f, 14.0f, sv <= 2)
        }
        val jamGnss = GnssSnapshot(jamSats, totalVisible = 5, usedInFix = 2, avgCn0DbHz = 14.0f)
        val jamRes = sentinel.evaluateLive(jamGnss, 56.9503, 24.1003, now + 15_000L, now + 15_000L, isMockProvider = false, speedMps = 2f, accuracyM = 25f)
        assertTrue(GnssSecurityFlag.BROADBAND_JAMMING_DROP in jamRes.flags)
    }

    @Test
    fun trackSecurityAudit_flagsTeleportsMockAndTimeReversals() {
        val pts = samplePoints(12).toMutableList()
        pts[5] = pts[5].copy(latitude = 58.5, longitude = 26.5, provider = "mock:gps") // massive teleport + mock
        pts[8] = pts[8].copy(timestampMs = pts[7].timestampMs - 5_000L) // non-monotonic reversal
        val audit = GnssSecuritySentinel.auditTrackSecurity(pts)
        assertEquals(SecurityThreatLevel.COMPROMISED, audit.threatLevel)
        assertTrue(audit.teleportCount >= 1)
        assertEquals(1, audit.timeReversalCount)
        assertTrue(GnssSecurityFlag.MOCK_LOCATION_PROVIDER in audit.flags)
    }

    @Test
    fun trackIntegrityEngine_detectsSingleCoordinateTamperAndVerifiesProofJson() {
        val track = sampleTrack()
        val pts = samplePoints(25)
        val proof = TrackIntegrityEngine.computeProof(track, pts)
        assertEquals(64, proof.sealFingerprintHex.length)
        assertEquals(64, proof.merkleRootHex.length)
        assertTrue(proof.monotonicTimestamps)

        // Exact match verifies
        val verified = TrackIntegrityEngine.verifyAgainstSeal(track, pts, proof.sealFingerprintHex)
        assertEquals(IntegrityStatus.VERIFIED, verified.status)

        // Single 0.00001° tamper breaks BOTH chain tip and Merkle root
        val tampered = pts.toMutableList()
        tampered[12] = tampered[12].copy(latitude = tampered[12].latitude + 0.00002)
        val tamperedCheck = TrackIntegrityEngine.verifyAgainstSeal(track, tampered, proof.sealFingerprintHex)
        assertEquals(IntegrityStatus.MODIFIED, tamperedCheck.status)
        assertNotEquals(proof.chainTipHashHex, tamperedCheck.computedProof.chainTipHashHex)
        assertNotEquals(proof.merkleRootHex, tamperedCheck.computedProof.merkleRootHex)

        // Exported Forensic Proof JSON passes self-consistency check, and fails if mutated
        val exported = TrackIntegrityEngine.exportForensicProofJson(track, pts)
        assertTrue(TrackIntegrityEngine.verifyProofCertificateJson(exported.content))
        val mutatedJson = exported.content.replace(proof.merkleRootHex, "0".repeat(64))
        assertFalse(TrackIntegrityEngine.verifyProofCertificateJson(mutatedJson))
    }

    @Test
    fun encryptedVaultEngine_roundTripAndTamperAndWrongPasswordRejection() {
        val plain = """{"format":"vektorlog_backup","version":1,"tracks":[{"name":"Secret Trail"}]}"""
        val payload = EncryptedVaultEngine.encryptBackup(plain, "SuperSecret#2026".toCharArray(), iterations = 15_000)
        assertTrue(EncryptedVaultEngine.isEncryptedVault(payload.content))

        // Correct passphrase decrypts identically
        val ok = EncryptedVaultEngine.decryptBackup(payload.content, "SuperSecret#2026".toCharArray())
        assertTrue(ok is VaultDecryptResult.Success)
        assertEquals(plain, (ok as VaultDecryptResult.Success).plaintextJson)

        // Wrong passphrase fails GCM authentication tag
        val wrong = EncryptedVaultEngine.decryptBackup(payload.content, "WrongPass#2026".toCharArray())
        assertTrue(wrong is VaultDecryptResult.Failure)
        assertEquals(VaultError.WRONG_PASSWORD_OR_TAMPERED, (wrong as VaultDecryptResult.Failure).error)

        // Tampering ciphertext fails GCM authentication tag
        val tamperedVault = payload.content.replaceFirst("\"ciphertextB64\": \"", "\"ciphertextB64\": \"A")
        val tamperedRes = EncryptedVaultEngine.decryptBackup(tamperedVault, "SuperSecret#2026".toCharArray())
        assertTrue(tamperedRes is VaultDecryptResult.Failure)

        // Strength ratings
        assertEquals(PassphraseStrength.WEAK, EncryptedVaultEngine.evaluatePassphraseStrength("12345"))
        assertEquals(PassphraseStrength.FAIR, EncryptedVaultEngine.evaluatePassphraseStrength("Track2026"))
        assertEquals(PassphraseStrength.STRONG, EncryptedVaultEngine.evaluatePassphraseStrength("VektorLog#2026!"))
    }

    @Test
    fun geoPrivacyObfuscator_endpointTrimPlanarLaplaceAndTimestampStrip() {
        val pts = samplePoints(50) // ~2.8 km straight line
        // Verify Lambert W_{-1} math identity: w * exp(w) == x
        for (x in listOf(-0.35, -0.2, -0.05, -0.001)) {
            val w = GeoPrivacyObfuscator.lambertWMinus1(x)
            assertTrue("w must be <= -1", w <= -1.0)
            assertEquals(x, w * exp(w), 1e-9)
        }

        val opts = PrivacyExportOptions(
            redactPrivacyZones = false,
            endpointTrimMeters = 300.0,
            geoIndistinguishabilityRadiusMeters = 50.0,
            stripTimestamps = true
        )
        val res = GeoPrivacyObfuscator.obfuscateDeterministic(pts, emptyList(), emptyList(), opts, seed = 42L)
        assertTrue("Endpoint crop should trim start and end points", res.endpointTrimmedPoints >= 6)
        assertEquals(res.points.size, res.perturbedPoints)
        assertTrue(res.timestampsAnonymized)
        assertEquals(GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS, res.points.first().timestampMs)
        // Relative durations preserved (10s spacing)
        assertEquals(10_000L, res.points[1].timestampMs - res.points[0].timestampMs)
        // Coordinates perturbed from raw but stay within plausible differential privacy range
        val avgShiftM = res.points.indices.map { idx ->
            val orig = pts[idx + 5] // approximate shift check against track corridor
            abs(res.points[idx].latitude - orig.latitude) * 111_132.0
        }.average()
        assertTrue("Perturbation should shift coords noticeably", avgShiftM > 1.0)
    }

    @Test
    fun appSecurityLockAndPrivacyAudit_hashingLockoutAndScoring() {
        val hash = AppSecurityLockEngine.hashPin("4829", iterations = 15_000)
        assertTrue(AppSecurityLockEngine.verifyPin("4829", hash))
        assertFalse(AppSecurityLockEngine.verifyPin("4828", hash))

        // Exponential lockout kicks in on 5th failed attempt
        var fails = 0
        var lockUntil = 0L
        val t0 = 1_730_000_000_000L
        for (attempt in 1..5) {
            val out = AppSecurityLockEngine.evaluatePinAttempt("0000", hash, fails, lockUntil, t0)
            assertFalse(out.unlocked)
            fails = out.failedAttempts
            lockUntil = out.lockedUntilEpochMs
        }
        assertEquals(5, fails)
        assertTrue("5th failure must enforce 30s lockout", lockUntil >= t0 + 30_000L)
        // Even correct PIN is rejected while cooldown active
        val duringLockout = AppSecurityLockEngine.evaluatePinAttempt("4829", hash, fails, lockUntil, t0 + 10_000L)
        assertFalse(duringLockout.unlocked)
        assertTrue(duringLockout.remainingCooldownSec >= 19)
        // Succeeds once cooldown expires
        val afterLockout = AppSecurityLockEngine.evaluatePinAttempt("4829", hash, fails, lockUntil, t0 + 31_000L)
        assertTrue(afterLockout.unlocked)
        assertEquals(0, afterLockout.failedAttempts)

        // Security audit scores 100 when all 7 controls hardened
        val hardenedSettings = VektorLogSettings(
            privacyRedactionOnExport = true,
            appLockEnabled = true,
            appLockPinHash = hash,
            screenSecurityEnabled = true,
            onlineTilesAllowed = false,
            spoofingSentinelEnabled = true,
            exportEndpointTrimMeters = 200f
        )
        val homeZone = SavedPlaceEntity(
            id = 1, name = "Home", category = PlaceCategory.HOME,
            latitude = 56.95, longitude = 24.10, radiusMeters = 150f,
            isPrivacyZone = true, notifyOnEnter = false, notifyOnExit = false, createdAtMs = t0
        )
        val auditFull = PrivacySecurityAuditEngine.audit(hardenedSettings, listOf(homeZone))
        assertEquals(100, auditFull.score)
        assertEquals("A+", auditFull.grade)
    }
}
