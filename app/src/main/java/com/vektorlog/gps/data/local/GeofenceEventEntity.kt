package com.vektorlog.gps.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vektorlog.gps.data.model.GeofenceEventType

@Entity(
    tableName = "geofence_events",
    indices = [
        Index(value = ["placeId"]),
        Index(value = ["timestampMs"])
    ]
)
data class GeofenceEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val placeId: Long,
    val placeName: String,
    val eventType: GeofenceEventType,
    val timestampMs: Long,
    val latitude: Double,
    val longitude: Double
)
