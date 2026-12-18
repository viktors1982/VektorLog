package com.vektorlog.gps.data.model

enum class TrackingProfile(
    val defaultIntervalMs: Long,
    val minDistanceMeters: Float,
    val maxAccuracyMeters: Float,
    val preferGpsOnly: Boolean
) {
    ULTRA_PRECISION(
        defaultIntervalMs = 1_000L,
        minDistanceMeters = 1f,
        maxAccuracyMeters = 25f,
        preferGpsOnly = true
    ),
    SPORT(
        defaultIntervalMs = 2_000L,
        minDistanceMeters = 3f,
        maxAccuracyMeters = 35f,
        preferGpsOnly = true
    ),
    BALANCED_SMART(
        defaultIntervalMs = 5_000L,
        minDistanceMeters = 8f,
        maxAccuracyMeters = 50f,
        preferGpsOnly = false
    ),
    BATTERY_SAVER(
        defaultIntervalMs = 15_000L,
        minDistanceMeters = 25f,
        maxAccuracyMeters = 75f,
        preferGpsOnly = false
    ),
    TIMELINE_PASSIVE(
        defaultIntervalMs = 30_000L,
        minDistanceMeters = 50f,
        maxAccuracyMeters = 100f,
        preferGpsOnly = false
    ),
    CUSTOM(
        defaultIntervalMs = 5_000L,
        minDistanceMeters = 10f,
        maxAccuracyMeters = 50f,
        preferGpsOnly = false
    )
}

enum class TransportMode {
    UNKNOWN,
    STATIONARY,
    WALKING,
    RUNNING,
    CYCLING,
    DRIVING,
    TRANSIT,
    FLIGHT
}

enum class WaypointCategory {
    POI,
    PARKING,
    PHOTO,
    HAZARD,
    CAMP,
    FUEL,
    FOOD,
    WATER,
    VIEWPOINT,
    NOTE
}

enum class MapStyleMode(val requiresNetwork: Boolean) {
    OFFLINE_TACTICAL(false),
    CARTO_DARK(true),
    OSM_STANDARD(true),
    OPEN_TOPO(true)
}

enum class TrackColorMode {
    SPEED,
    ALTITUDE,
    GRADE,
    MODE,
    ACCURACY,
    SOLID
}

enum class MapOverlayMode {
    TRACKS,
    HEATMAP,
    FOG_OF_WAR,
    EXPLORER_TILES
}

enum class UnitSystem {
    METRIC,
    IMPERIAL,
    NAUTICAL
}

enum class CoordinateFormat {
    DECIMAL_DEGREES,
    DMS,
    DDM,
    MGRS,
    PLUS_CODE
}

enum class AppThemeMode {
    SYSTEM,
    DARK,
    OLED_BLACK,
    LIGHT
}

enum class TrackingState {
    IDLE,
    RECORDING,
    PAUSED,
    AUTO_PAUSED
}

enum class PlaceCategory {
    HOME,
    WORK,
    GYM,
    FAVORITE,
    PRIVACY_ONLY,
    OTHER
}

enum class GeofenceEventType {
    ENTER,
    EXIT
}

enum class GnssConstellation {
    GPS,
    GLONASS,
    GALILEO,
    BEIDOU,
    QZSS,
    SBAS,
    IRNSS,
    UNKNOWN
}
