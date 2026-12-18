package com.vektorlog.gps.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.vektorlog.gps.R
import com.vektorlog.gps.data.local.GeofenceEventEntity
import com.vektorlog.gps.data.local.PointCoordProjection
import com.vektorlog.gps.data.local.SavedPlaceDao
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackDao
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.VektorLogDatabase
import com.vektorlog.gps.data.local.WaypointDao
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.BarometerSnapshot
import com.vektorlog.gps.data.model.GnssSnapshot
import com.vektorlog.gps.data.model.LiveLocationTelemetry
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.data.prefs.SettingsRepository
import com.vektorlog.gps.domain.CrashAlertState
import com.vektorlog.gps.domain.DeadManSwitchState
import com.vektorlog.gps.domain.EncryptedVaultEngine
import com.vektorlog.gps.domain.ExportPayload
import com.vektorlog.gps.domain.GhostRouteStatus
import com.vektorlog.gps.domain.GnssGeometryEngine
import com.vektorlog.gps.domain.ImportResult
import com.vektorlog.gps.domain.IntegrityVerificationResult
import com.vektorlog.gps.domain.LiveGnssSecurityStatus
import com.vektorlog.gps.domain.PrivacyExportOptions
import com.vektorlog.gps.domain.StorageHealthEngine
import com.vektorlog.gps.domain.StreamImportSummary
import com.vektorlog.gps.domain.TrackEditorEngine
import com.vektorlog.gps.domain.TrackExporter
import com.vektorlog.gps.domain.TrackImporter
import com.vektorlog.gps.domain.TrackIntegrityEngine
import com.vektorlog.gps.domain.TrackIntegrityProof
import com.vektorlog.gps.domain.TrackSmoothingEngine
import com.vektorlog.gps.domain.VaultDecryptResult
import com.vektorlog.gps.util.AppLocaleManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TrackingRepository(
    private val context: Context,
    private val database: VektorLogDatabase,
    private val trackDao: TrackDao,
    private val waypointDao: WaypointDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val settingsRepository: SettingsRepository
) {
    private val _trackingState = MutableStateFlow(TrackingState.IDLE)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _liveTelemetry = MutableStateFlow(LiveLocationTelemetry())
    val liveTelemetry: StateFlow<LiveLocationTelemetry> = _liveTelemetry.asStateFlow()

    private val _gnssSnapshot = MutableStateFlow(GnssSnapshot())
    val gnssSnapshot: StateFlow<GnssSnapshot> = _gnssSnapshot.asStateFlow()

    private val _barometerSnapshot = MutableStateFlow(BarometerSnapshot())
    val barometerSnapshot: StateFlow<BarometerSnapshot> = _barometerSnapshot.asStateFlow()

    private val _activeTrackPoints = MutableStateFlow<List<TrackPointEntity>>(emptyList())
    val activeTrackPoints: StateFlow<List<TrackPointEntity>> = _activeTrackPoints.asStateFlow()

    @Volatile
    private var activeGhostSnapshot: Pair<TrackEntity, List<TrackPointEntity>>? = null

    private val _ghostTrack = MutableStateFlow<TrackEntity?>(null)
    val ghostTrack: StateFlow<TrackEntity?> = _ghostTrack.asStateFlow()

    private val _ghostTrackPoints = MutableStateFlow<List<TrackPointEntity>>(emptyList())
    val ghostTrackPoints: StateFlow<List<TrackPointEntity>> = _ghostTrackPoints.asStateFlow()

    private val _ghostRouteStatus = MutableStateFlow<GhostRouteStatus?>(null)
    val ghostRouteStatus: StateFlow<GhostRouteStatus?> = _ghostRouteStatus.asStateFlow()

    private val _gnssSecurityStatus = MutableStateFlow(LiveGnssSecurityStatus())
    val gnssSecurityStatus: StateFlow<LiveGnssSecurityStatus> = _gnssSecurityStatus.asStateFlow()

    private val _crashAlertState = MutableStateFlow(CrashAlertState())
    val crashAlertState: StateFlow<CrashAlertState> = _crashAlertState.asStateFlow()

    private val _deadManSwitchState = MutableStateFlow(DeadManSwitchState())
    val deadManSwitchState: StateFlow<DeadManSwitchState> = _deadManSwitchState.asStateFlow()

    fun getActiveGhostSnapshot(): Pair<TrackEntity, List<TrackPointEntity>>? = activeGhostSnapshot

    val allTracksFlow: Flow<List<TrackEntity>> = trackDao.observeAllTracks()
    val allPointCoordsFlow: Flow<List<PointCoordProjection>> = trackDao.observeAllPointCoords()
    val allWaypointsFlow: Flow<List<WaypointEntity>> = waypointDao.observeAllWaypoints()
    val latestParkingWaypointFlow: Flow<WaypointEntity?> = waypointDao.observeLatestParkingWaypoint()
    val allPlacesFlow: Flow<List<SavedPlaceEntity>> = savedPlaceDao.observeAllPlaces()
    val recentGeofenceEventsFlow: Flow<List<GeofenceEventEntity>> = savedPlaceDao.observeRecentGeofenceEvents(50)

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    fun setTrackingState(state: TrackingState) {
        _trackingState.value = state
    }

    fun updateLiveTelemetry(telemetry: LiveLocationTelemetry) {
        _liveTelemetry.value = telemetry
    }

    fun updateGnssSnapshot(snapshot: GnssSnapshot) {
        _gnssSnapshot.value = snapshot
    }

    fun updateBarometerSnapshot(snapshot: BarometerSnapshot) {
        _barometerSnapshot.value = snapshot
    }

    fun appendActiveTrackPointInMemory(point: TrackPointEntity) {
        val current = _activeTrackPoints.value
        // Cap live in-memory trail at 8000 points for smooth Canvas rendering; full history is in Room
        val updated = if (current.size >= 8000) current.drop(1) + point else current + point
        _activeTrackPoints.value = updated
    }

    fun setActiveTrackPointsInMemory(points: List<TrackPointEntity>) {
        _activeTrackPoints.value = points.takeLast(8000)
    }

    private fun setActiveGhostSnapshot(track: TrackEntity?, points: List<TrackPointEntity>) {
        if (track != null && points.size >= 2) {
            activeGhostSnapshot = track to points
            _ghostTrack.value = track
            _ghostTrackPoints.value = points
        } else {
            activeGhostSnapshot = null
            _ghostTrack.value = null
            _ghostTrackPoints.value = emptyList()
        }
        _ghostRouteStatus.value = null
    }

    suspend fun loadGhostTrack(trackId: Long?) {
        if (trackId == null || trackId <= 0L) {
            setActiveGhostSnapshot(null, emptyList())
            settingsRepository.setActiveGhostTrackId(-1L)
            return
        }
        val track = trackDao.getTrackById(trackId)
        val pts = if (track != null) trackDao.getPointsForTrack(trackId) else emptyList()
        if (track != null && pts.size >= 2) {
            setActiveGhostSnapshot(track, pts)
            settingsRepository.setActiveGhostTrackId(trackId)
        } else {
            setActiveGhostSnapshot(null, emptyList())
            settingsRepository.setActiveGhostTrackId(-1L)
        }
    }

    fun updateGhostRouteStatus(status: GhostRouteStatus?) {
        _ghostRouteStatus.value = status
    }

    fun updateGnssSecurityStatus(status: LiveGnssSecurityStatus) {
        _gnssSecurityStatus.value = status
    }

    fun updateCrashAlertState(state: CrashAlertState) {
        _crashAlertState.value = state
    }

    fun updateDeadManSwitchState(state: DeadManSwitchState) {
        _deadManSwitchState.value = state
    }

    suspend fun startNewTrack(
        profileName: String,
        batteryPercent: Int,
        customName: String? = null
    ): TrackEntity {
        val now = System.currentTimeMillis()
        val label = customName?.takeIf { it.isNotBlank() } ?: defaultTrackName(now)
        val entity = TrackEntity(
            name = label,
            startedAtMs = now,
            isActive = true,
            profileName = profileName,
            batteryStartPct = batteryPercent
        )
        val id = database.withTransaction {
            // Finalize any lingering zombie active tracks so watchdog never loops on stale sessions
            trackDao.clearActiveFlagOnAllTracks(now)
            trackDao.insertTrack(entity)
        }
        val saved = entity.copy(id = id)
        _activeTrackPoints.value = emptyList()
        settingsRepository.setTrackingInterrupted(false, id)
        return saved
    }

    suspend fun recoverOrResumeActiveTrack(): Pair<TrackEntity, List<TrackPointEntity>>? {
        val active = trackDao.getActiveTrack() ?: return null
        val pts = trackDao.getPointsForTrack(active.id)
        setActiveTrackPointsInMemory(pts)
        return active to pts
    }

    suspend fun persistPoint(point: TrackPointEntity): Long {
        val id = trackDao.insertPoint(point)
        appendActiveTrackPointInMemory(point.copy(id = id))
        return id
    }

    suspend fun updateTrack(track: TrackEntity) {
        trackDao.updateTrack(track)
    }

    suspend fun finalizeActiveTrack(trackId: Long, batteryEndPct: Int?): TrackEntity? {
        val existing = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val finalized = if (points.isEmpty()) {
            existing.copy(
                isActive = false,
                endedAtMs = System.currentTimeMillis(),
                batteryEndPct = batteryEndPct
            )
        } else {
            TrackEditorEngine.recomputeTrackMetadata(
                base = existing.copy(
                    isActive = false,
                    endedAtMs = points.last().timestampMs,
                    batteryEndPct = batteryEndPct
                ),
                points = points
            )
        }
        trackDao.updateTrack(finalized)
        if (points.isNotEmpty()) {
            val proof = TrackIntegrityEngine.computeProof(finalized, points)
            settingsRepository.saveTrackIntegritySeal(finalized.id, proof.sealFingerprintHex)
        }
        _activeTrackPoints.value = emptyList()
        settingsRepository.setTrackingInterrupted(false, -1L)
        return finalized
    }

    fun observeTrack(trackId: Long): Flow<TrackEntity?> = trackDao.observeTrackById(trackId)

    fun observePointsForTrack(trackId: Long): Flow<List<TrackPointEntity>> = trackDao.observePointsForTrack(trackId)

    fun observeWaypointsForTrack(trackId: Long): Flow<List<WaypointEntity>> = waypointDao.observeWaypointsForTrack(trackId)

    fun observePointsInRange(startMs: Long, endMs: Long): Flow<List<TrackPointEntity>> =
        trackDao.observePointsInRange(startMs, endMs)

    suspend fun getTrackById(trackId: Long): TrackEntity? = trackDao.getTrackById(trackId)

    suspend fun getPointsForTrack(trackId: Long): List<TrackPointEntity> = trackDao.getPointsForTrack(trackId)

    suspend fun getWaypointsForTrack(trackId: Long): List<WaypointEntity> = waypointDao.getWaypointsForTrack(trackId)

    suspend fun getAllTracks(): List<TrackEntity> = trackDao.getAllTracks()

    suspend fun getPointCoordsForTracks(trackIds: List<Long>): List<PointCoordProjection> {
        if (trackIds.isEmpty()) return emptyList()
        val out = ArrayList<PointCoordProjection>()
        trackIds.distinct().chunked(500).forEach { chunk ->
            out.addAll(trackDao.getPointCoordsForTracks(chunk))
        }
        return out
    }

    suspend fun getAllPlaces(): List<SavedPlaceEntity> = savedPlaceDao.getAllPlaces()

    suspend fun getPrivacyZones(): List<SavedPlaceEntity> = savedPlaceDao.getPrivacyZones()

    suspend fun deleteTrack(trackId: Long) {
        trackDao.deleteTrackById(trackId)
        settingsRepository.removeTrackIntegritySeal(trackId)
        if (_ghostTrack.value?.id == trackId) {
            setActiveGhostSnapshot(null, emptyList())
            settingsRepository.setActiveGhostTrackId(-1L)
        }
    }

    suspend fun updateTrackMetadata(
        trackId: Long,
        name: String,
        notes: String,
        tags: String,
        mode: TransportMode
    ) {
        val existing = trackDao.getTrackById(trackId) ?: return
        val updated = existing.copy(
            name = name.trim().ifBlank { existing.name },
            notes = notes.trim(),
            tags = tags.trim(),
            transportMode = mode
        )
        trackDao.updateTrack(updated)
        val currentGhost = activeGhostSnapshot
        if (currentGhost != null && currentGhost.first.id == trackId) {
            activeGhostSnapshot = updated to currentGhost.second
            _ghostTrack.value = updated
        }
    }

    suspend fun addWaypoint(
        latitude: Double,
        longitude: Double,
        altitudeM: Double,
        title: String,
        note: String = "",
        category: WaypointCategory = WaypointCategory.POI,
        trackId: Long? = _liveTelemetry.value.activeTrackId
    ): Long {
        val entity = WaypointEntity(
            trackId = trackId,
            timestampMs = System.currentTimeMillis(),
            latitude = latitude,
            longitude = longitude,
            altitudeM = altitudeM,
            title = title.trim().ifBlank { category.name },
            note = note.trim(),
            category = category
        )
        return waypointDao.insertWaypoint(entity)
    }

    suspend fun deleteWaypoint(id: Long) {
        waypointDao.deleteWaypointById(id)
    }

    private fun l10nContext(): Context = AppLocaleManager.wrapContext(context)

    suspend fun addSavedPlace(
        name: String,
        category: PlaceCategory,
        latitude: Double,
        longitude: Double,
        radiusMeters: Float,
        isPrivacyZone: Boolean,
        notifyOnEnter: Boolean,
        notifyOnExit: Boolean
    ): Long {
        val defaultName = l10nContext().getString(R.string.place_default_name)
        return savedPlaceDao.insertPlace(
            SavedPlaceEntity(
                name = name.trim().ifBlank { defaultName },
                category = category,
                latitude = latitude,
                longitude = longitude,
                radiusMeters = radiusMeters.coerceIn(30f, 5000f),
                isPrivacyZone = isPrivacyZone,
                notifyOnEnter = notifyOnEnter,
                notifyOnExit = notifyOnExit,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateSavedPlace(place: SavedPlaceEntity) {
        savedPlaceDao.updatePlace(place)
    }

    suspend fun deleteSavedPlace(id: Long) {
        savedPlaceDao.deletePlaceById(id)
    }

    suspend fun recordGeofenceEvent(event: GeofenceEventEntity) {
        savedPlaceDao.insertGeofenceEvent(event)
        if (event.eventType == com.vektorlog.gps.data.model.GeofenceEventType.ENTER) {
            savedPlaceDao.recordVisit(event.placeId, event.timestampMs)
        }
    }

    // Track Post-Processing Toolkit (Simplify / Clean Outliers / Trim / Split / Merge)
    suspend fun simplifyTrack(trackId: Long, toleranceMeters: Double): Int {
        val track = trackDao.getTrackById(trackId) ?: return 0
        val points = trackDao.getPointsForTrack(trackId)
        val simplified = TrackEditorEngine.simplifyDouglasPeucker(points, toleranceMeters)
        val removed = points.size - simplified.size
        if (removed > 0) {
            replaceTrackPoints(track, simplified)
        }
        return removed
    }

    suspend fun cleanTrackOutliers(trackId: Long): Int {
        val track = trackDao.getTrackById(trackId) ?: return 0
        val points = trackDao.getPointsForTrack(trackId)
        val cleaned = TrackEditorEngine.removeOutliers(points)
        val removed = points.size - cleaned.size
        if (removed > 0) {
            replaceTrackPoints(track, cleaned)
        }
        return removed
    }

    suspend fun smoothTrackRts(trackId: Long): Boolean {
        val track = trackDao.getTrackById(trackId) ?: return false
        val points = trackDao.getPointsForTrack(trackId)
        if (points.size < 3) return false
        val smoothed = TrackSmoothingEngine.smoothRtsKalman(points)
        replaceTrackPoints(track, smoothed)
        return true
    }

    suspend fun smoothTrackElevation(trackId: Long): Boolean {
        val track = trackDao.getTrackById(trackId) ?: return false
        val points = trackDao.getPointsForTrack(trackId)
        if (points.size < 5) return false
        val smoothed = TrackSmoothingEngine.smoothTrackElevation(points)
        replaceTrackPoints(track, smoothed)
        return true
    }

    suspend fun repairTrackSignalGaps(trackId: Long): Int {
        val track = trackDao.getTrackById(trackId) ?: return 0
        val points = trackDao.getPointsForTrack(trackId)
        val (repaired, inserted) = GnssGeometryEngine.repairSignalGaps(points)
        if (inserted > 0) {
            replaceTrackPoints(track, repaired)
        }
        return inserted
    }

    suspend fun trimTrack(trackId: Long, startFraction: Float, endFraction: Float): Int {
        val track = trackDao.getTrackById(trackId) ?: return 0
        val points = trackDao.getPointsForTrack(trackId)
        if (points.size < 4) return 0
        val s = (points.lastIndex * startFraction.coerceIn(0f, 0.9f)).toInt()
        val e = (points.lastIndex * endFraction.coerceIn(0.1f, 1f)).toInt()
        val trimmed = TrackEditorEngine.trim(points, s, e)
        val removed = points.size - trimmed.size
        if (removed > 0) {
            replaceTrackPoints(track, trimmed)
        }
        return removed
    }

    suspend fun splitTrackAtFraction(trackId: Long, fraction: Float): Long? {
        val track = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val splitIdx = (points.size * fraction.coerceIn(0.1f, 0.9f)).toInt()
        val (firstHalf, secondHalf) = TrackEditorEngine.split(points, splitIdx) ?: return null

        val l10n = l10nContext()
        var newTrackId: Long? = null
        database.withTransaction {
            val updatedFirst = TrackEditorEngine.recomputeTrackMetadata(
                base = track.copy(name = l10n.getString(R.string.track_part_name_fmt, track.name, 1)),
                points = firstHalf,
                preserveManualMode = true
            )
            trackDao.deletePointsForTrack(track.id)
            trackDao.insertPoints(firstHalf.map { it.copy(id = 0L, trackId = track.id) })
            trackDao.updateTrack(updatedFirst)

            val secondBase = TrackEntity(
                name = l10n.getString(R.string.track_part_name_fmt, track.name, 2),
                notes = track.notes,
                tags = track.tags,
                startedAtMs = secondHalf.first().timestampMs,
                isActive = false,
                transportMode = track.transportMode,
                profileName = track.profileName
            )
            val secondId = trackDao.insertTrack(secondBase)
            val secondWithId = TrackEditorEngine.recomputeTrackMetadata(
                base = secondBase.copy(id = secondId),
                points = secondHalf,
                preserveManualMode = true
            )
            trackDao.insertPoints(secondHalf.map { it.copy(id = 0L, trackId = secondId) })
            trackDao.updateTrack(secondWithId)

            // Reassign waypoints belonging to the second half's time window
            val splitTs = secondHalf.first().timestampMs
            val trackWaypoints = waypointDao.getWaypointsForTrack(track.id)
            for (w in trackWaypoints) {
                if (w.timestampMs >= splitTs) {
                    waypointDao.updateWaypoint(w.copy(trackId = secondId))
                }
            }
            newTrackId = secondId
        }
        if (_ghostTrack.value?.id == track.id) {
            loadGhostTrack(track.id)
        }
        return newTrackId
    }

    suspend fun mergeTracks(trackIds: List<Long>, mergedName: String): Long? {
        if (trackIds.size < 2) return null
        val tracks = trackIds.mapNotNull { trackDao.getTrackById(it) }.sortedBy { it.startedAtMs }
        if (tracks.size < 2) return null
        val pointLists = tracks.map { trackDao.getPointsForTrack(it.id) }
        val sourceWaypoints = tracks.flatMap { waypointDao.getWaypointsForTrack(it.id) }

        val defaultMerged = l10nContext().getString(R.string.track_merged_name_fmt, tracks.size)
        var newId: Long? = null
        database.withTransaction {
            val base = TrackEntity(
                name = mergedName.trim().ifBlank { defaultMerged },
                notes = tracks.mapNotNull { it.notes.takeIf(String::isNotBlank) }.joinToString(" | "),
                startedAtMs = tracks.first().startedAtMs,
                isActive = false,
                profileName = "MERGED"
            )
            val id = trackDao.insertTrack(base)
            val mergedPts = TrackEditorEngine.mergePoints(pointLists, id)
            trackDao.insertPoints(mergedPts)
            if (sourceWaypoints.isNotEmpty()) {
                waypointDao.insertWaypoints(sourceWaypoints.map { it.copy(id = 0L, trackId = id) })
            }
            trackDao.updateTrack(TrackEditorEngine.recomputeTrackMetadata(base.copy(id = id), mergedPts))
            newId = id
        }
        return newId
    }

    private suspend fun replaceTrackPoints(track: TrackEntity, newPoints: List<TrackPointEntity>) {
        database.withTransaction {
            trackDao.deletePointsForTrack(track.id)
            trackDao.insertPoints(newPoints.map { it.copy(id = 0L, trackId = track.id) })
            val updated = TrackEditorEngine.recomputeTrackMetadata(track, newPoints, preserveManualMode = true)
            trackDao.updateTrack(updated)
        }
        if (_ghostTrack.value?.id == track.id) {
            loadGhostTrack(track.id)
        }
    }

    suspend fun createReversedTrack(trackId: Long, setAsGhost: Boolean = false): Long? {
        val original = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        if (points.size < 2) return null
        val revTitle = l10nContext().getString(R.string.track_reversed_name_fmt, original.name)
        var newId: Long? = null
        database.withTransaction {
            val base = TrackEntity(
                name = revTitle,
                notes = original.notes,
                tags = original.tags,
                startedAtMs = points.first().timestampMs,
                isActive = false,
                transportMode = original.transportMode,
                profileName = "REVERSED"
            )
            val id = trackDao.insertTrack(base)
            val revPoints = TrackEditorEngine.reverseTrackPoints(points, id)
            trackDao.insertPoints(revPoints)
            val updated = TrackEditorEngine.recomputeTrackMetadata(
                base = base.copy(id = id),
                points = revPoints,
                preserveManualMode = true
            )
            trackDao.updateTrack(updated)
            newId = id
        }
        val createdId = newId
        if (createdId != null) {
            sealTrackIntegrity(createdId)
            if (setAsGhost) {
                loadGhostTrack(createdId)
            }
        }
        return createdId
    }

    suspend fun sealTrackIntegrity(trackId: Long): TrackIntegrityProof? {
        val track = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val proof = TrackIntegrityEngine.computeProof(track, points)
        settingsRepository.saveTrackIntegritySeal(trackId, proof.sealFingerprintHex)
        return proof
    }

    suspend fun verifyTrackIntegrity(trackId: Long): IntegrityVerificationResult? {
        val track = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val expectedSeal = settingsRepository.getTrackIntegritySeal(trackId)
        return TrackIntegrityEngine.verifyAgainstSeal(track, points, expectedSeal)
    }

    suspend fun exportForensicProof(trackId: Long, redactPrivacyZones: Boolean): ExportPayload? {
        val track = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val places = if (redactPrivacyZones) savedPlaceDao.getPrivacyZones() else emptyList()
        return TrackIntegrityEngine.exportForensicProofJson(track, points, places, redactPrivacyZones)
    }

    suspend fun exportEncryptedVault(passphrase: CharArray): ExportPayload {
        val plainBackup = exportFullBackup()
        return EncryptedVaultEngine.encryptBackup(plainBackup.content, passphrase)
    }

    suspend fun importEncryptedVault(
        vaultJson: String,
        passphrase: CharArray,
        fallbackName: String
    ): Pair<VaultDecryptResult, ImportResult?> {
        val decrypted = EncryptedVaultEngine.decryptBackup(vaultJson, passphrase)
        return if (decrypted is VaultDecryptResult.Success) {
            val imported = importContent(decrypted.plaintextJson, fallbackName)
            decrypted to imported
        } else {
            decrypted to null
        }
    }

    suspend fun cleanEmptyTracks(): Int {
        val report = StorageHealthEngine.analyze(trackDao.getAllTracks())
        for (id in report.emptyOrCorruptTrackIds) {
            deleteTrack(id)
        }
        return report.emptyOrCorruptTrackIds.size
    }

    suspend fun removeDuplicateTracks(): Int {
        val report = StorageHealthEngine.analyze(trackDao.getAllTracks())
        for (id in report.duplicateTrackIds) {
            deleteTrack(id)
        }
        return report.duplicateTrackIds.size
    }

    // Export helpers
    suspend fun exportTrack(
        trackId: Long,
        format: String,
        redactPrivacyZones: Boolean,
        privacyOptions: PrivacyExportOptions? = null
    ): ExportPayload? {
        val track = trackDao.getTrackById(trackId) ?: return null
        val points = trackDao.getPointsForTrack(trackId)
        val waypoints = waypointDao.getWaypointsForTrack(trackId)
        val effectiveOpts = privacyOptions ?: settingsRepository.getCurrentSettings().privacyExportOptions()
            .copy(redactPrivacyZones = redactPrivacyZones)
        val places = if (effectiveOpts.redactPrivacyZones) savedPlaceDao.getPrivacyZones() else emptyList()
        return when (format.uppercase(Locale.ROOT)) {
            "GPX" -> TrackExporter.exportGpx(track, points, waypoints, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "KML" -> TrackExporter.exportKml(track, points, waypoints, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "GEOJSON" -> TrackExporter.exportGeoJson(track, points, waypoints, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "CSV" -> TrackExporter.exportCsv(track, points, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "TCX" -> TrackExporter.exportTcx(track, points, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "NMEA" -> TrackExporter.exportNmea0183(track, points, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "REPORT" -> TrackExporter.exportAnalyticsReport(track, points, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
            "PROOF" -> TrackIntegrityEngine.exportForensicProofJson(track, points, places, effectiveOpts.redactPrivacyZones)
            else -> TrackExporter.exportGpx(track, points, waypoints, places, effectiveOpts.redactPrivacyZones, effectiveOpts)
        }
    }

    suspend fun exportFullBackup(): ExportPayload {
        val tracks = trackDao.getAllTracks()
        val pointsMap = tracks.associate { it.id to trackDao.getPointsForTrack(it.id) }
        val waypoints = waypointDao.getAllWaypoints()
        val places = savedPlaceDao.getAllPlaces()
        return TrackExporter.exportFullBackupJson(tracks, pointsMap, waypoints, places)
    }

    suspend fun importContent(rawContent: String, fallbackName: String): ImportResult {
        val result = TrackImporter.importAuto(rawContent, fallbackName)
        if (result.tracks.isEmpty() && result.waypoints.isEmpty() && result.places.isEmpty()) {
            return result
        }
        database.withTransaction {
            val insertedTrackIds = ArrayList<Long>(result.tracks.size)
            for (bundle in result.tracks) {
                val id = trackDao.insertTrack(bundle.track.copy(id = 0L, isActive = false))
                insertedTrackIds.add(id)
                bundle.points.chunked(2_000).forEach { chunk ->
                    trackDao.insertPoints(chunk.map { it.copy(id = 0L, trackId = id) })
                }
            }
            if (result.waypoints.isNotEmpty()) {
                val isBackup = result.sourceFormat == "VEKTORLOG_JSON"
                val singleTrackId = if (!isBackup && insertedTrackIds.size == 1) insertedTrackIds.first() else null
                result.waypoints.mapIndexed { idx, wpt ->
                    val mappedTrackId = if (isBackup) {
                        result.waypointTrackIndexMap[idx]?.let { insertedTrackIds.getOrNull(it) }
                    } else {
                        singleTrackId
                    }
                    wpt.copy(id = 0L, trackId = mappedTrackId)
                }.chunked(500).forEach { chunk ->
                    waypointDao.insertWaypoints(chunk)
                }
            }
            for (place in result.places) {
                savedPlaceDao.insertPlace(place.copy(id = 0L))
            }
        }
        return result
    }

    /**
     * OOM-safe streaming import directly from an [InputStream] (e.g. Android `ContentResolver`),
     * persisting tracks and points in bounded batches so 100 MB+ Google Takeout `Records.json`
     * files import cleanly on low-RAM devices.
     * Multi-batch chunks belonging to the same Google Timeline UTC day (e.g. >20k-point single day
     * or combined `semanticSegments` + `rawSignals` exports) are merged into one daily track.
     */
    suspend fun importStream(inputStream: InputStream, fallbackName: String): StreamImportSummary {
        return persistImportStream(
            inputStream = inputStream,
            fallbackName = fallbackName,
            maxBufferedPoints = TrackImporter.DEFAULT_STREAM_BATCH_POINTS,
            runInTransaction = { block -> database.withTransaction { block() } },
            insertTrack = { trackDao.insertTrack(it) },
            insertPoints = { trackDao.insertPoints(it) },
            getTrackById = { trackDao.getTrackById(it) },
            getPointsForTrack = { trackDao.getPointsForTrack(it) },
            updateTrack = { trackDao.updateTrack(it) },
            insertWaypoints = { waypointDao.insertWaypoints(it) },
            insertPlace = { savedPlaceDao.insertPlace(it) }
        )
    }

    suspend fun runRetentionCleanup() {
        val settings = settingsRepository.getCurrentSettings()
        if (settings.retentionDays > 0) {
            val cutoff = System.currentTimeMillis() - settings.retentionDays * 86_400_000L
            trackDao.deleteTracksOlderThan(cutoff)
            savedPlaceDao.pruneOldGeofenceEvents(cutoff)
            val activeGhostId = _ghostTrack.value?.id
            if (activeGhostId != null && trackDao.getTrackById(activeGhostId) == null) {
                loadGhostTrack(null)
            }
        }
    }

    private fun defaultTrackName(epochMs: Long): String {
        val l10n = l10nContext()
        val locale = l10n.resources.configuration.locales.let { if (!it.isEmpty) it[0] else Locale.getDefault() }
        val fmt = SimpleDateFormat("MMM dd • HH:mm", locale)
        return l10n.getString(R.string.track_default_name_fmt, fmt.format(Date(epochMs)))
    }

    companion object {
        /**
         * Pure repository-level streaming persistence coordinator.
         * Persists track/point/waypoint/place batches in bounded chunks and merges multi-batch
         * chunks belonging to the same Google Timeline UTC day into a single daily track.
         */
        internal suspend fun persistImportStream(
            inputStream: InputStream,
            fallbackName: String,
            maxBufferedPoints: Int = TrackImporter.DEFAULT_STREAM_BATCH_POINTS,
            runInTransaction: suspend (suspend () -> Unit) -> Unit,
            insertTrack: suspend (TrackEntity) -> Long,
            insertPoints: suspend (List<TrackPointEntity>) -> Unit,
            getTrackById: suspend (Long) -> TrackEntity?,
            getPointsForTrack: suspend (Long) -> List<TrackPointEntity>,
            updateTrack: suspend (TrackEntity) -> Unit,
            insertWaypoints: suspend (List<WaypointEntity>) -> Unit,
            insertPlace: suspend (SavedPlaceEntity) -> Unit
        ): StreamImportSummary {
            val insertedTrackIds = ArrayList<Long>()
            val timelineTrackIdByDayName = HashMap<String, Long>()
            val mergedTrackIds = LinkedHashSet<Long>()
            var sawMultipleTrackBatches = false
            var trackBatchCount = 0

            val rawSummary = TrackImporter.importStreamBatched(
                inputStream = inputStream,
                fallbackName = fallbackName,
                maxBufferedPoints = maxBufferedPoints,
                onTrackBatch = { bundles ->
                    trackBatchCount++
                    if (trackBatchCount > 1) sawMultipleTrackBatches = true
                    runInTransaction {
                        for (bundle in bundles) {
                            val isGoogleTimeline = bundle.track.importedSource == "GOOGLE_TIMELINE"
                            val existingId = if (isGoogleTimeline) timelineTrackIdByDayName[bundle.track.name] else null
                            val targetId = if (existingId != null) {
                                mergedTrackIds.add(existingId)
                                existingId
                            } else {
                                val id = insertTrack(bundle.track.copy(id = 0L, isActive = false))
                                insertedTrackIds.add(id)
                                if (isGoogleTimeline) {
                                    timelineTrackIdByDayName[bundle.track.name] = id
                                }
                                id
                            }
                            bundle.points.chunked(2_000).forEach { chunk ->
                                insertPoints(chunk.map { it.copy(id = 0L, trackId = targetId) })
                            }
                        }
                    }
                },
                onWaypoints = { waypoints, waypointTrackIndexMap, sourceFormat ->
                    runInTransaction {
                        val isBackup = sourceFormat == "VEKTORLOG_JSON"
                        val isTimeline = sourceFormat == "GOOGLE_TIMELINE"
                        val singleTrackId = if (!isBackup && !isTimeline && !sawMultipleTrackBatches && insertedTrackIds.size == 1) {
                            insertedTrackIds.first()
                        } else {
                            null
                        }
                        waypoints.mapIndexed { idx, wpt ->
                            val mappedTrackId = if (isBackup) {
                                waypointTrackIndexMap[idx]?.let { insertedTrackIds.getOrNull(it) }
                            } else {
                                singleTrackId
                            }
                            wpt.copy(id = 0L, trackId = mappedTrackId)
                        }.chunked(500).forEach { chunk ->
                            insertWaypoints(chunk)
                        }
                    }
                },
                onPlaces = { places ->
                    runInTransaction {
                        for (place in places) {
                            insertPlace(place.copy(id = 0L))
                        }
                    }
                }
            )

            // Recompute accurate summary stats for any Google Timeline day that spanned multiple stream batches
            for (mergedId in mergedTrackIds) {
                runInTransaction {
                    val track = getTrackById(mergedId) ?: return@runInTransaction
                    val allDayPts = getPointsForTrack(mergedId)
                    if (allDayPts.isNotEmpty()) {
                        val recomputed = TrackEditorEngine.recomputeTrackMetadata(
                            base = track.copy(startedAtMs = allDayPts.first().timestampMs),
                            points = allDayPts
                        )
                        updateTrack(recomputed)
                    }
                }
            }

            return if (mergedTrackIds.isNotEmpty()) {
                rawSummary.copy(tracksCount = insertedTrackIds.size)
            } else {
                rawSummary
            }
        }
    }
}
