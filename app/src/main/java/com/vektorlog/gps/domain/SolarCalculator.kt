package com.vektorlog.gps.domain

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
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
    val minutesUntilSunset: Long?,     // positive ONLY when sun is up (now in [sunrise, sunset))
    val minutesUntilCivilDusk: Long?,  // positive ONLY when now in [sunrise, civilDusk)
    val isPolarDay: Boolean = false,
    val isPolarNight: Boolean = false,
    val minutesUntilSunrise: Long? = null // positive when before sunrise (now < sunrise)
)

/**
 * 100% Offline Astronomical Solar & Daylight Safety Calculator (NOAA Solar Equations).
 * Gives hikers, cyclists, and runners exact Sunrise, Sunset, Golden Hour, Civil Twilight,
 * solar elevation angle, and remaining daylight minutes from pure WGS84 coordinates & date.
 *
 * All event timestamps are anchored strictly in UTC solar time for the local calendar date,
 * eliminating ±1h DST transition errors and pre-dawn daylight countdown bugs.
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
        val lon = GeoMath.normalizeLon(longitude)

        val nowInstant = Instant.ofEpochMilli(nowEpochMs)
        val localZdt = nowInstant.atZone(zoneId)
        val utcZdt = nowInstant.atZone(ZoneOffset.UTC)
        val localDate = localZdt.toLocalDate()
        val daysInYear = if (localDate.isLeapYear) 366.0 else 365.0

        // Instantaneous solar elevation using exact UTC hour
        val utcDaysInYear = if (utcZdt.toLocalDate().isLeapYear) 366.0 else 365.0
        val utcMinutes = utcZdt.hour * 60.0 + utcZdt.minute + utcZdt.second / 60.0
        val gammaNow = (2.0 * PI / utcDaysInYear) * (utcZdt.dayOfYear - 1 + (utcZdt.hour - 12.0) / 24.0)
        val eqNow = equationOfTimeMinutes(gammaNow)
        val declNow = solarDeclinationRad(gammaNow)
        val trueSolarMin = ((utcMinutes + eqNow + 4.0 * lon) % 1440.0 + 1440.0) % 1440.0
        val hourAngleDeg = trueSolarMin / 4.0 - 180.0
        val latRad = Math.toRadians(lat)
        val haRad = Math.toRadians(hourAngleDeg)
        val sinElev = (sin(latRad) * sin(declNow) + cos(latRad) * cos(declNow) * cos(haRad))
            .coerceIn(-1.0, 1.0)
        val solarElevDeg = Math.toDegrees(asin(sinElev)).toFloat()

        // Solar noon in UTC minutes for the local calendar date (DST-immune!)
        // Fractional year at approximate local solar noon (UTC hour = 12 - lon/15)
        val approxNoonUtcHour = 12.0 - lon / 15.0
        val gammaNoon = (2.0 * PI / daysInYear) * (localDate.dayOfYear - 1 + (approxNoonUtcHour - 12.0) / 24.0)
        val eqTimeMin = equationOfTimeMinutes(gammaNoon)
        val declRad = solarDeclinationRad(gammaNoon)
        val cosHaSunrise = cosHourAngle(latRad, declRad, SUNRISE_ZENITH_DEG)

        if (cosHaSunrise < -1.0) {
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

        // Anchor UTC midnight of the local calendar date: immune to DST spring/fall 1-hour shifts
        val utcMidnightForLocalDateMs = LocalDateTime.of(localDate, LocalTime.MIDNIGHT)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
        val solarNoonUtcMin = 720.0 - 4.0 * lon - eqTimeMin

        val haSunriseDeg = Math.toDegrees(acos(cosHaSunrise))
        val sunriseUtcMin = solarNoonUtcMin - haSunriseDeg * 4.0
        val sunsetUtcMin = solarNoonUtcMin + haSunriseDeg * 4.0

        val sunriseMs = utcMidnightForLocalDateMs + (sunriseUtcMin * 60_000.0).toLong()
        val sunsetMs = utcMidnightForLocalDateMs + (sunsetUtcMin * 60_000.0).toLong()

        val cosHaDusk = cosHourAngle(latRad, declRad, CIVIL_TWILIGHT_ZENITH_DEG)
        val duskMs = if (cosHaDusk in -1.0..1.0) {
            val duskUtcMin = solarNoonUtcMin + Math.toDegrees(acos(cosHaDusk)) * 4.0
            utcMidnightForLocalDateMs + (duskUtcMin * 60_000.0).toLong()
        } else {
            null
        }

        val cosHaGolden = cosHourAngle(latRad, declRad, GOLDEN_HOUR_ZENITH_DEG)
        val goldenMs = if (cosHaGolden in -1.0..1.0) {
            val goldenUtcMin = solarNoonUtcMin + Math.toDegrees(acos(cosHaGolden)) * 4.0
            utcMidnightForLocalDateMs + (goldenUtcMin * 60_000.0).toLong()
        } else {
            null
        }

        // Remaining daylight countdowns ONLY apply once the sun has actually risen!
        val isBeforeSunrise = nowEpochMs < sunriseMs
        val isSunUp = nowEpochMs in sunriseMs until sunsetMs
        val minsToSunset = if (isSunUp) ((sunsetMs - nowEpochMs) / 60_000L).coerceAtLeast(1L) else null
        val minsToDusk = if (!isBeforeSunrise && duskMs != null && nowEpochMs < duskMs) {
            ((duskMs - nowEpochMs) / 60_000L).coerceAtLeast(1L)
        } else {
            null
        }
        val minsToSunrise = if (isBeforeSunrise) ((sunriseMs - nowEpochMs) / 60_000L).coerceAtLeast(1L) else null

        return SolarDaylightInfo(
            sunriseEpochMs = sunriseMs,
            sunsetEpochMs = sunsetMs,
            civilDuskEpochMs = duskMs,
            goldenHourStartEpochMs = goldenMs,
            solarElevationDeg = solarElevDeg,
            isDaylight = isSunUp || solarElevDeg > -0.833f,
            minutesUntilSunset = minsToSunset,
            minutesUntilCivilDusk = minsToDusk,
            minutesUntilSunrise = minsToSunrise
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
