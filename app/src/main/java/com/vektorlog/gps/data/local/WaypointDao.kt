package com.vektorlog.gps.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WaypointDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWaypoint(waypoint: WaypointEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWaypoints(waypoints: List<WaypointEntity>)

    @Update
    suspend fun updateWaypoint(waypoint: WaypointEntity)

    @Query("SELECT * FROM waypoints ORDER BY timestampMs DESC")
    fun observeAllWaypoints(): Flow<List<WaypointEntity>>

    @Query("SELECT * FROM waypoints ORDER BY timestampMs DESC")
    suspend fun getAllWaypoints(): List<WaypointEntity>

    @Query("SELECT * FROM waypoints WHERE trackId = :trackId ORDER BY timestampMs ASC")
    fun observeWaypointsForTrack(trackId: Long): Flow<List<WaypointEntity>>

    @Query("SELECT * FROM waypoints WHERE trackId = :trackId ORDER BY timestampMs ASC")
    suspend fun getWaypointsForTrack(trackId: Long): List<WaypointEntity>

    @Query("SELECT * FROM waypoints WHERE category = 'PARKING' ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatestParkingWaypoint(): Flow<WaypointEntity?>

    @Query("DELETE FROM waypoints WHERE id = :id")
    suspend fun deleteWaypointById(id: Long)
}
