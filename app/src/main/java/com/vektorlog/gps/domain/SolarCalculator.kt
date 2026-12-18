package com.vektorlog.gps.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

data class SolarDaylightInfo(
    val sunriseEpochMs: Long?,
    val sunsetEpochMs: Long?,
    val civilDuskEpochMs: Long?,
    val goldenHourStartEpochMs: Long?,
    val solarElevationDeg: Float,
    val isDaylight: Boolean,
    val minutesUntilSunset: Long?,     // positive when sun is up and sunset is ahead
    val minutesUntilCivilDusk: Long?,  // positive when civil dusk is ahead
    val isPolarDay: Boolean = false,
    val isPolarNight: Boolean = false
)

/**
 * 100% Offline Astronomical Solar & Daylight Safety Calculator (NOAA Solar Equations).
 * Gives hikers, cyclists, and runners exact Sunrise, Sunset, Golden Hour, Civil Twilight,
 * solar elevation angle, and remaining daylight minutes from pure WGS84 coordinates & date.
 */
object SolarCalculator {

    private const val SUNRISE_ZENITH_DEG = 90.833      // Atmospheric refraction + solar disc radius
    private const val CIVIL_TWILIGHT_ZENITH_DEG = 96.0 // Sun 6° below horizon
    private const val GOLDEN_HOUR_ZENITH_DEG = 84.0    // Sun 6° above horizon

    fun compute(
        latitude: Double,
        longitude: Double,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SolarDaylightInfo {
        if (!latitude.isFinite() || !longitude.isFinite()) {
            return SolarDaylightInfo(null, null, null, null, 0f, false, null, null)
        }
        val lat = latitude.coerceIn(-89.5, 89.5)
        val lon = longitude.coerceIn(-180.0, 180.0)

        val zdt = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val date = zdt.toLocalDate()
        val dayOfYear = date.dayOfYear
        val utcOffsetHours = zdt.offset.totalSeconds / 3600.0
        val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()

        // Fractional year (radians) at solar noon
        val gammaNoon = (2.0 * PI / 365.0) * (dayOfYear - 1)
        val eqTimeMin = equationOfTimeMinutes(gammaNoon)
        val declRad = solarDeclinationRad(gammaNoon)

        // Instantaneous solar elevation right now
        val localMinutes = zdt.hour * 60.0 + zdt.minute + zdt.second / 60.0
        val gammaNow = (2.0 * PI / 365.0) * (dayOfYear - 1 + (zdt.hour - 12.0) / 24.0)
        val eqNow = equationOfTimeMinutes(gammaNow)
        val declNow = solarDeclinationRad(gammaNow)
        val trueSolarMin = (localMinutes + eqNow + 4.0 * lon - 60.0 * utcOffsetHours).let {
            ((it % 1440.0) + 1440.0) % 1440.0
        }
        val hourAngleDeg = trueSolarMin / 4.0 - 180.0
        val latRad = Math.toRadians(lat)
        val haRad = Math.toRadians(hourAngleDeg)
        val sinElev = (sin(latRad) * sin(declNow) + cos(latRad) * cos(declNow) * cos(haRad))
            .coerceIn(-1.0, 1.0)
        val solarElevDeg = Math.toDegrees(asin(sinElev)).toFloat()

        // Sunrise / Sunset / Twilight hour angles
        val solarNoonMin = 720.0 - 4.0 * lon - eqTimeMin + utcOffsetHours * 60.0
        val cosHaSunrise = cosHourAngle(latRad, declRad, SUNRISE_ZENITH_DEG)

        if (cosHaSunrise < -1.0) {
            // Midnight Sun (Polar Day)
            return SolarDaylightInfo(
                sunriseEpochMs = null,
                sunsetEpochMs = null,
                civilDuskEpochMs = null,
                goldenHourStartEpochMs = null,
                solarElevationDeg = solarElevDeg,
                isDaylight = true,
                minutesUntilSunset = null,
                minutesUntilCivilDusk = null,
                isPolarDay = true
            )
        }
        if (cosHaSunrise > 1.0) {
            // Polar Night
            return SolarDaylightInfo(
                sunriseEpochMs = null,
                sunsetEpochMs = null,
                civilDuskEpochMs = null,
                goldenHourStartEpochMs = null,
                solarElevationDeg = solarElevDeg,
                isDaylight = false,
                minutesUntilSunset = null,
                minutesUntilCivilDusk = null,
                isPolarNight = true
            )
        }

        val haSunriseDeg = Math.toDegrees(acos(cosHaSunrise))
        val sunriseMin = solarNoonMin - haSunriseDeg * 4.0
        val sunsetMin = solarNoonMin + haSunriseDeg * 4.0

        val sunriseMs = dayStartMs + (sunriseMin * 60_000.0).toLong()
        val sunsetMs = dayStartMs + (sunsetMin * 60_000.0).toLong()

        val cosHaDusk = cosHourAngle(latRad, declRad, CIVIL_TWILIGHT_ZENITH_DEG)
        val duskMs = if (cosHaDusk in -1.0..1.0) {
            val duskMin = solarNoonMin + Math.toDegrees(acos(cosHaDusk)) * 4.0
            dayStartMs + (duskMin * 60_000.0).toLong()
        } else {
            null
        }

        val cosHaGolden = cosHourAngle(latRad, declRad, GOLDEN_HOUR_ZENITH_DEG)
        val goldenMs = if (cosHaGolden in -1.0..1.0) {
            val goldenMin = solarNoonMin + Math.toDegrees(acos(cosHaGolden)) * 4.0
            dayStartMs + (goldenMin * 60_000.0).toLong()
        } else {
            null
        }

        val minsToSunset = if (sunsetMs > nowEpochMs) (sunsetMs - nowEpochMs) / 60_000L else null
        val minsToDusk = if (duskMs != null && duskMs > nowEpochMs) (duskMs - nowEpochMs) / 60_000L else null

        return SolarDaylightInfo(
            sunriseEpochMs = sunriseMs,
            sunsetEpochMs = sunsetMs,
            civilDuskEpochMs = duskMs,
            goldenHourStartEpochMs = goldenMs,
            solarElevationDeg = solarElevDeg,
            isDaylight = solarElevDeg > -0.833f,
            minutesUntilSunset = minsToSunset,
            minutesUntilCivilDusk = minsToDusk
        )
    }

    private fun equationOfTimeMinutes(gamma: Double): Double = 229.18 * (
        0.000075 +
            0.001868 * cos(gamma) -
            0.032077 * sin(gamma) -
            0.014615 * cos(2.0 * gamma) -
            0.040849 * sin(2.0 * gamma)
        )

    private fun solarDeclinationRad(gamma: Double): Double =
        0.006918 -
            0.399912 * cos(gamma) +
            0.070257 * sin(gamma) -
            0.006758 * cos(2.0 * gamma) +
            0.000907 * sin(2.0 * gamma) -
            0.002697 * cos(3.0 * gamma) +
            0.00148 * sin(3.0 * gamma)

    private fun cosHourAngle(latRad: Double, declRad: Double, zenithDeg: Double): Double {
        val zenRad = Math.toRadians(zenithDeg)
        val denom = (cos(latRad) * cos(declRad)).coerceAtLeast(1e-9)
        return (cos(zenRad) / denom) - tan(latRad) * tan(declRad)
    }
}
