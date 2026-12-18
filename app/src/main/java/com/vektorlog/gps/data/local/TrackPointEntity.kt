package com.vektorlog.gps.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.vektorlog.gps.data.model.TransportMode

@Entity(
    tableName = "track_points",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["trackId", "timestampMs"]),
        Index(value = ["timestampMs"])
    ]
)
data class TrackPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackId: Long,
    val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val rawLatitude: Double = latitude,
    val rawLongitude: Double = longitude,
    val altitudeM: Double = 0.0,
    val barometricAltitudeM: Double? = null,
    val speedMps: Float = 0f,
    val bearingDeg: Float = 0f,
    val accuracyM: Float = 0f,
    val verticalAccuracyM: Float? = null,
    val satellitesUsed: Int = 0,
    val gradePercent: Float = 0f,
    val transportMode: TransportMode = TransportMode.UNKNOWN,
    val provider: String = "gps",
    val batteryPercent: Int? = null
)
