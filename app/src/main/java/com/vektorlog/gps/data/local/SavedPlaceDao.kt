package com.vektorlog.gps.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPlaceDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlace(place: SavedPlaceEntity): Long

    @Update
    suspend fun updatePlace(place: SavedPlaceEntity)

    @Query("SELECT * FROM saved_places ORDER BY isPrivacyZone DESC, name ASC")
    fun observeAllPlaces(): Flow<List<SavedPlaceEntity>>

    @Query("SELECT * FROM saved_places ORDER BY isPrivacyZone DESC, name ASC")
    suspend fun getAllPlaces(): List<SavedPlaceEntity>

    @Query("SELECT * FROM saved_places WHERE isPrivacyZone = 1")
    suspend fun getPrivacyZones(): List<SavedPlaceEntity>

    @Query("DELETE FROM saved_places WHERE id = :id")
    suspend fun deletePlaceById(id: Long)

    @Query("UPDATE saved_places SET visitCount = visitCount + 1, lastVisitedMs = :visitedAtMs WHERE id = :id")
    suspend fun recordVisit(id: Long, visitedAtMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGeofenceEvent(event: GeofenceEventEntity): Long

    @Query("SELECT * FROM geofence_events ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecentGeofenceEvents(limit: Int = 50): Flow<List<GeofenceEventEntity>>

    @Query("DELETE FROM geofence_events WHERE timestampMs < :cutoffMs")
    suspend fun pruneOldGeofenceEvents(cutoffMs: Long)
}
