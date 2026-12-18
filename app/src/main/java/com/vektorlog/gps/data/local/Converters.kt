package com.vektorlog.gps.data.local

import androidx.room.TypeConverter
import com.vektorlog.gps.data.model.GeofenceEventType
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.WaypointCategory

class Converters {

    @TypeConverter
    fun fromTransportMode(value: TransportMode): String = value.name

    @TypeConverter
    fun toTransportMode(value: String): TransportMode =
        runCatching { TransportMode.valueOf(value) }.getOrDefault(TransportMode.UNKNOWN)

    @TypeConverter
    fun fromWaypointCategory(value: WaypointCategory): String = value.name

    @TypeConverter
    fun toWaypointCategory(value: String): WaypointCategory =
        runCatching { WaypointCategory.valueOf(value) }.getOrDefault(WaypointCategory.POI)

    @TypeConverter
    fun fromPlaceCategory(value: PlaceCategory): String = value.name

    @TypeConverter
    fun toPlaceCategory(value: String): PlaceCategory =
        runCatching { PlaceCategory.valueOf(value) }.getOrDefault(PlaceCategory.OTHER)

    @TypeConverter
    fun fromGeofenceEventType(value: GeofenceEventType): String = value.name

    @TypeConverter
    fun toGeofenceEventType(value: String): GeofenceEventType =
        runCatching { GeofenceEventType.valueOf(value) }.getOrDefault(GeofenceEventType.ENTER)
}
