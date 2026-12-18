package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.GnssSnapshot
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.SatelliteInfo
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.util.FormatUtils
import com.vektorlog.gps.util.RouteCardRenderer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class V3HardeningAndRegressionTest {

    @Test
    fun appSecurityLock_preventsRotationProcessDeathAndClockTamperBypass() {
        val tokenA = "proc-aaa"
        val tokenB = "proc-bbb"

        // Cold start locks when enabled
        assertTrue(AppSecurityLockEngine.resolveInitialLockState(true, false, null, null, tokenA))
        // Disabled lock stays unlocked
        assertFalse(AppSecurityLockEngine.resolveInitialLockState(false, false, null, null, tokenA))
        // Same-process rotation while LOCKED must STAY LOCKED (critical security invariant!)
        assertTrue(AppSecurityLockEngine.resolveInitialLockState(true, true, true, tokenA, tokenA))
        // Same-process rotation while UNLOCKED stays unlocked
        assertFalse(AppSecurityLockEngine.resolveInitialLockState(true, true, false, tokenA, tokenA))
        // Missing saved lock flag fails closed
        assertTrue(AppSecurityLockEngine.resolveInitialLockState(true, true, null, tokenA, tokenA))
        // OS process death (different process token even if savedLockState was false) MUST re-lock!
        assertTrue(AppSecurityLockEngine.resolveInitialLockState(true, true, false, tokenA, tokenB))

        // Backward clock jump during background fails closed
        assertTrue(
            AppSecurityLockEngine.shouldRelockAfterBackground(
                appLockEnabled = true,
                hasConfiguredPin = true,
                backgroundedAtMs = 5_000_000L,
                resumedAtMs = 4_999_000L,
                timeoutSeconds = 60
            )
        )

        // Backward clock jump during cooldown clamps remaining lockout to <= 300s
        val hash = AppSecurityLockEngine.hashPin("1357", iterations = 15_000)
        val outcome = AppSecurityLockEngine.evaluatePinAttempt(
            candidatePin = "1357",
            storedRecord = hash,
            priorFailedAttempts = 5,
            lockedUntilEpochMs = 9_999_999_999_000L,
            nowMs = 1_730_000_000_000L
        )
        assertFalse(outcome.unlocked)
        assertTrue("Clamped cooldown must be <= 300s, got ${outcome.remainingCooldownSec}", outcome.remainingCooldownSec <= 300)
    }

    @Test
    fun gnssSecurity_detectsRfJammingWipeoutWithoutLocationFixAndDoesNotFlagImportedGpx() {
        val sentinel = GnssSecuritySentinel()
        val t0 = 1_730_000_000_000L
        val strongSats = (1..8).map { sv ->
            SatelliteInfo(sv, if (sv % 2 == 0) GnssConstellation.GPS else GnssConstellation.GALILEO, sv * 40f, 15f + sv * 8f, 24f + sv * 2f, true)
        }
        val strongGnss = GnssSnapshot(strongSats, totalVisible = 8, usedInFix = 8, avgCn0DbHz = 33f)
        val baseline = sentinel.evaluateLive(strongGnss, 56.95, 24.10, t0, t0, false, 2f, 4f)
        assertEquals(SecurityThreatLevel.SECURE, baseline.threatLevel)

        // Simulate broadband RF jammer wiping out all satellites: onLocationChanged stops firing,
        // only evaluateSatelliteOnly receives empty GNSS status -> MUST flag BROADBAND_JAMMING_DROP!
        val wiped = GnssSnapshot(emptyList(), totalVisible = 0, usedInFix = 0, avgCn0DbHz = 0f)
        val jammed = sentinel.evaluateSatelliteOnly(wiped, t0 + 2_000L)
        assertTrue(GnssSecurityFlag.BROADBAND_JAMMING_DROP in jammed.flags)
        assertTrue("Jamming wipeout must drop trust score <= 65, got ${jammed.trustScore}", jammed.trustScore <= 65)

        // Imported GPX track with legitimate accuracyM = 0f (GPX omits horizontal accuracy) must score 100 SECURE
        val importedGpxPts = (0 until 20).map { i ->
            TrackPointEntity(
                trackId = 1,
                timestampMs = t0 + i * 5_000L,
                latitude = 56.95 + i * 0.0002,
                longitude = 24.10,
                accuracyM = 0f,
                provider = "gpx"
            )
        }
        val gpxAudit = GnssSecuritySentinel.auditTrackSecurity(importedGpxPts)
        assertEquals(100, gpxAudit.trustScore)
        assertEquals(SecurityThreatLevel.SECURE, gpxAudit.threatLevel)
        assertTrue(gpxAudit.flags.isEmpty())

        // Claimed live "gps" points with 100% zero accuracy are still flagged as anomalous
        val syntheticGpsPts = importedGpxPts.map { it.copy(provider = "gps") }
        val syntheticAudit = GnssSecuritySentinel.auditTrackSecurity(syntheticGpsPts)
        assertTrue(syntheticAudit.trustScore < 100)
    }

    @Test
    fun encryptedVault_authenticatesAllHeaderFieldsSnifferIgnoresPlainNotesAndFullBackupRoundTrips() {
        val track = TrackEntity(
            id = 5L,
            name = "Contains VEKTORLOG_VAULT_V1 note",
            notes = "Discussing \"VEKTORLOG_VAULT_V1\" in plain notes",
            startedAtMs = 1_730_000_000_000L,
            endedAtMs = 1_730_000_120_000L,
            transportMode = TransportMode.CYCLING,
            distanceMeters = 600.0,
            pointCount = 5
        )
        val pts = (0 until 5).map { i ->
            TrackPointEntity(
                trackId = 5L,
                timestampMs = 1_730_000_000_000L + i * 10_000L,
                latitude = 56.95 + i * 0.001,
                longitude = 24.10,
                altitudeM = 15.0 + i,
                speedMps = 6.0f,
                accuracyM = 4.0f
            )
        }
        val wpt = WaypointEntity(
            id = 1L,
            trackId = 5L,
            timestampMs = 1_730_000_020_000L,
            latitude = 56.952,
            longitude = 24.10,
            title = "Water Stop",
            category = WaypointCategory.WATER
        )
        val place = SavedPlaceEntity(
            id = 1L,
            name = "Home Base",
            category = PlaceCategory.HOME,
            latitude = 56.95,
            longitude = 24.10,
            radiusMeters = 150f,
            isPrivacyZone = true,
            notifyOnEnter = false,
            notifyOnExit = false,
            createdAtMs = 1_730_000_000_000L
        )
        val plainBackup = TrackExporter.exportFullBackupJson(listOf(track), mapOf(5L to pts), listOf(wpt), listOf(place))

        // Plaintext VektorLog backup mentioning VEKTORLOG_VAULT_V1 inside track notes MUST NOT sniff as encrypted vault!
        assertFalse(EncryptedVaultEngine.isEncryptedVault(plainBackup.content))

        // Encrypt -> Decrypt -> ImportAuto full round-trip preserves tracks, waypoints & saved places
        val vault = EncryptedVaultEngine.encryptBackup(plainBackup.content, "VaultPass#2026".toCharArray(), iterations = 15_000)
        assertTrue(EncryptedVaultEngine.isEncryptedVault(vault.content))

        val decrypted = EncryptedVaultEngine.decryptBackup(vault.content, "VaultPass#2026".toCharArray())
        assertTrue(decrypted is VaultDecryptResult.Success)
        val imported = TrackImporter.importAuto((decrypted as VaultDecryptResult.Success).plaintextJson, "vault")
        assertEquals("VEKTORLOG_JSON", imported.sourceFormat)
        assertEquals(1, imported.tracks.size)
        assertEquals(5, imported.tracks.first().points.size)
        assertEquals(1, imported.waypoints.size)
        assertEquals(1, imported.places.size)
        assertEquals(0, imported.waypointTrackIndexMap[0])

        // Tampering with createdAtUtc header field MUST FAIL GCM authentication tag (AAD binding!)
        val tamperedDateObj = JSONObject(vault.content).put("createdAtUtc", "2099-01-01T00:00:00Z")
        val tamperedDateRes = EncryptedVaultEngine.decryptBackup(tamperedDateObj.toString(), "VaultPass#2026".toCharArray())
        assertTrue(tamperedDateRes is VaultDecryptResult.Failure)
        assertEquals(VaultError.WRONG_PASSWORD_OR_TAMPERED, (tamperedDateRes as VaultDecryptResult.Failure).error)

        // Downgrading aadVersion from 2 to 1 MUST FAIL GCM tag check
        val downgradeObj = JSONObject(vault.content).put("aadVersion", 1)
        val downgradeRes = EncryptedVaultEngine.decryptBackup(downgradeObj.toString(), "VaultPass#2026".toCharArray())
        assertTrue(downgradeRes is VaultDecryptResult.Failure)
        assertEquals(VaultError.WRONG_PASSWORD_OR_TAMPERED, (downgradeRes as VaultDecryptResult.Failure).error)

        // Tampering cipher algorithm header MUST FAIL validation
        val badCipherObj = JSONObject(vault.content).put("cipher", "AES-128-ECB")
        val badCipherRes = EncryptedVaultEngine.decryptBackup(badCipherObj.toString(), "VaultPass#2026".toCharArray())
        assertTrue(badCipherRes is VaultDecryptResult.Failure)
        assertEquals(VaultError.INVALID_FORMAT, (badCipherRes as VaultDecryptResult.Failure).error)

        // Bounded stream reader enforces byte cap cleanly
        val hugeStream = ByteArrayInputStream(ByteArray(2048) { 'A'.code.toByte() })
        assertNull(EncryptedVaultEngine.readBoundedVaultText(hugeStream, maxBytes = 1024))
        val okStream = ByteArrayInputStream("{\"ok\":true}".toByteArray())
        assertEquals("{\"ok\":true}", EncryptedVaultEngine.readBoundedVaultText(okStream, maxBytes = 1024))
    }

    @Test
    fun trackIntegrity_replaysCheckpointsAndRejectsCheckpointTampering() {
        val track = TrackEntity(id = 9L, name = "Audit Run", startedAtMs = 1_730_000_000_000L, pointCount = 12)
        val pts = (0 until 12).map { i ->
            TrackPointEntity(
                trackId = 9L,
                timestampMs = 1_730_000_000_000L + i * 5_000L,
                latitude = 56.95 + i * 0.0004,
                longitude = 24.10 + i * 0.0002,
                altitudeM = -0.0, // signed zero edge case
                speedMps = 3.2f,
                accuracyM = 4.5f,
                satellitesUsed = 11,
                provider = "gps"
            )
        }
        val exported = TrackIntegrityEngine.exportForensicProofJson(track, pts)
        assertTrue(TrackIntegrityEngine.verifyProofCertificateJson(exported.content))

        // Mutating a single checkpoint's latitude WITHOUT changing header seal/tip/merkle MUST FAIL verification!
        val mutatedCoordRoot = JSONObject(exported.content)
        mutatedCoordRoot.getJSONArray("checkpoints").getJSONObject(5).put("lat", 57.123456)
        assertFalse(TrackIntegrityEngine.verifyProofCertificateJson(mutatedCoordRoot.toString()))

        // Deleting checkpoints MUST FAIL verification!
        val strippedCheckpoints = JSONObject(exported.content).put("checkpoints", org.json.JSONArray())
        assertFalse(TrackIntegrityEngine.verifyProofCertificateJson(strippedCheckpoints.toString()))
    }

    @Test
    fun geoPrivacyAndTrackExporter_shieldSinglePointEndpointWaypointsAndStripTimestamps() {
        val t0 = 1_730_000_000_000L
        val pts = (0 until 40).map { i ->
            TrackPointEntity(
                trackId = 1L,
                timestampMs = t0 + i * 10_000L,
                latitude = 56.95 + i * 0.0005, // ~55m per step => ~2.1 km total
                longitude = 24.10,
                altitudeM = 10.0,
                speedMps = 5.5f
            )
        }
        val homeWpt = WaypointEntity(trackId = 1L, timestampMs = t0, latitude = 56.95, longitude = 24.10, title = "Home")
        val midWpt = WaypointEntity(trackId = 1L, timestampMs = t0 + 200_000L, latitude = 56.95 + 20 * 0.0005, longitude = 24.10, title = "Bridge")
        val opts = PrivacyExportOptions(redactPrivacyZones = false, endpointTrimMeters = 300.0, stripTimestamps = true)

        // Waypoint inside start crop zone MUST be removed while midpoint waypoint survives
        val obf = GeoPrivacyObfuscator.obfuscate(pts, listOf(homeWpt, midWpt), emptyList(), opts)
        assertEquals(1, obf.waypoints.size)
        assertEquals("Bridge", obf.waypoints.first().title)
        assertEquals(1, obf.endpointTrimmedWaypoints)

        // Single-point track with endpointTrimMeters > 0 MUST return empty list (never leak origin)
        val singleRes = GeoPrivacyObfuscator.obfuscate(listOf(pts.first()), listOf(homeWpt), emptyList(), opts)
        assertTrue(singleRes.points.isEmpty())
        assertTrue(singleRes.waypoints.isEmpty())

        // Lambert W_{-1} near -1/e boundary never produces NaN
        val nearBranch = GeoPrivacyObfuscator.lambertWMinus1(-1.0 / Math.E + 1e-14)
        assertTrue(nearBranch.isFinite() && nearBranch <= -1.0)

        // TCX & Markdown Report with stripTimestamps=true NEVER leak real start date (2024) even when 100% cropped
        val shortTrack = TrackEntity(id = 1L, name = "Short Private Walk", startedAtMs = t0, transportMode = TransportMode.WALKING)
        val cropAllOpts = PrivacyExportOptions(redactPrivacyZones = false, endpointTrimMeters = 5_000.0, stripTimestamps = true)
        val tcx = TrackExporter.exportTcx(shortTrack, pts.take(3), emptyList(), false, cropAllOpts)
        assertTrue(tcx.content.contains("2000-01-01T00:00:00Z"))
        assertFalse(tcx.content.contains("2024-"))

        val report = TrackExporter.exportAnalyticsReport(shortTrack, pts, emptyList(), false, opts)
        assertTrue(report.content.contains("2000-01-01T00:00:00Z"))
        assertFalse(report.content.contains("2024-"))

        // GPX export with obfuscation round-trips cleanly through TrackImporter
        val gpx = TrackExporter.exportGpx(shortTrack, pts, listOf(homeWpt, midWpt), emptyList(), false, opts)
        val reimported = TrackImporter.importAuto(gpx.content, "obf.gpx")
        assertEquals(1, reimported.tracks.size)
        assertEquals(1, reimported.waypoints.size)
        assertEquals(GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS, reimported.tracks.first().points.first().timestampMs)
    }

    @Test
    fun criticalSpeed_countsBurnedMatchesDuring1HzModerateSurgesAboveCs() {
        // 1 Hz simulation: CS = 4.0 m/s, D' = 200 m.
        // Surge at 6.0 m/s (+2 m/s above CS) for 25s -> expends 50m = 25% of D' (reserve goes 100% -> 75%).
        // Old bug reset peakBeforeSurge on every 1 Hz tick, making dropFraction=1% and matchesBurned=0!
        val pts = ArrayList<TrackPointEntity>()
        var lat = 56.95
        val t0 = 1_730_000_000_000L
        for (s in 0..120) {
            val v = if (s in 10..34) 6.0f else 3.5f
            if (s > 0) lat += v / 111_132.92
            pts.add(TrackPointEntity(trackId = 1, timestampMs = t0 + s * 1_000L, latitude = lat, longitude = 24.10, speedMps = v))
        }
        val sim = CriticalSpeedEngine.simulateSkibaBalance(pts, csMps = 4.0f, dPrimeM = 200.0)
        assertTrue(sim.isValid)
        assertEquals("25% D' surge at 1 Hz must count as 1 match burned", 1, sim.matchesBurnedCount)
        assertTrue("Min reserve should be ~75%, got ${sim.minReservePercent}", sim.minReservePercent in 70..80)
    }

    @Test
    fun powerPhysics_doesNotSmearPrePauseWattsAcrossCafeStopGap() {
        // 20 seconds of hard cycling (10 m/s), then 15-minute cafe stop gap (dt = 900s), then 20s easy (4 m/s)
        val pts = ArrayList<TrackPointEntity>()
        var lat = 56.95
        val t0 = 1_730_000_000_000L
        for (s in 0..20) {
            if (s > 0) lat += 10.0 / 111_132.92
            pts.add(TrackPointEntity(trackId = 1, timestampMs = t0 + s * 1_000L, latitude = lat, longitude = 24.10, speedMps = 10f))
        }
        val afterPauseMs = t0 + 920_000L // 15-min gap!
        for (s in 0..20) {
            if (s > 0) lat += 4.0 / 111_132.92
            pts.add(TrackPointEntity(trackId = 1, timestampMs = afterPauseMs + s * 1_000L, latitude = lat, longitude = 24.10, speedMps = 4f))
        }
        val power = PowerPhysicsEngine.analyzeTrack(pts, TransportMode.CYCLING, 75.0)
        assertTrue(power.isValid)
        // Neither contiguous riding segment lasts 60s or 300s -> peak60s & peak300s MUST be 0 (not smeared from pause!)
        assertEquals("Cafe pause must not fabricate 60s peak power", 0, power.peak60sWatts)
        assertEquals("Cafe pause must not fabricate 300s peak power", 0, power.peak300sWatts)
        assertTrue("5s peak power during 20s sprint should still be captured", power.peak5sWatts > 200)
    }

    @Test
    fun routeGeometry_closedLoopReportsHighTortuosityNotOne() {
        // 1 km radius circular loop returning to exact start point (crowFlies == 0m)
        val pts = ArrayList<TrackPointEntity>()
        val t0 = 1_730_000_000_000L
        val centerLat = 56.95
        val centerLon = 24.10
        val radiusM = 500.0
        for (i in 0..72) {
            val ang = (i.toDouble() / 72.0) * 2.0 * PI
            val dLat = (radiusM * cos(ang)) / 111_132.92
            val dLon = (radiusM * sin(ang)) / (111_319.49 * cos(Math.toRadians(centerLat)))
            pts.add(
                TrackPointEntity(
                    trackId = 1,
                    timestampMs = t0 + i * 10_000L,
                    latitude = centerLat + dLat,
                    longitude = centerLon + dLon
                )
            )
        }
        val geom = RouteGeometryEngine.analyze(pts)
        assertTrue(geom.isValid)
        assertTrue("Closed loop straightness should be near 0, got ${geom.straightnessIndex}", geom.straightnessIndex < 0.05f)
        assertTrue("Closed loop tortuosity must be high (>20x), got ${geom.tortuosityRatio}", geom.tortuosityRatio > 20f)
    }

    @Test
    fun storageHealth_neverDeletesReversedLoopTrackOrDistinctEndRoutes() {
        val originalLoop = TrackEntity(
            id = 10,
            name = "Forest Loop",
            startedAtMs = 1_730_000_000_000L,
            distanceMeters = 5_000.0,
            pointCount = 300,
            profileName = "SPORT",
            startLat = 56.95,
            startLon = 24.10,
            endLat = 56.95,
            endLon = 24.10
        )
        val reversedLoop = originalLoop.copy(
            id = 11,
            name = "Forest Loop (Reversed)",
            profileName = "REVERSED"
        )
        val distinctSameStart = originalLoop.copy(
            id = 12,
            name = "Different Destination",
            endLat = 56.99,
            endLon = 24.15
        )
        val report = StorageHealthEngine.analyze(listOf(originalLoop, reversedLoop, distinctSameStart))
        assertTrue("Reversed track and distinct-end track must NOT be marked duplicate", report.duplicateTrackIds.isEmpty())
    }

    @Test
    fun crashFallDetector_latePickupAtSecond7CancelsFalseAlarmBeforeCountdown() {
        val engine = CrashFallDetectionEngine(countdownDurationSec = 30)
        val g = CrashFallDetectionEngine.GRAVITY_MPS2
        var t = 1_730_000_000_000L

        // High-G phone drop onto floor
        val impact = engine.onAccelerometerSample(3.8f * g, 0f, 0f, t, CrashSensitivity.BALANCED)
        assertEquals(CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY, impact.phase)

        // Phone sits completely still on floor for 7 seconds at 20 Hz (140 motionless samples)
        for (i in 1..140) {
            t += 50L
            engine.onAccelerometerSample(0f, 0f, 1.0f * g, t, CrashSensitivity.BALANCED)
        }
        assertEquals(CrashDetectorPhase.IMPACT_VERIFYING_IMMOBILITY, engine.currentState(t).phase)

        // User walks over at second 7, picks up phone, and starts moving for 1.5s (10 vigorous samples)
        for (i in 1..10) {
            t += 150L
            engine.onAccelerometerSample(0f, 1.75f * g, 0f, t, CrashSensitivity.BALANCED)
        }
        assertEquals(
            "Late recovery motion inside immobility window MUST cancel false alarm",
            CrashDetectorPhase.MONITORING,
            engine.currentState(t).phase
        )
    }

    @Test
    fun tacticalGridSafetyBeaconAndComparison_boundaryEdgeCases() {
        // Antimeridian Plus Code boundary must not overflow into invalid 'W' digit
        val nearDateLine = TacticalGridEngine.encodePlusCode(0.0, 179.9999999999999, 11)
        val decoded = TacticalGridEngine.decodePlusCode(nearDateLine)
        assertNotNull("Boundary Plus Code $nearDateLine must decode cleanly", decoded)

        // Malformed Plus Code with double '+' must return null
        assertNull(TacticalGridEngine.decodePlusCode("9G86W4X4+R3+X"))

        // Dead-Man Switch with 500ms left shows 1s (never 0s while not overdue)
        val dms = SafetyBeaconEngine.evaluateDeadManSwitch(30, deadlineEpochMs = 10_500L, nowMs = 10_000L, alreadyFired = false)
        assertFalse(dms.isOverdue)
        assertEquals(1L, dms.remainingSeconds)

        // SOS message with NaN accuracy omits bogus ±0m / ±2147483647m
        val sos = SafetyBeaconEngine.buildSosDispatchMessage(
            latitude = 56.95, longitude = 24.10, altitudeM = 10.0,
            accuracyM = Float.NaN, speedMps = 0f, bearingDeg = 0f,
            batteryPercent = 50, timestampMs = 1_730_000_000_000L, reasonLabel = "Test"
        )
        assertFalse(sos.contains("±"))

        // TrackComparisonEngine handles Infinite/NaN speedMps safely
        val t0 = 1_730_000_000_000L
        val badSpeedTrack = (0 until 10).map { i ->
            TrackPointEntity(
                trackId = 1,
                timestampMs = t0 + i * 5_000L,
                latitude = 56.95 + i * 0.0005,
                longitude = 24.10,
                speedMps = if (i == 0) Float.NaN else Float.POSITIVE_INFINITY
            )
        }
        val cmp = TrackComparisonEngine.compareByDistance(badSpeedTrack, badSpeedTrack, "Ref", stationCount = 10)
        assertTrue(cmp.isValid)
        assertTrue(cmp.avgSpeedDeltaMps.isFinite())
        assertTrue(cmp.stations.all { it.speedDeltaMps.isFinite() && it.cumulativeTimeDeltaSec.isFinite() })
    }

    @Test
    fun routeCardRenderer_appliesEndpointCropGeoIndistinguishabilityAndPreservesPrivacyZoneSplits() {
        val t0 = 1_730_000_000_000L // 2024-10-27 UTC
        // 31 points going north at ~100 m steps (0 m .. 3000 m)
        val stepDegLat = 100.0 / 111_132.92
        val pts = (0..30).map { i ->
            TrackPointEntity(
                trackId = 7L,
                timestampMs = t0 + i * 10_000L,
                latitude = 56.95 + i * stepDegLat,
                longitude = 24.10
            )
        }
        // Privacy zone centered at index 15 (~1500 m) with 220 m radius -> redacts indices 13..17
        val midZone = SavedPlaceEntity(
            id = 2L,
            name = "Work",
            category = PlaceCategory.WORK,
            latitude = pts[15].latitude,
            longitude = pts[15].longitude,
            radiusMeters = 220f,
            isPrivacyZone = true,
            createdAtMs = t0
        )

        // 1. Privacy zone + Endpoint Crop (350 m from both start and end) + Planar Laplace DP (60 m) + Strip Timestamps
        val fullOpts = PrivacyExportOptions(
            redactPrivacyZones = true,
            endpointTrimMeters = 350.0,
            geoIndistinguishabilityRadiusMeters = 60.0,
            stripTimestamps = true
        )
        val rng = Random(42L)
        val segments = RouteCardRenderer.selectVisibleSegments(
            points = pts,
            privacyZones = listOf(midZone),
            redactPrivacy = true,
            privacyOptions = fullOpts,
            randomDouble = { rng.nextDouble() }
        )

        // Privacy zone gap in the middle MUST stay split into 2 segments (no bridge drawn across Work)
        assertEquals("Route passing through middle privacy zone must stay split into 2 segments", 2, segments.size)
        // Start cropped (~4 pts removed: indices 0..3) and indices 13..17 redacted -> seg 0 has indices 4..12 (9 pts)
        // End cropped (~4 pts removed: indices 27..30) -> seg 1 has indices 18..26 (9 pts)
        assertEquals(9, segments[0].size)
        assertEquals(9, segments[1].size)

        // Planar Laplace perturbation MUST genuinely displace coordinates away from raw GPS points
        val rawSeg0 = pts.subList(4, 13)
        val rawSeg1 = pts.subList(18, 27)
        val seg0Shifts = segments[0].zip(rawSeg0) { obf, raw ->
            GeoMath.distanceMeters(obf.latitude, obf.longitude, raw.latitude, raw.longitude)
        }
        val seg1Shifts = segments[1].zip(rawSeg1) { obf, raw ->
            GeoMath.distanceMeters(obf.latitude, obf.longitude, raw.latitude, raw.longitude)
        }
        assertTrue("Expected positive DP coordinate perturbation on segment 0", seg0Shifts.all { it > 0.1 && it.isFinite() })
        assertTrue("Expected positive DP coordinate perturbation on segment 1", seg1Shifts.all { it > 0.1 && it.isFinite() })
        assertTrue("Expected DP mean shift within realistic bounds", (seg0Shifts + seg1Shifts).average() in 5.0..400.0)

        // Timestamps on visible segments MUST be rebased to neutral epoch 2000-01-01 preserving inter-segment delta
        assertEquals(GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS, segments[0].first().timestampMs)
        val expectedSeg1OffsetMs = pts[18].timestampMs - pts[4].timestampMs
        assertEquals(GeoPrivacyObfuscator.ANONYMIZED_EPOCH_MS + expectedSeg1OffsetMs, segments[1].first().timestampMs)

        // 2. When entire first segment falls inside start endpoint crop, only trimmed second segment survives
        val heavyStartTrimOpts = PrivacyExportOptions(
            redactPrivacyZones = true,
            endpointTrimMeters = 1_400.0,
            geoIndistinguishabilityRadiusMeters = 0.0,
            stripTimestamps = false
        )
        // Total is 3000m > 2*1400m=2800m: only points in [1400m..1600m] survive, all of which are inside midZone -> empty!
        val croppedIntoZone = RouteCardRenderer.selectVisibleSegments(
            points = pts,
            privacyZones = listOf(midZone),
            redactPrivacy = true,
            privacyOptions = heavyStartTrimOpts
        )
        assertTrue("Track whose uncropped core falls inside privacy zone must yield empty segments", croppedIntoZone.isEmpty())

        // Zone near start (around 300m, radius 120m -> redacts 200m..400m) + endpointTrim 450m drops seg0 completely
        val earlyZone = midZone.copy(id = 3L, latitude = pts[3].latitude, longitude = pts[3].longitude, radiusMeters = 120f)
        val dropFirstSeg = RouteCardRenderer.selectVisibleSegments(
            points = pts,
            privacyZones = listOf(earlyZone),
            redactPrivacy = true,
            privacyOptions = PrivacyExportOptions(redactPrivacyZones = true, endpointTrimMeters = 450.0)
        )
        assertEquals("Entire first segment inside crop radius should be dropped leaving 1 segment", 1, dropFirstSeg.size)
        assertTrue(dropFirstSeg.first().first().timestampMs >= pts[5].timestampMs)
        assertTrue(dropFirstSeg.first().last().timestampMs <= pts[25].timestampMs)

        // 3. Single-segment equivalence with GeoPrivacyObfuscator.obfuscate
        val singleSegOpts = PrivacyExportOptions(
            redactPrivacyZones = false,
            endpointTrimMeters = 300.0,
            geoIndistinguishabilityRadiusMeters = 50.0,
            stripTimestamps = true
        )
        val rngA = Random(99L)
        val rngB = Random(99L)
        val cardSegs = RouteCardRenderer.selectVisibleSegments(
            points = pts,
            privacyZones = emptyList(),
            redactPrivacy = false,
            privacyOptions = singleSegOpts,
            randomDouble = { rngA.nextDouble() }
        )
        val directObf = GeoPrivacyObfuscator.obfuscate(pts, emptyList(), emptyList(), singleSegOpts) { rngB.nextDouble() }
        assertEquals(1, cardSegs.size)
        assertEquals(directObf.points, cardSegs.first())
    }

    @Test
    fun routeCardRenderer_endpointCropShortTracksEdgeCasesAndTimestampScrubbing() {
        val t0 = 1_730_000_000_000L // 2024-10-27 UTC
        val shortPts = (0..4).map { i ->
            TrackPointEntity(
                trackId = 8L,
                timestampMs = t0 + i * 5_000L,
                latitude = 56.95 + i * 0.0005, // ~222 m total
                longitude = 24.10
            )
        }
        val cropAllOpts = PrivacyExportOptions(
            redactPrivacyZones = false,
            endpointTrimMeters = 300.0,
            geoIndistinguishabilityRadiusMeters = 0.0,
            stripTimestamps = true
        )

        // Short track & single-point track with endpoint crop MUST return empty (never leak raw origin)
        val croppedShort = RouteCardRenderer.selectVisibleSegments(shortPts, emptyList(), redactPrivacy = false, privacyOptions = cropAllOpts)
        assertTrue("Short track inside endpoint crop MUST return empty segments", croppedShort.isEmpty())
        assertTrue(
            "Hidden-route notice MUST trigger when endpoint crop removes entire route even without privacy zones",
            RouteCardRenderer.isRouteHiddenByPrivacy(shortPts, croppedShort, emptyList(), cropAllOpts)
        )

        val croppedSingle = RouteCardRenderer.selectVisibleSegments(listOf(shortPts.first()), emptyList(), redactPrivacy = false, privacyOptions = cropAllOpts)
        assertTrue("Single-point track with endpointTrimMeters > 0 MUST return empty", croppedSingle.isEmpty())

        // Non-finite adversarial values: +Infinity fails closed (empty), NaN/negative treated as disabled
        val infTrim = RouteCardRenderer.selectVisibleSegments(
            shortPts, emptyList(), redactPrivacy = false,
            privacyOptions = PrivacyExportOptions(redactPrivacyZones = false, endpointTrimMeters = Double.POSITIVE_INFINITY)
        )
        assertTrue("Infinite endpointTrimMeters must fail closed", infTrim.isEmpty())

        val nanTrim = RouteCardRenderer.selectVisibleSegments(
            shortPts, emptyList(), redactPrivacy = false,
            privacyOptions = PrivacyExportOptions(redactPrivacyZones = false, endpointTrimMeters = Double.NaN)
        )
        assertEquals(1, nanTrim.size)
        assertEquals(shortPts.size, nanTrim.first().size)

        // Timestamp scrubbing on OLED card subtitle NEVER leaks real recording date/time
        val unstripped = RouteCardRenderer.resolveDateSubtitle(
            startedAtMs = t0,
            privacyOptions = PrivacyExportOptions(stripTimestamps = false),
            scrubbedLabel = "Timestamp Anonymized"
        )
        assertEquals(FormatUtils.formatDateTime(t0), unstripped)
        assertTrue("Unstripped subtitle should include recording year 2024, got $unstripped", unstripped.contains("2024"))

        val scrubbedWithLabel = RouteCardRenderer.resolveDateSubtitle(
            startedAtMs = t0,
            privacyOptions = PrivacyExportOptions(stripTimestamps = true),
            scrubbedLabel = "Timestamp Anonymized"
        )
        assertEquals("Timestamp Anonymized", scrubbedWithLabel)
        assertFalse("Scrubbed subtitle MUST NOT leak recording year", scrubbedWithLabel.contains("2024"))

        val scrubbedOmitted = RouteCardRenderer.resolveDateSubtitle(
            startedAtMs = t0,
            privacyOptions = PrivacyExportOptions(stripTimestamps = true),
            scrubbedLabel = null
        )
        assertEquals("", scrubbedOmitted)

        // Footer badge & false-redaction-notice checks
        val farHomeZone = SavedPlaceEntity(
            id = 10L, name = "Home", category = PlaceCategory.HOME,
            latitude = 40.0, longitude = 10.0, radiusMeters = 200f,
            isPrivacyZone = true, createdAtMs = t0
        )
        assertEquals(
            RouteCardRenderer.CardPrivacyBadge.NONE,
            RouteCardRenderer.resolvePrivacyBadge(emptyList(), PrivacyExportOptions(redactPrivacyZones = true))
        )
        assertEquals(
            RouteCardRenderer.CardPrivacyBadge.PRIVACY_ZONES_ONLY,
            RouteCardRenderer.resolvePrivacyBadge(listOf(farHomeZone), PrivacyExportOptions(redactPrivacyZones = true))
        )
        assertEquals(
            RouteCardRenderer.CardPrivacyBadge.PRIVACY_SHIELD_ACTIVE,
            RouteCardRenderer.resolvePrivacyBadge(emptyList(), PrivacyExportOptions(redactPrivacyZones = false, stripTimestamps = true))
        )
        assertFalse(
            "Single unredacted point outside privacy zone must not falsely show redacted notice",
            RouteCardRenderer.isRouteHiddenByPrivacy(
                originalPoints = listOf(shortPts.first()),
                visibleSegments = listOf(listOf(shortPts.first())),
                privacyZones = listOf(farHomeZone),
                privacyOptions = PrivacyExportOptions(redactPrivacyZones = true)
            )
        )
    }

    @Test
    fun routeCardRenderer_scrubsAutoTimestampTitlesHandlesSingletonOrphansAndUnwrapsAntimeridian() {
        val t0 = 1_730_000_000_000L // 2024-10-27 UTC
        val stripOpts = PrivacyExportOptions(redactPrivacyZones = false, stripTimestamps = true)
        val keepOpts = PrivacyExportOptions(redactPrivacyZones = false, stripTimestamps = false)

        // 1. Auto-generated EN/LV default track names & Google Timeline names MUST NOT leak date/time when stripTimestamps=true
        assertEquals(
            "Private Route",
            RouteCardRenderer.resolveCardTitle("Track Oct 27 • 08:15", stripOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "Track Oct 27 • 08:15",
            RouteCardRenderer.resolveCardTitle("Track Oct 27 • 08:15", keepOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "Privāts maršruts",
            RouteCardRenderer.resolveCardTitle("Maršruts okt. 27 • 08:15", stripOpts, fallbackTitle = "Privāts maršruts")
        )
        assertEquals(
            "Privāts maršruts",
            RouteCardRenderer.resolveCardTitle("Maršruts dec. 18 • 17:31 (1. daļa)", stripOpts, fallbackTitle = "Privāts maršruts")
        )
        assertEquals(
            "Private Route",
            RouteCardRenderer.resolveCardTitle("Timeline 2026-05-01", stripOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "Morning Run",
            RouteCardRenderer.resolveCardTitle("Morning Run 2024-10-27 08:15", stripOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "Riga Trail",
            RouteCardRenderer.resolveCardTitle("Riga Trail • 27.10.2024 • 06:30", stripOpts, fallbackTitle = "Private Route")
        )
        // Custom non-temporal names & pace strings MUST remain intact
        assertEquals(
            "Sigulda Ridge 10K",
            RouteCardRenderer.resolveCardTitle("Sigulda Ridge 10K", stripOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "5:30/km Tempo Run",
            RouteCardRenderer.resolveCardTitle("5:30/km Tempo Run", stripOpts, fallbackTitle = "Private Route")
        )
        assertEquals(
            "Route 66 Loop #2",
            RouteCardRenderer.resolveCardTitle("Route 66 Loop #2", stripOpts, fallbackTitle = "Private Route")
        )

        // TrackExporter MUST also scrub auto-generated timestamp titles & filenames when stripTimestamps=true
        val autoNamedTrack = TrackEntity(
            id = 42L,
            name = "Track Oct 27 • 08:15",
            startedAtMs = t0,
            transportMode = TransportMode.RUNNING
        )
        val stepDegLat = 100.0 / 111_132.92
        val basePts = (0..20).map { i ->
            TrackPointEntity(
                trackId = 42L,
                timestampMs = t0 + i * 10_000L,
                latitude = 56.95 + i * stepDegLat,
                longitude = 24.10
            )
        }
        val gpxExport = TrackExporter.exportGpx(autoNamedTrack, basePts, emptyList(), emptyList(), false, stripOpts)
        assertFalse("GPX content must not leak default name timestamp", gpxExport.content.contains("08:15") || gpxExport.content.contains("Oct 27"))
        assertFalse("GPX filename must not leak default name timestamp", gpxExport.fileName.contains("08_15") || gpxExport.fileName.contains("Oct"))
        val geoExport = TrackExporter.exportGeoJson(autoNamedTrack, basePts, emptyList(), emptyList(), false, stripOpts)
        assertFalse("GeoJSON must not leak default name timestamp", geoExport.content.contains("08:15") || geoExport.content.contains("Oct 27"))
        val mdReport = TrackExporter.exportAnalyticsReport(autoNamedTrack, basePts, emptyList(), false, stripOpts)
        assertFalse("Markdown report must not leak default name timestamp", mdReport.content.contains("08:15") || mdReport.content.contains("Oct 27"))

        // 2. Singleton orphan segments [[p4], [p16]] after Privacy Zone split + Endpoint Crop MUST trigger hidden notice
        // 21 points (0m..2000m); middle Privacy Zone centered at 1000m radius 550m redacts indices 5..15 (500m..1500m)
        val wideMidZone = SavedPlaceEntity(
            id = 20L,
            name = "Campus",
            category = PlaceCategory.WORK,
            latitude = basePts[10].latitude,
            longitude = basePts[10].longitude,
            radiusMeters = 550f,
            isPrivacyZone = true,
            createdAtMs = t0
        )
        val splitTrimOpts = PrivacyExportOptions(redactPrivacyZones = true, endpointTrimMeters = 350.0)
        val twoSingletons = RouteCardRenderer.selectVisibleSegments(basePts, listOf(wideMidZone), true, splitTrimOpts)
        assertEquals("Expected 2 singleton segments [[p4], [p16]]", 2, twoSingletons.size)
        assertEquals(1, twoSingletons[0].size)
        assertEquals(1, twoSingletons[1].size)
        assertTrue(
            "Zero drawable polyline segments remain from [[p4], [p16]]",
            RouteCardRenderer.drawableSegments(twoSingletons).isEmpty()
        )
        assertTrue(
            "Projected canvas segments MUST be empty when no segment has >= 2 points",
            RouteCardRenderer.projectSegmentsToCanvas(twoSingletons, 84f, 300f, 996f, 920f).isEmpty()
        )
        assertTrue(
            "[[p4], [p16]] with no drawable line MUST trigger hidden-route privacy notice",
            RouteCardRenderer.isRouteHiddenByPrivacy(basePts, twoSingletons, listOf(wideMidZone), splitTrimOpts)
        )

        // 3. Mixed [[p4], [p16, p17]]: orphan [p4] MUST be excluded so [p16, p17] fills viewport cleanly
        val pts22 = basePts + TrackPointEntity(
            trackId = 42L,
            timestampMs = t0 + 21 * 10_000L,
            latitude = 56.95 + 21 * stepDegLat,
            longitude = 24.10
        )
        val mixedSegs = RouteCardRenderer.selectVisibleSegments(pts22, listOf(wideMidZone), true, splitTrimOpts)
        assertEquals(2, mixedSegs.size)
        assertEquals(1, mixedSegs[0].size)
        assertEquals(2, mixedSegs[1].size)
        assertFalse(RouteCardRenderer.isRouteHiddenByPrivacy(pts22, mixedSegs, listOf(wideMidZone), splitTrimOpts))
        val mixedProjected = RouteCardRenderer.projectSegmentsToCanvas(mixedSegs, 84f, 300f, 996f, 920f, pad = 64f)
        assertEquals("Only the drawable 2-point segment should be projected", 1, mixedProjected.size)
        assertEquals(2, mixedProjected[0].size)
        // Straight N-S segment [p16, p17] must span full inner vertical height (920 - 300 - 128 = 492px), not squashed by p4!
        val ySpan = kotlin.math.abs(mixedProjected[0][0].second - mixedProjected[0][1].second)
        assertEquals("Drawable segment must fill full padded viewport height", 492f, ySpan, 1.5f)
        // Horizontally centered at (84 + 996) / 2 = 540px
        assertEquals(540f, mixedProjected[0][0].first, 1.0f)

        // Displayed point count reflects drawn privacy-safe points rather than leaking raw track.pointCount
        assertEquals(2, RouteCardRenderer.resolveDisplayedPointCount(pts22, mixedSegs, trackPointCount = 22))
        assertEquals(0, RouteCardRenderer.resolveDisplayedPointCount(basePts, twoSingletons, trackPointCount = 21))
        assertEquals(0, RouteCardRenderer.resolveDisplayedPointCount(basePts, emptyList(), trackPointCount = 21))
        assertEquals(99, RouteCardRenderer.resolveDisplayedPointCount(emptyList(), emptyList(), trackPointCount = 99))

        // 4. Antimeridian (±180°) crossing with Planar Laplace DP MUST unwrap cleanly without a full-world horizontal slash
        val datelinePts = listOf(179.994, 179.997, 179.9995, -179.9985, -179.995, -179.992).mapIndexed { i, lon ->
            TrackPointEntity(
                trackId = 50L,
                timestampMs = t0 + i * 10_000L,
                latitude = -16.80 + i * 0.0005,
                longitude = lon
            )
        }
        val datelineRng = Random(123L)
        val datelineObf = RouteCardRenderer.selectVisibleSegments(
            points = datelinePts,
            privacyZones = emptyList(),
            redactPrivacy = false,
            privacyOptions = PrivacyExportOptions(
                redactPrivacyZones = false,
                geoIndistinguishabilityRadiusMeters = 40.0
            ),
            randomDouble = { datelineRng.nextDouble() }
        )
        val datelineProj = RouteCardRenderer.projectSegmentsToCanvas(datelineObf, 84f, 300f, 996f, 920f, pad = 64f)
        assertEquals(1, datelineProj.size)
        val projPts = datelineProj[0]
        assertEquals(datelinePts.size, projPts.size)
        assertTrue("All projected coords must be finite & inside padded mapRect", projPts.all { (x, y) ->
            x.isFinite() && y.isFinite() && x in 147f..933f && y in 363f..857f
        })
        // Without antimeridian unwrapping, the crossing step jumps ~784px across the entire canvas;
        // unwrapped, every consecutive step is a modest fraction of width (< 400px) and overall direction is West->East
        val maxStepX = projPts.zipWithNext { a, b -> kotlin.math.abs(b.first - a.first) }.max()
        assertTrue("Antimeridian crossing must not jump across canvas width (maxStepX=$maxStepX)", maxStepX < 400f)
        assertTrue("Overall eastbound route must end to the right of its start", projPts.last().first > projPts.first().first + 200f)

        // 5. Degenerate stationary track & NaN coordinates project safely without NaN/Infinity
        val stationaryPts = listOf(
            TrackPointEntity(trackId = 51L, timestampMs = t0, latitude = 56.95, longitude = 24.10),
            TrackPointEntity(trackId = 51L, timestampMs = t0 + 1000L, latitude = 56.95, longitude = 24.10),
            TrackPointEntity(trackId = 51L, timestampMs = t0 + 2000L, latitude = Double.NaN, longitude = 24.10)
        )
        val stationaryProj = RouteCardRenderer.projectSegmentsToCanvas(listOf(stationaryPts), 84f, 300f, 996f, 920f, pad = 64f)
        assertEquals(1, stationaryProj.size)
        assertEquals(2, stationaryProj[0].size)
        assertEquals(540f, stationaryProj[0][0].first, 0.5f)
        assertEquals(610f, stationaryProj[0][0].second, 0.5f)

        // offsetLatLonMeters handles NaN safely
        val safeOff = GeoPrivacyObfuscator.offsetLatLonMeters(Double.NaN, 24.10, 10.0, 10.0)
        assertTrue(safeOff.latitude.isFinite() && safeOff.longitude.isFinite())
    }
}
