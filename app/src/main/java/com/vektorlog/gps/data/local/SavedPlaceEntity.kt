package com.vektorlog.gps.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vektorlog.gps.data.model.PlaceCategory

@Entity(
    tableName = "saved_places",
    indices = [Index(value = ["isPrivacyZone"])]
)
data class SavedPlaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val category: PlaceCategory = PlaceCategory.FAVORITE,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float = 150f,
    val isPrivacyZone: Boolean = false,
    val notifyOnEnter: Boolean = false,
    val notifyOnExit: Boolean = false,
    val createdAtMs: Long,
    val visitCount: Int = 0,
    val lastVisitedMs: Long? = null
)
