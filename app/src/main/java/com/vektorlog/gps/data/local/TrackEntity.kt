package com.vektorlog.gps.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vektorlog.gps.data.model.TransportMode

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["startedAtMs"]),
        Index(value = ["isActive"])
    ]
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val notes: String = "",
    val tags: String = "",
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val isActive: Boolean = false,
    val transportMode: TransportMode = TransportMode.UNKNOWN,
    val profileName: String = "BALANCED_SMART",
    val distanceMeters: Double = 0.0,
    val movingDurationMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val avgSpeedMps: Float = 0f,
    val maxSpeedMps: Float = 0f,
    val minAltitudeM: Double? = null,
    val maxAltitudeM: Double? = null,
    val elevationGainM: Double = 0.0,
    val elevationLossM: Double = 0.0,
    val pointCount: Int = 0,
    val batteryStartPct: Int? = null,
    val batteryEndPct: Int? = null,
    val startLat: Double? = null,
    val startLon: Double? = null,
    val endLat: Double? = null,
    val endLon: Double? = null,
    val importedSource: String? = null
)
