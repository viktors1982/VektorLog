package com.vektorlog.gps.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vektorlog.gps.data.model.WaypointCategory

@Entity(
    tableName = "waypoints",
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["timestampMs"])
    ]
)
data class WaypointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: Long? = null,
    val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeM: Double = 0.0,
    val title: String,
    val note: String = "",
    val category: WaypointCategory = WaypointCategory.POI,
    val isFavorite: Boolean = false
)
