package com.vektorlog.gps.data.model

data class SatelliteInfo(
    val svid: Int,
    val constellation: GnssConstellation,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val cn0DbHz: Float,
    val usedInFix: Boolean,
    val hasEphemeris: Boolean = false,
    val hasAlmanac: Boolean = false,
    val carrierFrequencyHz: Float? = null,
    val isDualFrequencyL5: Boolean = false
)

data class GnssSnapshot(
    val satellites: List<SatelliteInfo> = emptyList(),
    val totalVisible: Int = 0,
    val usedInFix: Int = 0,
    val avgCn0DbHz: Float = 0f,
    val l5DualBandCount: Int = 0,
    val ttffMs: Int? = null,
    val hdop: Float? = null,
    val vdop: Float? = null,
    val pdop: Float? = null,
    val qualityGrade: String = "—",
    val updatedAtMs: Long = 0L
)

data class BarometerSnapshot(
    val available: Boolean = false,
    val pressureHpa: Float? = null,
    val barometricAltitudeM: Double? = null,
    val seaLevelPressureHpa: Float = 1013.25f,
    val trendHpaPerHour: Float = 0f,
    val stormWarning: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class LiveLocationTelemetry(
    val hasFix: Boolean = false,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val altitudeM: Double = 0.0,
    val barometricAltitudeM: Double? = null,
    val speedMps: Float = 0f,
    val bearingDeg: Float = 0f,
    val accuracyM: Float = 0f,
    val verticalAccuracyM: Float? = null,
    val gradePercent: Float = 0f,
    val gradeAdjustedSpeedMps: Float = 0f,
    val transportMode: TransportMode = TransportMode.UNKNOWN,
    val provider: String = "",
    val batteryPercent: Int = 100,
    val activeTrackId: Long? = null,
    val activeTrackName: String = "",
    val pointCount: Int = 0,
    val distanceMeters: Double = 0.0,
    val movingDurationMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val elevationGainM: Double = 0.0,
    val elevationLossM: Double = 0.0,
    val maxSpeedMps: Float = 0f,
    val avgSpeedMps: Float = 0f,
    val filteredOutliers: Int = 0,
    val startLatitude: Double? = null,
    val startLongitude: Double? = null,
    val startAltitudeM: Double? = null,
    val batteryStartPct: Int? = null,
    val isAutoPaused: Boolean = false,
    val lowBatteryDowngraded: Boolean = false,
    val activeIntervalMs: Long = 5_000L,
    val timestampMs: Long = 0L,
    val isMockFix: Boolean = false,
    val magneticDeclinationDeg: Float = 0f,
    val magneticBearingDeg: Float = 0f,
    val effectiveOxygenPct: Float = 20.95f
)
