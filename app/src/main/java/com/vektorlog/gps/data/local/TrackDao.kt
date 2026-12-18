package com.vektorlog.gps.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.vektorlog.gps.data.model.TransportMode
import kotlinx.coroutines.flow.Flow

data class PointCoordProjection(
    val trackId: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Float,
    val altitudeM: Double,
    val timestampMs: Long,
    val gradePercent: Float = 0f,
    val transportMode: TransportMode = TransportMode.UNKNOWN,
    val accuracyM: Float = 0f
)

@Dao
interface TrackDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrack(track: TrackEntity): Long

    @Update
    suspend fun updateTrack(track: TrackEntity)

    @Query("SELECT * FROM tracks ORDER BY startedAtMs DESC")
    fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY startedAtMs DESC")
    suspend fun getAllTracks(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    fun observeTrackById(trackId: Long): Flow<TrackEntity?>

    @Query("SELECT * FROM tracks WHERE isActive = 1 ORDER BY startedAtMs DESC LIMIT 1")
    suspend fun getActiveTrack(): TrackEntity?

    @Query("UPDATE tracks SET isActive = 0, endedAtMs = COALESCE(endedAtMs, :endedAtMs) WHERE isActive = 1")
    suspend fun clearActiveFlagOnAllTracks(endedAtMs: Long)

    @Query("SELECT * FROM tracks WHERE startedAtMs >= :startMs AND startedAtMs < :endMs ORDER BY startedAtMs DESC")
    fun observeTracksInRange(startMs: Long, endMs: Long): Flow<List<TrackEntity>>

    @Query("DELETE FROM tracks WHERE id = :trackId")
    suspend fun deleteTrackById(trackId: Long)

    @Query("DELETE FROM tracks WHERE isActive = 0 AND startedAtMs < :cutoffMs")
    suspend fun deleteTracksOlderThan(cutoffMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPoint(point: TrackPointEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPoints(points: List<TrackPointEntity>)

    @Query("SELECT * FROM track_points WHERE trackId = :trackId ORDER BY timestampMs ASC")
    fun observePointsForTrack(trackId: Long): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points WHERE trackId = :trackId ORDER BY timestampMs ASC")
    suspend fun getPointsForTrack(trackId: Long): List<TrackPointEntity>

    @Query("SELECT * FROM track_points WHERE timestampMs >= :startMs AND timestampMs < :endMs ORDER BY timestampMs ASC")
    fun observePointsInRange(startMs: Long, endMs: Long): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points WHERE timestampMs >= :startMs AND timestampMs < :endMs ORDER BY timestampMs ASC")
    suspend fun getPointsInRange(startMs: Long, endMs: Long): List<TrackPointEntity>

    @Query("SELECT trackId, latitude, longitude, speedMps, altitudeM, timestampMs, gradePercent, transportMode, accuracyM FROM track_points ORDER BY timestampMs ASC")
    fun observeAllPointCoords(): Flow<List<PointCoordProjection>>

    @Query("SELECT trackId, latitude, longitude, speedMps, altitudeM, timestampMs, gradePercent, transportMode, accuracyM FROM track_points ORDER BY timestampMs ASC")
    suspend fun getAllPointCoords(): List<PointCoordProjection>

    @Query("SELECT trackId, latitude, longitude, speedMps, altitudeM, timestampMs, gradePercent, transportMode, accuracyM FROM track_points WHERE trackId IN (:trackIds) ORDER BY timestampMs ASC")
    suspend fun getPointCoordsForTracks(trackIds: List<Long>): List<PointCoordProjection>

    @Query("SELECT COUNT(*) FROM track_points")
    suspend fun getTotalPointCount(): Int

    @Query("DELETE FROM track_points WHERE trackId = :trackId")
    suspend fun deletePointsForTrack(trackId: Long)
}
